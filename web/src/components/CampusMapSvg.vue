<script setup lang="ts">
/**
 * 纯离线 SVG 校园地图。
 *
 * 依据 docs/DESIGN.md 第 2、4 节：
 * - 以 2440×760 米场景范围等比投影、y 轴向上为北、四周留白 24 px；
 * - 分层渲染区域背景、道路、建筑、选中路线、站点与调度车；
 * - 状态同时用颜色与非颜色形状（三角/圆形/箭头/感叹号）表达；
 * - 站点与车辆可键盘聚焦，Enter/Space 选中，焦点使用 2 px 可见轮廓。
 * 地图不引用远程字体、瓦片或 CDN；里程一律取自后端米制字段。
 */
import { computed } from "vue";
import type {
  CampusMap,
  MapArea,
  MapEdge,
  MapNode,
  StationInventoryItem,
  TripRoute,
  TruckItem,
  TruckState,
} from "../api/types";
import {
  createMapProjection,
  layoutLabels,
  MAP_PADDING,
  SCENARIO_HEIGHT_M,
  SCENARIO_WIDTH_M,
  type LabelPlacement,
} from "../utils/mapProjection";
import {
  resolveTruckPosition,
  stageForTruckState,
} from "../utils/truckInterpolation";

const props = withDefaults(
  defineProps<{
    map: CampusMap | null;
    stations: StationInventoryItem[];
    trucks: TruckItem[];
    selectedStationId?: string | null;
    selectedTripRoute?: TripRoute | null;
    simAt?: string | null;
    paused?: boolean;
    reducedMotion?: boolean;
    /** 选中路线快照对应的仿真时刻；用于按仿真时间插值。 */
    routeCapturedAt?: string | null;
    /** 车辆仿真速度（米/仿真秒），由调用方按配置传入。 */
    truckSpeedMps?: number;
  }>(),
  {
    selectedStationId: null,
    selectedTripRoute: null,
    simAt: null,
    paused: false,
    reducedMotion: false,
    routeCapturedAt: null,
    truckSpeedMps: 0,
  },
);

const emit = defineEmits<{
  "select-station": [stationId: string];
  "select-truck": [truckId: string];
}>();

type StationSemantics = "SHORTAGE" | "NORMAL" | "BACKLOG";

/**
 * 在 1366×768（970px 面板扣除内边距/边框后 SVG 内宽约 888px，比例 ≈ 0.357）与 1920×1080 两种投影尺寸下，
 * 按最紧缩放比反算 SVG 单位尺寸，保证实际屏幕像素满足标记直径 ≥ 22px（64×0.357≈22.8px）、
 * 点击热区直径 ≥ 40px（114×0.357≈40.7px）。
 */
const STATION_RADIUS = 32;
const STATION_HIT_RADIUS = 57;
const ROUTE_LOADED_WIDTH = 4;
const ROUTE_EMPTY_WIDTH = 3;
const ROAD_MAIN_WIDTH = 4;
const ROAD_BRANCH_WIDTH = 2;

const AREA_FILL: Readonly<Record<string, string>> = {
  WEST: "#F5F5F5",
  CENTRAL: "#FAFAFA",
  EAST: "#F0F3F1",
};

const AREA_LABEL: Readonly<Record<string, string>> = {
  WEST: "西苑",
  CENTRAL: "中苑",
  EAST: "东苑",
};

const TRUCK_STATE_LABEL: Readonly<Record<TruckState, string>> = {
  IDLE: "空闲",
  TO_PICKUP: "空驶",
  LOADING: "装车",
  IN_TRANSIT: "载货",
  UNLOADING: "卸车",
  BLOCKED: "冻结",
};

const SEMANTICS_LABEL: Readonly<Record<StationSemantics, string>> = {
  SHORTAGE: "缺车",
  NORMAL: "正常",
  BACKLOG: "积压候选",
};

const semanticsColor: Readonly<Record<StationSemantics, string>> = {
  SHORTAGE: "#B42318",
  NORMAL: "#166534",
  BACKLOG: "#92400E",
};

const projection = computed(() =>
  createMapProjection({
    widthM:
      props.map && props.map.widthM > 0 ? props.map.widthM : SCENARIO_WIDTH_M,
    heightM:
      props.map && props.map.heightM > 0
        ? props.map.heightM
        : SCENARIO_HEIGHT_M,
    padding: MAP_PADDING,
  }),
);

const nodesById = computed(() => {
  const map = new Map<string, MapNode>();
  for (const node of props.map?.nodes ?? []) {
    map.set(node.id, node);
  }
  return map;
});

const stationNodeIds = computed(() => {
  const map = new Map<string, string>();
  for (const ref of props.map?.stations ?? []) {
    map.set(ref.stationId, ref.nodeId);
  }
  return map;
});

/* -------------------------------- 区域背景 -------------------------------- */

interface AreaView {
  code: string;
  name: string;
  fill: string;
  x: number;
  y: number;
  width: number;
  height: number;
  labelX: number;
  labelY: number;
}

function areaLabelPosition(area: MapArea): { x: number; y: number } {
  const rect = projection.value.projectRect(area);
  return { x: rect.x + rect.width / 2, y: rect.y + 20 };
}

const areaViews = computed<AreaView[]>(() => {
  if (!props.map) {
    return [];
  }
  return props.map.areas.map((area) => {
    const rect = projection.value.projectRect(area);
    const label = areaLabelPosition(area);
    return {
      code: area.code,
      name: area.name || AREA_LABEL[area.code] || area.code,
      fill: AREA_FILL[area.code] ?? "#F7F7F7",
      ...rect,
      labelX: label.x,
      labelY: label.y,
    };
  });
});

/* --------------------------------- 道路 ---------------------------------- */

interface RoadView {
  key: string;
  roadType: MapEdge["roadType"];
  x1: number;
  y1: number;
  x2: number;
  y2: number;
  width: number;
  color: string;
}

const roadViews = computed<RoadView[]>(() => {
  if (!props.map) {
    return [];
  }
  const nodes = nodesById.value;
  const seen = new Set<string>();
  const views: RoadView[] = [];
  for (const edge of props.map.edges) {
    const key =
      edge.from < edge.to
        ? `${edge.from}|${edge.to}`
        : `${edge.to}|${edge.from}`;
    if (seen.has(key)) {
      continue;
    }
    seen.add(key);
    const from = nodes.get(edge.from);
    const to = nodes.get(edge.to);
    if (!from || !to) {
      continue;
    }
    const start = projection.value.project(from);
    const end = projection.value.project(to);
    const isMain = edge.roadType === "MAIN";
    views.push({
      key,
      roadType: edge.roadType,
      x1: start.x,
      y1: start.y,
      x2: end.x,
      y2: end.y,
      width: isMain ? ROAD_MAIN_WIDTH : ROAD_BRANCH_WIDTH,
      color: isMain ? "#A3A3A3" : "#D4D4D4",
    });
  }
  return views;
});

/* --------------------------------- 建筑 ---------------------------------- */

interface BuildingView {
  id: string;
  name: string;
  x: number;
  y: number;
  width: number;
  height: number;
}

const buildingViews = computed<BuildingView[]>(() => {
  if (!props.map) {
    return [];
  }
  return props.map.buildings.map((building) => {
    const point = projection.value.project(building);
    return {
      id: building.id,
      name: building.name ?? building.id,
      x: point.x - 10,
      y: point.y - 7,
      width: 20,
      height: 14,
    };
  });
});

/* --------------------------------- 站点 ---------------------------------- */

interface StationView {
  id: string;
  code: string;
  name: string;
  area: string;
  x: number;
  y: number;
  capacity: number;
  target: number;
  onHand: number;
  reservedOut: number;
  reservedIn: number;
  gap: number;
  availableSurplus: number;
  semantics: StationSemantics;
  color: string;
  selected: boolean;
  ariaLabel: string;
  label: LabelPlacement;
  labelText: string;
}

function stationSemantics(item: StationInventoryItem): StationSemantics {
  if (item.gap > 0) {
    return "SHORTAGE";
  }
  if ((item.availableSurplus ?? 0) > 0) {
    return "BACKLOG";
  }
  return "NORMAL";
}

function stationAriaLabel(
  item: StationInventoryItem,
  semantics: StationSemantics,
): string {
  return [
    `${item.code} ${item.name}`,
    `现存量 ${item.onHand} 辆`,
    `容量 ${item.capacity}`,
    `目标 ${item.target}`,
    `预留出 ${item.reservedOut} 辆、预留入 ${item.reservedIn} 辆`,
    `净缺口 ${item.gap} 辆`,
    SEMANTICS_LABEL[semantics],
  ].join("，");
}

const stationViews = computed<StationView[]>(() => {
  if (!props.map) {
    return [];
  }
  const nodes = nodesById.value;
  const refs = stationNodeIds.value;
  const items: Omit<StationView, "label">[] = [];
  for (const item of props.stations) {
    const nodeId = refs.get(item.stationId) ?? item.code;
    const node = nodes.get(nodeId);
    if (!node) {
      continue;
    }
    const point = projection.value.project(node);
    const semantics = stationSemantics(item);
    items.push({
      id: item.stationId,
      code: item.code,
      name: item.name,
      area: item.area,
      x: point.x,
      y: point.y,
      capacity: item.capacity,
      target: item.target,
      onHand: item.onHand,
      reservedOut: item.reservedOut,
      reservedIn: item.reservedIn,
      gap: item.gap,
      availableSurplus: item.availableSurplus ?? 0,
      semantics,
      color: semanticsColor[semantics],
      selected: props.selectedStationId === item.stationId,
      ariaLabel: stationAriaLabel(item, semantics),
      labelText: `${item.code} ${item.onHand}`,
    });
  }

  const placements = layoutLabels(
    items.map((item) => ({
      id: item.id,
      x: item.x,
      y: item.y - STATION_RADIUS - 4,
      width: Math.max(30, item.labelText.length * 7),
      height: 16,
    })),
    { gap: 2, maxSteps: 8 },
  );
  const placementById = new Map(placements.map((item) => [item.id, item]));
  return items.map((item) => ({
    ...item,
    label:
      placementById.get(item.id) ??
      ({
        id: item.id,
        x: item.x - 15,
        y: item.y - 30,
        width: 30,
        height: 16,
        anchorX: item.x,
        anchorY: item.y,
        shifted: false,
        leader: null,
      } satisfies LabelPlacement),
  }));
});

const selectedStation = computed(
  () =>
    stationViews.value.find(
      (station) => station.id === props.selectedStationId,
    ) ?? null,
);

interface StationDetail {
  station: StationView;
  x: number;
  y: number;
  width: number;
  height: number;
  leader: { x1: number; y1: number; x2: number; y2: number };
}

const SELECTED_DETAIL_WIDTH = 184;
const SELECTED_DETAIL_HEIGHT = 88;

const stationDetail = computed<StationDetail | null>(() => {
  const station = selectedStation.value;
  if (!station) {
    return null;
  }
  const view = projection.value;
  const x = Math.min(
    station.x + 20,
    Math.max(4, view.viewWidth - SELECTED_DETAIL_WIDTH - 4),
  );
  const y = Math.max(4, station.y - SELECTED_DETAIL_HEIGHT - 18);
  return {
    station,
    x,
    y,
    width: SELECTED_DETAIL_WIDTH,
    height: SELECTED_DETAIL_HEIGHT,
    leader: {
      x1: station.x,
      y1: station.y,
      x2: x,
      y2: y + SELECTED_DETAIL_HEIGHT / 2,
    },
  };
});

/* -------------------------------- 选中路线 -------------------------------- */

interface RouteArrow {
  x: number;
  y: number;
  angle: number;
}

interface RouteLeg {
  kind: "EMPTY" | "LOADED";
  index: number;
  points: string;
  x1: number;
  y1: number;
  x2: number;
  y2: number;
  arrow: RouteArrow | null;
}

interface RouteBadge {
  stopNo: number;
  name: string;
  x: number;
  y: number;
}

interface RouteView {
  legs: RouteLeg[];
  badges: RouteBadge[];
}

const routeView = computed<RouteView | null>(() => {
  const route = props.selectedTripRoute;
  if (!route || !props.map) {
    return null;
  }
  if (route.scenarioVersion !== props.map.scenarioVersion) {
    return null;
  }
  const nodes = nodesById.value;
  const points: { x: number; y: number }[] = [];
  for (const nodeId of route.nodeIds) {
    const node = nodes.get(nodeId);
    if (!node) {
      return null;
    }
    points.push(projection.value.project(node));
  }
  const pickupIndex = Math.min(
    Math.max(route.pickupNodeIndex ?? 0, 0),
    Math.max(points.length - 1, 0),
  );
  const legs: RouteLeg[] = [];
  for (let index = 0; index < points.length - 1; index += 1) {
    const from = points[index];
    const to = points[index + 1];
    const kind: RouteLeg["kind"] = index < pickupIndex ? "EMPTY" : "LOADED";
    const dx = to.x - from.x;
    const dy = to.y - from.y;
    const hasLength = Math.hypot(dx, dy) > 0;
    legs.push({
      kind,
      index,
      points: `${from.x},${from.y} ${to.x},${to.y}`,
      x1: from.x,
      y1: from.y,
      x2: to.x,
      y2: to.y,
      arrow:
        kind === "LOADED" && hasLength
          ? {
              x: (from.x + to.x) / 2,
              y: (from.y + to.y) / 2,
              angle: (Math.atan2(dy, dx) * 180) / Math.PI,
            }
          : null,
    });
  }

  const badges: RouteBadge[] = [];
  for (const stop of route.stops) {
    const node = nodes.get(stop.nodeId);
    if (!node) {
      continue;
    }
    const point = projection.value.project(node);
    badges.push({
      stopNo: stop.stopNo,
      name: stop.stationName,
      x: point.x,
      y: point.y,
    });
  }
  return { legs, badges };
});

/* --------------------------------- 调度车 -------------------------------- */

interface TruckView {
  id: string;
  code: string;
  state: TruckState;
  stateLabel: string;
  cargo: number;
  x: number;
  y: number;
  blocked: boolean;
  semantics: "IN_TRANSIT" | "FAULT" | "IDLE";
  snapped: boolean;
  stale: boolean;
  staleTimeLabel: string | null;
  lastConfirmedAt: string | null;
  ariaLabel: string;
}

const truckViews = computed<TruckView[]>(() => {
  if (!props.map) {
    return [];
  }
  const nodes = nodesById.value;
  const route = props.selectedTripRoute;
  const views: TruckView[] = [];
  for (const truck of props.trucks) {
    const node = nodes.get(truck.nodeCode);
    let x = node ? projection.value.project(node).x : null;
    let y = node ? projection.value.project(node).y : null;
    let snapped = false;
    let stale = false;
    let lastConfirmedAt: string | null = null;

    const followsRoute =
      route !== null &&
      route.scenarioVersion === props.map.scenarioVersion &&
      truck.activeTripId !== null &&
      truck.activeTripId !== undefined &&
      truck.activeTripId === route.tripId;
    if (followsRoute && route) {
      const position = resolveTruckPosition({
        route,
        nodes: props.map.nodes,
        stage: stageForTruckState(truck.state),
        baseSimAt: props.routeCapturedAt,
        simAt: props.simAt,
        speedMps: props.truckSpeedMps,
        paused: props.paused,
        reducedMotion: props.reducedMotion,
        fallbackNodeId: truck.nodeCode,
        lastConfirmedAt: props.routeCapturedAt ?? props.simAt,
      });
      if (position.x !== null && position.y !== null) {
        const projected = projection.value.project({
          x: position.x,
          y: position.y,
        });
        x = projected.x;
        y = projected.y;
      }
      snapped = position.snapped;
      stale = position.stale;
      lastConfirmedAt = position.lastConfirmedAt;
    }

    if (x === null || y === null) {
      continue;
    }
    const blocked = truck.state === "BLOCKED";
    const stateLabel = TRUCK_STATE_LABEL[truck.state];
    const semantics: TruckView["semantics"] = blocked
      ? "FAULT"
      : truck.state === "IN_TRANSIT"
        ? "IN_TRANSIT"
        : "IDLE";
    views.push({
      id: truck.id,
      code: truck.code,
      state: truck.state,
      stateLabel,
      cargo: truck.cargo,
      x,
      y,
      blocked,
      semantics,
      snapped,
      stale,
      staleTimeLabel: stale ? confirmedTimeLabel(lastConfirmedAt) : null,
      lastConfirmedAt,
      ariaLabel: blocked
        ? `调度车 ${truck.code}，故障冻结，载货 ${truck.cargo} 辆，位置自 ${lastConfirmedAt ?? "最后确认时刻"} 起冻结`
        : stale
          ? `调度车 ${truck.code}，${stateLabel}，载货 ${truck.cargo} 辆，缺少路线数据，停在最后确认节点，确认时间 ${lastConfirmedAt ?? "未知"}`
          : `调度车 ${truck.code}，${stateLabel}，载货 ${truck.cargo} 辆，容量 ${truck.capacity} 辆`,
    });
  }
  return views;
});

const svgStyle = computed(() => ({
  aspectRatio: `${projection.value.viewWidth} / ${projection.value.viewHeight}`,
}));

const CAMPUS_TIME_FORMATTER = new Intl.DateTimeFormat("en-GB", {
  timeZone: "Asia/Shanghai",
  hour: "2-digit",
  minute: "2-digit",
  second: "2-digit",
  hour12: false,
});

/** 按校园时区 Asia/Shanghai 格式化 ISO 8601 时刻为 HH:mm:ss，用于标注最后确认时刻。 */
function confirmedTimeLabel(iso: string | null): string | null {
  if (!iso) {
    return null;
  }
  const parsed = new Date(iso);
  if (!Number.isNaN(parsed.getTime())) {
    return CAMPUS_TIME_FORMATTER.format(parsed);
  }
  const match = /T(\d{2}:\d{2}:\d{2})/.exec(iso);
  return match ? match[1] : iso;
}

function arrowTransform(arrow: RouteArrow): string {
  return `translate(${arrow.x} ${arrow.y}) rotate(${arrow.angle})`;
}
</script>

<template>
  <div class="campus-map">
    <svg
      v-if="map"
      class="campus-map-svg"
      :viewBox="projection.viewBox"
      preserveAspectRatio="xMidYMid meet"
      role="group"
      aria-label="校园离线地图"
      :style="svgStyle"
    >
      <title>校园离线地图：西苑、中苑、东苑，北向上</title>

      <!-- 区域背景 -->
      <g class="area-layer">
        <g
          v-for="area in areaViews"
          :key="area.code"
          :data-area-code="area.code"
        >
          <rect
            :x="area.x"
            :y="area.y"
            :width="area.width"
            :height="area.height"
            :fill="area.fill"
            stroke="#DDDDDD"
            stroke-dasharray="6 4"
          />
          <text
            class="area-label"
            :x="area.labelX"
            :y="area.labelY"
            text-anchor="middle"
          >
            {{ area.name }}
          </text>
        </g>
      </g>

      <!-- 道路层：主干路灰色 4 px，支路 2 px -->
      <g class="road-layer">
        <line
          v-for="road in roadViews"
          :key="road.key"
          :data-road-type="road.roadType"
          :x1="road.x1"
          :y1="road.y1"
          :x2="road.x2"
          :y2="road.y2"
          :stroke="road.color"
          :stroke-width="road.width"
          stroke-linecap="round"
        />
      </g>

      <!-- 建筑浅灰底 -->
      <g class="building-layer">
        <rect
          v-for="building in buildingViews"
          :key="building.id"
          :data-building-id="building.id"
          :x="building.x"
          :y="building.y"
          :width="building.width"
          :height="building.height"
          fill="#E5E5E5"
          stroke="#D4D4D4"
          rx="2"
        >
          <title>{{ building.name }}</title>
        </rect>
      </g>

      <!-- 选中趟次路线：空驶虚线，载货实线 + 方向箭头 + 卸车序号 -->
      <g v-if="routeView" class="route-layer" data-testid="route-layer">
        <g
          v-for="leg in routeView.legs"
          :key="`${leg.kind}-${leg.index}`"
          :data-route-leg="leg.kind"
        >
          <line
            :x1="leg.x1"
            :y1="leg.y1"
            :x2="leg.x2"
            :y2="leg.y2"
            :stroke="leg.kind === 'LOADED' ? '#1D4ED8' : '#525252'"
            :stroke-width="
              leg.kind === 'LOADED' ? ROUTE_LOADED_WIDTH : ROUTE_EMPTY_WIDTH
            "
            :stroke-dasharray="leg.kind === 'EMPTY' ? '8 6' : undefined"
            stroke-linecap="round"
          />
          <polygon
            v-if="leg.arrow"
            data-route-arrow
            points="-6 -4 5 0 -6 4"
            fill="#1D4ED8"
            :transform="arrowTransform(leg.arrow)"
          />
        </g>
        <g
          v-for="badge in routeView.badges"
          :key="badge.stopNo"
          data-stop-badge
          :data-stop-no="badge.stopNo"
        >
          <circle
            :cx="badge.x"
            :cy="badge.y"
            r="9"
            fill="#1D4ED8"
            stroke="#FFFFFF"
            stroke-width="2"
          />
          <text
            class="stop-badge-text"
            :x="badge.x"
            :y="badge.y + 4"
            text-anchor="middle"
          >
            {{ badge.stopNo }}
          </text>
          <title>卸车次序 {{ badge.stopNo }}：{{ badge.name }}</title>
        </g>
      </g>

      <!-- 站点层：位于路线之上 -->
      <g class="station-layer">
        <g
          v-for="station in stationViews"
          :key="station.id"
          class="station"
          :class="{ 'station--selected': station.selected }"
          :data-station-id="station.id"
          :data-station-code="station.code"
          :data-semantics="station.semantics"
          :data-marker-size="STATION_RADIUS * 2"
          tabindex="0"
          role="button"
          :aria-label="station.ariaLabel"
          @click="emit('select-station', station.id)"
          @keydown.enter.prevent="emit('select-station', station.id)"
          @keydown.space.prevent="emit('select-station', station.id)"
        >
          <title>{{ station.ariaLabel }}</title>
          <!-- 透明点击热区：直径 40 px -->
          <circle
            class="station-hit"
            :cx="station.x"
            :cy="station.y"
            :r="STATION_HIT_RADIUS"
            fill="transparent"
          />
          <!-- 非颜色形状：正常圆形，缺车向下三角，积压候选向上三角 -->
          <circle
            v-if="station.semantics === 'NORMAL'"
            class="station-shape station-shape--normal"
            :cx="station.x"
            :cy="station.y"
            :r="STATION_RADIUS"
            :fill="station.color"
            stroke="#FFFFFF"
            stroke-width="2"
          />
          <path
            v-else-if="station.semantics === 'SHORTAGE'"
            class="station-shape station-shape--shortage"
            :d="`M ${station.x} ${station.y + STATION_RADIUS} L ${station.x - STATION_RADIUS} ${station.y - Math.round(STATION_RADIUS * 0.72)} L ${station.x + STATION_RADIUS} ${station.y - Math.round(STATION_RADIUS * 0.72)} Z`"
            :fill="station.color"
            stroke="#FFFFFF"
            stroke-width="3"
          />
          <path
            v-else
            class="station-shape station-shape--backlog"
            :d="`M ${station.x} ${station.y - STATION_RADIUS} L ${station.x - STATION_RADIUS} ${station.y + Math.round(STATION_RADIUS * 0.72)} L ${station.x + STATION_RADIUS} ${station.y + Math.round(STATION_RADIUS * 0.72)} Z`"
            :fill="station.color"
            stroke="#FFFFFF"
            stroke-width="3"
          />
          <circle
            v-if="station.selected"
            class="station-selection-ring"
            :cx="station.x"
            :cy="station.y"
            :r="STATION_RADIUS + 8"
            fill="none"
            stroke="#171717"
            stroke-width="2"
          />
          <g class="station-label" data-station-label>
            <line
              v-if="station.label.leader"
              class="station-leader"
              :x1="station.label.leader.x1"
              :y1="station.label.leader.y1"
              :x2="station.label.leader.x2"
              :y2="station.label.leader.y2"
              stroke="#525252"
              stroke-width="1"
            />
            <text
              :x="station.label.x + station.label.width / 2"
              :y="station.label.y + 12"
              text-anchor="middle"
            >
              {{ station.labelText }}
            </text>
          </g>
        </g>
      </g>

      <!-- 选中站点详情：站名、容量、目标、预留与净缺口 -->
      <g
        v-if="stationDetail"
        class="station-detail"
        data-testid="station-detail"
      >
        <line
          :x1="stationDetail.leader.x1"
          :y1="stationDetail.leader.y1"
          :x2="stationDetail.leader.x2"
          :y2="stationDetail.leader.y2"
          stroke="#525252"
          stroke-width="1"
        />
        <rect
          :x="stationDetail.x"
          :y="stationDetail.y"
          :width="stationDetail.width"
          :height="stationDetail.height"
          rx="8"
          fill="#FFFFFF"
          stroke="#8A8A8A"
        />
        <text
          class="detail-title"
          :x="stationDetail.x + 12"
          :y="stationDetail.y + 20"
        >
          {{ stationDetail.station.name }}
        </text>
        <text :x="stationDetail.x + 12" :y="stationDetail.y + 38">
          容量 {{ stationDetail.station.capacity }} · 目标
          {{ stationDetail.station.target }}
        </text>
        <text :x="stationDetail.x + 12" :y="stationDetail.y + 56">
          预留 出 {{ stationDetail.station.reservedOut }} / 入
          {{ stationDetail.station.reservedIn }}
        </text>
        <text
          class="detail-gap"
          :x="stationDetail.x + 12"
          :y="stationDetail.y + 76"
          :fill="stationDetail.station.color"
        >
          净缺口 {{ stationDetail.station.gap }} 辆
        </text>
      </g>

      <!-- 调度车层：车号、状态、载货数；故障用感叹号与冻结文字 -->
      <g class="truck-layer">
        <g
          v-for="truck in truckViews"
          :key="truck.id"
          class="truck"
          :class="{ 'truck--blocked': truck.blocked }"
          :data-truck-id="truck.id"
          :data-truck-code="truck.code"
          :data-truck-state="truck.state"
          :data-semantics="truck.semantics"
          tabindex="0"
          role="button"
          :aria-label="truck.ariaLabel"
          @click="emit('select-truck', truck.id)"
          @keydown.enter.prevent="emit('select-truck', truck.id)"
          @keydown.space.prevent="emit('select-truck', truck.id)"
        >
          <title>{{ truck.ariaLabel }}</title>
          <g :transform="`translate(${truck.x} ${truck.y})`">
            <rect
              x="-24"
              y="-13"
              width="48"
              height="26"
              rx="6"
              fill="#FFFFFF"
              :stroke="truck.blocked ? '#86198F' : '#1D4ED8'"
              stroke-width="2"
            />
            <text class="truck-code" x="0" y="-2">
              {{ truck.code }}
            </text>
            <text class="truck-state" x="0" y="9">
              {{ truck.stateLabel }} · {{ truck.cargo }}
            </text>
            <text
              v-if="truck.stale && truck.staleTimeLabel"
              class="truck-stale"
              data-testid="truck-stale-time"
              x="0"
              y="21"
            >
              位置确认于 {{ truck.staleTimeLabel }}
            </text>
            <text
              v-if="truck.blocked"
              class="fault-mark"
              data-testid="fault-indicator"
              x="16"
              y="-4"
              text-anchor="middle"
            >
              !
            </text>
            <text
              v-if="truck.blocked"
              class="truck-frozen"
              x="0"
              y="21"
              text-anchor="middle"
            >
              冻结 · 待处置 {{ truck.cargo }} 辆
            </text>
          </g>
        </g>
      </g>
    </svg>
    <p v-else class="map-empty" role="status">校园场景尚未初始化。</p>
  </div>
</template>

<style scoped>
.campus-map {
  width: 100%;
  min-width: 0;
  padding: 24px;
  box-sizing: border-box;
  background: var(--color-bg);
  border-radius: var(--radius-control);
  overflow: hidden;
}

.campus-map-svg {
  display: block;
  width: 100%;
  height: auto;
  background: #ffffff;
}

.area-label {
  fill: var(--color-text-muted);
  font-size: 13px;
  font-weight: var(--font-weight-strong);
  letter-spacing: 2px;
  pointer-events: none;
}

.station-label text {
  fill: var(--color-text);
  font-size: 11px;
  font-variant-numeric: tabular-nums;
  paint-order: stroke;
  stroke: #ffffff;
  stroke-width: 3px;
  pointer-events: none;
}

.station-leader {
  pointer-events: none;
}

.detail-title {
  font-size: 13px;
  font-weight: var(--font-weight-strong);
  fill: var(--color-text);
}

.station-detail text {
  font-size: 11px;
  fill: var(--color-text);
  font-variant-numeric: tabular-nums;
}

.stop-badge-text {
  fill: #ffffff;
  font-size: 10px;
  font-weight: var(--font-weight-strong);
  font-variant-numeric: tabular-nums;
  pointer-events: none;
}

.truck text {
  pointer-events: none;
  text-anchor: middle;
}

.truck-code {
  font-size: 11px;
  font-weight: var(--font-weight-strong);
  fill: var(--color-text);
}

.truck-state {
  font-size: 9px;
  fill: var(--color-text-muted);
}

.truck--blocked .truck-code {
  fill: #86198f;
}

.truck-frozen {
  font-size: 9px;
  fill: #86198f;
}

.truck-stale {
  font-size: 9px;
  fill: var(--color-text-muted);
}

.fault-mark {
  font-size: 14px;
  font-weight: var(--font-weight-strong);
  fill: #86198f;
}

.station:focus-visible,
.truck:focus-visible {
  outline: var(--focus-outline);
  outline-offset: var(--focus-outline-offset);
}

.station:focus-visible .station-hit,
.truck:focus-visible rect {
  stroke: var(--color-transit);
  stroke-width: 2px;
}

.station {
  cursor: pointer;
}

.truck {
  cursor: pointer;
}

.map-empty {
  margin: 0;
  padding: var(--space-6);
  color: var(--color-text-muted);
  text-align: center;
}
</style>
