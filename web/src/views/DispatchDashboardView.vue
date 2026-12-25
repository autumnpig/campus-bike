<script setup lang="ts">
/**
 * 调度首页主视图（全屏真实南信大地图 + 4 区极简悬浮 HUD）。
 * - 地图铺满整个 100dvh 视口，默认零滚动条、释放 ≥75% 视野；
 * - 顶部悬浮条由 AdminLayout 承接，此处实时同步守恒与站况指标到 dashboardHudState；
 * - 左侧可折叠 300px 统一四级任务池，点击任务平滑居中高亮目标站点；
 * - 右侧默认完全隐藏，仅右上角保留极简迷你车条；点击站点气泡或车辆胶囊平滑滑出 340px 详情抽屉；
 * - 底部居中悬浮仿真控制 + 6 大潮汐时间轴；右下角独立极简地图工具按钮。
 */
import {
  computed,
  onBeforeUnmount,
  onMounted,
  ref,
  shallowRef,
  watch,
} from "vue";
import { PanelLeftOpen, Truck } from "lucide-vue-next";
import { ApiError, createLatestGuard } from "../api/client";
import { getCampusMap, getDashboard, getTripRoute } from "../api/reporting";
import type {
  CampusMap,
  DashboardSnapshot,
  EntityId,
  StationInventoryItem,
  TaskItem,
  TripRoute,
  TruckItem,
} from "../api/types";
import BottomSimTimelineBar from "../components/BottomSimTimelineBar.vue";
import CampusMapSvg from "../components/CampusMapSvg.vue";
import StationDrawer from "../components/StationDrawer.vue";
import TaskPoolPanel from "../components/TaskPoolPanel.vue";
import TruckDrawer from "../components/TruckDrawer.vue";
import { Alert } from "../components/ui/alert";
import { dashboardHudState } from "../stores/dashboardHudState";

interface UiError {
  message: string;
  requestId: string;
}

const POLL_INTERVAL_MS = 5_000;
const TRUCK_DOT_COLORS = ["#10B981", "#F59E0B", "#0EA5E9"] as const;

const dashboard = ref<DashboardSnapshot | null>(null);
const campusMap = ref<CampusMap | null>(null);
const loading = ref(true);
const loadError = ref<UiError | null>(null);
const lastSuccessAt = ref<Date | null>(null);

const leftCollapsed = ref(false);
const selectedTaskId = ref<EntityId | null>(null);
const selectedTruckId = ref<EntityId | null>(null);
const selectedStationId = ref<EntityId | null>(null);
const focusStationId = ref<EntityId | null>(null);
const focusNonce = ref(0);

const stationDrawerOpen = ref(false);
const truckDrawerOpen = ref(false);
const returnFocusTo = shallowRef<HTMLElement | null>(null);

const selectedTripRoute = ref<TripRoute | null>(null);
const activeTripRoutes = ref<TripRoute[]>([]);
const routeCapturedAt = ref<string | null>(null);
const routeLoading = ref(false);
const routeError = ref<string | null>(null);

const reducedMotion = ref(false);

const dataGuard = createLatestGuard();
const routeGuard = createLatestGuard();
const activeRoutesGuard = createLatestGuard();
let inFlight = false;
let pollTimer: ReturnType<typeof setInterval> | null = null;

const stations = computed<StationInventoryItem[]>(
  () => dashboard.value?.stations ?? [],
);
const trucks = computed<TruckItem[]>(() => dashboard.value?.trucks ?? []);
const tasks = computed<TaskItem[]>(() => dashboard.value?.activeTasks ?? []);

const countItems = computed(() => {
  const data = dashboard.value;
  return [
    { label: "站内（辆）", value: data ? String(data.atStation) : "读取中" },
    { label: "在途（辆）", value: data ? String(data.inTransit) : "读取中" },
    { label: "合计（辆）", value: data ? String(data.total) : "读取中" },
    { label: "总缺口（辆）", value: data ? String(data.totalGap) : "读取中" },
  ];
});

const selectedTask = computed(
  () => tasks.value.find((task) => task.id === selectedTaskId.value) ?? null,
);

const selectedTruck = computed(() => {
  const truckId = selectedTruckId.value ?? selectedTask.value?.truckId ?? null;
  return truckId
    ? (trucks.value.find((truck) => truck.id === truckId) ?? null)
    : null;
});

const linkedTaskForTruck = computed(() => {
  const truck = selectedTruck.value;
  if (!truck) {
    return null;
  }
  return tasks.value.find((task) => task.truckId === truck.id) ?? null;
});

const activeTripId = computed(() => selectedTruck.value?.activeTripId ?? null);

const selectedStation = computed(
  () =>
    stations.value.find(
      (station) => station.stationId === selectedStationId.value,
    ) ?? null,
);

const routeNotice = computed(() => {
  if (routeError.value) {
    return routeError.value;
  }
  if (selectedTask.value && !selectedTask.value.truckId) {
    return "选中任务尚未被车辆认领，暂无在途路线。";
  }
  if (selectedTask.value && !activeTripId.value) {
    return "选中任务的车辆当前没有活动趟次路线。";
  }
  return null;
});

const lastSuccessLabel = computed(() => {
  if (!lastSuccessAt.value) {
    return "";
  }
  return new Intl.DateTimeFormat("zh-CN", {
    hour: "2-digit",
    minute: "2-digit",
    second: "2-digit",
    hourCycle: "h23",
  }).format(lastSuccessAt.value);
});

function syncHudStore(snapshot: DashboardSnapshot) {
  let normal = 0;
  let backlog = 0;
  let shortage = 0;
  for (const st of snapshot.stations) {
    if (st.gap > 0) {
      shortage += 1;
    } else if ((st.availableSurplus ?? 0) > 0) {
      backlog += 1;
    } else {
      normal += 1;
    }
  }
  dashboardHudState.scenarioVersion = snapshot.scenarioVersion;
  dashboardHudState.simAt = snapshot.simAt;
  dashboardHudState.clock = snapshot.clock;
  dashboardHudState.mode = snapshot.mode;
  dashboardHudState.speed = snapshot.speed;
  dashboardHudState.configVersion = snapshot.configVersion;
  dashboardHudState.atStation = snapshot.atStation;
  dashboardHudState.inTransit = snapshot.inTransit;
  dashboardHudState.total = snapshot.total;
  dashboardHudState.totalGap = snapshot.totalGap;
  dashboardHudState.normalStations = normal;
  dashboardHudState.backlogStations = backlog;
  dashboardHudState.shortageStations = shortage;
}

function truckDotColor(truck: TruckItem, idx: number): string {
  if (truck.state === "BLOCKED") {
    return "#86198F";
  }
  return TRUCK_DOT_COLORS[idx % TRUCK_DOT_COLORS.length];
}

function truckShortLabel(truck: TruckItem, idx: number): string {
  const match = /(\d+)$/.exec(truck.code);
  const num = match
    ? match[1].padStart(2, "0")
    : String(idx + 1).padStart(2, "0");
  return `#${num}`;
}

function describeError(cause: unknown): UiError {
  if (cause instanceof ApiError) {
    return {
      message: cause.message || "请求失败",
      requestId: cause.requestId || "",
    };
  }
  return {
    message:
      cause instanceof Error && cause.message
        ? `请求失败：${cause.message}`
        : "请求失败",
    requestId: "",
  };
}

async function loadDashboardData(silent = false) {
  if (inFlight) {
    return;
  }
  inFlight = true;
  if (!silent) {
    loading.value = true;
  }
  const token = dataGuard.begin(dashboard.value?.roundId);
  try {
    const result = await dataGuard.guard(
      token,
      Promise.all([getDashboard(), getCampusMap()]),
    );
    if (!result) {
      return;
    }
    const [nextDashboard, nextMap] = result;
    if (nextDashboard.roundId !== nextMap.roundId) {
      loadError.value = {
        message: "首页与地图返回了不同轮次的数据，已忽略本次刷新。",
        requestId: "",
      };
      return;
    }
    dashboard.value = nextDashboard;
    campusMap.value = nextMap;
    syncHudStore(nextDashboard);
    lastSuccessAt.value = new Date();
    loadError.value = null;
    void loadActiveTruckRoutes(nextDashboard);
  } catch (cause) {
    if (dataGuard.isCurrent(token)) {
      loadError.value = describeError(cause);
    }
  } finally {
    inFlight = false;
    if (dataGuard.isCurrent(token)) {
      loading.value = false;
    }
  }
}

async function loadActiveTruckRoutes(snapshot: DashboardSnapshot) {
  const tripIds = Array.from(
    new Set(
      snapshot.trucks
        .map((t) => t.activeTripId)
        .filter((id): id is EntityId => Boolean(id)),
    ),
  );
  if (tripIds.length === 0) {
    activeRoutesGuard.reset();
    activeTripRoutes.value = [];
    return;
  }
  const token = activeRoutesGuard.begin(tripIds.join(","));
  try {
    const settled = await activeRoutesGuard.guard(
      token,
      Promise.allSettled(tripIds.map((id) => getTripRoute(id))),
    );
    if (!settled) {
      return;
    }
    const routes: TripRoute[] = [];
    for (const item of settled) {
      if (item.status === "fulfilled" && item.value) {
        routes.push(item.value);
      }
    }
    activeTripRoutes.value = routes;
    if (!routeCapturedAt.value) {
      routeCapturedAt.value = snapshot.simAt ?? null;
    }
  } catch {
    // 后台批量路线刷新失败不覆盖主界面错误条
  }
}

async function loadRoute(tripId: EntityId) {
  const token = routeGuard.begin(tripId);
  routeLoading.value = true;
  routeError.value = null;
  try {
    const route = await routeGuard.guard(token, getTripRoute(tripId));
    if (route) {
      selectedTripRoute.value = route;
      routeCapturedAt.value = dashboard.value?.simAt ?? null;
    }
  } catch (cause) {
    if (routeGuard.isCurrent(token)) {
      const info = describeError(cause);
      routeError.value = `无法加载趟次 ${tripId} 路线：${info.message}${
        info.requestId ? `（请求编号 ${info.requestId}）` : ""
      }`;
    }
  } finally {
    if (routeGuard.isCurrent(token)) {
      routeLoading.value = false;
    }
  }
}

function clearRoute() {
  routeGuard.reset();
  selectedTripRoute.value = null;
  routeCapturedAt.value = null;
  routeLoading.value = false;
  routeError.value = null;
}

function selectTask(taskId: EntityId) {
  selectedTaskId.value = taskId;
  selectedTruckId.value = null;
  truckDrawerOpen.value = false;
  const task = tasks.value.find((item) => item.id === taskId);
  if (task) {
    selectedStationId.value = task.stationId;
    focusStationId.value = task.stationId;
    focusNonce.value += 1;
  }
}

function openTruckDrawer(truckId: EntityId) {
  if (typeof document !== "undefined") {
    const active =
      document.activeElement instanceof HTMLElement &&
      document.activeElement !== document.body
        ? document.activeElement
        : null;
    returnFocusTo.value = active;
  }
  selectedTruckId.value = truckId;
  selectedTaskId.value = null;
  stationDrawerOpen.value = false;
  truckDrawerOpen.value = true;
}

function toggleTruckPopover(truckId: EntityId) {
  if (truckDrawerOpen.value && selectedTruck.value?.id === truckId) {
    truckDrawerOpen.value = false;
    return;
  }
  openTruckDrawer(truckId);
}

function openStationDrawer(stationId: EntityId) {
  if (typeof document === "undefined") {
    returnFocusTo.value = null;
  } else {
    const marker = document.querySelector<HTMLElement>(
      `[data-station-id="${stationId.replace(/"/g, '\\"')}"]`,
    );
    const active =
      document.activeElement instanceof HTMLElement &&
      document.activeElement !== document.body
        ? document.activeElement
        : null;
    returnFocusTo.value = marker ?? active;
  }
  selectedStationId.value = stationId;
  truckDrawerOpen.value = false;
  stationDrawerOpen.value = true;
}

function closeStationDrawer() {
  stationDrawerOpen.value = false;
}

function closeTruckDrawer() {
  truckDrawerOpen.value = false;
}

function focusLinkedTask(taskId: EntityId) {
  leftCollapsed.value = false;
  selectTask(taskId);
}

function refreshAfterAction() {
  void loadDashboardData(true);
}

function syncPolling() {
  if (pollTimer !== null) {
    clearInterval(pollTimer);
    pollTimer = null;
  }
  if (dashboard.value?.clock !== "RUNNING") {
    return;
  }
  pollTimer = setInterval(() => {
    if (typeof document !== "undefined" && document.hidden) {
      return;
    }
    if (inFlight) {
      return;
    }
    void loadDashboardData(true);
  }, POLL_INTERVAL_MS);
}

function onVisibilityChange() {
  if (
    typeof document !== "undefined" &&
    document.visibilityState === "visible" &&
    dashboard.value?.clock === "RUNNING" &&
    !inFlight
  ) {
    void loadDashboardData(true);
  }
}

function syncReducedMotion() {
  if (
    typeof window !== "undefined" &&
    typeof window.matchMedia === "function"
  ) {
    reducedMotion.value = window.matchMedia(
      "(prefers-reduced-motion: reduce)",
    ).matches;
  }
}

watch(activeTripId, (tripId) => {
  if (!tripId) {
    clearRoute();
    return;
  }
  selectedTripRoute.value = null;
  routeCapturedAt.value = null;
  void loadRoute(tripId);
});

watch(
  () => dashboard.value?.clock,
  () => {
    syncPolling();
  },
  { immediate: true },
);

function onSimulationUpdated() {
  void loadDashboardData(true);
}

onMounted(() => {
  syncReducedMotion();
  document.addEventListener("visibilitychange", onVisibilityChange);
  window.addEventListener(
    "campus-bike:simulation-updated",
    onSimulationUpdated,
  );
  syncPolling();
  void loadDashboardData();
});

onBeforeUnmount(() => {
  if (pollTimer !== null) {
    clearInterval(pollTimer);
    pollTimer = null;
  }
  document.removeEventListener("visibilitychange", onVisibilityChange);
  window.removeEventListener(
    "campus-bike:simulation-updated",
    onSimulationUpdated,
  );
  dataGuard.reset();
  routeGuard.reset();
  activeRoutesGuard.reset();
});
</script>

<template>
  <div class="hud-canvas">
    <!-- 无障碍与自动化测试统计节点（视觉由顶部 HUD 胶囊统一承载，避免重复占屏） -->
    <dl class="counts sr-only" aria-label="全校车辆统计">
      <div v-for="item in countItems" :key="item.label">
        <dt>{{ item.label }}</dt>
        <dd class="numeric">{{ item.value }}</dd>
      </div>
    </dl>
    <p class="sr-only" role="status">
      <span v-if="lastSuccessAt" class="numeric">
        最近成功更新 {{ lastSuccessLabel }}
      </span>
      <span v-else>尚未取得首页数据。</span>
    </p>

    <!-- 全屏底层真实南信大地图 -->
    <section class="map-stage" aria-labelledby="map-title">
      <h2 id="map-title" class="sr-only">校园地图</h2>

      <Alert
        v-if="loadError"
        variant="destructive"
        class="floating-error"
        role="alert"
      >
        首页数据刷新失败：{{ loadError.message }}
        <span v-if="loadError.requestId">
          （请求编号 {{ loadError.requestId }}）
        </span>
        <span class="keep-hint">已保留最近成功数据，请核实后再重试。</span>
      </Alert>

      <CampusMapSvg
        :map="campusMap"
        :stations="stations"
        :trucks="trucks"
        :selected-station-id="selectedStationId"
        :selected-trip-route="selectedTripRoute"
        :active-trip-routes="activeTripRoutes"
        :focus-station-id="focusStationId"
        :focus-nonce="focusNonce"
        :sim-at="dashboard?.simAt ?? null"
        :paused="dashboard?.clock === 'PAUSED'"
        :reduced-motion="reducedMotion"
        :route-captured-at="routeCapturedAt"
        :left-panel-collapsed="leftCollapsed"
        layout-mode="real-campus"
        :immersive="true"
        @select-station="openStationDrawer"
        @select-truck="openTruckDrawer"
      />
    </section>

    <!-- 左侧可折叠悬浮面板（300px） -->
    <div v-if="!leftCollapsed" class="hud-left">
      <TaskPoolPanel
        :tasks="tasks"
        :stations="stations"
        :trucks="trucks"
        :selected-task-id="selectedTaskId"
        :loading="loading"
        :error="loadError"
        :route-notice="routeNotice"
        :collapsible="true"
        @select-task="selectTask"
        @refresh="refreshAfterAction"
        @collapse="leftCollapsed = true"
      />
    </div>
    <button
      v-else
      type="button"
      class="hud-left-expand"
      aria-label="展开统一任务池"
      @click="leftCollapsed = false"
    >
      <PanelLeftOpen class="size-4 text-slate-700" aria-hidden="true" />
      <span>任务池</span>
      <span class="expand-count numeric">{{ tasks.length }}</span>
    </button>

    <!-- 右上角极简迷你调度车条（常驻可见，点击任意车辆在其正下方弹出详情浮窗） -->
    <div
      v-if="trucks.length > 0"
      class="mini-fleet-strip"
      role="group"
      aria-label="调度车快捷入口"
    >
      <Truck class="size-3.5 text-slate-400 shrink-0" aria-hidden="true" />
      <button
        v-for="(truck, idx) in trucks"
        :key="truck.id"
        type="button"
        class="mini-truck-pill"
        :class="{
          'is-active': truckDrawerOpen && selectedTruck?.id === truck.id,
        }"
        :aria-expanded="truckDrawerOpen && selectedTruck?.id === truck.id"
        :title="`查看 ${truck.code} 详情`"
        @click="toggleTruckPopover(truck.id)"
      >
        <span
          class="mini-truck-dot"
          :style="{ background: truckDotColor(truck, idx) }"
          aria-hidden="true"
        />
        <span class="numeric">
          {{ truckShortLabel(truck, idx) }} · {{ truck.cargo }}/{{
            truck.capacity
          }}
        </span>
      </button>
    </div>

    <!-- 底部居中悬浮条：仿真控制 + 6 大潮汐时间轴 -->
    <BottomSimTimelineBar
      :sim-at="dashboard?.simAt ?? null"
      @updated="refreshAfterAction"
    />

    <!-- 右侧滑出抽屉（默认完全隐藏，点站点或车辆后呼出） -->
    <StationDrawer
      :open="stationDrawerOpen"
      :station="selectedStation"
      :return-focus-to="returnFocusTo"
      @close="closeStationDrawer"
      @changed="refreshAfterAction"
    />

    <TruckDrawer
      :open="truckDrawerOpen"
      :truck="selectedTruck"
      :route="selectedTripRoute"
      :route-loading="routeLoading"
      :linked-task="linkedTaskForTruck"
      :return-focus-to="returnFocusTo"
      @close="closeTruckDrawer"
      @select-task="focusLinkedTask"
    />
  </div>
</template>

<style scoped>
.hud-canvas {
  position: relative;
  width: 100%;
  height: 100dvh;
  overflow: hidden;
  background: #f1f4f7;
}

.map-stage {
  position: relative;
  width: 100%;
  height: 100%;
}

.floating-error {
  position: absolute;
  top: 76px;
  left: 50%;
  z-index: 30;
  transform: translateX(-50%);
  max-width: min(560px, calc(100% - 64px));
}

.keep-hint {
  margin-left: 4px;
}

/* 左侧悬浮任务池（300px） */
.hud-left {
  position: absolute;
  top: 76px;
  left: 16px;
  bottom: 84px;
  z-index: 22;
  width: 300px;
  display: flex;
  flex-direction: column;
  pointer-events: none;
}

.hud-left > * {
  pointer-events: auto;
  height: 100%;
  max-height: 100% !important;
}

/* 折叠后的悬浮展开小按钮 */
.hud-left-expand {
  position: absolute;
  top: 76px;
  left: 16px;
  z-index: 22;
  display: inline-flex;
  align-items: center;
  gap: 8px;
  min-height: 38px;
  height: 38px;
  padding: 0 12px;
  border: 1px solid rgb(226 232 240 / 85%);
  border-radius: 12px;
  background: rgb(255 255 255 / 92%);
  backdrop-filter: blur(12px);
  box-shadow: 0 2px 10px rgb(15 23 42 / 7%);
  font-size: 12.5px;
  font-weight: 600;
  color: #0f172a;
  cursor: pointer;
}

.hud-left-expand:hover {
  background: #ffffff;
}

.expand-count {
  padding: 1px 6px;
  border-radius: 9999px;
  background: #0f172a;
  color: #ffffff;
  font-size: 11px;
  font-weight: 600;
}

/* 右上角极简迷你调度车条 */
.mini-fleet-strip {
  position: absolute;
  top: 76px;
  right: 16px;
  z-index: 22;
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 5px 8px;
  border: 1px solid rgb(226 232 240 / 85%);
  border-radius: 12px;
  background: rgb(255 255 255 / 90%);
  backdrop-filter: blur(12px);
  box-shadow: 0 2px 10px rgb(15 23 42 / 6%);
}

.mini-truck-pill {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  min-height: 26px;
  height: 26px;
  padding: 0 8px;
  border: 1px solid transparent;
  border-radius: 9999px;
  background: #f8fafc;
  color: #334155;
  font-size: 11.5px;
  font-weight: 600;
  cursor: pointer;
  transition:
    background-color 140ms ease,
    border-color 140ms ease;
}

.mini-truck-pill:hover {
  background: #ffffff;
  border-color: #cbd5e1;
}

.mini-truck-pill.is-active {
  background: #eff6ff;
  border-color: #93c5fd;
  color: #0f172a;
}

.mini-truck-dot {
  width: 7px;
  height: 7px;
  border-radius: 9999px;
  flex-shrink: 0;
}

.sr-only {
  position: absolute;
  width: 1px;
  height: 1px;
  margin: -1px;
  padding: 0;
  overflow: hidden;
  clip-path: inset(50%);
  white-space: nowrap;
  border: 0;
}

@media (max-width: 1080px) {
  .hud-canvas {
    height: auto;
    overflow: visible;
    display: grid;
    gap: 12px;
    padding: 12px;
  }

  .map-stage {
    height: 500px;
    border-radius: 12px;
    overflow: hidden;
    border: 1px solid #e2e8f0;
  }

  .hud-left,
  .hud-left-expand,
  .mini-fleet-strip {
    position: static;
    width: 100%;
    height: auto;
  }
}
</style>
