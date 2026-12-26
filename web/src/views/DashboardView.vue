<script setup>
/**
 * 调度首页（全屏南信大离线地图 + 极简悬浮 HUD）
 * - 顶部悬浮条由 App.vue 渲染，本页每秒轮询 GET /api/dashboard 并同步 HUD 状态
 * - 底部悬浮仿真控制条：开始/暂停、单步 ±60s、1×/30×/60× 倍速、重置跳转（07:29 / 11:55 / 17:50）
 * - 右侧可折叠任务池：一键执行 Dijkstra 调度（POST /api/dispatch/execute）+ 人工上报缺口（POST /api/dispatch/report）
 * - 点击地图站点或调度车胶囊（或左上角迷你车条）弹出详情抽屉
 */
import { computed, onBeforeUnmount, onMounted, ref, watch } from "vue";
import {
  PanelRightClose,
  PanelRightOpen,
  Pause,
  Play,
  PlusCircle,
  RotateCcw,
  StepBack,
  StepForward,
  Truck,
  Zap,
} from "lucide-vue-next";
import {
  controlSimulation,
  executeDispatch,
  getDashboard,
  getMap,
  reportDispatch,
} from "../api";
import {
  formatCampusDateTime,
  syncDashboardToHud,
} from "../stores/appState";
import CampusMapSvg from "../components/CampusMapSvg.vue";
import StationDrawer from "../components/StationDrawer.vue";
import TruckDrawer from "../components/TruckDrawer.vue";

const POLL_MS = 1000;
const SPEED_OPTIONS = [1, 30, 60];
const RESET_PRESETS = [
  { time: "07:29", label: "07:29 早课前" },
  { time: "11:55", label: "11:55 午高峰" },
  { time: "17:50", label: "17:50 晚高峰" },
];

const SOURCE_LABELS = {
  EVENT: "作息事件",
  PATROL: "自动巡检",
  REPORT: "人工上报",
  MANUAL: "手动任务",
};

const STATE_LABELS = {
  WAITING: "待调度",
  EXECUTING: "执行中",
  COMPLETED: "已完成",
  CANCELLED: "已取消",
};

const URGENCY_LABELS = {
  HIGH: "高紧急",
  NORMAL: "普通",
  LOW: "低紧急",
};

const TRUCK_DOT_COLORS = ["#EA580C", "#D97706", "#E11D48"];

const campusMap = ref(null);
const dashboard = ref(null);
const loading = ref(true);
const loadError = ref("");

// 右侧任务池与抽屉状态
const taskPanelOpen = ref(true);
const selectedStationId = ref(null);
const selectedTruckId = ref(null);
const focusStationId = ref(null);
const focusNonce = ref(0);
const stationDrawerOpen = ref(false);
const truckDrawerOpen = ref(false);

// 操作反馈与表单
const simBusy = ref(false);
const dispatchBusy = ref(false);
const toast = ref(null);
let toastTimer = null;

const reportFormOpen = ref(false);
const reportStationId = ref(null);
const reportQuantity = ref(10);
const reportUrgency = ref("HIGH");
const reportNote = ref("");
const reportBusy = ref(false);

let pollTimer = null;
let inFlight = false;

const simulation = computed(() => dashboard.value?.simulation ?? null);
const stations = computed(() => dashboard.value?.stations ?? []);
const trucks = computed(() => dashboard.value?.trucks ?? []);
const tasks = computed(() => dashboard.value?.tasks ?? []);
const activeTripRoutes = computed(() => dashboard.value?.activeTripRoutes ?? []);

const isRunning = computed(() => simulation.value?.clock === "RUNNING");
const currentSpeed = computed(() => simulation.value?.speed ?? 30);

const waitingTaskCount = computed(
  () => tasks.value.filter((t) => t.state === "WAITING").length,
);

const simTimeLabel = computed(() => {
  const simAt = simulation.value?.simAt;
  if (!simAt) return "";
  const d = new Date(simAt);
  if (Number.isNaN(d.getTime())) return "";
  return new Intl.DateTimeFormat("zh-CN", {
    timeZone: "Asia/Shanghai",
    hour: "2-digit",
    minute: "2-digit",
    hourCycle: "h23",
  }).format(d);
});

const selectedStation = computed(
  () => stations.value.find((s) => s.id === selectedStationId.value) ?? null,
);

const selectedTruck = computed(
  () => trucks.value.find((t) => t.id === selectedTruckId.value) ?? null,
);

const selectedTruckRoute = computed(() => {
  const truck = selectedTruck.value;
  if (!truck) return null;
  return (
    activeTripRoutes.value.find(
      (r) =>
        (truck.activeTripId && r.tripId === truck.activeTripId) ||
        r.truckId === truck.id,
    ) ?? null
  );
});

watch(
  stations,
  (list) => {
    if (list.length > 0 && !list.some((s) => s.id === reportStationId.value)) {
      const shortage = list.find((s) => (s.gap ?? 0) > 0);
      reportStationId.value = (shortage ?? list[0]).id;
    }
  },
  { immediate: true },
);

function showToast(type, text) {
  toast.value = { type, text };
  if (toastTimer) clearTimeout(toastTimer);
  toastTimer = setTimeout(() => {
    toast.value = null;
  }, 4200);
}

async function fetchDashboard(silent = false) {
  if (inFlight) return;
  inFlight = true;
  if (!silent) loading.value = true;
  try {
    const snap = await getDashboard();
    dashboard.value = snap;
    syncDashboardToHud(snap);
    loadError.value = "";
  } catch (err) {
    loadError.value = err.message || "首页数据加载失败";
  } finally {
    inFlight = false;
    loading.value = false;
  }
}

async function initData() {
  loading.value = true;
  try {
    const [mapData, dashData] = await Promise.all([getMap(), getDashboard()]);
    campusMap.value = mapData;
    dashboard.value = dashData;
    syncDashboardToHud(dashData);
    loadError.value = "";
  } catch (err) {
    loadError.value = err.message || "初始化校园地图失败";
  } finally {
    loading.value = false;
  }
}

function syncPolling() {
  if (pollTimer) {
    clearInterval(pollTimer);
    pollTimer = null;
  }
  if (!isRunning.value) return;
  pollTimer = setInterval(() => {
    if (!document.hidden && !inFlight) {
      void fetchDashboard(true);
    }
  }, POLL_MS);
}

watch(isRunning, () => syncPolling(), { immediate: true });

/* ---------------------------- 仿真控制操作 ---------------------------- */

async function runSimControl(payload, successMsg) {
  if (simBusy.value) return;
  simBusy.value = true;
  try {
    await controlSimulation(payload);
    await fetchDashboard(true);
    if (successMsg) showToast("success", successMsg);
  } catch (err) {
    showToast("error", err.message || "仿真控制失败");
  } finally {
    simBusy.value = false;
  }
}

function togglePlayPause() {
  void runSimControl({ action: isRunning.value ? "PAUSE" : "START" });
}

function stepBack() {
  void runSimControl({ action: "STEP_BACK" });
}

function stepOnce() {
  void runSimControl({ action: "STEP" });
}

function changeSpeed(speed) {
  void runSimControl({ action: "CONFIG", speed });
}

function shiftSpeed(delta) {
  const idx = SPEED_OPTIONS.indexOf(currentSpeed.value);
  const base = idx >= 0 ? idx : 1;
  const nextIdx = Math.max(0, Math.min(SPEED_OPTIONS.length - 1, base + delta));
  if (nextIdx !== base) {
    changeSpeed(SPEED_OPTIONS[nextIdx]);
  }
}

/** 键盘快捷键：Space 开始/暂停，← 后退 1 分钟，→ 快进 1 分钟，↑/↓ 切换倍速 */
function onKeyDown(event) {
  if (event.ctrlKey || event.metaKey || event.altKey) return;
  const target = event.target;
  const tag = target?.tagName?.toUpperCase?.() || "";
  if (
    tag === "INPUT" ||
    tag === "TEXTAREA" ||
    tag === "SELECT" ||
    target?.isContentEditable
  ) {
    return;
  }

  if (event.code === "Space") {
    event.preventDefault();
    togglePlayPause();
  } else if (event.code === "ArrowRight") {
    event.preventDefault();
    stepOnce();
  } else if (event.code === "ArrowLeft") {
    event.preventDefault();
    stepBack();
  } else if (event.code === "ArrowUp") {
    event.preventDefault();
    shiftSpeed(1);
  } else if (event.code === "ArrowDown") {
    event.preventDefault();
    shiftSpeed(-1);
  }
}

function resetToPreset(preset) {
  void runSimControl(
    { action: "RESET", targetTime: preset.time },
    `已重置至 ${preset.label}`,
  );
}

/* ---------------------------- 调度任务池操作 ---------------------------- */

async function handleExecuteDispatch() {
  if (dispatchBusy.value) return;
  dispatchBusy.value = true;
  try {
    const plan = await executeDispatch({});
    const tripCount = plan?.trips?.length ?? 0;
    const bikes = plan?.totalBikes ?? 0;
    const dist = Math.round(plan?.totalDistanceM ?? 0);
    showToast(
      "success",
      `调度规划已执行：派出 ${tripCount} 趟，调运 ${bikes} 辆，总里程 ${dist} m`,
    );
    await fetchDashboard(true);
  } catch (err) {
    showToast("error", err.message || "当前无可调度任务或无可用运力");
  } finally {
    dispatchBusy.value = false;
  }
}

async function handleQuickReport() {
  if (reportBusy.value || !reportStationId.value) return;
  const qty = Number(reportQuantity.value);
  if (!Number.isInteger(qty) || qty < 1 || qty > 100) {
    showToast("error", "缺口数量请填写 1~100 的整数");
    return;
  }
  reportBusy.value = true;
  try {
    const created = await reportDispatch({
      stationId: reportStationId.value,
      quantity: qty,
      urgency: reportUrgency.value,
      note: reportNote.value.trim() || "人工上报缺口",
    });
    showToast("success", `已上报 ${created.stationName || "站点"} 缺口 ${created.quantity} 辆`);
    reportNote.value = "";
    reportFormOpen.value = false;
    await fetchDashboard(true);
  } catch (err) {
    showToast("error", err.message || "上报失败");
  } finally {
    reportBusy.value = false;
  }
}

/* ---------------------------- 地图与抽屉联动 ---------------------------- */

function onSelectStation(stationId) {
  selectedStationId.value = stationId;
  truckDrawerOpen.value = false;
  if (typeof window !== "undefined" && window.innerWidth <= 960) {
    taskPanelOpen.value = false;
  }
  stationDrawerOpen.value = true;
}

function onSelectTruck(truckId) {
  selectedTruckId.value = truckId;
  stationDrawerOpen.value = false;
  if (typeof window !== "undefined" && window.innerWidth <= 960) {
    taskPanelOpen.value = false;
  }
  truckDrawerOpen.value = true;
}

function focusTaskStation(task) {
  if (!task.stationId) return;
  selectedStationId.value = task.stationId;
  focusStationId.value = task.stationId;
  focusNonce.value += 1;
}

function truckShortNo(truck, idx) {
  const m = /(\d+)$/.exec(truck.code || "");
  return `#${(m ? m[1] : String(idx + 1)).padStart(2, "0")}`;
}

function onExternalRefresh() {
  void fetchDashboard(true);
}

onMounted(() => {
  window.addEventListener("campus-bike:refresh", onExternalRefresh);
  window.addEventListener("keydown", onKeyDown);
  void initData();
});

onBeforeUnmount(() => {
  if (pollTimer) clearInterval(pollTimer);
  if (toastTimer) clearTimeout(toastTimer);
  window.removeEventListener("campus-bike:refresh", onExternalRefresh);
  window.removeEventListener("keydown", onKeyDown);
});
</script>

<template>
  <div class="dashboard-stage">
    <!-- 顶部全局反馈提示 -->
    <Transition name="fade">
      <div
        v-if="toast"
        class="floating-toast"
        :class="toast.type === 'error' ? 'toast-error' : 'toast-success'"
        role="status"
      >
        {{ toast.text }}
      </div>
    </Transition>

    <div v-if="loadError" class="floating-toast toast-error" role="alert">
      {{ loadError }}
    </div>

    <!-- 全屏离线南信大校园地图 -->
    <CampusMapSvg
      :map="campusMap"
      :stations="stations"
      :trucks="trucks"
      :selected-station-id="selectedStationId"
      :selected-trip-route="selectedTruckRoute"
      :active-trip-routes="activeTripRoutes"
      :focus-station-id="focusStationId"
      :focus-nonce="focusNonce"
      :sim-at="simulation?.simAt ?? null"
      :paused="!isRunning"
      :sim-time-label="simTimeLabel"
      :immersive="true"
      :right-panel-open="taskPanelOpen"
      @select-station="onSelectStation"
      @select-truck="onSelectTruck"
    />

    <!-- 左上角图层条下方：迷你车队快捷条 -->
    <div v-if="trucks.length > 0" class="mini-fleet-strip" aria-label="调度车快捷入口">
      <Truck class="icon-xs muted-icon" />
      <button
        v-for="(truck, idx) in trucks"
        :key="truck.id"
        type="button"
        class="mini-truck-pill numeric"
        :class="{ 'is-active': truckDrawerOpen && selectedTruckId === truck.id }"
        @click="onSelectTruck(truck.id)"
      >
        <span
          class="truck-dot"
          :style="{ background: TRUCK_DOT_COLORS[idx % TRUCK_DOT_COLORS.length] }"
        />
        <span>{{ truckShortNo(truck, idx) }} · {{ truck.cargo }}/{{ truck.capacity }}</span>
      </button>
    </div>

    <!-- 右侧可折叠精简任务池 -->
    <aside v-if="taskPanelOpen" class="task-panel" aria-label="调度任务池">
      <header class="panel-head">
        <div>
          <h2>调度任务池</h2>
          <p class="panel-sub numeric">
            待调度 {{ waitingTaskCount }} · 共 {{ tasks.length }} 项
          </p>
        </div>
        <button
          type="button"
          class="collapse-btn"
          title="收起任务池"
          @click="taskPanelOpen = false"
        >
          <PanelRightClose class="icon-xs" />
        </button>
      </header>

      <div class="panel-actions">
        <button
          type="button"
          class="btn btn-accent btn-sm flex-1"
          :disabled="dispatchBusy"
          @click="handleExecuteDispatch"
        >
          <Zap class="icon-xs" />
          <span>{{ dispatchBusy ? "规划中…" : "执行调度" }}</span>
        </button>
        <button
          type="button"
          class="btn btn-sm"
          :class="{ 'btn-primary': reportFormOpen }"
          @click="reportFormOpen = !reportFormOpen"
        >
          <PlusCircle class="icon-xs" />
          <span>人工上报</span>
        </button>
      </div>

      <!-- 快捷人工上报表单 -->
      <form v-if="reportFormOpen" class="report-box" @submit.prevent="handleQuickReport">
        <label class="mini-field">
          <span>缺口站点</span>
          <select v-model="reportStationId" class="select">
            <option v-for="st in stations" :key="st.id" :value="st.id">
              {{ st.code }} {{ st.name }}（余 {{ st.onHand }}）
            </option>
          </select>
        </label>
        <div class="mini-row">
          <label class="mini-field">
            <span>需求量</span>
            <input
              v-model.number="reportQuantity"
              class="input numeric"
              type="number"
              min="1"
              max="100"
              required
            />
          </label>
          <label class="mini-field">
            <span>紧急度</span>
            <select v-model="reportUrgency" class="select">
              <option value="HIGH">高紧急</option>
              <option value="NORMAL">普通</option>
              <option value="LOW">低紧急</option>
            </select>
          </label>
        </div>
        <input
          v-model="reportNote"
          class="input"
          type="text"
          maxlength="120"
          placeholder="备注（如：早课突发缺车）"
        />
        <button type="submit" class="btn btn-primary btn-sm w-full" :disabled="reportBusy">
          {{ reportBusy ? "提交中…" : "确认上报" }}
        </button>
      </form>

      <!-- 任务列表 -->
      <div class="task-list-wrap">
        <p v-if="loading && !dashboard" class="empty-tip">加载中…</p>
        <p v-else-if="tasks.length === 0" class="empty-tip">
          当前暂无调度任务。启动仿真或点击“人工上报”生成任务。
        </p>
        <ul v-else class="task-list">
          <li
            v-for="task in tasks"
            :key="task.id"
            class="task-card"
            :class="{
              'is-selected': selectedStationId === task.stationId,
              'is-done': task.state === 'COMPLETED' || task.state === 'CANCELLED',
            }"
            @click="focusTaskStation(task)"
          >
            <div class="task-top">
              <span class="badge badge-info">
                {{ SOURCE_LABELS[task.source] ?? task.source }}
              </span>
              <strong class="task-station">
                {{ task.stationCode }} {{ task.stationName }}
              </strong>
              <span
                class="badge"
                :class="
                  task.state === 'WAITING'
                    ? 'badge-err'
                    : task.state === 'EXECUTING'
                      ? 'badge-warn'
                      : 'badge-ok'
                "
              >
                {{ STATE_LABELS[task.state] ?? task.state }}
              </span>
            </div>
            <div class="task-meta numeric">
              <span>需求 {{ task.quantity }} 辆 · 已送达 {{ task.delivered ?? 0 }} 辆</span>
              <span>{{ URGENCY_LABELS[task.urgency] ?? task.urgency }}</span>
            </div>
            <p v-if="task.note" class="task-note">{{ task.note }}</p>
            <p v-if="task.deadline" class="task-time numeric">
              截止 {{ formatCampusDateTime(task.deadline) }}
            </p>
          </li>
        </ul>
      </div>
    </aside>

    <button
      v-else
      type="button"
      class="expand-panel-btn"
      @click="taskPanelOpen = true"
    >
      <PanelRightOpen class="icon-xs" />
      <span>任务池</span>
      <span class="expand-count numeric">{{ waitingTaskCount }}</span>
    </button>

    <!-- 底部居中悬浮仿真控制条 -->
    <div class="bottom-dock" role="region" aria-label="仿真时间轴控制">
      <button
        type="button"
        class="dock-play-btn"
        :disabled="simBusy"
        title="空格键（Space）：开始 / 暂停仿真"
        @click="togglePlayPause"
      >
        <Pause v-if="isRunning" class="icon-xs" />
        <Play v-else class="icon-xs" />
        <span>{{ isRunning ? "暂停" : "开始" }}</span>
      </button>

      <button
        type="button"
        class="dock-btn numeric"
        :disabled="simBusy"
        title="左方向键（←）：回退 1 分钟快照"
        @click="stepBack"
      >
        <StepBack class="icon-xs" />
        <span>-60s</span>
      </button>

      <button
        type="button"
        class="dock-btn numeric"
        :disabled="simBusy"
        title="右方向键（→）：快进 60 仿真秒"
        @click="stepOnce"
      >
        <StepForward class="icon-xs" />
        <span>+60s</span>
      </button>

      <div class="speed-group" role="group" aria-label="仿真倍速" title="上下方向键（↑/↓）：切换倍速">
        <button
          v-for="sp in SPEED_OPTIONS"
          :key="sp"
          type="button"
          class="speed-pill numeric"
          :class="{ 'is-active': currentSpeed === sp }"
          :disabled="simBusy"
          @click="changeSpeed(sp)"
        >
          {{ sp }}×
        </button>
      </div>

      <span class="dock-sep" />

      <div class="preset-group" role="group" aria-label="场景时段重置">
        <RotateCcw class="icon-xs muted-icon" />
        <button
          v-for="preset in RESET_PRESETS"
          :key="preset.time"
          type="button"
          class="preset-btn numeric"
          :disabled="simBusy"
          @click="resetToPreset(preset)"
        >
          {{ preset.label }}
        </button>
      </div>
    </div>

    <!-- 右侧滑出站点与调度车详情抽屉（任务池展开时自动左移避让，互不重叠） -->
    <StationDrawer
      :open="stationDrawerOpen"
      :station="selectedStation"
      :offset-right="taskPanelOpen"
      @close="stationDrawerOpen = false"
      @reported="fetchDashboard(true)"
    />

    <TruckDrawer
      :open="truckDrawerOpen"
      :truck="selectedTruck"
      :route="selectedTruckRoute"
      :offset-right="taskPanelOpen"
      @close="truckDrawerOpen = false"
    />
  </div>
</template>

<style scoped>
.dashboard-stage {
  position: relative;
  width: 100%;
  height: 100dvh;
  overflow: hidden;
  background: #f1f4f7;
}

.floating-toast {
  position: fixed;
  top: 74px;
  left: 50%;
  transform: translateX(-50%);
  z-index: 55;
  padding: 8px 16px;
  border-radius: 9999px;
  font-size: 12.5px;
  font-weight: 600;
  box-shadow: 0 6px 20px rgb(15 23 42 / 14%);
  white-space: nowrap;
}

.toast-success {
  background: #0f172a;
  color: #ffffff;
}

.toast-error {
  background: #fef2f2;
  color: #b91c1c;
  border: 1px solid #fecaca;
}

.fade-enter-active,
.fade-leave-active {
  transition: opacity 180ms ease;
}
.fade-enter-from,
.fade-leave-to {
  opacity: 0;
}

/* 左上角迷你调度车条 */
.mini-fleet-strip {
  position: absolute;
  top: 120px;
  left: 16px;
  z-index: 22;
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 5px 8px;
  border: 1px solid rgb(226 232 240 / 90%);
  border-radius: 12px;
  background: rgb(255 255 255 / 92%);
  backdrop-filter: blur(12px);
  box-shadow: 0 2px 10px rgb(15 23 42 / 6%);
}

.mini-truck-pill {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  height: 26px;
  padding: 0 8px;
  border: 1px solid transparent;
  border-radius: 9999px;
  background: #f8fafc;
  color: #334155;
  font: inherit;
  font-size: 11.5px;
  font-weight: 600;
  cursor: pointer;
}

.mini-truck-pill:hover {
  background: #ffffff;
  border-color: #cbd5e1;
}

.mini-truck-pill.is-active {
  background: #fff7ed;
  border-color: #fdba74;
  color: #9a3412;
}

.truck-dot {
  width: 7px;
  height: 7px;
  border-radius: 9999px;
}

/* 右侧悬浮任务池 */
.task-panel {
  position: absolute;
  top: 76px;
  right: 16px;
  bottom: 84px;
  z-index: 25;
  width: 316px;
  display: flex;
  flex-direction: column;
  gap: 10px;
  padding: 14px;
  border: 1px solid rgb(226 232 240 / 92%);
  border-radius: 14px;
  background: rgb(255 255 255 / 94%);
  backdrop-filter: blur(12px);
  box-shadow: 0 6px 24px rgb(15 23 42 / 9%);
}

.panel-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 8px;
}

.panel-head h2 {
  font-size: 15px;
  font-weight: 700;
}

.panel-sub {
  margin-top: 2px;
  font-size: 11.5px;
  color: var(--color-text-muted);
}

.collapse-btn {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 28px;
  height: 28px;
  border: 1px solid var(--color-divider);
  border-radius: 8px;
  background: #ffffff;
  color: #475569;
  cursor: pointer;
}

.panel-actions {
  display: flex;
  gap: 8px;
}

.flex-1 {
  flex: 1;
}

.w-full {
  width: 100%;
}

.report-box {
  display: flex;
  flex-direction: column;
  gap: 8px;
  padding: 10px;
  border: 1px solid var(--color-divider);
  border-radius: 10px;
  background: var(--color-surface);
}

.mini-row {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 8px;
}

.mini-field {
  display: flex;
  flex-direction: column;
  gap: 3px;
  font-size: 11.5px;
  color: #475569;
}

.task-list-wrap {
  flex: 1 1 auto;
  min-height: 0;
  overflow-y: auto;
}

.empty-tip {
  padding: 24px 10px;
  text-align: center;
  font-size: 12.5px;
  color: var(--color-text-muted);
}

.task-list {
  display: flex;
  flex-direction: column;
  gap: 8px;
  margin: 0;
  padding: 0;
  list-style: none;
}

.task-card {
  display: flex;
  flex-direction: column;
  gap: 5px;
  padding: 10px;
  border: 1px solid var(--color-divider);
  border-radius: 10px;
  background: #ffffff;
  cursor: pointer;
  transition: border-color 140ms ease, background-color 140ms ease;
}

.task-card:hover {
  border-color: #94a3b8;
  background: #f8fafc;
}

.task-card.is-selected {
  border-color: #2563eb;
  background: #eff6ff;
}

.task-card.is-done {
  opacity: 0.65;
}

.task-top {
  display: flex;
  align-items: center;
  gap: 6px;
}

.task-station {
  flex: 1;
  font-size: 13px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.task-meta {
  display: flex;
  justify-content: space-between;
  font-size: 11.5px;
  color: #475569;
}

.task-note,
.task-time {
  font-size: 11px;
  color: var(--color-text-muted);
}

.expand-panel-btn {
  position: absolute;
  top: 76px;
  right: 16px;
  z-index: 25;
  display: inline-flex;
  align-items: center;
  gap: 7px;
  height: 36px;
  padding: 0 12px;
  border: 1px solid rgb(226 232 240 / 90%);
  border-radius: 12px;
  background: rgb(255 255 255 / 94%);
  backdrop-filter: blur(12px);
  box-shadow: 0 2px 10px rgb(15 23 42 / 7%);
  font: inherit;
  font-size: 12.5px;
  font-weight: 600;
  cursor: pointer;
}

.expand-count {
  padding: 1px 7px;
  border-radius: 9999px;
  background: #0f172a;
  color: #ffffff;
  font-size: 11px;
}

/* 底部悬浮仿真控制条 */
.bottom-dock {
  position: absolute;
  left: 50%;
  bottom: 16px;
  transform: translateX(-50%);
  z-index: 25;
  display: flex;
  align-items: center;
  gap: 10px;
  max-width: calc(100% - 32px);
  padding: 7px 12px;
  border: 1px solid rgb(226 232 240 / 90%);
  border-radius: 14px;
  background: rgb(255 255 255 / 95%);
  backdrop-filter: blur(12px);
  box-shadow: 0 6px 24px rgb(15 23 42 / 10%);
  overflow-x: auto;
}

.dock-play-btn,
.dock-btn {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  height: 32px;
  padding: 0 12px;
  border-radius: 8px;
  font: inherit;
  font-size: 12.5px;
  font-weight: 600;
  cursor: pointer;
  white-space: nowrap;
}

.dock-play-btn {
  border: 1px solid #0f172a;
  background: #0f172a;
  color: #ffffff;
}

.dock-btn {
  border: 1px solid var(--color-border);
  background: #ffffff;
  color: #0f172a;
}

.dock-play-btn:disabled,
.dock-btn:disabled,
.speed-pill:disabled,
.preset-btn:disabled {
  opacity: 0.45;
  cursor: not-allowed;
}

.speed-group {
  display: inline-flex;
  padding: 2px;
  border: 1px solid var(--color-divider);
  border-radius: 8px;
  background: var(--color-surface);
}

.speed-pill {
  height: 26px;
  padding: 0 8px;
  border: 0;
  border-radius: 6px;
  background: transparent;
  color: #64748b;
  font: inherit;
  font-size: 11.5px;
  font-weight: 600;
  cursor: pointer;
}

.speed-pill.is-active {
  background: #ffffff;
  color: #0f172a;
  box-shadow: 0 1px 2px rgb(15 23 42 / 12%);
}

.dock-sep {
  width: 1px;
  height: 22px;
  background: var(--color-divider);
  flex-shrink: 0;
}

.preset-group {
  display: inline-flex;
  align-items: center;
  gap: 5px;
}

.preset-btn {
  height: 28px;
  padding: 0 9px;
  border: 1px solid var(--color-divider);
  border-radius: 8px;
  background: var(--color-surface);
  color: #334155;
  font: inherit;
  font-size: 11.5px;
  font-weight: 500;
  white-space: nowrap;
  cursor: pointer;
}

.preset-btn:hover:not(:disabled) {
  background: #e2e8f0;
  color: #0f172a;
}

.muted-icon {
  color: var(--color-text-muted);
}

.icon-xs {
  width: 14px;
  height: 14px;
  flex-shrink: 0;
}

@media (max-width: 1080px) {
  .dashboard-stage {
    height: auto;
    min-height: 100dvh;
    overflow: visible;
    display: flex;
    flex-direction: column;
    gap: 12px;
    padding: 12px;
  }
  .mini-fleet-strip,
  .task-panel,
  .bottom-dock {
    position: static;
    transform: none;
    width: 100%;
    max-width: 100%;
  }
}
</style>
