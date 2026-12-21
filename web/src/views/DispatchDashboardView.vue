<script setup lang="ts">
/**
 * 调度首页主视图（T-29）。
 * - 并行加载 /dashboard 与 /map，展示全校站内、在途、合计与总缺口 KPI；
 * - 地图与统一任务池联动：选中任务或活动车辆时按 /trips/{id}/route 拉取路线；
 * - 站点详情通过侧栏切换，关闭后保留选中项并恢复焦点；
 * - 仿真 RUNNING 且页面可见时按固定周期静默刷新，全部异步响应经 createLatestGuard
 *   丢弃旧轮次或乱序结果；请求失败保留最后一次成功快照与更新时间。
 * - 页面标题由根壳 AdminLayout 统一渲染，本视图不修改库存、不提供逐单确认执行。
 */
import {
  computed,
  onBeforeUnmount,
  onMounted,
  ref,
  shallowRef,
  watch,
} from "vue";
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
import CampusMapSvg from "../components/CampusMapSvg.vue";
import StationDrawer from "../components/StationDrawer.vue";
import TaskPoolPanel from "../components/TaskPoolPanel.vue";

interface UiError {
  message: string;
  requestId: string;
}

const POLL_INTERVAL_MS = 5_000;

const dashboard = ref<DashboardSnapshot | null>(null);
const campusMap = ref<CampusMap | null>(null);
const loading = ref(true);
const loadError = ref<UiError | null>(null);
const lastSuccessAt = ref<Date | null>(null);

const selectedTaskId = ref<EntityId | null>(null);
const selectedTruckId = ref<EntityId | null>(null);
const selectedStationId = ref<EntityId | null>(null);
const drawerOpen = ref(false);
const returnFocusTo = shallowRef<HTMLElement | null>(null);

const selectedTripRoute = ref<TripRoute | null>(null);
const routeCapturedAt = ref<string | null>(null);
const routeLoading = ref(false);
const routeError = ref<string | null>(null);

const reducedMotion = ref(false);

const dataGuard = createLatestGuard();
const routeGuard = createLatestGuard();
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
    lastSuccessAt.value = new Date();
    loadError.value = null;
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
  const task = tasks.value.find((item) => item.id === taskId);
  if (task) {
    selectedStationId.value = task.stationId;
  }
}

function selectTruck(truckId: EntityId) {
  selectedTruckId.value = truckId;
  selectedTaskId.value = null;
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
    // 优先恢复至被选中的地图站点标记，避免指针点击地图后关闭侧栏焦点跳回无关按钮。
    returnFocusTo.value = marker ?? active;
  }
  selectedStationId.value = stationId;
  drawerOpen.value = true;
}

function closeStationDrawer() {
  drawerOpen.value = false;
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
});
</script>

<template>
  <div class="dashboard-view">
    <dl class="counts" aria-label="全校车辆统计">
      <div v-for="item in countItems" :key="item.label">
        <dt>{{ item.label }}</dt>
        <dd class="numeric">{{ item.value }}</dd>
      </div>
    </dl>
    <p class="freshness" role="status">
      <span v-if="lastSuccessAt" class="numeric">
        最近成功更新 {{ lastSuccessLabel }}
      </span>
      <span v-else>尚未取得首页数据。</span>
    </p>
    <p v-if="loadError" class="load-error" role="alert">
      首页数据刷新失败：{{ loadError.message }}
      <span v-if="loadError.requestId">
        （请求编号 {{ loadError.requestId }}）
      </span>
      <span class="keep-hint">已保留最近成功数据，请核实后再重试。</span>
    </p>

    <div class="dashboard">
      <section class="panel map" aria-labelledby="map-title">
        <div class="map-head">
          <h2 id="map-title">校园地图</h2>
          <span v-if="routeLoading" class="map-loading" role="status">
            路线读取中…
          </span>
        </div>
        <CampusMapSvg
          :map="campusMap"
          :stations="stations"
          :trucks="trucks"
          :selected-station-id="selectedStationId"
          :selected-trip-route="selectedTripRoute"
          :sim-at="dashboard?.simAt ?? null"
          :paused="dashboard?.clock === 'PAUSED'"
          :reduced-motion="reducedMotion"
          :route-captured-at="routeCapturedAt"
          @select-station="openStationDrawer"
          @select-truck="selectTruck"
        />
      </section>

      <TaskPoolPanel
        :tasks="tasks"
        :stations="stations"
        :trucks="trucks"
        :selected-task-id="selectedTaskId"
        :loading="loading"
        :error="loadError"
        :route-notice="routeNotice"
        @select-task="selectTask"
        @refresh="refreshAfterAction"
      />
    </div>

    <StationDrawer
      :open="drawerOpen"
      :station="selectedStation"
      :return-focus-to="returnFocusTo"
      @close="closeStationDrawer"
      @changed="refreshAfterAction"
    />
  </div>
</template>

<style scoped>
.dashboard-view {
  display: grid;
  gap: var(--space-4);
  min-width: 0;
}

.counts,
.dashboard {
  display: grid;
  gap: var(--space-4);
  min-width: 0;
}

.counts {
  grid-template-columns: repeat(4, 1fr);
  margin: 0;
}

.counts div,
.panel {
  padding: var(--space-4);
  border: 1px solid var(--color-divider);
  border-radius: var(--radius-control);
}

.counts dt {
  color: var(--color-text-muted);
}

.counts dd {
  margin: 0;
  font-size: var(--font-size-metric);
  line-height: var(--line-height-metric);
}

.freshness {
  margin: 0;
  color: var(--color-text-muted);
  font-size: var(--font-size-caption);
  line-height: var(--line-height-caption);
}

.load-error {
  margin: 0;
  color: var(--color-shortage);
  font-size: var(--font-size-caption);
  line-height: var(--line-height-caption);
  overflow-wrap: anywhere;
}

.keep-hint {
  margin-left: var(--space-1);
}

.dashboard {
  grid-template-columns: minmax(0, 1fr) 340px;
}

.map {
  display: flex;
  flex-direction: column;
  min-width: 0;
  min-height: 440px;
  background: var(--color-surface);
}

.map-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--space-2);
}

.map-loading {
  color: var(--color-text-muted);
  font-size: var(--font-size-caption);
  line-height: var(--line-height-caption);
}

.map-head + * {
  margin-top: var(--space-2);
}

@media (min-width: 1600px) {
  .dashboard-view,
  .counts,
  .dashboard {
    gap: var(--space-6);
  }

  .dashboard {
    grid-template-columns: minmax(0, 1fr) 420px;
  }

  .map {
    min-height: 620px;
  }
}

@media (max-width: 900px) {
  .dashboard {
    grid-template-columns: minmax(0, 1fr);
  }
}

@media (max-width: 640px) {
  .counts {
    grid-template-columns: repeat(2, 1fr);
  }
}
</style>
