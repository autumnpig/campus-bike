<script setup lang="ts">
/**
 * 纯离线 SVG 校园地图（真实南信大浦口校区极简高清底图 + 兼容 schematic 模式）。
 *
 * - real-campus 模式：完全移除全站蜘蛛网虚线，保留 OpenStreetMap 真实道路、水系、
 *   龙王山绿地、运动场与 230 栋真实建筑；仅在有激活调度路径时动态渲染平滑圆角路径
 *   （3px，按车辆区分翡翠绿/琥珀橙/湖水蓝，带柔和流动动效）。
 * - 站点全部采用精致圆形气泡节点（浅色填充 + 1.5px 语义描边 + 居中 现存/容量 + 缺车柔和脉冲），
 *   调度车采用紧凑圆角胶囊标签（小货车 SVG + #01 · 载货/容量）。
 * - 图例与图层开关收拢至右下角极简浮窗按钮，绝不拥挤底部悬浮栏。
 */
import {
  computed,
  nextTick,
  onBeforeUnmount,
  onMounted,
  ref,
  watch,
} from "vue";
import {
  Building2,
  Grid2x2,
  Layers,
  Minus,
  Plus,
  RotateCcw,
} from "lucide-vue-next";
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
  type RealMapBuilding,
} from "../data/nuistRealMap";
import {
  expandRealCampusRoute,
  expandRealCampusStudentFlow,
  pointOnRealRouteAtDistance,
  sampleArrowsAlongPolyline,
  type ExpandedRealRoute,
} from "../utils/realRouteGeometry";
import {
  buildCampusBaseLayer,
  resolveBuildingFootprint,
  type BuildingFootprint,
} from "../utils/campusBaseLayer";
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
import {
  buildRoundedPolylinePath,
  computeCtmScale,
  computeDockedTruckOffset,
  computeSafeLabelPoint,
  deriveDefaultStudentFlows,
  LABEL_MIN_STATION_CLEARANCE_PX,
  laneScreenOffsetPx,
  laneScreenWidthPx,
  MAP_SEMANTIC_COLORS,
  mergeStudentFlowsBySegment,
  offsetPolylineByScreenPx,
  parseStationNumericId,
  resolveZoomTier,
  screenToUser,
  STATION_SCREEN_RADIUS_PX,
  TRUCK_DOCK_OFFSET_PX,
  type InventoryDeltaItem,
  type StudentFlowItem,
  type ZoomTier,
} from "../utils/mapFlowLayers";

const props = withDefaults(
  defineProps<{
    map: CampusMap | null;
    stations: StationInventoryItem[];
    trucks: TruckItem[];
    selectedStationId?: string | null;
    selectedTripRoute?: TripRoute | null;
    /** 当前所有在途调度车的激活路线（1~3 条），real-campus 模式下同步贴路展示。 */
    activeTripRoutes?: TripRoute[];
    /** 左侧任务池点击聚焦的站点 ID，触发平滑居中高亮。 */
    focusStationId?: string | null;
    focusNonce?: number;
    simAt?: string | null;
    paused?: boolean;
    reducedMotion?: boolean;
    /** 选中路线快照对应的仿真时刻；用于按仿真时间插值。 */
    routeCapturedAt?: string | null;
    /** 车辆仿真速度（米/仿真秒），由调用方按配置传入。 */
    truckSpeedMps?: number;
    layoutMode?: "schematic" | "real-campus";
    immersive?: boolean;
    /** 左侧任务面板是否收起，用于自动微调安全居中视野。 */
    leftPanelCollapsed?: boolean;
    /** 学生步行/骑行流动列表；未传时在 real-campus 下按站点状态与仿真时段自动推导。 */
    studentFlows?: StudentFlowItem[];
    /** 站点库存变化浮标（学生借/还、调度装/卸）。 */
    inventoryDeltas?: InventoryDeltaItem[];
    /** 需高亮的站点数字编号列表（如首屏早八引导同时高亮缺车宿舍/供车宿舍/教学楼）。 */
    highlightedStationIds?: number[];
    /** 当前仿真时间标签（如 "07:30"），用于自动推导早高峰/下课潮汐。 */
    simTimeLabel?: string;
  }>(),
  {
    selectedStationId: null,
    selectedTripRoute: null,
    activeTripRoutes: () => [],
    focusStationId: null,
    focusNonce: 0,
    simAt: null,
    paused: false,
    reducedMotion: false,
    routeCapturedAt: null,
    truckSpeedMps: 0,
    layoutMode: "schematic",
    immersive: false,
    leftPanelCollapsed: false,
    studentFlows: undefined,
    inventoryDeltas: () => [],
    highlightedStationIds: () => [],
    simTimeLabel: "",
  },
);

const emit = defineEmits<{
  "select-station": [stationId: string];
  "select-truck": [truckId: string];
}>();

type StationSemantics = "SHORTAGE" | "NORMAL" | "BACKLOG";

const isRealCampus = computed(
  () =>
    props.layoutMode === "real-campus" &&
    props.map?.scenarioVersion === "nuist-pukou-v1",
);

const STATION_RADIUS = computed(() =>
  isRealCampus.value
    ? screenToUser(STATION_SCREEN_RADIUS_PX, ctmScale.value)
    : 32,
);
const STATION_HIT_RADIUS = computed(() =>
  isRealCampus.value
    ? screenToUser(STATION_SCREEN_RADIUS_PX, ctmScale.value)
    : 57,
);
const STATION_KEY_VISUAL_RADIUS = computed(() =>
  isRealCampus.value ? screenToUser(12, ctmScale.value) : 32,
);
const STATION_NORMAL_VISUAL_RADIUS = computed(() =>
  isRealCampus.value ? screenToUser(7.5, ctmScale.value) : 32,
);
const ROUTE_LOADED_WIDTH = computed(() =>
  isRealCampus.value
    ? screenToUser(
        laneScreenWidthPx("DISPATCH", zoomTier.value),
        ctmScale.value,
      )
    : 4,
);
const ROUTE_EMPTY_WIDTH = computed(() =>
  isRealCampus.value
    ? screenToUser(
        laneScreenWidthPx("DISPATCH", zoomTier.value),
        ctmScale.value,
      )
    : 2.5,
);
const ROAD_MAIN_WIDTH = 4;
const ROAD_BRANCH_WIDTH = 2;

const MIN_ZOOM = 1;
const MAX_ZOOM = 2.8;
const ZOOM_STEP = 0.25;
const WHEEL_ZOOM_SENSITIVITY = Math.log(1 + ZOOM_STEP) / 100;
const WHEEL_DELTA_CLAMP = 240;
const WHEEL_LINE_PX = 16;
const WHEEL_PAGE_PX = 240;
const ZOOM_EDGE_EPSILON = 0.0005;

/* ---------------------------- 图层与视图控制 ---------------------------- */

const svgRef = ref<SVGSVGElement | null>(null);
const svgRectSize = ref({ width: 0, height: 0 });
const ctmEpoch = ref(0);
let resizeObserver: ResizeObserver | null = null;
let rafSyncId: number | null = null;

/** 地图浮层（任务池、车队条、缩放栏、图例等）与地图画布之间的最小安全间距。 */
const MAP_OVERLAY_GAP_PX = 4;
/** 浮层避让后地图画布至少保留的宽高比例，避免极端尺寸下画布被完全挤占。 */
const MAP_OVERLAY_MIN_VISIBLE_RATIO = 0.5;
interface MapOverlayInsets {
  top: number;
  right: number;
  bottom: number;
  left: number;
}
const overlayInsets = ref<MapOverlayInsets>({
  top: 0,
  right: 0,
  bottom: 0,
  left: 0,
});
let overlayResizeObserver: ResizeObserver | null = null;
let overlayFrameId: number | null = null;

const showStandardLayer = ref(true);
const showBuildings = ref(true);
const showGrid = ref(false);
const showWalkLayer = ref(true);
const showBikeLayer = ref(true);
const showDispatchLayer = ref(true);
const layerMenuOpen = ref(false);
const focusedTruckId = ref<string | null>(null);
const focusedRouteTripId = ref<string | null>(null);
const zoom = ref(1);
const panX = ref(0);
const panY = ref(0);
const dragging = ref(false);
let dragOrigin = { clientX: 0, clientY: 0, panX: 0, panY: 0 };

const zoomPercent = computed(() => `${Math.round(zoom.value * 100)}%`);
const zoomTier = computed<ZoomTier>(() => resolveZoomTier(zoom.value));
const effectiveShowWalk = computed(
  () => showWalkLayer.value && zoomTier.value !== "overview",
);

const ctmScale = computed(() => {
  void ctmEpoch.value;
  const svg = svgRef.value;
  let rectWidth = svgRectSize.value.width;
  let rectHeight = svgRectSize.value.height;
  let screenCtmA: number | null = null;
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
      // jsdom 环境未实现 getScreenCTM 时安全回退
    }
  }
  return computeCtmScale(
    usesCompensatedBase.value && compensatedBaseViewBox.value
      ? {
          zoom: 1,
          viewWidth: compensatedBaseViewBox.value.width,
          viewHeight: compensatedBaseViewBox.value.height,
          rectWidth,
          rectHeight,
          screenCtmA,
        }
      : {
          zoom: zoom.value,
          viewWidth: viewWidth.value,
          viewHeight: viewHeight.value,
          rectWidth,
          rectHeight,
          screenCtmA,
        },
  );
});

function px(screenPx: number): number {
  return screenToUser(screenPx, ctmScale.value);
}

function syncSvgRect() {
  const svg = svgRef.value;
  if (!svg) return;
  const rect = svg.getBoundingClientRect?.();
  if (rect && rect.width > 0 && rect.height > 0) {
    if (
      Math.abs(svgRectSize.value.width - rect.width) > 0.5 ||
      Math.abs(svgRectSize.value.height - rect.height) > 0.5
    ) {
      svgRectSize.value = { width: rect.width, height: rect.height };
    }
  }
  ctmEpoch.value += 1;
}

function scheduleSvgRectSync() {
  syncSvgRect();
  if (typeof requestAnimationFrame !== "undefined") {
    if (rafSyncId !== null) {
      cancelAnimationFrame(rafSyncId);
    }
    rafSyncId = requestAnimationFrame(() => {
      rafSyncId = null;
      syncSvgRect();
    });
  }
}

function collectMapOverlays(): Element[] {
  const svg = svgRef.value;
  if (!svg) return [];
  const root = svg.closest(".hud-canvas") ?? document;
  return Array.from(root.querySelectorAll("[data-map-overlay]"));
}

function writeOverlayInsetVars(insets: MapOverlayInsets) {
  const frame = svgRef.value?.parentElement;
  if (!frame) return;
  frame.style.setProperty("--map-overlay-inset-top", `${insets.top}px`);
  frame.style.setProperty("--map-overlay-inset-right", `${insets.right}px`);
  frame.style.setProperty("--map-overlay-inset-bottom", `${insets.bottom}px`);
  frame.style.setProperty("--map-overlay-inset-left", `${insets.left}px`);
}

/**
 * 按实际浮层的屏幕矩形计算地图画布的避让内边距，并写入 CSS 变量。
 * 画布框（含设计留白）记为 base；浮层压在画布上时，向距离浮层最近的边退让，
 * 使 SVG 的命中区域永远不落在浮层下方，与窗口尺寸/字号/换行无关。
 */
function measureMapOverlayInsets() {
  const svg = svgRef.value;
  if (!svg || !props.immersive || !isRealCampus.value) return;
  const svgRect = svg.getBoundingClientRect?.();
  if (!svgRect || svgRect.width <= 0 || svgRect.height <= 0) return;
  const current = overlayInsets.value;
  const base = {
    left: svgRect.left - current.left,
    top: svgRect.top - current.top,
    right: svgRect.right + current.right,
    bottom: svgRect.bottom + current.bottom,
  };
  const baseWidth = base.right - base.left;
  const baseHeight = base.bottom - base.top;
  if (baseWidth <= 0 || baseHeight <= 0) return;

  const next: MapOverlayInsets = { top: 0, right: 0, bottom: 0, left: 0 };
  for (const el of collectMapOverlays()) {
    const style = getComputedStyle(el);
    if (style.display === "none" || style.visibility === "hidden") continue;
    const rect = el.getBoundingClientRect();
    if (rect.width < 1 || rect.height < 1) continue;
    if (
      rect.right <= base.left ||
      rect.left >= base.right ||
      rect.bottom <= base.top ||
      rect.top >= base.bottom
    ) {
      continue;
    }
    const candidates: MapOverlayInsets = {
      top: rect.bottom + MAP_OVERLAY_GAP_PX - base.top,
      right: base.right - rect.left + MAP_OVERLAY_GAP_PX,
      bottom: base.bottom - rect.top + MAP_OVERLAY_GAP_PX,
      left: rect.right + MAP_OVERLAY_GAP_PX - base.left,
    };
    const side = (Object.keys(candidates) as (keyof MapOverlayInsets)[]).reduce(
      (best, key) => (candidates[key] < candidates[best] ? key : best),
    );
    if (candidates[side] > next[side]) {
      next[side] = candidates[side];
    }
  }

  const maxInsetSum = (axisSize: number) =>
    axisSize * (1 - MAP_OVERLAY_MIN_VISIBLE_RATIO);
  const scaleAxis = (start: number, end: number, axisSize: number) => {
    const sum = start + end;
    const max = maxInsetSum(axisSize);
    if (sum <= max || sum <= 0) return 1;
    return max / sum;
  };
  const verticalScale = scaleAxis(next.top, next.bottom, baseHeight);
  next.top *= verticalScale;
  next.bottom *= verticalScale;
  const horizontalScale = scaleAxis(next.left, next.right, baseWidth);
  next.left *= horizontalScale;
  next.right *= horizontalScale;

  const round = (value: number) => Math.round(value * 2) / 2;
  const rounded: MapOverlayInsets = {
    top: round(next.top),
    right: round(next.right),
    bottom: round(next.bottom),
    left: round(next.left),
  };
  const changed =
    rounded.top !== current.top ||
    rounded.right !== current.right ||
    rounded.bottom !== current.bottom ||
    rounded.left !== current.left;
  if (changed) {
    overlayInsets.value = rounded;
    writeOverlayInsetVars(rounded);
    scheduleSvgRectSync();
  }
}

function scheduleOverlayMeasure() {
  if (typeof requestAnimationFrame === "undefined") {
    measureMapOverlayInsets();
    return;
  }
  if (overlayFrameId !== null) return;
  overlayFrameId = requestAnimationFrame(() => {
    overlayFrameId = null;
    measureMapOverlayInsets();
  });
}

function observeMapOverlays() {
  overlayResizeObserver?.disconnect();
  overlayResizeObserver = null;
  const svg = svgRef.value;
  if (!svg || typeof ResizeObserver === "undefined") return;
  const overlays = collectMapOverlays();
  if (overlays.length === 0) return;
  const observer = new ResizeObserver(() => scheduleOverlayMeasure());
  for (const el of overlays) observer.observe(el);
  const stage = svg.closest(".map-stage");
  if (stage) observer.observe(stage);
  overlayResizeObserver = observer;
}

watch(
  svgRef,
  (el) => {
    resizeObserver?.disconnect();
    resizeObserver = null;
    if (!el) {
      return;
    }
    scheduleSvgRectSync();
    if (typeof ResizeObserver !== "undefined") {
      resizeObserver = new ResizeObserver((entries) => {
        const entry = entries[0];
        if (!entry) return;
        const { width, height } = entry.contentRect;
        if (width > 0 && height > 0) {
          svgRectSize.value = { width, height };
          ctmEpoch.value += 1;
        }
      });
      resizeObserver.observe(el);
    }
  },
  { immediate: true, flush: "post" },
);

watch(
  () => [
    props.map?.scenarioVersion ?? null,
    props.immersive,
    props.leftPanelCollapsed,
    props.trucks.length,
    props.stations.length,
  ],
  async () => {
    scheduleSvgRectSync();
    await nextTick();
    observeMapOverlays();
    measureMapOverlayInsets();
  },
  { flush: "post" },
);

onMounted(() => {
  scheduleSvgRectSync();
  observeMapOverlays();
  measureMapOverlayInsets();
});

onBeforeUnmount(() => {
  if (rafSyncId !== null && typeof cancelAnimationFrame !== "undefined") {
    cancelAnimationFrame(rafSyncId);
    rafSyncId = null;
  }
  if (overlayFrameId !== null && typeof cancelAnimationFrame !== "undefined") {
    cancelAnimationFrame(overlayFrameId);
    overlayFrameId = null;
  }
  resizeObserver?.disconnect();
  resizeObserver = null;
  overlayResizeObserver?.disconnect();
  overlayResizeObserver = null;
});

/**
 * 极简悬浮 HUD 下右侧抽屉默认隐藏，仅左侧有 300px 任务池（可折叠），
 * 故为 real-campus 沉浸视野设置非对称安全边距，让 24 站点占满 ≥75% 视野且无遮挡。
 */
const viewOriginX = computed(() => {
  if (!isRealCampus.value || !props.immersive) {
    return 0;
  }
  return -70;
});
const viewOriginY = computed(() =>
  isRealCampus.value && props.immersive ? -78 : 0,
);
const viewWidth = computed(() => {
  if (!isRealCampus.value) {
    return projection.value.viewWidth;
  }
  if (!props.immersive) {
    return NUIST_REAL_WIDTH;
  }
  return NUIST_REAL_WIDTH + 140;
});
const viewHeight = computed(() =>
  isRealCampus.value
    ? props.immersive
      ? NUIST_REAL_HEIGHT + 168
      : NUIST_REAL_HEIGHT
    : projection.value.viewHeight,
);

interface MapViewBoxRect {
  x: number;
  y: number;
  width: number;
  height: number;
}

/**
 * 100% 视角补偿：浮层避让会缩小 SVG 元素框，但不应改变地图本身的取景比例与位置。
 * 以「含设计留白的画布框」为基准计算等比缩放与偏移，再把当前（避让后）的 SVG 框
 * 映射回同一套屏幕坐标，保证 100% 时地图像素与未避让前一致。
 */
const compensatedBaseViewBox = computed<MapViewBoxRect | null>(() => {
  if (!isRealCampus.value || !props.immersive) return null;
  const visibleWidth = svgRectSize.value.width;
  const visibleHeight = svgRectSize.value.height;
  const { top, right, bottom, left } = overlayInsets.value;
  if (
    visibleWidth <= 0 ||
    visibleHeight <= 0 ||
    top + right + bottom + left <= 0
  ) {
    return null;
  }
  const baseWidth = viewWidth.value;
  const baseHeight = viewHeight.value;
  const frameWidth = visibleWidth + left + right;
  const frameHeight = visibleHeight + top + bottom;
  const scale = Math.min(frameWidth / baseWidth, frameHeight / baseHeight);
  if (!Number.isFinite(scale) || scale <= 0) return null;
  const offsetX = (frameWidth - baseWidth * scale) / 2;
  const offsetY = (frameHeight - baseHeight * scale) / 2;
  return {
    x: viewOriginX.value + (left - offsetX) / scale,
    y: viewOriginY.value + (top - offsetY) / scale,
    width: visibleWidth / scale,
    height: visibleHeight / scale,
  };
});

const usesCompensatedBase = computed(
  () =>
    compensatedBaseViewBox.value !== null &&
    zoom.value <= 1 &&
    panX.value === 0 &&
    panY.value === 0,
);

function formatViewBox(box: MapViewBoxRect): string {
  const round = (value: number) => Math.round(value * 10) / 10;
  return `${round(box.x)} ${round(box.y)} ${round(box.width)} ${round(box.height)}`;
}

function clampPan(nextX: number, nextY: number, currentZoom: number) {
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

function normalizeZoom(nextZoom: number): number {
  const clamped = Math.min(MAX_ZOOM, Math.max(MIN_ZOOM, nextZoom));
  if (clamped - MIN_ZOOM <= ZOOM_EDGE_EPSILON) {
    return MIN_ZOOM;
  }
  if (MAX_ZOOM - clamped <= ZOOM_EDGE_EPSILON) {
    return MAX_ZOOM;
  }
  return Math.round(clamped * 10000) / 10000;
}

function setZoom(nextZoom: number) {
  const clamped = normalizeZoom(nextZoom);
  zoom.value = clamped;
  if (clamped <= MIN_ZOOM) {
    panX.value = 0;
    panY.value = 0;
  } else {
    const clampedPan = clampPan(panX.value, panY.value, clamped);
    panX.value = clampedPan.x;
    panY.value = clampedPan.y;
  }
}

function normalizeWheelDeltaY(event: WheelEvent): number {
  if (!Number.isFinite(event.deltaY) || event.deltaY === 0) {
    return 0;
  }
  if (event.deltaMode === 1) {
    return event.deltaY * WHEEL_LINE_PX;
  }
  if (event.deltaMode === 2) {
    return event.deltaY * WHEEL_PAGE_PX;
  }
  return event.deltaY;
}

function onMapWheel(event: WheelEvent) {
  if (!event.metaKey || event.ctrlKey) {
    return;
  }
  const pixelDelta = normalizeWheelDeltaY(event);
  if (pixelDelta === 0) {
    return;
  }
  event.preventDefault();

  const before = zoom.value;
  const oldPanX = panX.value;
  const oldPanY = panY.value;
  const compensatedBefore =
    before <= 1 && oldPanX === 0 && oldPanY === 0
      ? compensatedBaseViewBox.value
      : null;
  const clampedDelta = Math.max(
    -WHEEL_DELTA_CLAMP,
    Math.min(WHEEL_DELTA_CLAMP, pixelDelta),
  );
  const after = normalizeZoom(
    before * Math.exp(-clampedDelta * WHEEL_ZOOM_SENSITIVITY),
  );

  if (after === before) {
    return;
  }

  zoom.value = after;
  if (after <= MIN_ZOOM) {
    panX.value = 0;
    panY.value = 0;
  } else {
    const svg = event.currentTarget as SVGSVGElement | null;
    const rect = svg?.getBoundingClientRect();
    const oldVbW = viewWidth.value / before;
    const oldVbH = viewHeight.value / before;
    const newVbW = viewWidth.value / after;
    const newVbH = viewHeight.value / after;

    if (compensatedBefore && rect && rect.width > 0 && rect.height > 0) {
      // 100% 视角经过屏幕取景补偿，需按补偿后的实际渲染框换算光标下的地图坐标。
      const oldScale = Math.min(
        rect.width / compensatedBefore.width,
        rect.height / compensatedBefore.height,
      );
      const oldRenderedW = compensatedBefore.width * oldScale;
      const oldRenderedH = compensatedBefore.height * oldScale;
      const oldOffsetX = (rect.width - oldRenderedW) / 2;
      const oldOffsetY = (rect.height - oldRenderedH) / 2;
      const worldX =
        compensatedBefore.x +
        (event.clientX - rect.left - oldOffsetX) / oldScale;
      const worldY =
        compensatedBefore.y +
        (event.clientY - rect.top - oldOffsetY) / oldScale;
      const newScale = Math.min(rect.width / newVbW, rect.height / newVbH);
      const newRenderedW = newVbW * newScale;
      const newRenderedH = newVbH * newScale;
      const newOffsetX = (rect.width - newRenderedW) / 2;
      const newOffsetY = (rect.height - newRenderedH) / 2;
      const nextX =
        worldX - (event.clientX - rect.left - newOffsetX) / newScale;
      const nextY = worldY - (event.clientY - rect.top - newOffsetY) / newScale;
      const defaultX = viewOriginX.value + (viewWidth.value - newVbW) / 2;
      const defaultY = viewOriginY.value + (viewHeight.value - newVbH) / 2;
      const clampedPan = clampPan(nextX - defaultX, nextY - defaultY, after);
      panX.value = clampedPan.x;
      panY.value = clampedPan.y;
    } else if (rect && rect.width > 0 && rect.height > 0) {
      const scale = Math.min(rect.width / oldVbW, rect.height / oldVbH);
      const renderedW = oldVbW * scale;
      const renderedH = oldVbH * scale;
      if (renderedW > 0 && renderedH > 0) {
        const offsetX = (rect.width - renderedW) / 2;
        const offsetY = (rect.height - renderedH) / 2;
        const u = (event.clientX - rect.left - offsetX) / renderedW;
        const v = (event.clientY - rect.top - offsetY) / renderedH;
        const clampedPan = clampPan(
          oldPanX + (u - 0.5) * (oldVbW - newVbW),
          oldPanY + (v - 0.5) * (oldVbH - newVbH),
          after,
        );
        panX.value = clampedPan.x;
        panY.value = clampedPan.y;
      } else {
        const clampedPan = clampPan(oldPanX, oldPanY, after);
        panX.value = clampedPan.x;
        panY.value = clampedPan.y;
      }
    } else {
      const clampedPan = clampPan(oldPanX, oldPanY, after);
      panX.value = clampedPan.x;
      panY.value = clampedPan.y;
    }
  }

  if (dragging.value) {
    dragOrigin = {
      clientX: event.clientX,
      clientY: event.clientY,
      panX: panX.value,
      panY: panY.value,
    };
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

function centerOnPoint(targetX: number, targetY: number) {
  if (!isRealCampus.value) {
    return;
  }
  const nextZoom = Math.max(zoom.value, 1.25);
  zoom.value = nextZoom;
  const defaultCenterX = viewOriginX.value + viewWidth.value / 2;
  const defaultCenterY = viewOriginY.value + viewHeight.value / 2;
  const clamped = clampPan(
    targetX - defaultCenterX,
    targetY - defaultCenterY,
    nextZoom,
  );
  panX.value = clamped.x;
  panY.value = clamped.y;
}

function onPointerDown(event: PointerEvent) {
  if (zoom.value <= 1) {
    return;
  }
  const target = event.target as Element | null;
  if (target?.closest("g.station, g.truck")) {
    return;
  }
  dragging.value = true;
  dragOrigin = {
    clientX: event.clientX,
    clientY: event.clientY,
    panX: panX.value,
    panY: panY.value,
  };
  const currentEl = event.currentTarget as Element | null;
  if (currentEl?.isConnected) {
    try {
      currentEl.setPointerCapture?.(event.pointerId);
    } catch {
      // 忽略非活动合成指针事件抛出的捕获异常
    }
  }
}

function onPointerMove(event: PointerEvent) {
  if (!dragging.value) {
    return;
  }
  const svg = event.currentTarget as SVGSVGElement | null;
  const rect = svg?.getBoundingClientRect();
  if (!rect || rect.width <= 0 || rect.height <= 0) {
    return;
  }
  const vbW = viewWidth.value / zoom.value;
  const vbH = viewHeight.value / zoom.value;
  const uniformScale = Math.min(rect.width / vbW, rect.height / vbH);
  const unitPerPx =
    uniformScale > 0
      ? 1 / uniformScale
      : Math.max(vbW / rect.width, vbH / rect.height);
  const next = clampPan(
    dragOrigin.panX - (event.clientX - dragOrigin.clientX) * unitPerPx,
    dragOrigin.panY - (event.clientY - dragOrigin.clientY) * unitPerPx,
    zoom.value,
  );
  panX.value = next.x;
  panY.value = next.y;
}

function onPointerUp(event: PointerEvent) {
  if (!dragging.value) {
    return;
  }
  dragging.value = false;
  const currentEl = event.currentTarget as Element | null;
  if (currentEl?.hasPointerCapture?.(event.pointerId)) {
    try {
      currentEl.releasePointerCapture?.(event.pointerId);
    } catch {
      // 忽略已失效指针的释放异常
    }
  }
}

/* ----------------------------- 语义色与标签 ----------------------------- */

const AREA_FILL: Readonly<Record<string, string>> = {
  WEST: "#F6F7F4",
  CENTRAL: "#FAFBF9",
  EAST: "#F3F6F3",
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

const schematicColor: Readonly<Record<StationSemantics, string>> = {
  SHORTAGE: "#B42318",
  NORMAL: "#166534",
  BACKLOG: "#92400E",
};

const bubblePalette: Readonly<
  Record<
    StationSemantics,
    { stroke: string; fill: string; text: string; pulse: string }
  >
> = {
  NORMAL: {
    stroke: MAP_SEMANTIC_COLORS.dropoff,
    fill: "#F0F9FF",
    text: "#0369A1",
    pulse: MAP_SEMANTIC_COLORS.dropoff,
  },
  BACKLOG: {
    stroke: MAP_SEMANTIC_COLORS.surplus,
    fill: "#F0FDF4",
    text: "#166534",
    pulse: MAP_SEMANTIC_COLORS.surplus,
  },
  SHORTAGE: {
    stroke: MAP_SEMANTIC_COLORS.shortage,
    fill: "#FEF2F2",
    text: "#991B1B",
    pulse: MAP_SEMANTIC_COLORS.shortage,
  },
};

/** 调度运输车暖色系（暖橙 / 琥珀 / 珊瑚红），严禁蓝/灰以免与骑行/步行混淆。 */
const TRUCK_COLORS: readonly string[] = MAP_SEMANTIC_COLORS.dispatchPalette;

const REAL_BUILDING_STYLE: Readonly<
  Record<
    RealMapBuilding["kind"],
    { fill: string; stroke: string; opacity?: number }
  >
> = {
  dorm: { fill: "#E7EBF2", stroke: "#CED6E2" },
  academic: { fill: "#DCE4EF", stroke: "#BDC9DB" },
  civic: { fill: "#ECE7DD", stroke: "#D5CCB9" },
  other: { fill: "#E9EDF2", stroke: "#D3DBE4" },
  outside: { fill: "#EEF1F5", stroke: "#DCE2E9", opacity: 0.65 },
};

function colorForTruck(truck: TruckItem, index: number): string {
  if (truck.state === "BLOCKED") {
    return "#86198F";
  }
  const match = /(\d+)$/.exec(truck.code);
  const slot = match ? Math.max(0, Number(match[1]) - 1) : index;
  return TRUCK_COLORS[slot % TRUCK_COLORS.length];
}

function shortTruckLabel(truck: TruckItem, index: number): string {
  const match = /(\d+)$/.exec(truck.code);
  const num = match
    ? match[1].padStart(2, "0")
    : String(index + 1).padStart(2, "0");
  return `#${num}`;
}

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

function projectMapNode(node: MapNode): { x: number; y: number } {
  if (isRealCampus.value) {
    const mapped = NUIST_REAL_NODE_COORDS[node.id];
    if (mapped) {
      return mapped;
    }
  }
  return projection.value.project(node);
}

const activeViewBox = computed(() => {
  const baseBox = isRealCampus.value
    ? props.immersive
      ? usesCompensatedBase.value && compensatedBaseViewBox.value
        ? formatViewBox(compensatedBaseViewBox.value)
        : `${viewOriginX.value} ${viewOriginY.value} ${viewWidth.value} ${viewHeight.value}`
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

const baseLayer = computed(() =>
  props.map
    ? buildCampusBaseLayer(
        projection.value,
        nodesById.value,
        props.map.scenarioVersion,
      )
    : null,
);

const realScaleBarLength = computed(() =>
  Math.round(200 / NUIST_METERS_PER_UNIT),
);

const realGridLines = computed(() => {
  const stepUnits = Math.round(200 / NUIST_METERS_PER_UNIT);
  const lines: {
    key: string;
    x1: number;
    y1: number;
    x2: number;
    y2: number;
    label?: string;
    labelX?: number;
    labelY?: number;
  }[] = [];
  for (
    let x = stepUnits, m = 200;
    x < NUIST_REAL_WIDTH;
    x += stepUnits, m += 200
  ) {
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
  for (
    let y = stepUnits, m = 200;
    y < NUIST_REAL_HEIGHT;
    y += stepUnits, m += 200
  ) {
    lines.push({
      key: `ry-${m}`,
      x1: 0,
      y1: y,
      x2: NUIST_REAL_WIDTH,
      y2: y,
    });
  }
  return lines;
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
  return { x: rect.x + rect.width / 2, y: rect.y + 22 };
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
      fill: AREA_FILL[area.code] ?? "#F7F8F6",
      ...rect,
      labelX: label.x,
      labelY: label.y,
    };
  });
});

/* ---------------------------- 道路（仅 schematic 模式） ---------------------------- */

interface RoadView {
  key: string;
  roadType: MapEdge["roadType"];
  x1: number;
  y1: number;
  x2: number;
  y2: number;
  width: number;
  casingWidth: number;
  innerWidth: number;
  color: string;
  innerColor: string;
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
    const start = projectMapNode(from);
    const end = projectMapNode(to);
    const isMain = edge.roadType === "MAIN";
    views.push({
      key,
      roadType: edge.roadType,
      x1: start.x,
      y1: start.y,
      x2: end.x,
      y2: end.y,
      width: isMain ? ROAD_MAIN_WIDTH : ROAD_BRANCH_WIDTH,
      casingWidth: isMain ? 16 : 9,
      innerWidth: isMain ? 12 : 6,
      color: isMain ? "#9EA6B0" : "#C6CCD3",
      innerColor: isMain ? "#FFFDF7" : "#FFFFFF",
    });
  }
  return views;
});

interface JunctionView {
  id: string;
  x: number;
  y: number;
}

const junctionViews = computed<JunctionView[]>(() => {
  if (!props.map) {
    return [];
  }
  return props.map.nodes
    .filter((node) => node.type === "JUNCTION")
    .map((node) => {
      const point = projectMapNode(node);
      return { id: node.id, x: point.x, y: point.y };
    });
});

interface DepotView {
  id: string;
  x: number;
  y: number;
}

const depotViews = computed<DepotView[]>(() => {
  if (!props.map) {
    return [];
  }
  return props.map.nodes
    .filter((node) => node.type === "DEPOT")
    .map((node) => {
      const point = projectMapNode(node);
      return { id: node.id, x: point.x, y: point.y };
    });
});

interface BuildingView {
  id: string;
  name: string;
  x: number;
  y: number;
  width: number;
  height: number;
  kind: BuildingFootprint["kind"];
}

const buildingViews = computed<BuildingView[]>(() => {
  if (!props.map) {
    return [];
  }
  return props.map.buildings.map((building) => {
    const point = projection.value.project(building);
    const name = building.name ?? building.id;
    const footprint = resolveBuildingFootprint(name);
    return {
      id: building.id,
      name,
      x: point.x - footprint.width / 2,
      y: point.y - footprint.height / 2 - 14,
      width: footprint.width,
      height: footprint.height,
      kind: footprint.kind,
    };
  });
});

/* --------------------------------- 站点 ---------------------------------- */

interface StationView {
  id: string;
  nodeId: string;
  numericId: number | null;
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
  bubble: { stroke: string; fill: string; text: string; pulse: string };
  selected: boolean;
  highlighted: boolean;
  isKeyStation: boolean;
  visualRadius: number;
  showLabelByDefault: boolean;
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
  const highlightedSet = new Set(props.highlightedStationIds);
  for (const item of props.stations) {
    const nodeId = refs.get(item.stationId) ?? item.code;
    const node = nodes.get(nodeId);
    if (!node) {
      continue;
    }
    const point = projectMapNode(node);
    const semantics = stationSemantics(item);
    const numericId =
      parseStationNumericId(item.code) ?? parseStationNumericId(item.stationId);
    const selected = props.selectedStationId === item.stationId;
    const highlighted = numericId !== null && highlightedSet.has(numericId);
    const isKeyStation = selected || semantics === "SHORTAGE" || highlighted;
    const visualRadius = isRealCampus.value
      ? isKeyStation
        ? STATION_KEY_VISUAL_RADIUS.value
        : STATION_NORMAL_VISUAL_RADIUS.value
      : STATION_RADIUS.value;
    const showLabelByDefault =
      !isRealCampus.value || isKeyStation || zoomTier.value !== "overview";
    items.push({
      id: item.stationId,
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
      reservedOut: item.reservedOut,
      reservedIn: item.reservedIn,
      gap: item.gap,
      availableSurplus: item.availableSurplus ?? 0,
      semantics,
      color: schematicColor[semantics],
      bubble: bubblePalette[semantics],
      selected,
      highlighted,
      isKeyStation,
      visualRadius,
      showLabelByDefault,
      ariaLabel: stationAriaLabel(item, semantics),
      labelText: isRealCampus.value ? item.name : `${item.code} ${item.onHand}`,
    });
  }

  const placements = layoutLabels(
    items.map((item) => ({
      id: item.id,
      x: item.x,
      y: isRealCampus.value
        ? item.y + item.visualRadius + px(11)
        : item.y - STATION_RADIUS.value - 4,
      width: Math.max(
        30,
        item.labelText.length * (isRealCampus.value ? 9.5 : 7),
      ),
      height: 14,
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

watch(
  () => [props.focusStationId, props.focusNonce] as const,
  ([stationId]) => {
    if (!stationId) {
      return;
    }
    const found = stationViews.value.find((item) => item.id === stationId);
    if (found) {
      centerOnPoint(found.x, found.y);
    }
  },
);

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

const SELECTED_DETAIL_WIDTH = 196;
const SELECTED_DETAIL_HEIGHT = 94;

/** 仅在非沉浸模式下渲染 SVG 内部浮窗；沉浸大屏下由右侧滑出抽屉承接详情。 */
const stationDetail = computed<StationDetail | null>(() => {
  if (props.immersive) {
    return null;
  }
  const station = selectedStation.value;
  if (!station) {
    return null;
  }
  const x = Math.min(
    station.x + 24,
    Math.max(8, viewWidth.value - SELECTED_DETAIL_WIDTH - 8),
  );
  const y = Math.max(8, station.y - SELECTED_DETAIL_HEIGHT - 18);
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

/* ------------------------- 激活调度路径（平滑圆角线） ------------------------- */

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
  tripId: string;
  ownerTruckId: string | null;
  color: string;
  selected: boolean;
  dimmed: boolean;
  emptyPath: string;
  loadedPath: string;
  loadedArrows: RouteArrow[];
  labelPoint: { x: number; y: number; text: string } | null;
  legs: RouteLeg[];
  badges: RouteBadge[];
}

/** 汇总所有需要在地图上展示的激活趟次路线（去重，选中路线置顶）。 */
const routesToRender = computed<TripRoute[]>(() => {
  const list: TripRoute[] = [];
  const seen = new Set<string>();
  const selectedId = props.selectedTripRoute?.tripId ?? null;
  if (isRealCampus.value && props.activeTripRoutes.length > 0) {
    for (const r of props.activeTripRoutes) {
      if (r.tripId !== selectedId && !seen.has(r.tripId)) {
        seen.add(r.tripId);
        list.push(r);
      }
    }
  }
  if (props.selectedTripRoute && !seen.has(props.selectedTripRoute.tripId)) {
    seen.add(props.selectedTripRoute.tripId);
    list.push(props.selectedTripRoute);
  }
  return list;
});

/** 为每条 real-campus 激活路线预展开真实校园道路折线，同时供路线渲染与车辆贴路插值复用。 */
const expandedRealRoutesByTripId = computed<Map<string, ExpandedRealRoute>>(
  () => {
    const out = new Map<string, ExpandedRealRoute>();
    if (!isRealCampus.value || !props.map) {
      return out;
    }
    const nodes = nodesById.value;
    for (const route of routesToRender.value) {
      if (route.scenarioVersion !== props.map.scenarioVersion) {
        continue;
      }
      const expanded = expandRealCampusRoute(route, nodes, projectMapNode);
      if (expanded) {
        out.set(route.tripId, expanded);
      }
    }
    return out;
  },
);

function buildRouteViewFor(
  route: TripRoute,
  selected: boolean,
): RouteView | null {
  if (!props.map || route.scenarioVersion !== props.map.scenarioVersion) {
    return null;
  }
  const nodes = nodesById.value;
  const ownerIndex = props.trucks.findIndex(
    (truck) => truck.activeTripId === route.tripId,
  );
  const ownerTruckId = ownerIndex >= 0 ? props.trucks[ownerIndex].id : null;
  const routeColor =
    ownerIndex >= 0
      ? colorForTruck(props.trucks[ownerIndex], ownerIndex)
      : MAP_SEMANTIC_COLORS.dispatch;
  const isTruckFocused =
    focusedTruckId.value !== null && ownerTruckId === focusedTruckId.value;
  const isRouteFocused =
    focusedRouteTripId.value !== null &&
    route.tripId === focusedRouteTripId.value;
  const hasAnyFocus =
    focusedTruckId.value !== null || focusedRouteTripId.value !== null;
  const dimmed = hasAnyFocus && !isTruckFocused && !isRouteFocused;

  const badges: RouteBadge[] = [];
  for (const stop of route.stops) {
    const mapped = isRealCampus.value
      ? NUIST_REAL_NODE_COORDS[stop.nodeId]
      : null;
    const node = nodes.get(stop.nodeId);
    const point = mapped ?? (node ? projectMapNode(node) : null);
    if (!point) {
      continue;
    }
    badges.push({
      stopNo: stop.stopNo,
      name: stop.stationName,
      x: point.x,
      y: point.y,
    });
  }

  if (isRealCampus.value) {
    const expanded = expandedRealRoutesByTripId.value.get(route.tripId);
    if (!expanded) {
      return null;
    }
    const dispatchOffsetPx = laneScreenOffsetPx("DISPATCH", zoomTier.value);
    const offsetEmpty = offsetPolylineByScreenPx(
      expanded.emptyPoints,
      dispatchOffsetPx,
      ctmScale.value,
    );
    const offsetLoaded = offsetPolylineByScreenPx(
      expanded.loadedPoints,
      dispatchOffsetPx,
      ctmScale.value,
    );
    const totalQty = route.stops.reduce((sum, s) => sum + s.quantity, 0);
    const firstPt = offsetLoaded[0];
    const lastPt = offsetLoaded[offsetLoaded.length - 1];
    const safePt =
      firstPt && lastPt
        ? computeSafeLabelPoint(
            offsetLoaded,
            firstPt,
            lastPt,
            ctmScale.value,
            LABEL_MIN_STATION_CLEARANCE_PX,
          )
        : null;
    return {
      tripId: route.tripId,
      ownerTruckId,
      color: routeColor,
      selected: selected || isTruckFocused || isRouteFocused,
      dimmed,
      emptyPath: buildRoundedPolylinePath(offsetEmpty, px(7)),
      loadedPath: buildRoundedPolylinePath(offsetLoaded, px(8)),
      loadedArrows: sampleArrowsAlongPolyline(
        offsetLoaded,
        Math.max(48, px(96)),
      ),
      labelPoint: safePt
        ? {
            x: safePt.x,
            y: safePt.y,
            text:
              zoomTier.value === "detail"
                ? `${route.tripId} · ${totalQty}辆`
                : `${totalQty}辆`,
          }
        : null,
      legs: [],
      badges,
    };
  }

  const points: { x: number; y: number }[] = [];
  for (const nodeId of route.nodeIds) {
    const node = nodes.get(nodeId);
    if (!node) {
      return null;
    }
    points.push(projectMapNode(node));
  }
  const pickupIndex = Math.min(
    Math.max(route.pickupNodeIndex ?? 0, 0),
    Math.max(points.length - 1, 0),
  );
  const emptyPts = points.slice(0, pickupIndex + 1);
  const loadedPts = points.slice(pickupIndex);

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

  return {
    tripId: route.tripId,
    ownerTruckId,
    color: routeColor,
    selected,
    dimmed,
    emptyPath: buildRoundedPolylinePath(emptyPts, 16),
    loadedPath: buildRoundedPolylinePath(loadedPts, 18),
    loadedArrows: [],
    labelPoint: null,
    legs,
    badges,
  };
}

const routeViews = computed<RouteView[]>(() => {
  const selectedId = props.selectedTripRoute?.tripId ?? null;
  const views: RouteView[] = [];
  for (const r of routesToRender.value) {
    const view = buildRouteViewFor(
      r,
      selectedId === null ? true : r.tripId === selectedId,
    );
    if (view) {
      views.push(view);
    }
  }
  return views;
});

const routeView = computed<RouteView | null>(
  () => routeViews.value[routeViews.value.length - 1] ?? null,
);

/* ------------------------------ 学生流动层 ------------------------------ */

interface StudentFlowView {
  key: string;
  mode: "WALK" | "RIDE";
  fromStationId: number;
  toStationId: number;
  count: number;
  path: string;
  color: string;
  strokeWidth: number;
  dashArray: string | undefined;
  arrow: RouteArrow | null;
  iconPoint: { x: number; y: number } | null;
  showCapsule: boolean;
  dimmed: boolean;
  highlighted: boolean;
}

const studentRoadPathCache = computed(() => {
  const cache = new Map<string, { x: number; y: number }[] | null>();
  const map = props.map;
  if (!isRealCampus.value || !map || map.edges.length === 0) {
    return cache;
  }
  const nodes = nodesById.value;
  return {
    getOrCompute(fromNodeId: string, toNodeId: string) {
      const key = `${fromNodeId}->${toNodeId}`;
      if (cache.has(key)) {
        return cache.get(key) ?? null;
      }
      const pts = expandRealCampusStudentFlow(
        fromNodeId,
        toNodeId,
        map.edges,
        nodes,
        projectMapNode,
      );
      cache.set(key, pts);
      return pts;
    },
  };
});

// 只平移站点标记和点击区域，保留道路端点与车辆停靠的地理坐标。
const stationMarkers = computed(() => {
  const markers = stationViews.value.map((station) => ({
    station,
    x: station.x,
    y: station.y,
  }));
  if (isRealCampus.value) {
    const spacing = STATION_HIT_RADIUS.value * 2;
    for (let pass = 0; pass < 8; pass++) {
      let moved = false;
      for (const [index, a] of markers.entries()) {
        for (const b of markers.slice(index + 1)) {
          const dx = b.x - a.x;
          const dy = b.y - a.y;
          const distance = Math.hypot(dx, dy);
          if (distance >= spacing - 0.01) continue;
          const shift = (spacing - distance) / 2;
          const sx = distance ? (dx / distance) * shift : shift;
          const sy = distance ? (dy / distance) * shift : 0;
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
  const map = new Map<number, StationView>();
  for (const st of stationViews.value) {
    if (st.numericId !== null) {
      map.set(st.numericId, st);
    }
  }
  return map;
});

const rawStudentFlows = computed<StudentFlowItem[]>(() => {
  if (props.studentFlows !== undefined) {
    return props.studentFlows;
  }
  if (!isRealCampus.value) {
    return [];
  }
  return deriveDefaultStudentFlows(props.stations, props.simTimeLabel);
});

const studentFlowViews = computed<StudentFlowView[]>(() => {
  const byNum = stationByNumericId.value;
  if (byNum.size === 0 || rawStudentFlows.value.length === 0) {
    return [];
  }
  const merged = mergeStudentFlowsBySegment(rawStudentFlows.value);
  const selectedNum = selectedStation.value?.numericId ?? null;
  const visibleFlows = merged.filter((flow) => {
    if (flow.mode === "RIDE" && !showBikeLayer.value) {
      return false;
    }
    if (flow.mode === "WALK" && !effectiveShowWalk.value) {
      return false;
    }
    return byNum.has(flow.fromStationId) && byNum.has(flow.toStationId);
  });

  // 全景（100%–140%）强降噪：未选中站点时仅保留 Top 4 主干流向，避免蜘蛛网
  const scopedFlows =
    zoomTier.value === "overview" && selectedNum === null
      ? [...visibleFlows].sort((a, b) => b.count - a.count).slice(0, 4)
      : zoomTier.value === "overview" && selectedNum !== null
        ? visibleFlows.filter(
            (flow) =>
              flow.fromStationId === selectedNum ||
              flow.toStationId === selectedNum,
          )
        : visibleFlows;

  const roadCache = studentRoadPathCache.value;
  const views: StudentFlowView[] = [];
  for (const flow of scopedFlows) {
    const from = byNum.get(flow.fromStationId);
    const to = byNum.get(flow.toStationId);
    if (!from || !to) {
      continue;
    }
    const basePts =
      isRealCampus.value && "getOrCompute" in roadCache
        ? roadCache.getOrCompute(from.nodeId, to.nodeId)
        : [
            { x: from.x, y: from.y },
            { x: to.x, y: to.y },
          ];
    if (!basePts || basePts.length < 2) {
      continue;
    }
    const offsetPx = laneScreenOffsetPx(flow.mode, zoomTier.value);
    const pts = offsetPolylineByScreenPx(basePts, offsetPx, ctmScale.value);
    const widthScreen = laneScreenWidthPx(flow.mode, zoomTier.value);
    const strokeWidth = screenToUser(Math.max(2, widthScreen), ctmScale.value);
    const safePt = computeSafeLabelPoint(
      pts,
      { x: from.x, y: from.y },
      { x: to.x, y: to.y },
      ctmScale.value,
      LABEL_MIN_STATION_CLEARANCE_PX,
    );
    const related =
      selectedNum !== null &&
      (flow.fromStationId === selectedNum || flow.toStationId === selectedNum);
    const showCapsule =
      related || zoomTier.value === "detail" || !props.immersive;
    views.push({
      key: flow.key,
      mode: flow.mode,
      fromStationId: flow.fromStationId,
      toStationId: flow.toStationId,
      count: flow.count,
      path: buildRoundedPolylinePath(pts, px(8)),
      color:
        flow.mode === "RIDE"
          ? MAP_SEMANTIC_COLORS.bike
          : MAP_SEMANTIC_COLORS.walk,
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
      showCapsule,
      highlighted: related,
      dimmed: selectedNum !== null && !related,
    });
  }
  return views;
});

interface InventoryDeltaView {
  id: string;
  x: number;
  y: number;
  label: string;
  kind: "student" | "dispatch";
  delta: number;
}

const activeDeltaIds = ref<Set<string>>(new Set());
const seenDeltaIds = new Set<string>();
const deltaTimers = new Map<string, ReturnType<typeof setTimeout>>();

watch(
  () => props.inventoryDeltas,
  (list) => {
    if (!props.immersive) {
      return;
    }
    for (const item of list) {
      if (seenDeltaIds.has(item.id)) {
        continue;
      }
      seenDeltaIds.add(item.id);
      if (props.paused) {
        continue;
      }
      const next = new Set(activeDeltaIds.value);
      next.add(item.id);
      activeDeltaIds.value = next;
      const timer = setTimeout(() => {
        deltaTimers.delete(item.id);
        const after = new Set(activeDeltaIds.value);
        after.delete(item.id);
        activeDeltaIds.value = after;
      }, 2800);
      deltaTimers.set(item.id, timer);
    }
  },
  { immediate: true },
);

onBeforeUnmount(() => {
  for (const timer of deltaTimers.values()) {
    clearTimeout(timer);
  }
  deltaTimers.clear();
});

const inventoryDeltaViews = computed<InventoryDeltaView[]>(() => {
  if (!props.inventoryDeltas.length) {
    return [];
  }
  if (props.immersive && props.paused) {
    return [];
  }
  const byNum = stationByNumericId.value;
  const seenStations = new Set<number>();
  const views: InventoryDeltaView[] = [];
  for (const item of props.inventoryDeltas) {
    if (props.immersive && !activeDeltaIds.value.has(item.id)) {
      continue;
    }
    if (seenStations.has(item.stationId)) {
      continue;
    }
    const st = byNum.get(item.stationId);
    if (!st) {
      continue;
    }
    seenStations.add(item.stationId);
    views.push({
      id: item.id,
      x: st.x,
      y: st.y - st.visualRadius - px(14),
      label: item.label,
      kind: item.kind,
      delta: item.delta,
    });
    if (views.length >= 3) {
      break;
    }
  }
  return views;
});

/* --------------------------------- 调度车 -------------------------------- */

interface TruckView {
  id: string;
  code: string;
  shortNo: string;
  color: string;
  state: TruckState;
  stateLabel: string;
  cargo: number;
  capacity: number;
  x: number;
  y: number;
  leaderFrom: { x: number; y: number } | null;
  leaderTo: { x: number; y: number } | null;
  dockedStationId: string | null;
  blocked: boolean;
  semantics: "IN_TRANSIT" | "FAULT" | "IDLE";
  snapped: boolean;
  stale: boolean;
  staleTimeLabel: string | null;
  lastConfirmedAt: string | null;
  ariaLabel: string;
}

const effectiveNodesForInterpolation = computed<MapNode[]>(() => {
  if (!props.map) {
    return [];
  }
  if (!isRealCampus.value) {
    return props.map.nodes;
  }
  return props.map.nodes.map((node) => {
    const mapped = NUIST_REAL_NODE_COORDS[node.id];
    return mapped ? { ...node, x: mapped.x, y: mapped.y } : node;
  });
});

const truckViews = computed<TruckView[]>(() => {
  if (!props.map) {
    return [];
  }
  const nodes = nodesById.value;
  const routeByTripId = new Map<string, TripRoute>();
  for (const r of routesToRender.value) {
    routeByTripId.set(r.tripId, r);
  }
  const views: TruckView[] = [];
  props.trucks.forEach((truck, index) => {
    const mappedDirect = isRealCampus.value
      ? NUIST_REAL_NODE_COORDS[truck.nodeCode]
      : null;
    const node = nodes.get(truck.nodeCode);
    let x = mappedDirect
      ? mappedDirect.x
      : node
        ? projectMapNode(node).x
        : null;
    let y = mappedDirect
      ? mappedDirect.y
      : node
        ? projectMapNode(node).y
        : null;
    let snapped = false;
    let stale = false;
    let lastConfirmedAt: string | null = null;

    const truckRoute =
      truck.activeTripId !== null && truck.activeTripId !== undefined
        ? (routeByTripId.get(truck.activeTripId) ?? null)
        : null;
    const followsRoute =
      truckRoute !== null &&
      truckRoute.scenarioVersion === props.map!.scenarioVersion;
    if (followsRoute && truckRoute) {
      const position = resolveTruckPosition({
        route: truckRoute,
        nodes: effectiveNodesForInterpolation.value,
        stage: stageForTruckState(truck.state),
        baseSimAt: props.routeCapturedAt,
        simAt: props.simAt,
        speedMps: props.truckSpeedMps,
        paused: props.paused,
        reducedMotion: props.reducedMotion,
        fallbackNodeId: truck.nodeCode,
        lastConfirmedAt: props.routeCapturedAt ?? props.simAt,
      });
      if (isRealCampus.value && !position.stale) {
        const expanded = expandedRealRoutesByTripId.value.get(
          truckRoute.tripId,
        );
        const onRoad = expanded
          ? pointOnRealRouteAtDistance(truckRoute, expanded, position.distanceM)
          : null;
        if (onRoad) {
          x = onRoad.x;
          y = onRoad.y;
        } else if (position.x !== null && position.y !== null) {
          x = position.x;
          y = position.y;
        }
      } else if (position.x !== null && position.y !== null) {
        if (isRealCampus.value) {
          x = position.x;
          y = position.y;
        } else {
          const projected = projection.value.project({
            x: position.x,
            y: position.y,
          });
          x = projected.x;
          y = projected.y;
        }
      }
      snapped = position.snapped;
      stale = position.stale;
      lastConfirmedAt = position.lastConfirmedAt;
    }

    if (x === null || y === null) {
      return;
    }
    let finalX = x;
    let finalY = y;
    let leaderFrom: { x: number; y: number } | null = null;
    let leaderTo: { x: number; y: number } | null = null;
    let dockedStationId: string | null = null;
    if (isRealCampus.value) {
      const placed = computeDockedTruckOffset(
        { x, y },
        stationViews.value,
        ctmScale.value,
        { x: NUIST_REAL_WIDTH / 2, y: NUIST_REAL_HEIGHT / 2 },
        TRUCK_DOCK_OFFSET_PX,
      );
      finalX = placed.x;
      finalY = placed.y;
      leaderFrom = placed.leaderFrom;
      leaderTo = placed.leaderTo;
      dockedStationId = placed.dockedStationId;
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
      shortNo: shortTruckLabel(truck, index),
      color: colorForTruck(truck, index),
      state: truck.state,
      stateLabel,
      cargo: truck.cargo,
      capacity: truck.capacity,
      x: finalX,
      y: finalY,
      leaderFrom,
      leaderTo,
      dockedStationId,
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
  });
  return views;
});

function handleSelectStation(stationId: string) {
  focusedTruckId.value = null;
  focusedRouteTripId.value = null;
  emit("select-station", stationId);
}

function handleSelectTruck(truckId: string) {
  focusedTruckId.value = focusedTruckId.value === truckId ? null : truckId;
  focusedRouteTripId.value = null;
  emit("select-truck", truckId);
}

function handleSelectRoute(rv: RouteView) {
  focusedRouteTripId.value =
    focusedRouteTripId.value === rv.tripId ? null : rv.tripId;
  focusedTruckId.value = rv.ownerTruckId;
  if (rv.ownerTruckId) {
    emit("select-truck", rv.ownerTruckId);
  }
}

const hudLeftOffsetStyle = computed(() => {
  if (props.immersive && !props.leftPanelCollapsed) {
    return { left: "336px" };
  }
  return { left: "12px" };
});

const hudLayerPillsStyle = computed(() => {
  if (props.immersive && !props.leftPanelCollapsed) {
    return { left: "336px" };
  }
  if (props.immersive && props.leftPanelCollapsed) {
    return { left: "124px" };
  }
  return { left: "12px" };
});

const svgStyle = computed(() =>
  props.immersive
    ? {}
    : { aspectRatio: `${viewWidth.value} / ${viewHeight.value}` },
);

const CAMPUS_TIME_FORMATTER = new Intl.DateTimeFormat("en-GB", {
  timeZone: "Asia/Shanghai",
  hour: "2-digit",
  minute: "2-digit",
  second: "2-digit",
  hour12: false,
});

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
  <div class="campus-map" :class="{ 'campus-map--immersive': immersive }">
    <div
      v-if="map"
      class="map-canvas-frame"
      :class="{ 'with-task-panel': immersive && !leftPanelCollapsed }"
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
        aria-label="校园离线地图"
        :style="svgStyle"
        @wheel="onMapWheel"
        @pointerdown="onPointerDown"
        @pointermove="onPointerMove"
        @pointerup="onPointerUp"
        @pointercancel="onPointerUp"
      >
        <title>
          南京信息工程大学浦口校区离线标准地图（西苑、中苑、东苑，北向上）
        </title>

        <defs>
          <filter
            id="map-card-shadow"
            x="-14%"
            y="-14%"
            width="130%"
            height="138%"
          >
            <feDropShadow
              dx="0"
              dy="2"
              stdDeviation="2.8"
              flood-color="#0F172A"
              flood-opacity="0.12"
            />
          </filter>
          <filter
            id="bubble-shadow"
            x="-30%"
            y="-30%"
            width="160%"
            height="160%"
          >
            <feDropShadow
              dx="0"
              dy="1.5"
              stdDeviation="2"
              flood-color="#0F172A"
              flood-opacity="0.11"
            />
          </filter>
        </defs>

        <!-- =================== 真实南信大浦口校区极简高清底图 =================== -->
        <template v-if="isRealCampus">
          <rect
            class="real-canvas-bg"
            x="-900"
            y="-400"
            width="3400"
            height="1700"
          />

          <g
            v-if="showStandardLayer"
            class="standard-basemap-layer"
            data-testid="standard-basemap-layer"
          >
            <!-- 龙王山与校园绿地公园 -->
            <path
              :d="NUIST_LONGWANG_MOUNTAIN"
              fill="#DFEFE0"
              stroke="#CAE1CB"
              stroke-width="1.2"
            />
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

            <!-- 校园广场、停车场与林荫行道树 -->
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

            <!-- 24 处真实运动场、球场与三苑标准椭圆田径场 -->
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

            <!-- 真实水系：天鹅湖水系、藕舫园、板滨河 -->
            <path
              :d="NUIST_SWAN_LAKE_CHANNEL"
              fill="#D0E8F8"
              stroke="#9FCBE8"
              stroke-width="1.3"
            />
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

            <!-- 五级真实校内与周边路网（步行道 -> 支路 -> 校内主干道 -> 城市干道 -> 快速路，零蜘蛛网虚线） -->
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

            <!-- 跨水桥梁护栏标识 -->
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
                stroke-linecap="butt"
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
                stroke-linecap="butt"
              />
            </g>

            <!-- 城市主干道：万家坝路、龙山北路、盘城新街 -->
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

            <!-- 江北大道快速路（G205） -->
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

          <g
            v-else
            class="fallback-road-layer"
            data-testid="fallback-road-layer"
          >
            <path
              v-for="(d, idx) in NUIST_HIGHWAYS_FOOTWAYS"
              :key="`fbf-${idx}`"
              :d="d"
              fill="none"
              stroke="#CBD5E1"
              stroke-width="2"
              stroke-linecap="round"
              stroke-linejoin="round"
            />
            <path
              v-for="(d, idx) in NUIST_HIGHWAYS_SERVICE"
              :key="`fbs-${idx}`"
              :d="d"
              fill="none"
              stroke="#94A3B8"
              stroke-width="2.9"
              stroke-linecap="round"
              stroke-linejoin="round"
            />
            <path
              v-for="(d, idx) in NUIST_HIGHWAYS_CAMPUS"
              :key="`fbc-${idx}`"
              :d="d"
              fill="none"
              stroke="#64748B"
              stroke-width="4.6"
              stroke-linecap="round"
              stroke-linejoin="round"
            />
            <path
              v-for="(d, idx) in NUIST_HIGHWAYS_MAIN"
              :key="`fbm-${idx}`"
              :d="d"
              fill="none"
              stroke="#475569"
              stroke-width="7.8"
              stroke-linecap="round"
              stroke-linejoin="round"
            />
          </g>

          <!-- 可选 200 米参考坐标网 -->
          <g
            v-if="showGrid"
            class="metric-grid-layer"
            data-testid="metric-grid-layer"
          >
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
              <text
                v-if="grid.label && grid.labelX && grid.labelY"
                class="grid-label"
                :x="grid.labelX"
                :y="grid.labelY"
              >
                {{ grid.label }}
              </text>
            </g>
          </g>

          <!-- 东、中、西三苑 166 栋分类建筑轮廓（宿舍/教学/公共设施分色） -->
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

          <!-- 真实路名、三苑细粒度建筑地标与区域水印 -->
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
            <g
              v-for="area in NUIST_AREA_LABELS"
              :key="area.code"
              :data-area-code="area.code"
            >
              <text
                class="zone-watermark"
                :x="area.x"
                :y="area.y"
                text-anchor="middle"
              >
                {{ area.name }}
              </text>
              <text
                class="zone-watermark-sub"
                :x="area.x"
                :y="area.y + 13"
                text-anchor="middle"
              >
                {{ area.sub }}
              </text>
            </g>
          </g>
        </template>

        <!-- =================== 兼容 schematic 模式（2440×760） =================== -->
        <template v-else>
          <rect
            x="0"
            y="0"
            :width="projection.viewWidth"
            :height="projection.viewHeight"
            fill="#EEF1EE"
          />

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
                stroke="#D5DDD5"
                stroke-width="1.5"
                stroke-dasharray="8 5"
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

          <g
            v-if="showStandardLayer && baseLayer"
            class="standard-basemap-layer"
            data-testid="standard-basemap-layer"
          >
            <rect
              :x="baseLayer.campusOutline.x"
              :y="baseLayer.campusOutline.y"
              :width="baseLayer.campusOutline.width"
              :height="baseLayer.campusOutline.height"
              fill="none"
              stroke="#C3CDC4"
              stroke-width="2"
              rx="10"
            />
            <g class="park-layer">
              <g
                v-for="park in baseLayer.parks"
                :key="park.id"
                :data-basemap-feature="park.id"
              >
                <polygon
                  :points="park.points"
                  fill="#E3EFE0"
                  stroke="#C8DEC4"
                  stroke-width="1.5"
                  stroke-linejoin="round"
                />
                <text
                  v-if="park.label && park.labelX && park.labelY"
                  class="basemap-poi-label basemap-poi-label--park"
                  :x="park.labelX"
                  :y="park.labelY"
                  text-anchor="middle"
                >
                  {{ park.label }}
                </text>
              </g>
            </g>
            <g class="plaza-layer">
              <g
                v-for="plaza in baseLayer.plazas"
                :key="plaza.id"
                :data-basemap-feature="plaza.id"
              >
                <polygon
                  :points="plaza.points"
                  fill="#EFECE2"
                  stroke="#DCD6C6"
                  stroke-width="1.5"
                  stroke-linejoin="round"
                />
                <text
                  v-if="plaza.label && plaza.labelX && plaza.labelY"
                  class="basemap-poi-label basemap-poi-label--plaza"
                  :x="plaza.labelX"
                  :y="plaza.labelY"
                  text-anchor="middle"
                >
                  {{ plaza.label }}
                </text>
              </g>
            </g>
            <g class="sports-layer">
              <g
                v-for="field in baseLayer.sportsFields"
                :key="field.id"
                :data-basemap-feature="field.id"
              >
                <rect
                  :x="field.cx - field.rx"
                  :y="field.cy - field.ry"
                  :width="field.rx * 2"
                  :height="field.ry * 2"
                  :rx="field.ry"
                  fill="#E7C8B5"
                  stroke="#D4AE97"
                  stroke-width="1.5"
                />
                <rect
                  :x="field.cx - field.innerRx"
                  :y="field.cy - field.innerRy"
                  :width="field.innerRx * 2"
                  :height="field.innerRy * 2"
                  :rx="field.innerRy"
                  fill="#CEE6C7"
                  stroke="#FFFFFF"
                  stroke-width="1.5"
                  stroke-opacity="0.75"
                />
                <text
                  class="basemap-poi-label basemap-poi-label--park"
                  :x="field.cx"
                  :y="field.cy + 4"
                  text-anchor="middle"
                >
                  {{ field.label }}
                </text>
              </g>
            </g>
            <g class="water-layer">
              <g
                v-for="water in baseLayer.waters"
                :key="water.id"
                :data-basemap-feature="water.id"
              >
                <polygon
                  :points="water.points"
                  fill="#D4EBF8"
                  stroke="#9AC6E3"
                  stroke-width="2"
                  stroke-linejoin="round"
                />
                <text
                  v-if="water.label && water.labelX && water.labelY"
                  class="basemap-poi-label basemap-poi-label--water"
                  :x="water.labelX"
                  :y="water.labelY"
                  text-anchor="middle"
                >
                  {{ water.label }}
                </text>
              </g>
            </g>
          </g>

          <g
            v-if="showGrid && baseLayer"
            class="metric-grid-layer"
            data-testid="metric-grid-layer"
          >
            <g v-for="grid in baseLayer.gridLines" :key="grid.key">
              <line
                :x1="grid.x1"
                :y1="grid.y1"
                :x2="grid.x2"
                :y2="grid.y2"
                stroke="#B8C2BA"
                stroke-width="1"
                stroke-dasharray="4 6"
                stroke-opacity="0.65"
              />
              <text
                v-if="grid.label && grid.labelX && grid.labelY"
                class="grid-label"
                :x="grid.labelX"
                :y="grid.labelY"
              >
                {{ grid.label }}
              </text>
            </g>
          </g>

          <g v-if="showStandardLayer" class="road-casing-layer">
            <line
              v-for="road in roadViews"
              :key="`casing-${road.key}`"
              :x1="road.x1"
              :y1="road.y1"
              :x2="road.x2"
              :y2="road.y2"
              stroke="#C7CDD4"
              :stroke-width="road.casingWidth"
              stroke-linecap="round"
            />
            <line
              v-for="road in roadViews"
              :key="`fill-${road.key}`"
              :x1="road.x1"
              :y1="road.y1"
              :x2="road.x2"
              :y2="road.y2"
              :stroke="road.innerColor"
              :stroke-width="road.innerWidth"
              stroke-linecap="round"
            />
          </g>

          <g class="road-layer">
            <line
              v-for="road in roadViews"
              :key="road.key"
              :data-road-type="road.roadType"
              :x1="road.x1"
              :y1="road.y1"
              :x2="road.x2"
              :y2="road.y2"
              :stroke="showStandardLayer ? '#D6DBE1' : road.color"
              :stroke-width="road.width"
              stroke-linecap="round"
            />
          </g>

          <g v-if="showStandardLayer" class="road-annotation-layer">
            <circle
              v-for="junction in junctionViews"
              :key="junction.id"
              :cx="junction.x"
              :cy="junction.y"
              r="4.5"
              fill="#FFFFFF"
              stroke="#A8B1BC"
              stroke-width="1.5"
            />
            <text
              v-for="label in baseLayer?.roadLabels ?? []"
              :key="label.id"
              class="road-name-label"
              :x="label.x"
              :y="label.y"
              :transform="`rotate(${label.angle} ${label.x} ${label.y})`"
              text-anchor="middle"
            >
              {{ label.text }}
            </text>
          </g>

          <g v-if="showBuildings" class="building-layer">
            <g
              v-for="building in buildingViews"
              :key="building.id"
              :data-building-id="building.id"
              :data-building-kind="building.kind"
            >
              <title>{{ building.name }}</title>
              <rect
                :x="building.x + 2.5"
                :y="building.y + 3"
                :width="building.width"
                :height="building.height"
                fill="#CBD2D9"
                fill-opacity="0.55"
                rx="3"
              />
              <rect
                :x="building.x"
                :y="building.y"
                :width="building.width"
                :height="building.height"
                :fill="building.kind === 'civic' ? '#E4E7EC' : '#ECEEF2'"
                stroke="#BFC6CF"
                stroke-width="1.5"
                rx="3"
              />
            </g>
          </g>

          <g v-if="showStandardLayer && depotViews.length" class="depot-layer">
            <g
              v-for="depot in depotViews"
              :key="depot.id"
              :data-depot-id="depot.id"
            >
              <rect
                :x="depot.x - 14"
                :y="depot.y - 8"
                width="28"
                height="16"
                rx="4"
                fill="#FFFFFF"
                stroke="#94A3B8"
                stroke-width="1.3"
              />
              <text
                class="depot-label"
                :x="depot.x"
                :y="depot.y + 3.5"
                text-anchor="middle"
              >
                {{ depot.id }}
              </text>
              <title>调度车库 {{ depot.id }}</title>
            </g>
          </g>
        </template>

        <!-- =================== 2. 路线与流向层（可点；在站点圆外命中） =================== -->
        <g
          v-if="showDispatchLayer && routeViews.length > 0"
          class="route-layer"
          data-testid="route-layer"
          :data-zoom-tier="zoomTier"
        >
          <!-- real-campus：1~3 条激活车辆路线严格沿真实校内道路折线渲染 -->
          <template v-if="isRealCampus">
            <g
              v-for="rv in routeViews"
              :key="rv.tripId"
              class="dispatch-route-item"
              :data-trip-id="rv.tripId"
              :data-owner-truck-id="rv.ownerTruckId ?? ''"
              :data-focused="rv.selected && !rv.dimmed ? 'true' : 'false'"
              :opacity="rv.dimmed ? 0.25 : rv.selected ? 1 : 0.78"
              style="cursor: pointer"
              @click.stop="handleSelectRoute(rv)"
            >
              <g v-if="rv.emptyPath" data-route-leg="EMPTY">
                <path
                  :d="rv.emptyPath"
                  fill="none"
                  :stroke="rv.color"
                  stroke-opacity="0.72"
                  :stroke-width="ROUTE_EMPTY_WIDTH"
                  :stroke-dasharray="`${px(6).toFixed(1)} ${px(4).toFixed(1)}`"
                  stroke-linecap="round"
                  stroke-linejoin="round"
                />
              </g>
              <g v-if="rv.loadedPath" data-route-leg="LOADED">
                <path
                  :d="rv.loadedPath"
                  fill="none"
                  :stroke="rv.color"
                  :stroke-width="ROUTE_LOADED_WIDTH + px(4)"
                  stroke-opacity="0.16"
                  stroke-linecap="round"
                  stroke-linejoin="round"
                />
                <path
                  :d="rv.loadedPath"
                  fill="none"
                  :stroke="rv.color"
                  :stroke-width="ROUTE_LOADED_WIDTH"
                  stroke-linecap="round"
                  stroke-linejoin="round"
                />
                <path
                  v-if="!reducedMotion && !paused"
                  class="route-flow-dash"
                  :d="rv.loadedPath"
                  fill="none"
                  stroke="#FFFFFF"
                  :stroke-width="px(1.2)"
                  :stroke-dasharray="`${px(5).toFixed(1)} ${px(13).toFixed(1)}`"
                  stroke-linecap="round"
                  stroke-linejoin="round"
                />
                <polygon
                  v-for="(arr, idx) in rv.loadedArrows"
                  :key="`arr-${rv.tripId}-${idx}`"
                  data-route-arrow
                  points="-3 -3 3 0 -3 3"
                  :fill="rv.color"
                  stroke="#FFFFFF"
                  :stroke-width="px(0.8)"
                  :transform="`translate(${arr.x} ${arr.y}) rotate(${arr.angle}) scale(${px(1)})`"
                />
              </g>
              <g
                v-if="rv.labelPoint"
                class="route-task-label"
                data-testid="route-task-label"
                :transform="`translate(${rv.labelPoint.x} ${rv.labelPoint.y})`"
              >
                <rect
                  :x="px(-32)"
                  :y="px(-9)"
                  :width="px(64)"
                  :height="px(18)"
                  :rx="px(9)"
                  fill="#FFFFFF"
                  :stroke="rv.color"
                  :stroke-width="px(1.2)"
                />
                <text
                  :font-size="px(10)"
                  font-weight="700"
                  :fill="rv.color"
                  text-anchor="middle"
                  dominant-baseline="central"
                >
                  {{ rv.labelPoint.text }}
                </text>
              </g>
              <g
                v-for="badge in rv.badges"
                :key="`${rv.tripId}-${badge.stopNo}`"
                data-stop-badge
                :data-stop-no="badge.stopNo"
              >
                <circle
                  :cx="badge.x + px(14)"
                  :cy="badge.y - px(14)"
                  :r="px(8.5)"
                  :fill="rv.color"
                  stroke="#FFFFFF"
                  :stroke-width="px(1.8)"
                />
                <text
                  class="stop-badge-text"
                  :x="badge.x + px(14)"
                  :y="badge.y - px(14)"
                  :font-size="px(9.5)"
                  text-anchor="middle"
                  dominant-baseline="central"
                >
                  {{ badge.stopNo }}
                </text>
                <title>卸车次序 {{ badge.stopNo }}：{{ badge.name }}</title>
              </g>
            </g>
          </template>

          <!-- schematic 兼容渲染 -->
          <template v-else-if="routeView">
            <g class="route-halo-layer" aria-hidden="true">
              <line
                v-for="leg in routeView.legs.filter(
                  (item) => item.kind === 'LOADED',
                )"
                :key="`halo-${leg.index}`"
                :x1="leg.x1"
                :y1="leg.y1"
                :x2="leg.x2"
                :y2="leg.y2"
                stroke="#DBEAFE"
                stroke-width="10"
                stroke-linecap="round"
              />
            </g>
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
                points="-7 -5 6 0 -7 5"
                fill="#1D4ED8"
                stroke="#FFFFFF"
                stroke-width="1"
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
                r="10"
                fill="#1D4ED8"
                stroke="#FFFFFF"
                stroke-width="2"
              />
              <text
                class="stop-badge-text"
                :x="badge.x"
                :y="badge.y + 3.5"
                text-anchor="middle"
              >
                {{ badge.stopNo }}
              </text>
              <title>卸车次序 {{ badge.stopNo }}：{{ badge.name }}</title>
            </g>
          </template>
        </g>

        <!-- 学生流动路径层（步行灰虚线 / 骑行蓝实线） -->
        <g
          v-if="studentFlowViews.length > 0"
          class="student-flow-layer"
          data-testid="student-flow-layer"
        >
          <path
            v-for="flow in studentFlowViews"
            :key="flow.key"
            class="student-flow-path"
            :data-flow-mode="flow.mode"
            :data-from-station="flow.fromStationId"
            :data-to-station="flow.toStationId"
            :data-highlighted="flow.highlighted ? 'true' : 'false'"
            :d="flow.path"
            fill="none"
            :stroke="flow.color"
            :stroke-width="flow.strokeWidth"
            :stroke-dasharray="flow.dashArray"
            :opacity="flow.dimmed ? 0.22 : flow.highlighted ? 1 : 0.86"
            stroke-linecap="round"
            stroke-linejoin="round"
          />
        </g>

        <!-- =================== 3. 学生图标层（pointer-events: none） =================== -->
        <g
          v-if="studentFlowViews.length > 0"
          class="student-icon-layer"
          data-testid="student-icon-layer"
          style="pointer-events: none"
        >
          <g
            v-for="flow in studentFlowViews"
            :key="`icon-${flow.key}`"
            class="student-flow-icon"
            :data-flow-mode="flow.mode"
            :opacity="flow.dimmed ? 0.25 : 1"
          >
            <polygon
              v-if="flow.arrow"
              points="-3 -3 3 0 -3 3"
              :fill="flow.color"
              stroke="#FFFFFF"
              :stroke-width="px(0.8)"
              :transform="`translate(${flow.arrow.x} ${flow.arrow.y}) rotate(${flow.arrow.angle}) scale(${px(1)})`"
            />
            <g
              v-if="flow.iconPoint && flow.showCapsule"
              :transform="`translate(${flow.iconPoint.x} ${flow.iconPoint.y - px(12)})`"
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
                :font-size="px(11)"
                font-weight="600"
                :fill="flow.color"
                text-anchor="middle"
                dominant-baseline="central"
              >
                {{ flow.mode === "RIDE" ? "🚲" : "🚶" }} {{ flow.count }}
              </text>
            </g>
          </g>
        </g>

        <!-- =================== 4. 调度车层（停靠站点时外偏 22px 配短引导线） =================== -->
        <g
          v-if="showDispatchLayer"
          class="truck-layer"
          data-testid="truck-layer"
        >
          <g
            v-for="truck in truckViews"
            :key="truck.id"
            class="truck"
            :class="{ 'truck--blocked': truck.blocked }"
            :data-truck-id="truck.id"
            :data-truck-code="truck.code"
            :data-truck-state="truck.state"
            :data-semantics="truck.semantics"
            :data-docked-station-id="truck.dockedStationId ?? ''"
            tabindex="0"
            role="button"
            :aria-label="truck.ariaLabel"
            @click.stop="handleSelectTruck(truck.id)"
            @keydown.enter.prevent="handleSelectTruck(truck.id)"
            @keydown.space.prevent="handleSelectTruck(truck.id)"
          >
            <title>{{ truck.ariaLabel }}</title>
            <line
              v-if="truck.leaderFrom && truck.leaderTo"
              class="truck-dock-leader"
              data-testid="truck-dock-leader"
              :x1="truck.leaderFrom.x"
              :y1="truck.leaderFrom.y"
              :x2="truck.leaderTo.x"
              :y2="truck.leaderTo.y"
              :stroke="truck.color"
              :stroke-width="px(1.4)"
              :stroke-dasharray="`${px(3).toFixed(1)} ${px(2).toFixed(1)}`"
              pointer-events="none"
            />
            <g
              class="truck-body"
              :transform="`translate(${truck.x} ${truck.y})`"
            >
              <template v-if="isRealCampus">
                <g :transform="`scale(${px(1)})`">
                  <rect
                    x="-42"
                    y="-12"
                    width="84"
                    height="24"
                    rx="12"
                    fill="#FFFFFF"
                    :stroke="truck.blocked ? '#86198F' : truck.color"
                    stroke-width="1.4"
                    filter="url(#map-card-shadow)"
                  />
                  <!-- 迷你货车矢量图标 -->
                  <g transform="translate(-33 -5.5)">
                    <rect
                      x="0"
                      y="1"
                      width="8.5"
                      height="6.5"
                      rx="1.2"
                      :fill="truck.color"
                    />
                    <path
                      d="M 8.5 2.8 L 11.4 2.8 L 13 5.2 L 13 7.5 L 8.5 7.5 Z"
                      :fill="truck.color"
                      opacity="0.85"
                    />
                    <g fill="#334155">
                      <circle cx="2.7" cy="8.5" r="1.4" />
                      <circle cx="10.7" cy="8.5" r="1.4" />
                    </g>
                  </g>
                  <text class="truck-pill-text" x="7" y="3.5">
                    {{ truck.shortNo }} · {{ truck.cargo }}/{{ truck.capacity }}
                  </text>
                  <text
                    v-if="truck.blocked"
                    class="fault-mark"
                    data-testid="fault-indicator"
                    x="35"
                    y="3.5"
                    text-anchor="middle"
                  >
                    !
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
                </g>
              </template>

              <!-- schematic 兼容渲染 -->
              <template v-else>
                <rect
                  x="-30"
                  y="-15"
                  width="60"
                  height="30"
                  rx="8"
                  fill="#FFFFFF"
                  fill-opacity="0.96"
                  :stroke="truck.blocked ? '#86198F' : '#1D4ED8'"
                  stroke-width="2"
                  filter="url(#map-card-shadow)"
                />
                <text class="truck-code" x="0" y="-2">
                  {{ truck.code }}
                </text>
                <text class="truck-state" x="0" y="10">
                  {{ truck.stateLabel }} · {{ truck.cargo }}/{{
                    truck.capacity
                  }}
                </text>
                <text
                  v-if="truck.stale && truck.staleTimeLabel"
                  class="truck-stale"
                  data-testid="truck-stale-time"
                  x="0"
                  y="24"
                >
                  位置确认于 {{ truck.staleTimeLabel }}
                </text>
                <text
                  v-if="truck.blocked"
                  class="fault-mark"
                  data-testid="fault-indicator"
                  x="21"
                  y="-3"
                  text-anchor="middle"
                >
                  !
                </text>
                <text
                  v-if="truck.blocked"
                  class="truck-frozen"
                  x="0"
                  y="24"
                  text-anchor="middle"
                >
                  冻结 · 待处置 {{ truck.cargo }} 辆
                </text>
              </template>
            </g>
          </g>
        </g>

        <!-- =================== 5. 站点圆层（始终置顶，屏幕直径锁定 32px） =================== -->
        <g class="station-layer" data-testid="station-layer">
          <g
            v-for="{ station, x, y } in stationMarkers"
            :key="station.id"
            :transform="`translate(${x - station.x} ${y - station.y})`"
            class="station"
            :class="{
              'station--selected': station.selected,
              'station--highlighted': station.highlighted,
            }"
            :data-station-id="station.id"
            :data-station-code="station.code"
            :data-semantics="station.semantics"
            :data-marker-size="isRealCampus ? 32 : STATION_RADIUS * 2"
            :data-screen-diameter="
              isRealCampus
                ? Math.round(STATION_HIT_RADIUS * 2 * ctmScale)
                : undefined
            "
            :data-visual-diameter="
              isRealCampus
                ? Math.round(station.visualRadius * 2 * ctmScale)
                : undefined
            "
            :data-key-station="station.isKeyStation ? 'true' : 'false'"
            tabindex="0"
            role="button"
            :aria-label="station.ariaLabel"
            @click.stop="handleSelectStation(station.id)"
            @keydown.enter.prevent="handleSelectStation(station.id)"
            @keydown.space.prevent="handleSelectStation(station.id)"
          >
            <title>{{ station.ariaLabel }}</title>

            <!-- real-campus：视觉做轻（关键站 24px / 普通站 15px）、热区做大（透明 32px 置顶） -->
            <template v-if="isRealCampus">
              <circle
                v-if="station.semantics === 'SHORTAGE' && !reducedMotion"
                class="shortage-pulse-ring"
                :cx="station.x"
                :cy="station.y"
                :r="station.visualRadius + px(3.5)"
                fill="none"
                stroke="#DC2626"
                :stroke-width="px(1.8)"
              />
              <circle
                v-if="station.highlighted"
                class="station-guide-ring"
                data-testid="station-guide-ring"
                :cx="station.x"
                :cy="station.y"
                :r="station.visualRadius + px(4.5)"
                fill="none"
                :stroke="station.bubble.stroke"
                :stroke-width="px(1.6)"
                :stroke-dasharray="`${px(3.5).toFixed(1)} ${px(2.5).toFixed(1)}`"
                pointer-events="none"
              />
              <circle
                class="station-shape station-bubble"
                :class="{ 'station-bubble--quiet': !station.isKeyStation }"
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
                {{
                  station.isKeyStation
                    ? `${station.onHand}/${station.capacity}`
                    : station.onHand
                }}
              </text>
            </template>

            <!-- schematic 兼容模式 -->
            <template v-else>
              <circle
                v-if="station.semantics === 'NORMAL'"
                class="station-shape station-shape--normal"
                :cx="station.x"
                :cy="station.y"
                :r="STATION_RADIUS"
                :fill="station.color"
                stroke="#FFFFFF"
                stroke-width="3"
                filter="url(#bubble-shadow)"
              />
              <path
                v-else-if="station.semantics === 'SHORTAGE'"
                class="station-shape station-shape--shortage"
                :d="`M ${station.x} ${station.y + STATION_RADIUS} L ${station.x - STATION_RADIUS} ${station.y - Math.round(STATION_RADIUS * 0.72)} L ${station.x + STATION_RADIUS} ${station.y - Math.round(STATION_RADIUS * 0.72)} Z`"
                :fill="station.color"
                stroke="#FFFFFF"
                stroke-width="3.5"
                stroke-linejoin="round"
                filter="url(#bubble-shadow)"
              />
              <path
                v-else
                class="station-shape station-shape--backlog"
                :d="`M ${station.x} ${station.y - STATION_RADIUS} L ${station.x - STATION_RADIUS} ${station.y + Math.round(STATION_RADIUS * 0.72)} L ${station.x + STATION_RADIUS} ${station.y + Math.round(STATION_RADIUS * 0.72)} Z`"
                :fill="station.color"
                stroke="#FFFFFF"
                stroke-width="3.5"
                stroke-linejoin="round"
                filter="url(#bubble-shadow)"
              />
            </template>

            <circle
              v-if="station.selected"
              class="station-selection-ring"
              :cx="station.x"
              :cy="station.y"
              :r="station.visualRadius + (isRealCampus ? px(4) : 5)"
              fill="none"
              stroke="#0F172A"
              :stroke-width="isRealCampus ? px(2) : 2"
            />

            <g
              class="station-label"
              :class="{ 'station-label--quiet': !station.showLabelByDefault }"
              data-station-label
            >
              <line
                v-if="station.label.leader"
                class="station-leader"
                :x1="station.label.leader.x1"
                :y1="station.label.leader.y1"
                :x2="station.label.leader.x2"
                :y2="station.label.leader.y2"
                stroke="#94A3B8"
                stroke-width="0.9"
              />
              <text
                :class="{ 'station-label--real': isRealCampus }"
                :font-size="isRealCampus ? px(10) : undefined"
                :x="station.label.x + station.label.width / 2"
                :y="station.label.y + 10"
                text-anchor="middle"
              >
                {{ station.labelText }}
              </text>
            </g>

            <circle
              class="station-hit"
              :cx="station.x"
              :cy="station.y"
              :r="STATION_HIT_RADIUS"
              fill="transparent"
            />
          </g>
        </g>

        <!-- =================== 6. 库存变化浮标（pointer-events: none） =================== -->
        <g
          v-if="inventoryDeltaViews.length > 0"
          class="inventory-delta-layer"
          data-testid="inventory-delta-layer"
          style="pointer-events: none"
        >
          <g
            v-for="item in inventoryDeltaViews"
            :key="item.id"
            class="inventory-delta-badge"
            :data-delta-kind="item.kind"
            :transform="`translate(${item.x} ${item.y})`"
          >
            <rect
              :x="px(-42)"
              :y="px(-9)"
              :width="px(84)"
              :height="px(18)"
              :rx="px(9)"
              :fill="item.kind === 'dispatch' ? '#FFF7ED' : '#EFF6FF'"
              :stroke="item.kind === 'dispatch' ? '#EA580C' : '#2563EB'"
              :stroke-width="px(1.1)"
            />
            <text
              :font-size="px(9.5)"
              font-weight="700"
              :fill="item.kind === 'dispatch' ? '#C2410C' : '#1D4ED8'"
              text-anchor="middle"
              dominant-baseline="central"
            >
              {{ item.label }}
            </text>
          </g>
        </g>

        <!-- 选中站点内嵌详情浮窗（仅非沉浸模式使用） -->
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
            stroke-width="1.5"
          />
          <rect
            :x="stationDetail.x"
            :y="stationDetail.y"
            :width="stationDetail.width"
            :height="stationDetail.height"
            rx="10"
            fill="#FFFFFF"
            fill-opacity="0.96"
            stroke="#CBD5E1"
            stroke-width="1.5"
            filter="url(#map-card-shadow)"
          />
          <text
            class="detail-title"
            :x="stationDetail.x + 12"
            :y="stationDetail.y + 22"
          >
            {{ stationDetail.station.name }}
          </text>
          <text :x="stationDetail.x + 12" :y="stationDetail.y + 42">
            容量 {{ stationDetail.station.capacity }} · 目标
            {{ stationDetail.station.target }}
          </text>
          <text :x="stationDetail.x + 12" :y="stationDetail.y + 60">
            预留 出 {{ stationDetail.station.reservedOut }} / 入
            {{ stationDetail.station.reservedIn }}
          </text>
          <text
            class="detail-gap"
            :x="stationDetail.x + 12"
            :y="stationDetail.y + 80"
            :fill="stationDetail.station.color"
          >
            净缺口 {{ stationDetail.station.gap }} 辆
          </text>
        </g>

        <!-- 指北针与真实米制比例尺 -->
        <g
          v-if="showStandardLayer && (isRealCampus || baseLayer)"
          class="map-hud-layer"
          aria-hidden="true"
        >
          <g
            :transform="`translate(${isRealCampus ? NUIST_REAL_WIDTH - 42 : viewWidth - 46} ${isRealCampus ? 76 : 46})`"
            data-testid="north-arrow"
          >
            <circle
              cx="0"
              cy="0"
              r="16"
              fill="#FFFFFF"
              fill-opacity="0.92"
              stroke="#CBD5E1"
              stroke-width="1.2"
            />
            <polygon points="0,-10 4,3 0,0 -4,3" fill="#0F172A" />
            <text class="north-label" x="0" y="12.5">N</text>
          </g>

          <g
            v-if="!immersive"
            :transform="`translate(36 ${(isRealCampus ? NUIST_REAL_HEIGHT : viewHeight) - 34})`"
            data-testid="scale-bar"
          >
            <rect
              x="-8"
              y="-14"
              :width="
                (isRealCampus
                  ? realScaleBarLength
                  : (baseLayer?.scaleBarLength ?? 200)) + 16
              "
              height="24"
              rx="6"
              fill="#FFFFFF"
              fill-opacity="0.92"
              stroke="#CBD5E1"
              stroke-width="1.2"
            />
            <path
              :d="`M 0 -4 L 0 2 L ${isRealCampus ? realScaleBarLength : (baseLayer?.scaleBarLength ?? 200)} 2 L ${isRealCampus ? realScaleBarLength : (baseLayer?.scaleBarLength ?? 200)} -4`"
              fill="none"
              stroke="#171717"
              stroke-width="1.8"
            />
            <text class="scale-label" x="0" y="-5">0</text>
            <text
              class="scale-label scale-label--end"
              :x="
                isRealCampus
                  ? realScaleBarLength
                  : (baseLayer?.scaleBarLength ?? 200)
              "
              y="-5"
            >
              200 m
            </text>
          </g>
        </g>
      </svg>
    </div>

    <!-- 左上角：独立图层开关胶囊条（步行 / 骑行 / 调度运输） -->
    <div
      v-if="map"
      class="hud-layer-pills"
      :style="hudLayerPillsStyle"
      role="group"
      aria-label="流动图层开关"
      data-testid="layer-toggle-bar"
      data-map-overlay
    >
      <button
        type="button"
        class="flow-pill-btn flow-pill-btn--walk"
        :class="{ 'is-active': showWalkLayer }"
        :aria-pressed="showWalkLayer"
        data-testid="layer-toggle-walk"
        @click="showWalkLayer = !showWalkLayer"
      >
        <span class="swatch swatch--walk" aria-hidden="true" />
        <span>步行</span>
      </button>
      <button
        type="button"
        class="flow-pill-btn flow-pill-btn--bike"
        :class="{ 'is-active': showBikeLayer }"
        :aria-pressed="showBikeLayer"
        data-testid="layer-toggle-bike"
        @click="showBikeLayer = !showBikeLayer"
      >
        <span class="swatch swatch--bike" aria-hidden="true" />
        <span>骑行</span>
      </button>
      <button
        type="button"
        class="flow-pill-btn flow-pill-btn--dispatch"
        :class="{ 'is-active': showDispatchLayer }"
        :aria-pressed="showDispatchLayer"
        data-testid="layer-toggle-dispatch"
        @click="showDispatchLayer = !showDispatchLayer"
      >
        <span class="swatch swatch--dispatch" aria-hidden="true" />
        <span>调度运输</span>
      </button>
    </div>

    <!-- 右上角：常驻缩放百分比 + ⌘ + 滚轮缩放提示 + − / + / 重置 -->
    <div
      v-if="map"
      class="hud-zoom-bar"
      role="toolbar"
      aria-label="地图缩放控制"
      data-testid="zoom-control-bar"
      data-map-overlay
    >
      <span class="zoom-readout numeric" data-testid="zoom-percent">{{
        zoomPercent
      }}</span>
      <span class="zoom-hint" data-testid="zoom-hint">⌘ + 滚轮缩放</span>
      <span class="corner-sep" aria-hidden="true" />
      <button
        type="button"
        class="corner-icon-btn"
        :disabled="zoom <= MIN_ZOOM"
        aria-label="缩小地图"
        title="缩小"
        data-testid="map-zoom-out"
        @click="zoomOut"
      >
        <Minus class="tool-icon" aria-hidden="true" />
      </button>
      <button
        type="button"
        class="corner-icon-btn"
        :disabled="zoom >= MAX_ZOOM"
        aria-label="放大地图"
        title="放大"
        data-testid="map-zoom-in"
        @click="zoomIn"
      >
        <Plus class="tool-icon" aria-hidden="true" />
      </button>
      <button
        type="button"
        class="corner-icon-btn"
        :disabled="zoom === 1 && panX === 0 && panY === 0"
        aria-label="重置地图视图"
        title="重置视图"
        data-testid="map-zoom-reset"
        @click="resetView"
      >
        <RotateCcw class="tool-icon" aria-hidden="true" />
      </button>
    </div>

    <!-- 左下角：动态图例（与缩放档位和图层开关严格同步） -->
    <div
      v-if="map"
      class="hud-legend"
      :style="hudLeftOffsetStyle"
      role="region"
      aria-label="地图图例"
      data-testid="map-legend"
      :data-zoom-tier="zoomTier"
      data-map-overlay
    >
      <span
        v-if="effectiveShowWalk"
        class="legend-item"
        data-testid="legend-item-walk"
      >
        <span class="line line--walk" />步行
      </span>
      <span
        v-if="showBikeLayer"
        class="legend-item"
        data-testid="legend-item-bike"
      >
        <span class="line line--bike" />骑行
      </span>
      <span
        v-if="showDispatchLayer"
        class="legend-item"
        data-testid="legend-item-dispatch"
      >
        <span class="line line--dispatch" />调度运输
      </span>
      <span class="legend-sep" aria-hidden="true" />
      <span class="legend-item"> <span class="dot dot--shortage" />缺车 </span>
      <span class="legend-item"> <span class="dot dot--surplus" />可调出 </span>
      <span class="legend-item">
        <span class="dot dot--dropoff" />还车空位
      </span>
    </div>

    <!-- 沉浸模式：右下角极简底图图层切换按钮 -->
    <div v-if="map && immersive" class="corner-controls" data-map-overlay>
      <div
        v-if="layerMenuOpen"
        class="corner-popover"
        role="group"
        aria-label="底图图层开关"
      >
        <div class="popover-title">底图图层</div>
        <div class="layer-switches">
          <button
            type="button"
            class="map-tool-btn"
            :class="{ 'is-active': showStandardLayer }"
            :aria-pressed="showStandardLayer"
            data-testid="toggle-standard-layer"
            @click="showStandardLayer = !showStandardLayer"
          >
            <Layers class="tool-icon" aria-hidden="true" />
            <span>标准底图</span>
          </button>
          <button
            type="button"
            class="map-tool-btn"
            :class="{ 'is-active': showBuildings }"
            :aria-pressed="showBuildings"
            data-testid="toggle-buildings-layer"
            @click="showBuildings = !showBuildings"
          >
            <Building2 class="tool-icon" aria-hidden="true" />
            <span>建筑轮廓</span>
          </button>
          <button
            type="button"
            class="map-tool-btn"
            :class="{ 'is-active': showGrid }"
            :aria-pressed="showGrid"
            data-testid="toggle-grid-layer"
            @click="showGrid = !showGrid"
          >
            <Grid2x2 class="tool-icon" aria-hidden="true" />
            <span>200m 网格</span>
          </button>
        </div>
      </div>

      <div class="corner-bar" role="toolbar" aria-label="底图图层工具">
        <button
          type="button"
          class="corner-icon-btn"
          :class="{ 'is-active': layerMenuOpen }"
          aria-label="切换底图图层"
          title="底图图层"
          @click="layerMenuOpen = !layerMenuOpen"
        >
          <Layers class="tool-icon" aria-hidden="true" />
        </button>
      </div>
    </div>

    <!-- 非沉浸模式（调度记录回放 / 单元测试）：常规底部底图控制栏 -->
    <div v-else-if="map" class="map-footer">
      <div class="map-toolbar" role="toolbar" aria-label="地图底图图层控制">
        <div class="toolbar-group" role="group" aria-label="底图图层开关">
          <button
            type="button"
            class="map-tool-btn"
            :class="{ 'is-active': showStandardLayer }"
            :aria-pressed="showStandardLayer"
            data-testid="toggle-standard-layer"
            @click="showStandardLayer = !showStandardLayer"
          >
            <Layers class="tool-icon" aria-hidden="true" />
            <span>标准底图</span>
          </button>
          <button
            type="button"
            class="map-tool-btn"
            :class="{ 'is-active': showBuildings }"
            :aria-pressed="showBuildings"
            data-testid="toggle-buildings-layer"
            @click="showBuildings = !showBuildings"
          >
            <Building2 class="tool-icon" aria-hidden="true" />
            <span>建筑</span>
          </button>
          <button
            type="button"
            class="map-tool-btn"
            :class="{ 'is-active': showGrid }"
            :aria-pressed="showGrid"
            data-testid="toggle-grid-layer"
            @click="showGrid = !showGrid"
          >
            <Grid2x2 class="tool-icon" aria-hidden="true" />
            <span>200m 网格</span>
          </button>
        </div>
      </div>
    </div>

    <p v-else class="map-empty" role="status">校园场景尚未初始化。</p>
  </div>
</template>

<style scoped>
.campus-map {
  position: relative;
  display: flex;
  flex-direction: column;
  gap: 10px;
  width: 100%;
  min-width: 0;
  padding: 12px;
  box-sizing: border-box;
  background: var(--color-bg);
  border: 1px solid var(--color-divider);
  border-radius: var(--radius-control);
  overflow: hidden;
}

.campus-map--immersive {
  height: 100%;
  min-height: 100%;
  padding: 0;
  gap: 0;
  border: 0;
  border-radius: 0;
  background: #f1f4f7;
}

.campus-map--immersive .map-canvas-frame {
  /* 设计取景留白（按顺序避开左侧任务池与底部时间轴/图例） */
  --map-frame-pad-top: 72px;
  --map-frame-pad-right: 0px;
  --map-frame-pad-bottom: 112px;
  --map-frame-pad-left: 0px;
  /* 浮层实际避让量（运行时按浮层矩形实测写入，保证 SVG 不落在任何浮层下方） */
  --map-overlay-inset-top: 0px;
  --map-overlay-inset-right: 0px;
  --map-overlay-inset-bottom: 0px;
  --map-overlay-inset-left: 0px;
  flex: 1 1 auto;
  height: 100%;
  padding-block: calc(var(--map-frame-pad-top) + var(--map-overlay-inset-top))
    calc(var(--map-frame-pad-bottom) + var(--map-overlay-inset-bottom));
  padding-inline: calc(
      var(--map-frame-pad-left) + var(--map-overlay-inset-left)
    )
    calc(var(--map-frame-pad-right) + var(--map-overlay-inset-right));
  border: 0;
  border-radius: 0;
}

.map-canvas-frame.with-task-panel {
  --map-frame-pad-left: 328px;
}

@media (max-width: 1080px) {
  .campus-map--immersive .map-canvas-frame {
    --map-frame-pad-bottom: 48px;
  }

  .map-canvas-frame.with-task-panel {
    --map-frame-pad-left: 290px;
  }
}

.map-canvas-frame {
  width: 100%;
  overflow: hidden;
  border: 1px solid #dde3dd;
  border-radius: 8px;
  background: #f1f4f7;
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

/* 路径轻微流动动效 */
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

/* 缺车站点柔和红色脉冲光晕 */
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
    transform: scale(1.38);
  }
  100% {
    opacity: 0;
    transform: scale(1.38);
  }
}

.area-label {
  fill: #4f5d54;
  font-size: 15px;
  font-weight: var(--font-weight-strong);
  letter-spacing: 3px;
  paint-order: stroke;
  stroke: #ffffff;
  stroke-width: 4px;
  stroke-opacity: 0.9;
  pointer-events: none;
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
  stroke-opacity: 0.8;
  pointer-events: none;
}

.basemap-poi-label {
  font-size: 9.5px;
  font-weight: 600;
  pointer-events: none;
  paint-order: stroke;
  stroke: #ffffff;
  stroke-width: 2.5px;
  stroke-opacity: 0.88;
}

.basemap-poi-label--water {
  fill: #3b82f6;
}

.basemap-poi-label--park {
  fill: #4b7c50;
}

.basemap-poi-label--plaza {
  fill: #7a6d54;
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
  stroke-opacity: 0.9;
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
  font-variant-numeric: tabular-nums;
  pointer-events: none;
}

.depot-label {
  fill: #475569;
  font-size: 9px;
  font-weight: 700;
  pointer-events: none;
}

.north-label {
  fill: #0f172a;
  font-size: 9px;
  font-weight: 700;
  text-anchor: middle;
}

.scale-label {
  fill: #171717;
  font-size: 10px;
  font-weight: 600;
  font-variant-numeric: tabular-nums;
  text-anchor: start;
}

.scale-label--end {
  text-anchor: end;
}

.bubble-ratio-num {
  font-size: 9.5px;
  font-weight: 700;
  font-variant-numeric: tabular-nums;
  pointer-events: none;
}

.station-label text {
  fill: var(--color-text);
  font-size: 12px;
  font-weight: 600;
  font-variant-numeric: tabular-nums;
  paint-order: stroke;
  stroke: #ffffff;
  stroke-width: 3.5px;
  pointer-events: none;
}

.station-label text.station-label--real {
  font-size: 10px;
  font-weight: 600;
  fill: #334155;
  stroke-width: 3px;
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
  font-size: 9.5px;
  font-weight: 700;
  font-variant-numeric: tabular-nums;
  pointer-events: none;
}

.truck text {
  pointer-events: none;
  text-anchor: middle;
}

.truck-pill-text {
  font-size: 10px;
  font-weight: 600;
  font-variant-numeric: tabular-nums;
  fill: #0f172a;
}

.truck-code {
  font-size: 10.5px;
  font-weight: var(--font-weight-strong);
  fill: var(--color-text);
}

.truck-state {
  font-size: 8.5px;
  fill: var(--color-text-muted);
}

.truck--blocked .truck-pill-text,
.truck--blocked .truck-code {
  fill: #86198f;
}

.truck-frozen {
  font-size: 8.5px;
  font-weight: 600;
  fill: #86198f;
}

.truck-stale {
  font-size: 8.5px;
  fill: var(--color-text-muted);
}

.fault-mark {
  font-size: 12px;
  font-weight: 800;
  fill: #86198f;
}

.station:focus-visible,
.truck:focus-visible {
  outline: var(--focus-outline);
  outline-offset: var(--focus-outline-offset);
}

.station,
.truck {
  cursor: pointer;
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

/* 左上角独立图层开关胶囊条 */
.hud-layer-pills {
  position: absolute;
  top: 12px;
  left: 12px;
  z-index: 20;
  display: inline-flex;
  align-items: center;
  gap: 4px;
  padding: 4px;
  border: 1px solid rgb(226 232 240 / 90%);
  border-radius: 9999px;
  background: rgb(255 255 255 / 92%);
  backdrop-filter: blur(12px);
  box-shadow: 0 2px 10px rgb(15 23 42 / 7%);
}

.campus-map--immersive .hud-layer-pills,
.campus-map--immersive .hud-zoom-bar {
  top: 12px;
}

.campus-map--immersive .hud-legend {
  bottom: 84px;
}

.campus-map--immersive .corner-controls {
  bottom: 84px;
  right: 16px;
}

@media (max-width: 1080px) {
  .campus-map--immersive .hud-layer-pills,
  .campus-map--immersive .hud-zoom-bar {
    top: 10px;
  }

  .campus-map--immersive .hud-legend,
  .campus-map--immersive .corner-controls {
    bottom: 14px;
  }
}

.flow-pill-btn {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  height: 26px;
  padding: 0 9px;
  border: 1px solid transparent;
  border-radius: 9999px;
  background: transparent;
  color: #64748b;
  font-size: 11.5px;
  font-weight: 600;
  cursor: pointer;
  white-space: nowrap;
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

/* 右上角常驻缩放控件 */
.hud-zoom-bar {
  position: absolute;
  top: 12px;
  right: 12px;
  z-index: 20;
  display: inline-flex;
  align-items: center;
  gap: 3px;
  padding: 4px 6px;
  border: 1px solid rgb(226 232 240 / 90%);
  border-radius: 12px;
  background: rgb(255 255 255 / 92%);
  backdrop-filter: blur(12px);
  box-shadow: 0 2px 10px rgb(15 23 42 / 7%);
}

.zoom-hint {
  font-size: 10.5px;
  color: #64748b;
  white-space: nowrap;
  padding: 0 4px;
}

/* 左下角动态图例 */
.hud-legend {
  position: absolute;
  bottom: 14px;
  left: 12px;
  z-index: 20;
  display: inline-flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 10px;
  max-width: calc(100% - 88px);
  padding: 6px 10px;
  border: 1px solid rgb(226 232 240 / 90%);
  border-radius: 10px;
  background: rgb(255 255 255 / 92%);
  backdrop-filter: blur(12px);
  box-shadow: 0 2px 10px rgb(15 23 42 / 7%);
  font-size: 11px;
  color: #334155;
}

.legend-sep {
  width: 1px;
  height: 12px;
  background: #e2e8f0;
}

/* 右下角极简浮窗控件 */
.corner-controls {
  position: absolute;
  right: 16px;
  bottom: 16px;
  z-index: 20;
  display: flex;
  flex-direction: column;
  align-items: flex-end;
  gap: 8px;
}

.corner-popover {
  padding: 10px 12px;
  border: 1px solid rgb(226 232 240 / 85%);
  border-radius: 12px;
  background: rgb(255 255 255 / 92%);
  backdrop-filter: blur(12px);
  box-shadow: 0 4px 16px rgb(15 23 42 / 8%);
}

.popover-title {
  margin-bottom: 6px;
  font-size: 11px;
  font-weight: 600;
  color: #64748b;
}

.legend-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, auto));
  gap: 6px 14px;
  font-size: 11.5px;
  color: #334155;
}

.legend-item {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  white-space: nowrap;
}

.dot {
  width: 9px;
  height: 9px;
  border-radius: 9999px;
  border: 1.5px solid transparent;
}

.dot--normal {
  background: #f0f9ff;
  border-color: #0284c7;
}

.dot--dropoff {
  background: #f0f9ff;
  border-color: #0284c7;
}

.dot--backlog,
.dot--surplus {
  background: #f0fdf4;
  border-color: #16a34a;
}

.dot--shortage {
  background: #fef2f2;
  border-color: #dc2626;
}

.line {
  width: 14px;
  height: 3px;
  border-radius: 9999px;
}

.line--walk {
  background: repeating-linear-gradient(
    90deg,
    #64748b 0 4px,
    transparent 4px 7px
  );
}

.line--bike {
  background: #2563eb;
}

.line--dispatch {
  background: #ea580c;
}

.line--t1 {
  background: #ea580c;
}

.line--t2 {
  background: #d97706;
}

.line--t3 {
  background: #e11d48;
}

.layer-switches {
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.corner-bar {
  display: inline-flex;
  align-items: center;
  gap: 2px;
  padding: 4px;
  border: 1px solid rgb(226 232 240 / 85%);
  border-radius: 12px;
  background: rgb(255 255 255 / 92%);
  backdrop-filter: blur(12px);
  box-shadow: 0 2px 10px rgb(15 23 42 / 6%);
}

.corner-icon-btn {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 30px;
  min-height: 30px;
  height: 30px;
  padding: 0;
  border: 1px solid transparent;
  border-radius: 8px;
  background: transparent;
  color: #475569;
  cursor: pointer;
  transition:
    background-color 140ms ease,
    color 140ms ease;
}

.corner-icon-btn:hover:not(:disabled) {
  background: #f1f5f9;
  color: #0f172a;
}

.corner-icon-btn.is-active {
  background: #0f172a;
  color: #ffffff;
}

.corner-icon-btn:disabled {
  opacity: 0.35;
  cursor: not-allowed;
}

.corner-sep {
  width: 1px;
  height: 16px;
  margin: 0 2px;
  background: #e2e8f0;
}

.zoom-readout {
  min-width: 36px;
  text-align: center;
  font-size: 11px;
  font-weight: 600;
  color: #475569;
}

.map-footer {
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.map-toolbar {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}

.toolbar-group {
  display: inline-flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 6px;
}

.map-tool-btn {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  gap: 5px;
  min-height: 28px;
  height: 28px;
  padding: 0 9px;
  border: 1px solid #d4d8df;
  border-radius: 8px;
  background: var(--color-bg);
  color: var(--color-text-muted);
  font-size: 12px;
  line-height: 18px;
  font-weight: 500;
  cursor: pointer;
}

.map-tool-btn:hover:not(:disabled) {
  background: var(--color-surface);
  color: var(--color-text);
}

.map-tool-btn.is-active {
  background: #0f172a;
  border-color: #0f172a;
  color: #ffffff;
}

.map-tool-icon-btn {
  width: 28px;
  padding: 0;
}

.tool-icon {
  width: 14px;
  height: 14px;
  flex-shrink: 0;
}

.map-empty {
  margin: 0;
  padding: var(--space-6);
  color: var(--color-text-muted);
  text-align: center;
}
</style>
