<script setup>
/**
 * 站点与基础配置管理页：
 * 1. 站点筛选列表 + 选中站点详情编辑（名称、容量、基础目标与三级阈值）+ 本地 ECharts 借还曲线
 * 2. 校园作息事件管理（列表、快捷启停、新增/编辑弹窗）
 * 3. 调度车队配置（片区、容量、启停）
 */
import { computed, onMounted, reactive, ref, watch } from "vue";
import { CalendarClock, Edit3, MapPin, Plus, Save, Search, Truck } from "lucide-vue-next";
import {
  getDashboard,
  getEvents,
  getStationRides,
  getStations,
  updateEvent,
  updateStation,
  updateTruck,
} from "../api";
import StationRidesChart from "../components/StationRidesChart.vue";
import EventModal from "../components/EventModal.vue";
import AppSelect from "../components/AppSelect.vue";

const AREAS = [
  { value: "WEST", label: "西苑" },
  { value: "CENTRAL", label: "中苑" },
  { value: "EAST", label: "东苑" },
];
const AREA_FILTERS = [{ value: null, label: "全部苑区" }, ...AREAS];

const KIND_LABELS = {
  CLASS_START: "上课",
  CLASS_END: "下课",
  MEAL: "饭点",
  LIBRARY_OPEN: "开馆",
  LIBRARY_CLOSE: "闭馆",
};

const WEEKDAY_LABELS = ["周一", "周二", "周三", "周四", "周五", "周六", "周日"];

const TRUCK_STATE_LABELS = {
  IDLE: "空闲",
  TO_PICKUP: "前往取车",
  LOADING: "装车中",
  IN_TRANSIT: "在途",
  UNLOADING: "卸车中",
};

/* ---------------------------- 1. 站点列表与编辑 ---------------------------- */

const filterArea = ref(null);
const filterKeyword = ref("");
const stations = ref([]);
const allStations = ref([]);
const stationsLoading = ref(false);
const stationsError = ref("");

const selectedId = ref(null);
const selectedStation = computed(
  () => stations.value.find((s) => s.id === selectedId.value) ?? null,
);

const editForm = reactive({
  name: "",
  capacity: 60,
  baseTarget: 24,
  urgentPct: 10,
  triggerPct: 20,
  clearPct: 40,
});
const stationSaving = ref(false);
const stationNotice = ref(null);

const rides = ref([]);
const ridesLoading = ref(false);
const ridesError = ref("");

function areaLabel(code) {
  return AREAS.find((a) => a.value === code)?.label ?? code;
}

async function loadStations() {
  stationsLoading.value = true;
  stationsError.value = "";
  try {
    const params = {};
    if (filterArea.value) params.area = filterArea.value;
    if (filterKeyword.value.trim()) params.keyword = filterKeyword.value.trim();
    const list = await getStations(params);
    stations.value = list ?? [];
    if (!filterArea.value && !filterKeyword.value.trim()) {
      allStations.value = stations.value;
    }
    if (!stations.value.some((s) => s.id === selectedId.value)) {
      selectedId.value = stations.value[0]?.id ?? null;
    }
  } catch (err) {
    stationsError.value = err.message || "站点列表读取失败";
  } finally {
    stationsLoading.value = false;
  }
}

function resetFilters() {
  filterArea.value = null;
  filterKeyword.value = "";
  void loadStations();
}

watch(
  selectedStation,
  (st) => {
    stationNotice.value = null;
    if (!st) return;
    editForm.name = st.name;
    editForm.capacity = st.capacity;
    editForm.baseTarget = st.baseTarget;
    editForm.urgentPct = st.urgentPct;
    editForm.triggerPct = st.triggerPct;
    editForm.clearPct = st.clearPct;
    void loadRides(st.id);
  },
  { immediate: true },
);

async function loadRides(stationId) {
  ridesLoading.value = true;
  ridesError.value = "";
  try {
    const res = await getStationRides(stationId);
    rides.value = res?.items ?? [];
  } catch (err) {
    rides.value = [];
    ridesError.value = err.message || "借还曲线读取失败";
  } finally {
    ridesLoading.value = false;
  }
}

async function saveStation() {
  const st = selectedStation.value;
  if (!st || stationSaving.value) return;
  stationNotice.value = null;

  const payload = {
    name: editForm.name.trim(),
    capacity: Number(editForm.capacity),
    baseTarget: Number(editForm.baseTarget),
    urgentPct: Number(editForm.urgentPct),
    triggerPct: Number(editForm.triggerPct),
    clearPct: Number(editForm.clearPct),
  };

  if (!payload.name) {
    stationNotice.value = { type: "error", text: "站名不能为空" };
    return;
  }
  if (!(payload.urgentPct < payload.triggerPct && payload.triggerPct < payload.clearPct)) {
    stationNotice.value = { type: "error", text: "阈值需满足：高紧急 < 触发 < 解除" };
    return;
  }

  stationSaving.value = true;
  try {
    const updated = await updateStation(st.id, payload);
    stations.value = stations.value.map((item) => (item.id === updated.id ? updated : item));
    allStations.value = allStations.value.map((item) => (item.id === updated.id ? updated : item));
    stationNotice.value = { type: "success", text: `已保存「${updated.name}」配置` };
  } catch (err) {
    stationNotice.value = { type: "error", text: err.message || "保存站点失败" };
  } finally {
    stationSaving.value = false;
  }
}

/* ---------------------------- 2. 作息事件管理 ---------------------------- */

const events = ref([]);
const eventsLoading = ref(false);
const eventsNotice = ref(null);
const eventModalOpen = ref(false);
const editingEvent = ref(null);

async function loadEvents() {
  eventsLoading.value = true;
  try {
    events.value = (await getEvents()) ?? [];
  } catch (err) {
    eventsNotice.value = { type: "error", text: err.message || "作息事件读取失败" };
  } finally {
    eventsLoading.value = false;
  }
}

function openCreateEvent() {
  editingEvent.value = null;
  eventModalOpen.value = true;
}

function openEditEvent(ev) {
  editingEvent.value = ev;
  eventModalOpen.value = true;
}

async function onEventSaved(saved) {
  eventModalOpen.value = false;
  eventsNotice.value = { type: "success", text: `已保存作息事件「${saved.name}」` };
  await loadEvents();
}

async function toggleEventEnabled(ev) {
  eventsNotice.value = null;
  try {
    const updated = await updateEvent(ev.id, {
      name: ev.name,
      kind: ev.kind,
      localTime: ev.localTime,
      leadMinutes: ev.leadMinutes,
      weekdays: ev.weekdays,
      enabled: !ev.enabled,
      targets: ev.targets,
    });
    events.value = events.value.map((item) => (item.id === updated.id ? updated : item));
    eventsNotice.value = {
      type: "success",
      text: `${updated.enabled ? "已启用" : "已停用"}「${updated.name}」`,
    };
  } catch (err) {
    eventsNotice.value = { type: "error", text: err.message || "切换状态失败" };
  }
}

function formatWeekdays(list) {
  if (!Array.isArray(list) || list.length === 0) return "—";
  return [...list]
    .sort((a, b) => a - b)
    .map((d) => WEEKDAY_LABELS[d - 1] ?? d)
    .join("、");
}

/* ---------------------------- 3. 调度车队配置 ---------------------------- */

const trucks = ref([]);
const truckDrafts = reactive({});
const truckSavingId = ref(null);
const truckNotice = ref(null);

async function loadTrucks() {
  try {
    const dash = await getDashboard();
    trucks.value = dash?.trucks ?? [];
    for (const t of trucks.value) {
      truckDrafts[t.id] = {
        area: t.area || "WEST",
        capacity: t.capacity ?? 20,
        enabled: t.enabled !== false,
      };
    }
  } catch (err) {
    truckNotice.value = { type: "error", text: err.message || "调度车读取失败" };
  }
}

async function saveTruck(truck) {
  const draft = truckDrafts[truck.id];
  if (!draft || truckSavingId.value !== null) return;
  truckSavingId.value = truck.id;
  truckNotice.value = null;
  try {
    const updated = await updateTruck(truck.id, {
      area: draft.area,
      capacity: Number(draft.capacity),
      enabled: Boolean(draft.enabled),
    });
    trucks.value = trucks.value.map((t) => (t.id === updated.id ? updated : t));
    truckDrafts[updated.id] = {
      area: updated.area,
      capacity: updated.capacity,
      enabled: updated.enabled,
    };
    truckNotice.value = { type: "success", text: `已保存调度车 ${updated.code} 配置` };
  } catch (err) {
    truckNotice.value = { type: "error", text: err.message || "保存调度车失败" };
  } finally {
    truckSavingId.value = null;
  }
}

onMounted(() => {
  void Promise.all([loadStations(), loadEvents(), loadTrucks()]);
});
</script>

<template>
  <div class="page-container">
    <header class="page-header">
      <div>
        <h1 class="page-title">站点与运行配置</h1>
        <p class="page-subtitle">管理 24 处校园站点容量与阈值、查看单站借还曲线、配置作息事件与调度车队</p>
      </div>
    </header>

    <!-- 一、站点管理 + 借还曲线 -->
    <section class="card">
      <div class="section-head">
        <div class="section-title">
          <MapPin class="icon-sm" />
          <h2>站点列表与阈值策略</h2>
        </div>
        <form class="filter-bar" @submit.prevent="loadStations">
          <AppSelect v-model="filterArea" :options="AREA_FILTERS" aria-label="苑区" @change="loadStations" />
          <input
            v-model="filterKeyword"
            class="input"
            type="search"
            placeholder="搜索站名或编号"
            aria-label="搜索站名或编号"
          />
          <button type="submit" class="btn btn-primary btn-sm">
            <Search class="icon-xs" />
            <span>查询</span>
          </button>
          <button type="button" class="btn btn-sm" @click="resetFilters">重置</button>
        </form>
      </div>

      <p v-if="stationsError" class="alert alert-error">{{ stationsError }}</p>

      <div class="stations-layout">
        <!-- 左侧站点表格 -->
        <div class="table-wrap station-table-box">
          <p v-if="stationsLoading" class="empty-state">加载中…</p>
          <p v-else-if="stations.length === 0" class="empty-state">未找到匹配站点</p>
          <table v-else class="data-table">
            <thead>
              <tr>
                <th>编号</th>
                <th>站点名称</th>
                <th>苑区</th>
                <th class="num-col">现存/容量</th>
                <th class="num-col">目标</th>
                <th class="num-col">缺口</th>
                <th class="num-col">阈值(%)</th>
              </tr>
            </thead>
            <tbody>
              <tr
                v-for="st in stations"
                :key="st.id"
                class="clickable-row"
                :class="{ 'is-selected': selectedId === st.id }"
                @click="selectedId = st.id"
              >
                <td class="numeric">{{ st.code }}</td>
                <td><strong>{{ st.name }}</strong></td>
                <td>{{ areaLabel(st.area) }}</td>
                <td class="num-col">{{ st.onHand }} / {{ st.capacity }}</td>
                <td class="num-col">{{ st.target }}</td>
                <td class="num-col">
                  <span v-if="st.gap > 0" class="badge badge-err">{{ st.gap }}</span>
                  <span v-else class="muted-text">0</span>
                </td>
                <td class="num-col">{{ st.urgentPct }}/{{ st.triggerPct }}/{{ st.clearPct }}</td>
              </tr>
            </tbody>
          </table>
        </div>

        <!-- 右侧选中站点详情 + 曲线 + 编辑 -->
        <div v-if="selectedStation" class="station-detail-col">
          <div class="detail-kpis numeric">
            <div class="mini-kpi">
              <span>当前站点</span>
              <strong>{{ selectedStation.code }} {{ selectedStation.name }}</strong>
            </div>
            <div class="mini-kpi">
              <span>现存 / 容量</span>
              <strong>{{ selectedStation.onHand }} / {{ selectedStation.capacity }}</strong>
            </div>
            <div class="mini-kpi">
              <span>当前目标 / 缺口</span>
              <strong>{{ selectedStation.target }} / {{ selectedStation.gap }}</strong>
            </div>
          </div>

          <StationRidesChart
            :station-name="selectedStation.name"
            :points="rides"
            :loading="ridesLoading"
            :error="ridesError"
          />

          <form class="edit-box" @submit.prevent="saveStation">
            <h3>编辑站点参数</h3>
            <div class="edit-grid">
              <label class="field">
                <span>站点名称</span>
                <input v-model="editForm.name" class="input" type="text" maxlength="64" required />
              </label>
              <label class="field">
                <span>车位容量</span>
                <input v-model.number="editForm.capacity" class="input numeric" type="number" min="10" max="300" required />
              </label>
              <label class="field">
                <span>基础目标</span>
                <input v-model.number="editForm.baseTarget" class="input numeric" type="number" min="1" max="300" required />
              </label>
              <label class="field">
                <span>高紧急阈值 (%)</span>
                <input v-model.number="editForm.urgentPct" class="input numeric" type="number" min="1" max="95" required />
              </label>
              <label class="field">
                <span>触发告警阈值 (%)</span>
                <input v-model.number="editForm.triggerPct" class="input numeric" type="number" min="2" max="98" required />
              </label>
              <label class="field">
                <span>解除告警阈值 (%)</span>
                <input v-model.number="editForm.clearPct" class="input numeric" type="number" min="3" max="100" required />
              </label>
            </div>
            <div class="edit-foot">
              <p
                v-if="stationNotice"
                class="inline-msg"
                :class="stationNotice.type === 'error' ? 'msg-err' : 'msg-ok'"
              >
                {{ stationNotice.text }}
              </p>
              <button type="submit" class="btn btn-primary btn-sm" :disabled="stationSaving">
                <Save class="icon-xs" />
                <span>{{ stationSaving ? "保存中…" : "保存站点配置" }}</span>
              </button>
            </div>
          </form>
        </div>
      </div>
    </section>

    <!-- 二、校园作息事件管理 -->
    <section class="card">
      <div class="section-head">
        <div class="section-title">
          <CalendarClock class="icon-sm" />
          <h2>校园作息事件管理</h2>
        </div>
        <button type="button" class="btn btn-primary btn-sm" @click="openCreateEvent">
          <Plus class="icon-xs" />
          <span>新增作息事件</span>
        </button>
      </div>

      <p
        v-if="eventsNotice"
        class="alert"
        :class="eventsNotice.type === 'error' ? 'alert-error' : 'alert-success'"
      >
        {{ eventsNotice.text }}
      </p>

      <div class="table-wrap">
        <p v-if="eventsLoading" class="empty-state">加载中…</p>
        <p v-else-if="events.length === 0" class="empty-state">暂无作息事件</p>
        <table v-else class="data-table">
          <thead>
            <tr>
              <th>事件名称</th>
              <th>类型</th>
              <th>时刻</th>
              <th class="num-col">提前(分)</th>
              <th>适用星期</th>
              <th>目标站点</th>
              <th>状态</th>
              <th class="action-cell">操作</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="ev in events" :key="ev.id">
              <td><strong>{{ ev.name }}</strong></td>
              <td>{{ KIND_LABELS[ev.kind] ?? ev.kind }}</td>
              <td class="numeric">{{ ev.localTime }}</td>
              <td class="num-col">{{ ev.leadMinutes }}</td>
              <td>{{ formatWeekdays(ev.weekdays) }}</td>
              <td>
                <span class="targets-summary">
                  {{ (ev.targets ?? []).map((t) => `${t.stationName || t.stationCode}(${t.targetValue})`).join("、") || "—" }}
                </span>
              </td>
              <td>
                <span class="badge" :class="ev.enabled ? 'badge-ok' : ''">
                  {{ ev.enabled ? "已启用" : "已停用" }}
                </span>
              </td>
              <td class="action-cell">
                <div class="event-actions">
                  <button type="button" class="event-action" @click="openEditEvent(ev)">
                    <Edit3 class="icon-xs" aria-hidden="true" />
                    编辑
                  </button>
                  <button
                    type="button"
                    class="event-action"
                    :class="ev.enabled ? 'disable-event' : 'enable-event'"
                    @click="toggleEventEnabled(ev)"
                  >
                    {{ ev.enabled ? "停用" : "启用" }}
                  </button>
                </div>
              </td>
            </tr>
          </tbody>
        </table>
      </div>
    </section>

    <!-- 三、调度车队配置 -->
    <section class="card">
      <div class="section-head">
        <div class="section-title">
          <Truck class="icon-sm" />
          <h2>调度车队配置</h2>
        </div>
      </div>

      <p
        v-if="truckNotice"
        class="alert"
        :class="truckNotice.type === 'error' ? 'alert-error' : 'alert-success'"
      >
        {{ truckNotice.text }}
      </p>

      <div class="table-wrap">
        <p v-if="trucks.length === 0" class="empty-state">暂无调度车辆数据</p>
        <table v-else class="data-table">
          <thead>
            <tr>
              <th>车辆编号</th>
              <th>当前状态</th>
              <th>当前位置</th>
              <th class="num-col">在途载货</th>
              <th>负责苑区</th>
              <th>单车载量（辆）</th>
              <th>启停</th>
              <th>操作</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="t in trucks" :key="t.id">
              <td class="numeric"><strong>{{ t.code }}</strong></td>
              <td>
                <span class="badge" :class="t.state === 'IDLE' ? 'badge-ok' : 'badge-warn'">
                  {{ TRUCK_STATE_LABELS[t.state] ?? t.state }}
                </span>
              </td>
              <td class="numeric">{{ t.nodeCode }}</td>
              <td class="num-col">{{ t.cargo }} / {{ t.capacity }}</td>
              <td>
                <AppSelect
                  v-model="truckDrafts[t.id].area"
                  :options="AREAS"
                  :aria-label="t.code + ' 负责苑区'"
                  compact
                />
              </td>
              <td>
                <input
                  v-model.number="truckDrafts[t.id].capacity"
                  class="input numeric compact-input"
                  type="number"
                  min="1"
                  max="30"
                />
              </td>
              <td>
                <label class="inline-check">
                  <input v-model="truckDrafts[t.id].enabled" type="checkbox" />
                  <span>{{ truckDrafts[t.id].enabled ? "启用" : "停用" }}</span>
                </label>
              </td>
              <td>
                <button
                  type="button"
                  class="btn btn-primary btn-sm"
                  :disabled="truckSavingId === t.id"
                  @click="saveTruck(t)"
                >
                  <Save class="icon-xs" />
                  <span>{{ truckSavingId === t.id ? "保存中…" : "保存" }}</span>
                </button>
              </td>
            </tr>
          </tbody>
        </table>
      </div>
    </section>

    <EventModal
      :open="eventModalOpen"
      :event="editingEvent"
      :stations="allStations.length ? allStations : stations"
      @close="eventModalOpen = false"
      @saved="onEventSaved"
    />
  </div>
</template>

<style scoped>
.section-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
  margin-bottom: 14px;
}

.section-title {
  display: inline-flex;
  align-items: center;
  gap: 8px;
}

.section-title h2 {
  font-size: 16px;
  font-weight: 700;
}

.filter-bar {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}

.stations-layout {
  display: grid;
  grid-template-columns: minmax(0, 1.15fr) minmax(360px, 1fr);
  gap: 18px;
  align-items: start;
}

.station-table-box {
  max-height: 580px;
  overflow-y: auto;
  border: 1px solid var(--color-divider);
  border-radius: var(--radius-sm);
}

.clickable-row {
  cursor: pointer;
}

.station-detail-col {
  display: flex;
  flex-direction: column;
  gap: 14px;
}

.detail-kpis {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 8px;
}

.mini-kpi {
  padding: 10px 12px;
  border: 1px solid var(--color-divider);
  border-radius: 8px;
  background: var(--color-surface);
  display: flex;
  flex-direction: column;
  gap: 2px;
}

.mini-kpi span {
  font-size: 11.5px;
  color: var(--color-text-muted);
}

.mini-kpi strong {
  font-size: 14px;
}

.edit-box {
  display: flex;
  flex-direction: column;
  gap: 12px;
  padding: 14px;
  border: 1px solid var(--color-divider);
  border-radius: var(--radius-md);
  background: #ffffff;
}

.edit-box h3 {
  font-size: 14px;
  font-weight: 600;
}

.edit-grid {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 10px;
}

.field {
  display: flex;
  flex-direction: column;
  gap: 4px;
  font-size: 12px;
  color: #475569;
}

.edit-foot {
  display: flex;
  align-items: center;
  justify-content: flex-end;
  gap: 12px;
}

.inline-msg {
  font-size: 12.5px;
  margin-right: auto;
}
.msg-ok {
  color: #15803d;
}
.msg-err {
  color: #b91c1c;
}

.targets-summary {
  display: inline-block;
  max-width: 260px;
  font-size: 12px;
  color: #475569;
}

.data-table .action-cell {
  width: 1%;
  text-align: center;
}

.event-actions {
  display: flex;
  justify-content: center;
  gap: 4px;
}

.event-action {
  --hover-bg: var(--color-transit-bg);
  display: inline-flex;
  align-items: center;
  gap: 5px;
  min-height: 32px;
  padding: 0 9px;
  border: 0;
  border-radius: var(--radius-sm);
  background: transparent;
  color: #1d4ed8;
  font: inherit;
  font-weight: 500;
  white-space: nowrap;
  cursor: pointer;
}

.disable-event {
  --hover-bg: var(--color-shortage-bg);
  color: #b91c1c;
}

.enable-event {
  --hover-bg: var(--color-normal-bg);
  color: #15803d;
}

.event-action:hover,
.event-action:focus-visible {
  background: var(--hover-bg);
}

.compact-input {
  height: 30px;
  width: 82px;
}

.inline-check {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  font-size: 12.5px;
  cursor: pointer;
}

.muted-text {
  color: var(--color-text-muted);
}

.icon-sm {
  width: 18px;
  height: 18px;
  color: #475569;
}

.icon-xs {
  width: 14px;
  height: 14px;
}

@media (max-width: 1080px) {
  .stations-layout {
    grid-template-columns: 1fr;
  }
  .edit-grid {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
}
</style>
