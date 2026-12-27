<script setup>
/**
 * 纯离线南信大浦口校区 SVG 校园地图组件（纯 JS 版）
 * - 100% 离线矢量底图（230+ 栋真实建筑、龙王山、天鹅湖水系、群英河、三苑田径场与真实道路网）
 * - 实时呈现 24 处站点气泡（缺车红脉冲 / 可调出绿 / 正常蓝）、在途调度贴路折线与方向箭头、调度车胶囊
 * - 支持滚轮缩放（⌘/Ctrl + 滚轮 或按钮）、拖拽平移、点击站点/车辆高亮与弹窗联动
 */
import { computed, onBeforeUnmount, onMounted, ref, shallowRef, watch } from "vue";
import { advanceMotion, updateMotion } from "../utils/truckMotion";
import {
  Building2,
  Grid2x2,
  Layers,
  Minus,
  Plus,
  RotateCcw,
} from "lucide-vue-next";
import {
  NUIST_AREA_LABELS,
  NUIST_ATHLETIC_TRACKS,
  NUIST_BRIDGES,
  NUIST_BUILDING_LABELS,
  NUIST_BUILDINGS,
  NUIST_EAST_PARK_BELT,
  NUIST_HIGHWAYS_CAMPUS,
  NUIST_HIGHWAYS_FOOTWAYS,
  NUIST_HIGHWAYS_MAIN,
  NUIST_HIGHWAYS_MAJOR,
  NUIST_HIGHWAYS_SERVICE,
  NUIST_LONGWANG_MOUNTAIN,
  NUIST_METERS_PER_UNIT,
  NUIST_PARKINGS,
  NUIST_PARKS,
  NUIST_PITCHES,
  NUIST_PLAZAS,
  NUIST_POI_LABELS,
  NUIST_REAL_HEIGHT,
  NUIST_REAL_NODE_COORDS,
  NUIST_REAL_VIEWBOX,
  NUIST_REAL_WIDTH,
  NUIST_ROAD_LABELS,
  NUIST_SWAN_LAKE_CHANNEL,
  NUIST_TREE_ROWS,
  NUIST_WATERS,
  NUIST_WATERWAYS,
  NUIST_WEST_GREEN_BELT,
} from "../data/nuistRealMap";
import {
  expandRealCampusRoute,
  expandRealCampusStudentFlow,
  pointOnRealRouteAtDistance,
  sampleArrowsAlongPolyline,
} from "../utils/realRouteGeometry";
import {
  buildCampusBaseLayer,
  resolveBuildingFootprint,
} from "../utils/campusBaseLayer";
import {
  createMapProjection,
  layoutLabels,
  MAP_PADDING,
  SCENARIO_HEIGHT_M,
  SCENARIO_WIDTH_M,
} from "../utils/mapProjection";
import {
  resolveTruckPosition,
  stageForTruckState,
} from "../utils/truckInterpolation";
import {
  computeCtmScale,
  computeSafeLabelPoint,
  deriveDefaultStudentFlows,
  LABEL_MIN_STATION_CLEARANCE_PX,
  laneScreenOffsetPx,
  laneScreenWidthPx,
  MAP_SEMANTIC_COLORS,
  mergeStudentFlowsBySegment,
  offsetPolylineByScreenPx,
  parseStationNumericId,
  resolveFlowCapsuleCollisions,
  resolveTruckPlacement,
  resolveZoomTier,
  screenToUser,
  STATION_SCREEN_RADIUS_PX,
} from "../utils/mapFlowLayers";
import { resolveTidalPeriod } from "../stores/appState";

const props = defineProps({
  map: { type: Object, default: null },
  stations: { type: Array, default: () => [] },
  trucks: { type: Array, default: () => [] },
  selectedStationId: { type: [Number, String], default: null },
  selectedTripRoute: { type: Object, default: null },
  activeTripRoutes: { type: Array, default: () => [] },
  focusStationId: { type: [Number, String], default: null },
  focusNonce: { type: Number, default: 0 },
  simAt: { type: String, default: null },
  speed: { type: Number, required: true },
  paused: { type: Boolean, default: false },
  immersive: { type: Boolean, default: true },
  rightPanelOpen: { type: Boolean, default: false },
});

const emit = defineEmits(["select-station", "select-truck"]);

const isRealCampus = computed(
  () =>
    !props.map?.scenarioVersion ||
    props.map.scenarioVersion === "nuist-pukou-v1",
);

const MIN_ZOOM = 1;
const MAX_ZOOM = 2.8;
const ZOOM_STEP = 0.25;

/* ---------------------------- 图层与视口状态 ---------------------------- */

const svgRef = ref(null);
const svgRectSize = ref({ width: 0, height: 0 });
const ctmEpoch = ref(0);
let resizeObserver = null;

const showStandardLayer = ref(true);
const showBuildings = ref(true);
const showGrid = ref(false);
const showWalkLayer = ref(true);
const showBikeLayer = ref(true);
const showDispatchLayer = ref(true);
const layerMenuOpen = ref(false);

const focusedTruckId = ref(null);
const focusedRouteTripId = ref(null);

const zoom = ref(1);
const panX = ref(0);
const panY = ref(0);
const dragging = ref(false);
let dragOrigin = { clientX: 0, clientY: 0, panX: 0, panY: 0 };

const zoomPercent = computed(() => `${Math.round(zoom.value * 100)}%`);
const zoomTier = computed(() => resolveZoomTier(zoom.value));
const effectiveShowWalk = computed(
  () => showWalkLayer.value && zoomTier.value !== "overview",
);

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

const viewOriginX = computed(() => (isRealCampus.value && props.immersive ? -40 : 0));
const viewOriginY = computed(() => (isRealCampus.value && props.immersive ? -36 : 0));
const viewWidth = computed(() =>
  isRealCampus.value
    ? props.immersive
      ? NUIST_REAL_WIDTH + 80
      : NUIST_REAL_WIDTH
    : projection.value.viewWidth,
);
const viewHeight = computed(() =>
  isRealCampus.value
    ? props.immersive
      ? NUIST_REAL_HEIGHT + 72
      : NUIST_REAL_HEIGHT
    : projection.value.viewHeight,
);

const ctmScale = computed(() => {
  void ctmEpoch.value;
  let rectWidth = svgRectSize.value.width;
  let rectHeight = svgRectSize.value.height;
  let screenCtmA = null;
  const svg = svgRef.value;
  if (svg) {
    if (rectWidth <= 0 || rectHeight <= 0) {
      const rect = svg.getBoundingClientRect?.();
      if (rect && rect.width > 0 && rect.height > 0) {
        rectWidth = rect.width;
        rectHeight = rect.height;
      }
    }
    try {
      const ctm = svg.getScreenCTM?.();
      if (ctm && Number.isFinite(ctm.a) && ctm.a > 0) {
        screenCtmA = ctm.a;
      }
    } catch {
      // ignore
    }
  }
  return computeCtmScale({
    zoom: zoom.value,
    viewWidth: viewWidth.value,
    viewHeight: viewHeight.value,
    rectWidth,
    rectHeight,
    screenCtmA,
  });
});

function px(screenPx) {
  return screenToUser(screenPx, ctmScale.value);
}

const STATION_HIT_RADIUS = computed(() =>
  isRealCampus.value ? px(STATION_SCREEN_RADIUS_PX) : 38,
);
const STATION_KEY_VISUAL_RADIUS = computed(() =>
  isRealCampus.value ? px(12.5) : 30,
);
const STATION_NORMAL_VISUAL_RADIUS = computed(() =>
  isRealCampus.value ? px(8) : 26,
);
const ROUTE_WIDTH = computed(() =>
  isRealCampus.value
    ? px(Math.max(2.6, laneScreenWidthPx("DISPATCH", zoomTier.value)))
    : 4,
);

function syncSvgRect() {
  const svg = svgRef.value;
  if (!svg) return;
  const rect = svg.getBoundingClientRect?.();
  if (rect && rect.width > 0 && rect.height > 0) {
    svgRectSize.value = { width: rect.width, height: rect.height };
  }
  ctmEpoch.value += 1;
}

onMounted(() => {
  syncSvgRect();
  if (svgRef.value && typeof ResizeObserver !== "undefined") {
    resizeObserver = new ResizeObserver((entries) => {
      const entry = entries[0];
      if (!entry) return;
      const { width, height } = entry.contentRect;
      if (width > 0 && height > 0) {
        svgRectSize.value = { width, height };
        ctmEpoch.value += 1;
      }
    });
    resizeObserver.observe(svgRef.value);
  }
});

onBeforeUnmount(() => {
  cancelAnimationFrame(motionFrame);
  resizeObserver?.disconnect();
  resizeObserver = null;
});

function clampPan(nextX, nextY, currentZoom) {
  const maxX = Math.max(
    180,
    (viewWidth.value - viewWidth.value / currentZoom) / 2 + 120,
  );
  const maxY = Math.max(
    120,
    (viewHeight.value - viewHeight.value / currentZoom) / 2 + 80,
  );
  return {
    x: Math.min(maxX, Math.max(-maxX, nextX)),
    y: Math.min(maxY, Math.max(-maxY, nextY)),
  };
}

function setZoom(nextZoom) {
  const clamped = Math.min(MAX_ZOOM, Math.max(MIN_ZOOM, Math.round(nextZoom * 100) / 100));
  zoom.value = clamped;
  if (clamped <= MIN_ZOOM) {
    panX.value = 0;
    panY.value = 0;
  } else {
    const p = clampPan(panX.value, panY.value, clamped);
    panX.value = p.x;
    panY.value = p.y;
  }
}

function zoomIn() {
  setZoom(zoom.value + ZOOM_STEP);
}

function zoomOut() {
  setZoom(zoom.value - ZOOM_STEP);
}

function resetView() {
  zoom.value = 1;
  panX.value = 0;
  panY.value = 0;
}

function onMapWheel(event) {
  if (!event.metaKey && !event.ctrlKey) return;
  event.preventDefault();
  const delta = event.deltaY < 0 ? ZOOM_STEP : -ZOOM_STEP;
  setZoom(zoom.value + delta);
}

function centerOnPoint(targetX, targetY) {
  if (!isRealCampus.value) return;
  const nextZoom = Math.max(zoom.value, 1.35);
  zoom.value = nextZoom;
  const defaultCenterX = viewOriginX.value + viewWidth.value / 2;
  const defaultCenterY = viewOriginY.value + viewHeight.value / 2;
  const p = clampPan(targetX - defaultCenterX, targetY - defaultCenterY, nextZoom);
  panX.value = p.x;
  panY.value = p.y;
}

function onPointerDown(event) {
  if (zoom.value <= 1) return;
  const target = event.target;
  if (target?.closest?.("g.station, g.truck")) return;
  dragging.value = true;
  dragOrigin = {
    clientX: event.clientX,
    clientY: event.clientY,
    panX: panX.value,
    panY: panY.value,
  };
  event.currentTarget?.setPointerCapture?.(event.pointerId);
}

function onPointerMove(event) {
  if (!dragging.value) return;
  const svg = event.currentTarget;
  const rect = svg?.getBoundingClientRect?.();
  if (!rect || rect.width <= 0 || rect.height <= 0) return;
  const vbW = viewWidth.value / zoom.value;
  const vbH = viewHeight.value / zoom.value;
  const uniformScale = Math.min(rect.width / vbW, rect.height / vbH);
  const unitPerPx = uniformScale > 0 ? 1 / uniformScale : 1;
  const next = clampPan(
    dragOrigin.panX - (event.clientX - dragOrigin.clientX) * unitPerPx,
    dragOrigin.panY - (event.clientY - dragOrigin.clientY) * unitPerPx,
    zoom.value,
  );
  panX.value = next.x;
  panY.value = next.y;
}

function onPointerUp(event) {
  if (!dragging.value) return;
  dragging.value = false;
  if (event.currentTarget?.hasPointerCapture?.(event.pointerId)) {
    event.currentTarget.releasePointerCapture(event.pointerId);
  }
}

/* ---------------------------- 语义配色与数据映射 ---------------------------- */

const TRUCK_STATE_LABEL = {
  IDLE: "空闲",
  TO_PICKUP: "空驶",
  LOADING: "装车",
  IN_TRANSIT: "在途",
  UNLOADING: "卸车",
};

const SEMANTICS_LABEL = {
  SHORTAGE: "缺车",
  NORMAL: "正常",
  BACKLOG: "可调出",
};

const BUBBLE_PALETTE = {
  NORMAL: { stroke: "#0284C7", fill: "#F0F9FF", text: "#0369A1" },
  BACKLOG: { stroke: "#16A34A", fill: "#F0FDF4", text: "#166534" },
  SHORTAGE: { stroke: "#DC2626", fill: "#FEF2F2", text: "#991B1B" },
};

const TRUCK_COLORS = MAP_SEMANTIC_COLORS.dispatchPalette;

const REAL_BUILDING_STYLE = {
  dorm: { fill: "#E7EBF2", stroke: "#CED6E2" },
  academic: { fill: "#DCE4EF", stroke: "#BDC9DB" },
  civic: { fill: "#ECE7DD", stroke: "#D5CCB9" },
  other: { fill: "#E9EDF2", stroke: "#D3DBE4" },
  outside: { fill: "#EEF1F5", stroke: "#DCE2E9", opacity: 0.65 },
};

function colorForTruck(truck, index) {
  const match = /(\d+)$/.exec(truck.code || "");
  const slot = match ? Math.max(0, Number(match[1]) - 1) : index;
  return TRUCK_COLORS[slot % TRUCK_COLORS.length];
}

function shortTruckLabel(truck, index) {
  const match = /(\d+)$/.exec(truck.code || "");
  const num = match
    ? match[1].padStart(2, "0")
    : String(index + 1).padStart(2, "0");
  return `#${num}`;
}

function projectMapNode(node) {
  if (isRealCampus.value) {
    const mapped = NUIST_REAL_NODE_COORDS[node.id];
    if (mapped) return mapped;
  }
  return projection.value.project(node);
}

const activeViewBox = computed(() => {
  const baseBox = isRealCampus.value
    ? props.immersive
      ? `${viewOriginX.value} ${viewOriginY.value} ${viewWidth.value} ${viewHeight.value}`
      : NUIST_REAL_VIEWBOX
    : projection.value.viewBox;
  if (zoom.value <= 1 && panX.value === 0 && panY.value === 0) {
    return baseBox;
  }
  const width = viewWidth.value / zoom.value;
  const height = viewHeight.value / zoom.value;
  const x = viewOriginX.value + (viewWidth.value - width) / 2 + panX.value;
  const y = viewOriginY.value + (viewHeight.value - height) / 2 + panY.value;
  return `${Math.round(x * 10) / 10} ${Math.round(y * 10) / 10} ${Math.round(width * 10) / 10} ${Math.round(height * 10) / 10}`;
});

const nodesById = computed(() => {
  const map = new Map();
  for (const node of props.map?.nodes ?? []) {
    map.set(node.id, node);
  }
  return map;
});

const stationNodeIds = computed(() => {
  const map = new Map();
  for (const refItem of props.map?.stations ?? []) {
    const key = String(refItem.id ?? refItem.stationId ?? refItem.code);
    map.set(key, refItem.nodeId);
    if (refItem.code) map.set(refItem.code, refItem.nodeId);
  }
  return map;
});

const baseLayer = computed(() =>
  props.map
    ? buildCampusBaseLayer(
        projection.value,
        nodesById.value,
        props.map.scenarioVersion || "nuist-pukou-v1",
      )
    : null,
);

const realScaleBarLength = computed(() => Math.round(200 / NUIST_METERS_PER_UNIT));

const realGridLines = computed(() => {
  const stepUnits = Math.round(200 / NUIST_METERS_PER_UNIT);
  const lines = [];
  for (let x = stepUnits, m = 200; x < NUIST_REAL_WIDTH; x += stepUnits, m += 200) {
    lines.push({
      key: `rx-${m}`,
      x1: x,
      y1: 0,
      x2: x,
      y2: NUIST_REAL_HEIGHT,
      label: `${m}m`,
      labelX: x + 4,
      labelY: NUIST_REAL_HEIGHT - 8,
    });
  }
  for (let y = stepUnits, m = 200; y < NUIST_REAL_HEIGHT; y += stepUnits, m += 200) {
    lines.push({ key: `ry-${m}`, x1: 0, y1: y, x2: NUIST_REAL_WIDTH, y2: y });
  }
  return lines;
});

/* -------------------------------- 站点渲染 -------------------------------- */

function stationSemantics(item) {
  if ((item.gap ?? 0) > 0) return "SHORTAGE";
  const surplus = Math.max(
    0,
    (item.onHand ?? 0) - (item.reservedOut ?? 0) - (item.target ?? 0),
  );
  if (surplus > 0) return "BACKLOG";
  return "NORMAL";
}

const stationViews = computed(() => {
  const nodes = nodesById.value;
  const refs = stationNodeIds.value;
  const items = [];

  for (const item of props.stations) {
    const sid = item.id ?? item.stationId;
    const nodeId =
      item.nodeCode || refs.get(String(sid)) || refs.get(item.code) || item.code;
    const realCoord = isRealCampus.value ? NUIST_REAL_NODE_COORDS[nodeId] : null;
    const node = nodes.get(nodeId);
    const point = realCoord ?? (node ? projectMapNode(node) : null);
    if (!point) continue;

    const semantics = stationSemantics(item);
    const numericId = parseStationNumericId(item.code) ?? parseStationNumericId(sid);
    const selected =
      props.selectedStationId !== null &&
      String(props.selectedStationId) === String(sid);
    const isKeyStation = selected || semantics === "SHORTAGE";
    const visualRadius = isRealCampus.value
      ? isKeyStation
        ? STATION_KEY_VISUAL_RADIUS.value
        : STATION_NORMAL_VISUAL_RADIUS.value
      : 28;
    const showLabelByDefault =
      !isRealCampus.value || isKeyStation || zoomTier.value !== "overview";

    items.push({
      id: sid,
      nodeId,
      numericId,
      code: item.code,
      name: item.name,
      area: item.area,
      x: point.x,
      y: point.y,
      capacity: item.capacity,
      target: item.target,
      onHand: item.onHand,
      reservedOut: item.reservedOut ?? 0,
      reservedIn: item.reservedIn ?? 0,
      gap: item.gap ?? 0,
      semantics,
      bubble: BUBBLE_PALETTE[semantics],
      selected,
      isKeyStation,
      visualRadius,
      showLabelByDefault,
      ariaLabel: `${item.code} ${item.name}，现存 ${item.onHand}/${item.capacity}，目标 ${item.target}，缺口 ${item.gap ?? 0}，${SEMANTICS_LABEL[semantics]}`,
      labelText: item.name,
    });
  }

  const placements = layoutLabels(
    items.map((item) => ({
      id: String(item.id),
      x: item.x,
      y: isRealCampus.value
        ? item.y + item.visualRadius + px(11)
        : item.y - 32,
      width: Math.max(32, item.labelText.length * 9.5),
      height: 14,
    })),
    { gap: 2, maxSteps: 8 },
  );
  const placementById = new Map(placements.map((item) => [item.id, item]));

  return items.map((item) => ({
    ...item,
    label: placementById.get(String(item.id)) ?? {
      x: item.x - 16,
      y: item.y - 26,
      width: 32,
      height: 14,
      leader: null,
    },
  }));
});

watch(
  () => [props.focusStationId, props.focusNonce],
  ([stationId]) => {
    if (stationId === null || stationId === undefined) return;
    const found = stationViews.value.find(
      (item) => String(item.id) === String(stationId),
    );
    if (found) centerOnPoint(found.x, found.y);
  },
);

const stationMarkers = computed(() => {
  const markers = stationViews.value.map((station) => ({
    station,
    x: station.x,
    y: station.y,
  }));
  if (isRealCampus.value) {
    const spacing = STATION_HIT_RADIUS.value * 1.6;
    for (let pass = 0; pass < 6; pass += 1) {
      let moved = false;
      for (let i = 0; i < markers.length; i += 1) {
        for (let j = i + 1; j < markers.length; j += 1) {
          const a = markers[i];
          const b = markers[j];
          const dx = b.x - a.x;
          const dy = b.y - a.y;
          const dist = Math.hypot(dx, dy);
          if (dist >= spacing - 0.01) continue;
          const shift = (spacing - dist) / 2;
          const sx = dist ? (dx / dist) * shift : shift;
          const sy = dist ? (dy / dist) * shift : 0;
          a.x -= sx;
          a.y -= sy;
          b.x += sx;
          b.y += sy;
          moved = true;
        }
      }
      if (!moved) break;
    }
  }
  return markers;
});

const stationByNumericId = computed(() => {
  const map = new Map();
  for (const st of stationViews.value) {
    if (st.numericId !== null) map.set(st.numericId, st);
  }
  return map;
});

const selectedStation = computed(
  () =>
    stationViews.value.find(
      (st) =>
        props.selectedStationId !== null &&
        String(st.id) === String(props.selectedStationId),
    ) ?? null,
);

/* ---------------------------- 激活调度路径 ---------------------------- */

const routesToRender = computed(() => {
  const list = [];
  const seen = new Set();
  const selectedId =
    props.selectedTripRoute?.tripId ?? props.selectedTripRoute?.id ?? null;

  for (const r of props.activeTripRoutes ?? []) {
    const rid = r.tripId ?? r.id;
    if (rid !== selectedId && !seen.has(rid)) {
      seen.add(rid);
      list.push(r);
    }
  }
  if (props.selectedTripRoute) {
    const rid = props.selectedTripRoute.tripId ?? props.selectedTripRoute.id;
    if (!seen.has(rid)) {
      seen.add(rid);
      list.push(props.selectedTripRoute);
    }
  }
  return list;
});

const expandedRealRoutesByTripId = computed(() => {
  const out = new Map();
  if (!isRealCampus.value) return out;
  for (const route of routesToRender.value) {
    out.set(String(route.tripId ?? route.id), expandRealCampusRoute(route));
  }
  return out;
});

const routeViews = computed(() => {
  const selectedId =
    props.selectedTripRoute?.tripId ?? props.selectedTripRoute?.id ?? null;
  const nodes = nodesById.value;
  const views = [];

  for (const route of routesToRender.value) {
    const rid = route.tripId ?? route.id;
    const ownerIndex = props.trucks.findIndex(
      (t) =>
        (t.activeTripId !== null && String(t.activeTripId) === String(rid)) ||
        (route.truckId !== undefined && String(t.id) === String(route.truckId)),
    );
    const ownerTruckId = ownerIndex >= 0 ? props.trucks[ownerIndex].id : (route.truckId ?? null);
    const routeColor =
      ownerIndex >= 0
        ? colorForTruck(props.trucks[ownerIndex], ownerIndex)
        : MAP_SEMANTIC_COLORS.dispatch;

    const isSelected = selectedId !== null && String(rid) === String(selectedId);
    const isFocused =
      (focusedTruckId.value !== null && String(ownerTruckId) === String(focusedTruckId.value)) ||
      (focusedRouteTripId.value !== null && String(rid) === String(focusedRouteTripId.value));
    const hasFocus = focusedTruckId.value !== null || focusedRouteTripId.value !== null;
    const dimmed = hasFocus && !isFocused;

    const badges = [];
    for (const stop of route.stops ?? []) {
      const mapped = isRealCampus.value ? NUIST_REAL_NODE_COORDS[stop.nodeId] : null;
      const node = nodes.get(stop.nodeId);
      const point = mapped ?? (node ? projectMapNode(node) : null);
      if (!point) continue;
      badges.push({
        stopNo: stop.stopNo,
        name: stop.stationName || stop.stationCode || "",
        x: point.x,
        y: point.y,
      });
    }

    const expanded = expandedRealRoutesByTripId.value.get(String(rid));
    if (!expanded) continue;

    const { emptyPoints, loadedPoints } = expanded;
    const totalQty = (route.stops ?? []).reduce((sum, s) => sum + (s.quantity ?? 0), 0);
    const firstPt = loadedPoints[0];
    const lastPt = loadedPoints[loadedPoints.length - 1];
    const safePt =
      firstPt && lastPt
        ? computeSafeLabelPoint(
            loadedPoints,
            firstPt,
            lastPt,
            ctmScale.value,
            LABEL_MIN_STATION_CLEARANCE_PX,
          )
        : null;

    views.push({
      tripId: rid,
      ownerTruckId,
      color: routeColor,
      selected: isSelected || isFocused,
      dimmed,
      emptyPath: roadPath(emptyPoints),
      loadedPath: roadPath(loadedPoints),
      loadedArrows: sampleArrowsAlongPolyline(loadedPoints, Math.max(48, px(96))),
      labelPoint:
        safePt && totalQty > 0
          ? {
              x: safePt.x,
              y: safePt.y,
              text: `${route.truckCode || "调度"} · ${totalQty}辆`,
            }
          : null,
      badges,
    });
  }
  return views;
});

/* ---------------------------- 学生潮汐流向层 ---------------------------- */

const studentFlowViews = computed(() => {
  const byNum = stationByNumericId.value;
  if (!isRealCampus.value || byNum.size === 0 || props.stations.length < 2) {
    return [];
  }
  const rawFlows = deriveDefaultStudentFlows(props.stations, resolveTidalPeriod(props.simAt));
  if (rawFlows.length === 0) return [];

  const merged = mergeStudentFlowsBySegment(rawFlows);
  const selectedNum = selectedStation.value?.numericId ?? null;
  const visible = merged.filter((flow) => {
    if (flow.mode === "RIDE" && !showBikeLayer.value) return false;
    if (flow.mode === "WALK" && !effectiveShowWalk.value) return false;
    return byNum.has(flow.fromStationId) && byNum.has(flow.toStationId);
  });

  const scoped =
    zoomTier.value === "overview" && selectedNum === null
      ? [...visible].sort((a, b) => b.count - a.count).slice(0, 6)
      : visible;

  const edges = props.map?.edges ?? [];
  const views = [];

  // 统计同一有向起终点对是否存在 RIDE + WALK 双模式，若共存则沿折线前后错开标注点
  const pairModeCount = new Map();
  for (const flow of scoped) {
    const pairKey = `${flow.fromStationId}->${flow.toStationId}`;
    pairModeCount.set(pairKey, (pairModeCount.get(pairKey) ?? 0) + 1);
  }

  for (const flow of scoped) {
    const from = byNum.get(flow.fromStationId);
    const to = byNum.get(flow.toStationId);
    if (!from || !to) continue;

    const basePts = expandRealCampusStudentFlow(
      from.nodeId,
      to.nodeId,
      edges,
    );
    if (!basePts || basePts.length < 2) continue;

    const offsetPx = laneScreenOffsetPx(flow.mode, zoomTier.value);
    const pts = offsetPolylineByScreenPx(basePts, offsetPx, ctmScale.value);
    const widthScreen = laneScreenWidthPx(flow.mode, zoomTier.value);
    const strokeWidth = screenToUser(Math.max(2, widthScreen), ctmScale.value);
    const pairKey = `${flow.fromStationId}->${flow.toStationId}`;
    const hasBothModes = (pairModeCount.get(pairKey) ?? 0) > 1;
    const preferredRatio = hasBothModes
      ? flow.mode === "RIDE"
        ? 0.36
        : 0.64
      : 0.5;
    const safePt = computeSafeLabelPoint(
      pts,
      { x: from.x, y: from.y },
      { x: to.x, y: to.y },
      ctmScale.value,
      LABEL_MIN_STATION_CLEARANCE_PX,
      preferredRatio,
    );
    const related =
      selectedNum !== null &&
      (flow.fromStationId === selectedNum || flow.toStationId === selectedNum);

    views.push({
      key: flow.key,
      mode: flow.mode,
      count: flow.count,
      path: roadPath(pts),
      color: flow.mode === "RIDE" ? MAP_SEMANTIC_COLORS.bike : MAP_SEMANTIC_COLORS.walk,
      strokeWidth,
      dashArray:
        flow.mode === "WALK"
          ? `${px(4).toFixed(1)} ${px(4).toFixed(1)}`
          : undefined,
      arrow:
        flow.mode === "RIDE" && safePt
          ? { x: safePt.x, y: safePt.y, angle: safePt.angle }
          : null,
      iconPoint: safePt ? { x: safePt.x, y: safePt.y } : null,
      capsulePoint: null,
      showCapsule: related || zoomTier.value === "detail",
      highlighted: related,
      dimmed: selectedNum !== null && !related,
    });
  }
  return resolveFlowCapsuleCollisions(views, ctmScale.value);
});

/* -------------------------------- 调度车渲染 -------------------------------- */

const effectiveNodesForInterpolation = computed(() => {
  const list = props.map?.nodes ?? [];
  if (!isRealCampus.value) return list;
  return list.map((node) => {
    const mapped = NUIST_REAL_NODE_COORDS[node.id];
    return mapped ? { ...node, x: mapped.x, y: mapped.y } : node;
  });
});

const truckSnapshots = computed(() => {
  const nodes = nodesById.value;
  const routeByTripId = new Map();
  for (const r of routesToRender.value) {
    routeByTripId.set(String(r.tripId ?? r.id), r);
  }

  const snapshots = new Map();
  for (const truck of props.trucks) {
    const mappedDirect = isRealCampus.value
      ? NUIST_REAL_NODE_COORDS[truck.nodeCode]
      : null;
    const node = nodes.get(truck.nodeCode);
    let x = mappedDirect ? mappedDirect.x : node ? projectMapNode(node).x : null;
    let y = mappedDirect ? mappedDirect.y : node ? projectMapNode(node).y : null;

    const truckRoute =
      truck.activeTripId !== null && truck.activeTripId !== undefined
        ? (routeByTripId.get(String(truck.activeTripId)) ?? null)
        : null;

    let expanded = null;
    let distanceM = 0;
    if (truckRoute) {
      const position = resolveTruckPosition({
        route: truckRoute,
        nodes: effectiveNodesForInterpolation.value,
        stage: stageForTruckState(truck.state),
        simAt: props.simAt,
        paused: props.paused,
        fallbackNodeId: truck.nodeCode,
      });
      if (isRealCampus.value && !position.stale) {
        expanded = expandedRealRoutesByTripId.value.get(
          String(truckRoute.tripId ?? truckRoute.id),
        );
        distanceM = position.distanceM;
        ({ x, y } = pointOnRealRouteAtDistance(truckRoute, expanded, distanceM));
      }
    }
    if (x === null || y === null) continue;
    snapshots.set(truck.id, {
      route: expanded ? truckRoute : null, expanded, distanceM, point: { x, y },
    });
  }
  return snapshots;
});

const truckPoints = shallowRef(new Map());
const labelPoints = shallowRef(new Map());
let motions = new Map();
let motionFrame = 0;
let lastFrame = 0;

function renderMotion(now) {
  const seconds = Math.max(0, Math.min(50, now - lastFrame)) / 1000;
  lastFrame = now;
  const points = new Map();
  let moving = false;
  for (const [id, motion] of motions) {
    advanceMotion(motion, seconds);
    points.set(id, motion.point);
    moving ||= motion.legs.length > 0;
  }
  truckPoints.value = points;
  const labels = new Map();
  for (const target of truckTargets.value) {
    const current = labelPoints.value.get(target.id) ?? target;
    const delta = Math.hypot(target.x - current.x, target.y - current.y);
    const ratio = props.paused || delta < 0.25 ? 1 : 1 - Math.exp(-seconds * 18);
    labels.set(target.id, {
      x: current.x + (target.x - current.x) * ratio,
      y: current.y + (target.y - current.y) * ratio,
    });
    moving ||= ratio < 1;
  }
  labelPoints.value = labels;
  motionFrame = moving ? requestAnimationFrame(renderMotion) : 0;
}

const truckTargets = computed(() => {
  const views = [];
  const placedTrucks = [];
  props.trucks.forEach((truck, index) => {
    const point = truckPoints.value.get(truck.id);
    if (!point) return;
    const { x, y } = point;

    let finalX = x;
    let finalY = y;
    if (isRealCampus.value) {
      const placed = resolveTruckPlacement(
        { x, y },
        stationViews.value,
        placedTrucks,
        ctmScale.value,
        { x: NUIST_REAL_WIDTH / 2, y: NUIST_REAL_HEIGHT / 2 },
      );
      finalX = placed.x;
      finalY = placed.y;
      placedTrucks.push({ x: finalX, y: finalY });
    }

    const stateLabel = TRUCK_STATE_LABEL[truck.state] ?? truck.state;
    const dock = stationViews.value.find((s) => s.x === x && s.y === y);
    views.push({
      id: truck.id,
      code: truck.code,
      shortNo: shortTruckLabel(truck, index),
      color: colorForTruck(truck, index),
      state: truck.state,
      stateLabel,
      cargo: truck.cargo ?? 0,
      capacity: truck.capacity ?? 20,
      enabled: truck.enabled !== false,
      x: finalX,
      y: finalY,
      ariaLabel: `调度车 ${truck.code}，${stateLabel}，载货 ${truck.cargo ?? 0}/${truck.capacity ?? 20}`,
      roadX: x,
      roadY: y,
      dockRadius: dock ? dock.visualRadius + px(3) : null,
    });
  });
  return views;
});

watch([truckSnapshots, () => props.paused, () => props.simAt, ctmScale],
  ([snapshots, paused, time, scale], prior) => {
    const reset = paused || !prior?.[0] || Date.parse(time) < Date.parse(prior[2]);
    const next = new Map();
    for (const [id, snapshot] of snapshots) {
      next.set(id, updateMotion(reset ? null : motions.get(id), snapshot, props.speed));
    }
    motions = next;
    if (reset || scale !== prior[3]) labelPoints.value = new Map();
    cancelAnimationFrame(motionFrame);
    lastFrame = performance.now();
    renderMotion(lastFrame);
  }, { immediate: true });

const truckViews = computed(() => truckTargets.value.map((truck) => ({
  ...truck,
  ...labelPoints.value.get(truck.id),
})));

function roadPath(points) {
  return points.length ? "M" + points.map(({ x, y }) => `${x} ${y}`).join(" L") : "";
}

function handleSelectStation(stationId) {
  focusedTruckId.value = null;
  focusedRouteTripId.value = null;
  emit("select-station", stationId);
}

function handleSelectTruck(truckId) {
  focusedTruckId.value =
    String(focusedTruckId.value) === String(truckId) ? null : truckId;
  focusedRouteTripId.value = null;
  emit("select-truck", truckId);
}

function handleSelectRoute(rv) {
  focusedRouteTripId.value =
    String(focusedRouteTripId.value) === String(rv.tripId) ? null : rv.tripId;
  focusedTruckId.value = rv.ownerTruckId;
  if (rv.ownerTruckId !== null && rv.ownerTruckId !== undefined) {
    emit("select-truck", rv.ownerTruckId);
  }
}

const svgStyle = computed(() =>
  props.immersive
    ? {}
    : { aspectRatio: `${viewWidth.value} / ${viewHeight.value}` },
);
</script>

<template>
  <div class="campus-map" :class="{ 'campus-map--immersive': immersive }">
    <div
      class="map-canvas-frame"
      :class="{ 'with-right-panel': immersive && rightPanelOpen }"
    >
      <svg
        ref="svgRef"
        class="campus-map-svg"
        :class="{
          'is-pannable': zoom > 1,
          'is-dragging': dragging,
          'is-immersive': immersive,
        }"
        :viewBox="activeViewBox"
        preserveAspectRatio="xMidYMid meet"
        role="group"
        aria-label="南京信息工程大学离线校园地图"
        :style="svgStyle"
        @wheel="onMapWheel"
        @pointerdown="onPointerDown"
        @pointermove="onPointerMove"
        @pointerup="onPointerUp"
        @pointercancel="onPointerUp"
      >
        <defs>
          <filter id="map-card-shadow" x="-14%" y="-14%" width="130%" height="138%">
            <feDropShadow dx="0" dy="2" stdDeviation="2.8" flood-color="#0F172A" flood-opacity="0.12" />
          </filter>
          <filter id="bubble-shadow" x="-30%" y="-30%" width="160%" height="160%">
            <feDropShadow dx="0" dy="1.5" stdDeviation="2" flood-color="#0F172A" flood-opacity="0.11" />
          </filter>
        </defs>

        <!-- =================== 南信大浦口校区高精度离线底图 =================== -->
        <rect class="real-canvas-bg" x="-900" y="-400" width="3400" height="1700" />

        <g v-if="showStandardLayer" class="standard-basemap-layer">
          <!-- 龙王山与校园绿地 -->
          <path :d="NUIST_LONGWANG_MOUNTAIN" fill="#DFEFE0" stroke="#CAE1CB" stroke-width="1.2" />
          <path :d="NUIST_WEST_GREEN_BELT" fill="#E6F2E5" opacity="0.82" />
          <path :d="NUIST_EAST_PARK_BELT" fill="#E3F0E3" opacity="0.88" />
          <path
            v-for="(park, idx) in NUIST_PARKS"
            :key="`park-${idx}`"
            :d="park.d"
            fill="#E4F1E3"
            stroke="#CFE3CD"
            stroke-width="0.9"
          />

          <!-- 广场、停车场与林荫树列 -->
          <path
            v-for="(plaza, idx) in NUIST_PLAZAS"
            :key="`plaza-${idx}`"
            :d="plaza.d"
            fill="#F1EEE6"
            stroke="#DDD7C8"
            stroke-width="0.9"
          />
          <path
            v-for="(pkg, idx) in NUIST_PARKINGS"
            :key="`pkg-${idx}`"
            :d="pkg"
            fill="#E6ECF2"
            stroke="#D0D9E4"
            stroke-width="0.7"
          />
          <path
            v-for="(tree, idx) in NUIST_TREE_ROWS"
            :key="`tree-${idx}`"
            :d="tree"
            fill="none"
            stroke="#A3D1AA"
            stroke-width="3.2"
            stroke-dasharray="2.5 5.5"
            stroke-linecap="round"
            opacity="0.65"
          />

          <!-- 球场与三苑椭圆田径场 -->
          <path
            v-for="(pitch, idx) in NUIST_PITCHES"
            :key="`pitch-${idx}`"
            :d="pitch.d"
            :fill="
              pitch.kind === 'track'
                ? '#EBD8C8'
                : pitch.kind === 'court'
                  ? '#D2E7E1'
                  : '#D3EAD0'
            "
            :stroke="
              pitch.kind === 'track'
                ? '#D8B9A0'
                : pitch.kind === 'court'
                  ? '#B2D5CB'
                  : '#BBDAB6'
            "
            stroke-width="0.9"
          />
          <g
            v-for="track in NUIST_ATHLETIC_TRACKS"
            :key="track.name"
            :transform="`rotate(${track.angle} ${track.cx} ${track.cy})`"
          >
            <rect
              :x="track.cx - track.rx"
              :y="track.cy - track.ry"
              :width="track.rx * 2"
              :height="track.ry * 2"
              :rx="track.rx"
              fill="#E8C7B2"
              stroke="#D4AB92"
              stroke-width="1"
            />
            <rect
              :x="track.cx - track.rx * 0.68"
              :y="track.cy - track.ry * 0.72"
              :width="track.rx * 1.36"
              :height="track.ry * 1.44"
              :rx="track.rx * 0.62"
              fill="#CCE6C5"
              stroke="#FFFFFF"
              stroke-width="0.8"
              stroke-opacity="0.85"
            />
            <line
              :x1="track.cx - track.rx * 0.64"
              :y1="track.cy"
              :x2="track.cx + track.rx * 0.64"
              :y2="track.cy"
              stroke="#FFFFFF"
              stroke-width="0.7"
              stroke-opacity="0.8"
            />
          </g>

          <!-- 水系 -->
          <path :d="NUIST_SWAN_LAKE_CHANNEL" fill="#D0E8F8" stroke="#9FCBE8" stroke-width="1.3" />
          <path
            v-for="(water, idx) in NUIST_WATERS"
            :key="`water-${idx}`"
            :d="water.d"
            fill="#D0E8F8"
            stroke="#9FCBE8"
            stroke-width="1.2"
          />
          <path
            v-for="(way, idx) in NUIST_WATERWAYS"
            :key="`ww-${idx}`"
            :d="way.d"
            fill="none"
            stroke="#A8D3EE"
            stroke-width="3.6"
            stroke-linecap="round"
            stroke-linejoin="round"
          />

          <!-- 五级校内与周边路网 -->
          <g class="real-roads-footways">
            <path
              v-for="(d, idx) in NUIST_HIGHWAYS_FOOTWAYS"
              :key="`rf-${idx}`"
              :d="d"
              fill="none"
              stroke="#E5E9EF"
              stroke-width="2"
              stroke-linecap="round"
              stroke-linejoin="round"
            />
          </g>
          <g class="real-roads-service">
            <path
              v-for="(d, idx) in NUIST_HIGHWAYS_SERVICE"
              :key="`rs-c-${idx}`"
              :d="d"
              fill="none"
              stroke="#D8E0E8"
              stroke-width="4.4"
              stroke-linecap="round"
              stroke-linejoin="round"
            />
            <path
              v-for="(d, idx) in NUIST_HIGHWAYS_SERVICE"
              :key="`rs-f-${idx}`"
              :d="d"
              fill="none"
              stroke="#FFFFFF"
              stroke-width="2.9"
              stroke-linecap="round"
              stroke-linejoin="round"
            />
          </g>
          <g class="real-roads-campus">
            <path
              v-for="(d, idx) in NUIST_HIGHWAYS_CAMPUS"
              :key="`rc-c-${idx}`"
              :d="d"
              fill="none"
              stroke="#CBD5E1"
              stroke-width="6.5"
              stroke-linecap="round"
              stroke-linejoin="round"
            />
            <path
              v-for="(d, idx) in NUIST_HIGHWAYS_CAMPUS"
              :key="`rc-f-${idx}`"
              :d="d"
              fill="none"
              stroke="#FFFFFF"
              stroke-width="4.6"
              stroke-linecap="round"
              stroke-linejoin="round"
            />
          </g>
          <g class="real-bridges">
            <line
              v-for="bridge in NUIST_BRIDGES"
              :key="bridge.name"
              :x1="bridge.x1"
              :y1="bridge.y1"
              :x2="bridge.x2"
              :y2="bridge.y2"
              stroke="#B8C4D4"
              stroke-width="7.2"
            />
            <line
              v-for="bridge in NUIST_BRIDGES"
              :key="`${bridge.name}-deck`"
              :x1="bridge.x1"
              :y1="bridge.y1"
              :x2="bridge.x2"
              :y2="bridge.y2"
              stroke="#FFFFFF"
              stroke-width="4.6"
            />
          </g>
          <g class="real-roads-main">
            <path
              v-for="(d, idx) in NUIST_HIGHWAYS_MAIN"
              :key="`rm-c-${idx}`"
              :d="d"
              fill="none"
              stroke="#C8D2DE"
              stroke-width="10.5"
              stroke-linecap="round"
              stroke-linejoin="round"
            />
            <path
              v-for="(d, idx) in NUIST_HIGHWAYS_MAIN"
              :key="`rm-f-${idx}`"
              :d="d"
              fill="none"
              stroke="#FFFFFF"
              stroke-width="7.8"
              stroke-linecap="round"
              stroke-linejoin="round"
            />
          </g>
          <g class="real-roads-express">
            <path
              v-for="(d, idx) in NUIST_HIGHWAYS_MAJOR"
              :key="`re-c-${idx}`"
              :d="d"
              fill="none"
              stroke="#E4C782"
              stroke-width="15"
              stroke-linecap="round"
              stroke-linejoin="round"
            />
            <path
              v-for="(d, idx) in NUIST_HIGHWAYS_MAJOR"
              :key="`re-f-${idx}`"
              :d="d"
              fill="none"
              stroke="#FDF1CD"
              stroke-width="11.5"
              stroke-linecap="round"
              stroke-linejoin="round"
            />
          </g>
        </g>

        <!-- 简化路网回退层（关闭标准底图时） -->
        <g v-else class="fallback-road-layer">
          <path
            v-for="(d, idx) in NUIST_HIGHWAYS_SERVICE"
            :key="`fbs-${idx}`"
            :d="d"
            fill="none"
            stroke="#94A3B8"
            stroke-width="2.6"
            stroke-linecap="round"
          />
          <path
            v-for="(d, idx) in NUIST_HIGHWAYS_MAIN"
            :key="`fbm-${idx}`"
            :d="d"
            fill="none"
            stroke="#475569"
            stroke-width="6"
            stroke-linecap="round"
          />
        </g>

        <!-- 可选 200 米参考坐标网 -->
        <g v-if="showGrid" class="metric-grid-layer">
          <g v-for="grid in realGridLines" :key="grid.key">
            <line
              :x1="grid.x1"
              :y1="grid.y1"
              :x2="grid.x2"
              :y2="grid.y2"
              stroke="#94A3B8"
              stroke-width="0.8"
              stroke-dasharray="4 6"
              stroke-opacity="0.45"
            />
            <text v-if="grid.label" class="grid-label" :x="grid.labelX" :y="grid.labelY">
              {{ grid.label }}
            </text>
          </g>
        </g>

        <!-- 三苑建筑轮廓 -->
        <g v-if="showBuildings" class="real-building-layer">
          <path
            v-for="(b, idx) in NUIST_BUILDINGS"
            :key="`rb-${idx}`"
            :d="b.d"
            :fill="REAL_BUILDING_STYLE[b.kind].fill"
            :stroke="REAL_BUILDING_STYLE[b.kind].stroke"
            :opacity="REAL_BUILDING_STYLE[b.kind].opacity ?? 1"
            stroke-width="0.9"
            stroke-linejoin="round"
          >
            <title v-if="b.n">{{ b.n }}</title>
          </path>
        </g>

        <!-- 路名、建筑地标与三苑水印 -->
        <g v-if="showStandardLayer" class="real-annotation-layer">
          <text
            v-for="(label, idx) in NUIST_ROAD_LABELS"
            :key="`rlabel-${idx}`"
            class="road-name-label"
            :x="label.x"
            :y="label.y"
            :transform="`rotate(${label.angle} ${label.x} ${label.y})`"
            text-anchor="middle"
          >
            {{ label.text }}
          </text>
          <text
            v-for="(bl, idx) in NUIST_BUILDING_LABELS"
            :key="`blabel-${idx}`"
            class="building-micro-label"
            :x="bl.x"
            :y="bl.y"
            text-anchor="middle"
          >
            {{ bl.text }}
          </text>
          <text
            v-for="(poi, idx) in NUIST_POI_LABELS"
            :key="`poi-${idx}`"
            class="basemap-poi-label"
            :class="`basemap-poi-label--${poi.kind}`"
            :x="poi.x"
            :y="poi.y"
            text-anchor="middle"
          >
            {{ poi.text }}
          </text>
          <g v-for="area in NUIST_AREA_LABELS" :key="area.code">
            <text class="zone-watermark" :x="area.x" :y="area.y" text-anchor="middle">
              {{ area.name }}
            </text>
            <text class="zone-watermark-sub" :x="area.x" :y="area.y + 13" text-anchor="middle">
              {{ area.sub }}
            </text>
          </g>
        </g>

        <!-- =================== 2. 调度路线层（贴合真实道路） =================== -->
        <g v-if="showDispatchLayer && routeViews.length > 0" class="route-layer">
          <g
            v-for="rv in routeViews"
            :key="rv.tripId"
            :opacity="rv.dimmed ? 0.25 : rv.selected ? 1 : 0.85"
            style="cursor: pointer"
            @click.stop="handleSelectRoute(rv)"
          >
            <path
              v-if="rv.emptyPath"
              :d="rv.emptyPath"
              fill="none"
              :stroke="rv.color"
              stroke-opacity="0.72"
              :stroke-width="ROUTE_WIDTH"
              :stroke-dasharray="`${px(6).toFixed(1)} ${px(4).toFixed(1)}`"
              stroke-linecap="round"
              stroke-linejoin="round"
            />
            <g v-if="rv.loadedPath">
              <path
                :d="rv.loadedPath"
                fill="none"
                :stroke="rv.color"
                :stroke-width="ROUTE_WIDTH + px(4)"
                stroke-opacity="0.16"
                stroke-linecap="round"
                stroke-linejoin="round"
              />
              <path
                :d="rv.loadedPath"
                fill="none"
                :stroke="rv.color"
                :stroke-width="ROUTE_WIDTH"
                stroke-linecap="round"
                stroke-linejoin="round"
              />
              <path
                v-if="!paused"
                class="route-flow-dash"
                :d="rv.loadedPath"
                fill="none"
                stroke="#FFFFFF"
                :stroke-width="px(1.2)"
                :stroke-dasharray="`${px(5).toFixed(1)} ${px(13).toFixed(1)}`"
                stroke-linecap="round"
              />
              <polygon
                v-for="(arr, idx) in rv.loadedArrows"
                :key="`arr-${rv.tripId}-${idx}`"
                points="-3 -3 3 0 -3 3"
                :fill="rv.color"
                stroke="#FFFFFF"
                :stroke-width="px(0.8)"
                :transform="`translate(${arr.x} ${arr.y}) rotate(${arr.angle}) scale(${px(1)})`"
              />
            </g>
            <g
              v-if="rv.labelPoint && !truckViews.some(t =>
                Math.abs(t.roadX - rv.labelPoint.x) < px(47) && Math.abs(t.roadY - rv.labelPoint.y) < px(20))"
              :transform="`translate(${rv.labelPoint.x} ${rv.labelPoint.y})`"
            >
              <rect
                :x="px(-36)"
                :y="px(-9)"
                :width="px(72)"
                :height="px(18)"
                :rx="px(9)"
                fill="#FFFFFF"
                :stroke="rv.color"
                :stroke-width="px(1.2)"
              />
              <text
                :font-size="px(9.5)"
                font-weight="700"
                :fill="rv.color"
                text-anchor="middle"
                dominant-baseline="central"
              >
                {{ rv.labelPoint.text }}
              </text>
            </g>
            <g v-for="badge in rv.badges" :key="`${rv.tripId}-${badge.stopNo}`">
              <circle
                :cx="badge.x + px(13)"
                :cy="badge.y - px(13)"
                :r="px(8)"
                :fill="rv.color"
                stroke="#FFFFFF"
                :stroke-width="px(1.6)"
              />
              <text
                class="stop-badge-text"
                :x="badge.x + px(13)"
                :y="badge.y - px(13)"
                :font-size="px(9)"
                text-anchor="middle"
                dominant-baseline="central"
              >
                {{ badge.stopNo }}
              </text>
              <title>卸车次序 {{ badge.stopNo }}：{{ badge.name }}</title>
            </g>
          </g>
        </g>

        <!-- =================== 3. 学生潮汐流动层 =================== -->
        <g v-if="studentFlowViews.length > 0" class="student-flow-layer" style="pointer-events: none">
          <path
            v-for="flow in studentFlowViews"
            :key="flow.key"
            :data-flow="flow.key"
            :d="flow.path"
            fill="none"
            :stroke="flow.color"
            :stroke-width="flow.strokeWidth"
            :stroke-dasharray="flow.dashArray"
            :opacity="flow.dimmed ? 0.22 : flow.highlighted ? 0.95 : 0.72"
            stroke-linecap="round"
            stroke-linejoin="round"
          />
          <g v-for="flow in studentFlowViews" :key="`icon-${flow.key}`" :opacity="flow.dimmed ? 0.25 : 1">
            <polygon
              v-if="flow.arrow"
              points="-3 -3 3 0 -3 3"
              :fill="flow.color"
              stroke="#FFFFFF"
              :stroke-width="px(0.8)"
              :transform="`translate(${flow.arrow.x} ${flow.arrow.y}) rotate(${flow.arrow.angle}) scale(${px(1)})`"
            />
            <g
              v-if="flow.capsulePoint && flow.showCapsule"
              :transform="`translate(${flow.capsulePoint.x} ${flow.capsulePoint.y})`"
            >
              <rect
                :x="px(-22)"
                :y="px(-9)"
                :width="px(44)"
                :height="px(18)"
                :rx="px(9)"
                fill="#FFFFFF"
                :stroke="flow.color"
                :stroke-width="px(1.1)"
              />
              <text
                :font-size="px(10)"
                font-weight="600"
                :fill="flow.color"
                text-anchor="middle"
                dominant-baseline="central"
              >
                {{ flow.mode === "RIDE" ? "骑" : "步" }} ≈{{ flow.count }}
              </text>
            </g>
          </g>
        </g>

        <!-- =================== 4. 调度车胶囊层 =================== -->
        <g v-if="showDispatchLayer" class="truck-layer">
          <g
            v-for="truck in truckViews"
            :key="truck.id"
            class="truck"
            :opacity="truck.enabled ? 1 : 0.45"
            tabindex="0"
            role="button"
            :aria-label="truck.ariaLabel"
            @click.stop="handleSelectTruck(truck.id)"
            @keydown.enter.prevent="handleSelectTruck(truck.id)"
          >
            <title>{{ truck.ariaLabel }}</title>
            <line
              :x1="truck.roadX"
              :y1="truck.roadY"
              :x2="truck.x"
              :y2="truck.y"
              :stroke="truck.color"
              :stroke-width="px(1.4)"
              :stroke-dasharray="`${px(3).toFixed(1)} ${px(2).toFixed(1)}`"
              pointer-events="none"
            />
            <g :transform="`translate(${truck.x} ${truck.y})`">
              <g :transform="`scale(${px(1)})`">
                <rect
                  x="-42"
                  y="-12"
                  width="84"
                  height="24"
                  rx="12"
                  fill="#FFFFFF"
                  :stroke="truck.color"
                  stroke-width="1.5"
                  filter="url(#map-card-shadow)"
                />
                <text class="truck-pill-text" x="0" y="3.5">
                  {{ truck.shortNo }} · {{ truck.cargo }}/{{ truck.capacity }}
                </text>
              </g>
            </g>
          </g>
        </g>

        <!-- =================== 5. 站点圆泡层 =================== -->
        <g class="station-layer">
          <g
            v-for="{ station, x, y } in stationMarkers"
            :key="station.id"
            :transform="`translate(${x - station.x} ${y - station.y})`"
            class="station"
            tabindex="0"
            role="button"
            :aria-label="station.ariaLabel"
            @click.stop="handleSelectStation(station.id)"
            @keydown.enter.prevent="handleSelectStation(station.id)"
          >
            <title>{{ station.ariaLabel }}</title>
            <circle
              v-if="station.semantics === 'SHORTAGE'"
              class="shortage-pulse-ring"
              :cx="station.x"
              :cy="station.y"
              :r="station.visualRadius + px(3.5)"
              fill="none"
              stroke="#DC2626"
              :stroke-width="px(1.8)"
            />
            <circle
              class="station-bubble"
              :cx="station.x"
              :cy="station.y"
              :r="station.visualRadius"
              :fill="station.bubble.fill"
              :stroke="station.bubble.stroke"
              :stroke-width="station.isKeyStation ? px(2) : px(1.5)"
              filter="url(#bubble-shadow)"
            />
            <text
              v-if="station.isKeyStation || zoomTier !== 'overview'"
              class="bubble-ratio-num"
              :x="station.x"
              :y="station.y"
              :font-size="station.isKeyStation ? px(8.5) : px(7.5)"
              :fill="station.bubble.text"
              text-anchor="middle"
              dominant-baseline="central"
            >
              {{ station.isKeyStation ? `${station.onHand}/${station.capacity}` : station.onHand }}
            </text>
            <circle
              v-if="station.selected"
              :cx="station.x"
              :cy="station.y"
              :r="station.visualRadius + px(4)"
              fill="none"
              stroke="#0F172A"
              :stroke-width="px(2)"
            />
            <g class="station-label" :class="{ 'station-label--quiet': !station.showLabelByDefault }">
              <line
                v-if="station.label.leader"
                :x1="station.label.leader.x1"
                :y1="station.label.leader.y1"
                :x2="station.label.leader.x2"
                :y2="station.label.leader.y2"
                stroke="#94A3B8"
                stroke-width="0.9"
              />
              <text
                class="station-label--real"
                :font-size="px(10)"
                :x="station.label.x + station.label.width / 2"
                :y="station.label.y + 10"
                text-anchor="middle"
              >
                {{ station.labelText }}
              </text>
            </g>
            <circle :cx="station.x" :cy="station.y" :r="STATION_HIT_RADIUS" fill="transparent" />
          </g>
        </g>

        <!-- 行驶时显示真实路面位置，停靠后用同色圆环保留站点库存读数。 -->
        <g v-if="showDispatchLayer">
          <g
            v-for="truck in truckViews"
            :key="truck.id"
            class="truck-marker"
            :transform="`translate(${truck.roadX} ${truck.roadY})`"
            :opacity="truck.enabled ? 1 : 0.45"
            style="cursor: pointer"
            @click.stop="handleSelectTruck(truck.id)"
          >
            <title>{{ truck.ariaLabel }}</title>
            <circle v-if="truck.dockRadius" :r="truck.dockRadius" fill="none"
              :stroke="truck.color" :stroke-width="px(2.5)" />
            <g v-else :transform="`scale(${px(1)})`">
              <circle r="10" :fill="truck.color" stroke="white" stroke-width="1.6" />
              <path d="M-6 -4 H1 V2 H-6 Z M2 -2 H4 L6 0 V2 H2 Z" fill="white" />
              <circle cx="-3.5" cy="3.1" r="1.5" fill="white" />
              <circle cx="4" cy="3.1" r="1.5" fill="white" />
            </g>
          </g>
        </g>

        <!-- 指北针 -->
        <g v-if="showStandardLayer" aria-hidden="true" :transform="`translate(${NUIST_REAL_WIDTH - 42} 54)`">
          <circle cx="0" cy="0" r="15" fill="#FFFFFF" fill-opacity="0.92" stroke="#CBD5E1" stroke-width="1.2" />
          <polygon points="0,-9 3.8,2.5 0,0 -3.8,2.5" fill="#0F172A" />
          <text class="north-label" x="0" y="11.5">N</text>
        </g>

        <!-- 比例尺（非沉浸模式显示） -->
        <g v-if="!immersive && showStandardLayer" :transform="`translate(32 ${NUIST_REAL_HEIGHT - 30})`">
          <rect
            x="-8"
            y="-14"
            :width="realScaleBarLength + 16"
            height="24"
            rx="6"
            fill="#FFFFFF"
            fill-opacity="0.92"
            stroke="#CBD5E1"
            stroke-width="1.2"
          />
          <path
            :d="`M 0 -4 L 0 2 L ${realScaleBarLength} 2 L ${realScaleBarLength} -4`"
            fill="none"
            stroke="#0F172A"
            stroke-width="1.8"
          />
          <text class="scale-label" x="0" y="-5">0</text>
          <text class="scale-label scale-label--end" :x="realScaleBarLength" y="-5">200 m</text>
        </g>
      </svg>
    </div>

    <!-- 左上角：图层开关胶囊 + 缩放控件 -->
    <div class="hud-top-left" role="toolbar" aria-label="地图图层与缩放">
      <div class="hud-pill-group">
        <button
          type="button"
          class="flow-pill-btn"
          :class="{ 'is-active': showWalkLayer }"
          @click="showWalkLayer = !showWalkLayer"
        >
          <span class="swatch swatch--walk" />
          <span>步行</span>
        </button>
        <button
          type="button"
          class="flow-pill-btn"
          :class="{ 'is-active': showBikeLayer }"
          @click="showBikeLayer = !showBikeLayer"
        >
          <span class="swatch swatch--bike" />
          <span>骑行</span>
        </button>
        <button
          type="button"
          class="flow-pill-btn"
          :class="{ 'is-active': showDispatchLayer }"
          @click="showDispatchLayer = !showDispatchLayer"
        >
          <span class="swatch swatch--dispatch" />
          <span>调度</span>
        </button>
      </div>

      <div class="hud-pill-group">
        <span class="zoom-readout numeric">{{ zoomPercent }}</span>
        <button
          type="button"
          class="icon-btn"
          :disabled="zoom <= MIN_ZOOM"
          title="缩小"
          @click="zoomOut"
        >
          <Minus class="tool-icon" />
        </button>
        <button
          type="button"
          class="icon-btn"
          :disabled="zoom >= MAX_ZOOM"
          title="放大"
          @click="zoomIn"
        >
          <Plus class="tool-icon" />
        </button>
        <button
          type="button"
          class="icon-btn"
          :disabled="zoom === 1 && panX === 0 && panY === 0"
          title="重置视图"
          @click="resetView"
        >
          <RotateCcw class="tool-icon" />
        </button>
        <button
          type="button"
          class="icon-btn"
          :class="{ 'is-active': layerMenuOpen }"
          title="底图图层"
          @click="layerMenuOpen = !layerMenuOpen"
        >
          <Layers class="tool-icon" />
        </button>
      </div>

      <div v-if="layerMenuOpen" class="layer-popover">
        <button
          type="button"
          class="map-tool-btn"
          :class="{ 'is-active': showStandardLayer }"
          @click="showStandardLayer = !showStandardLayer"
        >
          <Layers class="tool-icon" />
          <span>标准底图</span>
        </button>
        <button
          type="button"
          class="map-tool-btn"
          :class="{ 'is-active': showBuildings }"
          @click="showBuildings = !showBuildings"
        >
          <Building2 class="tool-icon" />
          <span>建筑轮廓</span>
        </button>
        <button
          type="button"
          class="map-tool-btn"
          :class="{ 'is-active': showGrid }"
          @click="showGrid = !showGrid"
        >
          <Grid2x2 class="tool-icon" />
          <span>200m 网格</span>
        </button>
      </div>
    </div>

    <!-- 左下角：语义图例 -->
    <div class="hud-legend" aria-label="地图图例">
      <span v-if="effectiveShowWalk" class="legend-item">
        <span class="line line--walk" />步行
      </span>
      <span v-if="showBikeLayer" class="legend-item">
        <span class="line line--bike" />骑行
      </span>
      <span v-if="showDispatchLayer" class="legend-item">
        <span class="line line--dispatch" />调度路线
      </span>
      <span class="legend-sep" />
      <span class="legend-item"><span class="dot dot--shortage" />缺车</span>
      <span class="legend-item"><span class="dot dot--surplus" />可调出</span>
      <span class="legend-item"><span class="dot dot--dropoff" />正常</span>
    </div>
  </div>
</template>

<style scoped>
.campus-map {
  position: relative;
  display: flex;
  flex-direction: column;
  width: 100%;
  min-width: 0;
  background: #f1f4f7;
  border: 1px solid var(--color-divider);
  border-radius: var(--radius-md);
  overflow: hidden;
}

.campus-map--immersive {
  height: 100%;
  min-height: 100%;
  border: 0;
  border-radius: 0;
}

.map-canvas-frame {
  flex: 1 1 auto;
  width: 100%;
  height: 100%;
  overflow: hidden;
  background: #f1f4f7;
}

.campus-map--immersive .map-canvas-frame {
  padding-top: 66px;
  padding-bottom: 84px;
  transition: padding-right 180ms ease;
}

.campus-map--immersive .map-canvas-frame.with-right-panel {
  padding-right: 332px;
}

.real-canvas-bg {
  fill: #f1f4f7;
}

.campus-map-svg {
  display: block;
  width: 100%;
  height: auto;
  background: #f1f4f7;
  user-select: none;
}

.campus-map-svg.is-immersive {
  height: 100%;
}

.campus-map-svg.is-pannable {
  cursor: grab;
}

.campus-map-svg.is-dragging {
  cursor: grabbing;
}

.route-flow-dash {
  animation: route-dash-flow 1.4s linear infinite;
}

@keyframes route-dash-flow {
  from {
    stroke-dashoffset: 20;
  }
  to {
    stroke-dashoffset: 0;
  }
}

.shortage-pulse-ring {
  transform-box: fill-box;
  transform-origin: center;
  animation: shortage-pulse 2.2s ease-out infinite;
  pointer-events: none;
}

@keyframes shortage-pulse {
  0% {
    opacity: 0.65;
    transform: scale(0.96);
  }
  70% {
    opacity: 0;
    transform: scale(1.4);
  }
  100% {
    opacity: 0;
    transform: scale(1.4);
  }
}

.zone-watermark {
  fill: #475569;
  font-size: 16px;
  font-weight: 700;
  letter-spacing: 2px;
  opacity: 0.72;
  paint-order: stroke;
  stroke: #ffffff;
  stroke-width: 4px;
  stroke-opacity: 0.85;
  pointer-events: none;
}

.zone-watermark-sub {
  fill: #64748b;
  font-size: 9.5px;
  font-weight: 600;
  opacity: 0.7;
  paint-order: stroke;
  stroke: #ffffff;
  stroke-width: 3px;
  pointer-events: none;
}

.basemap-poi-label {
  font-size: 9.5px;
  font-weight: 600;
  pointer-events: none;
  paint-order: stroke;
  stroke: #ffffff;
  stroke-width: 2.5px;
}

.basemap-poi-label--water {
  fill: #3b82f6;
}
.basemap-poi-label--park {
  fill: #4b7c50;
}
.basemap-poi-label--transit {
  fill: #2563eb;
}
.basemap-poi-label--gate {
  fill: #0f766e;
}

.building-micro-label {
  fill: #64748b;
  font-size: 8.2px;
  font-weight: 500;
  opacity: 0.88;
  pointer-events: none;
  paint-order: stroke;
  stroke: #ffffff;
  stroke-width: 2.2px;
}

.road-name-label {
  fill: #64748b;
  font-size: 9.5px;
  font-weight: 500;
  pointer-events: none;
  paint-order: stroke;
  stroke: #ffffff;
  stroke-width: 2.8px;
}

.grid-label {
  fill: #64748b;
  font-size: 9px;
  pointer-events: none;
}

.north-label {
  fill: #0f172a;
  font-size: 9px;
  font-weight: 700;
  text-anchor: middle;
}

.scale-label {
  fill: #0f172a;
  font-size: 10px;
  font-weight: 600;
  text-anchor: start;
}

.scale-label--end {
  text-anchor: end;
}

.bubble-ratio-num {
  font-weight: 700;
  pointer-events: none;
}

.station-label text.station-label--real {
  font-weight: 600;
  fill: #334155;
  paint-order: stroke;
  stroke: #ffffff;
  stroke-width: 3px;
  pointer-events: none;
}

.station-label--quiet {
  opacity: 0;
  pointer-events: none;
  transition: opacity 140ms ease;
}

.station:hover .station-label--quiet,
.station:focus-visible .station-label--quiet {
  opacity: 1;
}

.stop-badge-text {
  fill: #ffffff;
  font-weight: 700;
  pointer-events: none;
}

.truck text {
  pointer-events: none;
  text-anchor: middle;
}

.truck-pill-text {
  font-size: 10px;
  font-weight: 600;
  fill: #0f172a;
}

.station,
.truck {
  cursor: pointer;
}

/* 悬浮工具条 */
.hud-top-left {
  position: absolute;
  top: 76px;
  left: 16px;
  z-index: 20;
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
}

.campus-map:not(.campus-map--immersive) .hud-top-left {
  top: 12px;
  left: 12px;
}

.hud-pill-group {
  display: inline-flex;
  align-items: center;
  gap: 3px;
  padding: 4px;
  border: 1px solid rgb(226 232 240 / 90%);
  border-radius: 12px;
  background: rgb(255 255 255 / 92%);
  backdrop-filter: blur(12px);
  box-shadow: 0 2px 10px rgb(15 23 42 / 7%);
}

.flow-pill-btn {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  height: 26px;
  padding: 0 9px;
  border: 1px solid transparent;
  border-radius: 8px;
  background: transparent;
  color: #64748b;
  font: inherit;
  font-size: 11.5px;
  font-weight: 600;
  cursor: pointer;
}

.flow-pill-btn.is-active {
  background: #f8fafc;
  border-color: #cbd5e1;
  color: #0f172a;
}

.swatch {
  width: 8px;
  height: 8px;
  border-radius: 9999px;
}
.swatch--walk {
  background: #64748b;
}
.swatch--bike {
  background: #2563eb;
}
.swatch--dispatch {
  background: #ea580c;
}

.zoom-readout {
  min-width: 38px;
  text-align: center;
  font-size: 11px;
  font-weight: 600;
  color: #475569;
}

.icon-btn {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 28px;
  height: 28px;
  padding: 0;
  border: 1px solid transparent;
  border-radius: 8px;
  background: transparent;
  color: #475569;
  cursor: pointer;
}

.icon-btn:hover:not(:disabled) {
  background: #f1f5f9;
  color: #0f172a;
}

.icon-btn.is-active {
  background: #0f172a;
  color: #ffffff;
}

.icon-btn:disabled {
  opacity: 0.35;
  cursor: not-allowed;
}

.tool-icon {
  width: 14px;
  height: 14px;
}

.layer-popover {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  padding: 4px;
  border: 1px solid rgb(226 232 240 / 90%);
  border-radius: 10px;
  background: rgb(255 255 255 / 95%);
  box-shadow: 0 4px 16px rgb(15 23 42 / 10%);
}

.map-tool-btn {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  height: 26px;
  padding: 0 8px;
  border: 1px solid #cbd5e1;
  border-radius: 7px;
  background: #ffffff;
  color: #475569;
  font: inherit;
  font-size: 11.5px;
  font-weight: 500;
  cursor: pointer;
}

.map-tool-btn.is-active {
  background: #0f172a;
  border-color: #0f172a;
  color: #ffffff;
}

/* 左下角图例 */
.hud-legend {
  position: absolute;
  left: 16px;
  bottom: 84px;
  z-index: 20;
  display: inline-flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 10px;
  padding: 6px 12px;
  border: 1px solid rgb(226 232 240 / 90%);
  border-radius: 10px;
  background: rgb(255 255 255 / 92%);
  backdrop-filter: blur(12px);
  box-shadow: 0 2px 10px rgb(15 23 42 / 7%);
  font-size: 11.5px;
  color: #334155;
}

.campus-map:not(.campus-map--immersive) .hud-legend {
  left: 12px;
  bottom: 12px;
}

.legend-item {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  white-space: nowrap;
}

.legend-sep {
  width: 1px;
  height: 12px;
  background: #cbd5e1;
}

.dot {
  width: 9px;
  height: 9px;
  border-radius: 9999px;
  border: 1.5px solid transparent;
}
.dot--shortage {
  background: #fef2f2;
  border-color: #dc2626;
}
.dot--surplus {
  background: #f0fdf4;
  border-color: #16a34a;
}
.dot--dropoff {
  background: #f0f9ff;
  border-color: #0284c7;
}

.line {
  width: 14px;
  height: 3px;
  border-radius: 9999px;
}
.line--walk {
  background: repeating-linear-gradient(90deg, #64748b 0 4px, transparent 4px 7px);
}
.line--bike {
  background: #2563eb;
}
.line--dispatch {
  background: #ea580c;
}

@media (max-width: 1080px) {
  .campus-map--immersive .map-canvas-frame.with-right-panel {
    padding-right: 0;
  }
  .hud-top-left {
    top: 12px;
    left: 12px;
  }
  .hud-legend {
    bottom: 12px;
  }
}
</style>
