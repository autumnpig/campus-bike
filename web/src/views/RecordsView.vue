<script setup>
/**
 * 调度记录查询页：
 * - 支持按来源（EVENT/PATROL/REPORT/MANUAL）、状态、关键字筛选调度方案
 * - 展示方案汇总（总搬运量、已送达、总里程）及每趟搬运明细（起点→终点、数量、距离、途径站点）
 * - 支持点击任意趟次展开途径路径详情并在南信大离线地图上预览贴路轨迹
 */
import { computed, onMounted, ref } from "vue";
import {
  ArrowRight,
  ChevronDown,
  ChevronRight,
  ClipboardList,
  Map as MapIcon,
  Search,
  X,
} from "lucide-vue-next";
import { getDispatchPlans, getMap, getStations } from "../api";
import { formatCampusDateTime } from "../stores/appState";
import CampusMapSvg from "../components/CampusMapSvg.vue";

const SOURCE_OPTIONS = [
  { value: "", label: "全部来源" },
  { value: "AUTO", label: "自动调度" },
  { value: "EVENT", label: "作息事件" },
  { value: "PATROL", label: "自动巡检" },
  { value: "REPORT", label: "人工上报" },
  { value: "MANUAL", label: "手动触发" },
];

const STATE_OPTIONS = [
  { value: "", label: "全部状态" },
  { value: "EXECUTING", label: "执行中" },
  { value: "COMPLETED", label: "已完成" },
  { value: "SUCCESS", label: "成功" },
  { value: "PENDING", label: "待执行" },
  { value: "FAILED", label: "失败" },
];

const SOURCE_LABELS = {
  AUTO: "自动调度",
  EVENT: "作息事件",
  PATROL: "自动巡检",
  REPORT: "人工上报",
  MANUAL: "手动触发",
};

const STATE_LABELS = {
  PENDING: "待执行",
  EXECUTING: "执行中",
  COMPLETED: "已完成",
  SUCCESS: "已完成",
  PARTIAL_SUCCESS: "部分完成",
  FAILED: "失败",
  CANCELLED: "已取消",
  RESERVED: "已预留",
  DEPARTED: "已发车",
};

const sourceFilter = ref("");
const stateFilter = ref("");
const keywordFilter = ref("");

const plans = ref([]);
const loading = ref(false);
const errorMsg = ref("");
const expandedPlanIds = ref(new Set());

// 路线地图预览弹窗
const campusMap = ref(null);
const stations = ref([]);
const previewTrip = ref(null);

const totalBikesSum = computed(() =>
  plans.value.reduce((sum, p) => sum + (p.totalBikes ?? 0), 0),
);
const totalDeliveredSum = computed(() =>
  plans.value.reduce((sum, p) => sum + (p.deliveredBikes ?? 0), 0),
);
const totalDistanceKm = computed(() => {
  const meters = plans.value.reduce((sum, p) => sum + (p.totalDistanceM ?? 0), 0);
  return (meters / 1000).toFixed(2);
});

const previewRoute = computed(() => {
  const trip = previewTrip.value;
  if (!trip) return null;
  return {
    tripId: trip.id,
    truckId: trip.truckId,
    truckCode: trip.truckCode,
    pickupStationId: trip.pickupStationId,
    pickupStationCode: trip.pickupStationCode,
    pickupStationName: trip.pickupStationName,
    nodeIds: trip.nodeIds ?? [],
    edgeLengthsM: trip.edgeLengthsM ?? [],
    pickupNodeIndex: trip.pickupNodeIndex ?? 0,
    distanceM: trip.distanceM ?? 0,
    traveledM: trip.traveledM ?? 0,
    stops: trip.stops ?? [],
  };
});

function stateBadgeClass(state) {
  if (state === "COMPLETED" || state === "SUCCESS") return "badge-ok";
  if (state === "EXECUTING" || state === "DEPARTED" || state === "PARTIAL_SUCCESS") {
    return "badge-warn";
  }
  if (state === "FAILED") return "badge-err";
  return "badge-info";
}

function togglePlan(planId) {
  const next = new Set(expandedPlanIds.value);
  if (next.has(planId)) {
    next.delete(planId);
  } else {
    next.add(planId);
  }
  expandedPlanIds.value = next;
}

function formatRouteStations(trip) {
  if (Array.isArray(trip.routeStationNames) && trip.routeStationNames.length > 0) {
    return trip.routeStationNames.join(" → ");
  }
  if (Array.isArray(trip.nodeIds) && trip.nodeIds.length > 0) {
    return trip.nodeIds.join(" → ");
  }
  return `${trip.pickupStationName || trip.pickupStationCode || "起点"} → ${trip.dropoffStationName || trip.dropoffStationCode || "终点"}`;
}

async function loadPlans() {
  loading.value = true;
  errorMsg.value = "";
  try {
    const params = {};
    if (sourceFilter.value) params.source = sourceFilter.value;
    if (stateFilter.value) params.state = stateFilter.value;
    if (keywordFilter.value.trim()) params.keyword = keywordFilter.value.trim();
    const list = await getDispatchPlans(params);
    plans.value = list ?? [];
    // 默认展开最新一条调度方案
    if (plans.value.length > 0 && expandedPlanIds.value.size === 0) {
      expandedPlanIds.value = new Set([plans.value[0].id]);
    }
  } catch (err) {
    errorMsg.value = err.message || "调度记录读取失败";
  } finally {
    loading.value = false;
  }
}

function resetFilters() {
  sourceFilter.value = "";
  stateFilter.value = "";
  keywordFilter.value = "";
  void loadPlans();
}

async function openMapPreview(trip) {
  previewTrip.value = trip;
  if (!campusMap.value) {
    try {
      const [m, st] = await Promise.all([getMap(), getStations()]);
      campusMap.value = m;
      stations.value = st ?? [];
    } catch {
      // ignore
    }
  }
}

onMounted(() => {
  void loadPlans();
});
</script>

<template>
  <div class="page-container">
    <header class="page-header">
      <div>
        <h1 class="page-title">调度记录查询</h1>
        <p class="page-subtitle">查看历史调度方案汇总、每趟搬运起终点、Dijkstra 最短路径与站点途经清单</p>
      </div>
    </header>

    <!-- 汇总 KPI -->
    <section class="summary-grid numeric">
      <div class="card kpi-card">
        <span class="kpi-label">调度方案数</span>
        <strong class="kpi-val">{{ plans.length }}</strong>
      </div>
      <div class="card kpi-card">
        <span class="kpi-label">累计计划调运（辆）</span>
        <strong class="kpi-val">{{ totalBikesSum }}</strong>
      </div>
      <div class="card kpi-card">
        <span class="kpi-label">累计实际送达（辆）</span>
        <strong class="kpi-val text-ok">{{ totalDeliveredSum }}</strong>
      </div>
      <div class="card kpi-card">
        <span class="kpi-label">累计调度里程（km）</span>
        <strong class="kpi-val">{{ totalDistanceKm }}</strong>
      </div>
    </section>

    <!-- 筛选栏 -->
    <section class="card">
      <form class="filter-row" @submit.prevent="loadPlans">
        <label class="filter-field">
          <span>触发来源</span>
          <select v-model="sourceFilter" class="select" @change="loadPlans">
            <option v-for="opt in SOURCE_OPTIONS" :key="opt.value" :value="opt.value">
              {{ opt.label }}
            </option>
          </select>
        </label>
        <label class="filter-field">
          <span>执行状态</span>
          <select v-model="stateFilter" class="select" @change="loadPlans">
            <option v-for="opt in STATE_OPTIONS" :key="opt.value" :value="opt.value">
              {{ opt.label }}
            </option>
          </select>
        </label>
        <label class="filter-field keyword-field">
          <span>关键字</span>
          <input
            v-model="keywordFilter"
            class="input"
            type="search"
            placeholder="搜索站名、车辆编号或方案号"
          />
        </label>
        <div class="filter-actions">
          <button type="submit" class="btn btn-primary">
            <Search class="icon-xs" />
            <span>筛选</span>
          </button>
          <button type="button" class="btn" @click="resetFilters">重置</button>
        </div>
      </form>
    </section>

    <!-- 调度方案列表 -->
    <section class="card">
      <div class="list-head">
        <ClipboardList class="icon-sm" />
        <h2>方案明细（按时间倒序）</h2>
      </div>

      <p v-if="errorMsg" class="alert alert-error">{{ errorMsg }}</p>
      <p v-else-if="loading" class="empty-state">加载中…</p>
      <p v-else-if="plans.length === 0" class="empty-state">
        暂无匹配的调度记录。可在调度首页点击“执行调度”生成新方案。
      </p>

      <div v-else class="plan-list">
        <article v-for="plan in plans" :key="plan.id" class="plan-item">
          <button
            type="button"
            class="plan-summary"
            :aria-expanded="expandedPlanIds.has(plan.id)"
            @click="togglePlan(plan.id)"
          >
            <span class="chevron">
              <ChevronDown v-if="expandedPlanIds.has(plan.id)" class="icon-sm" />
              <ChevronRight v-else class="icon-sm" />
            </span>

            <span class="plan-id numeric">方案 #{{ plan.id }}</span>
            <span class="badge badge-info">
              {{ SOURCE_LABELS[plan.source] ?? plan.source }}
            </span>
            <span class="badge" :class="stateBadgeClass(plan.state)">
              {{ STATE_LABELS[plan.state] ?? plan.state }}
            </span>

            <span class="plan-metrics numeric">
              调运 <strong>{{ plan.deliveredBikes ?? 0 }} / {{ plan.totalBikes ?? 0 }}</strong> 辆 ·
              里程 <strong>{{ Math.round(plan.totalDistanceM ?? 0) }} m</strong> ·
              共 <strong>{{ plan.trips?.length ?? 0 }}</strong> 趟
            </span>

            <span class="plan-time numeric">
              {{ formatCampusDateTime(plan.simAt || plan.createdAt) }}
            </span>
          </button>

          <!-- 展开趟次与途径路线详情 -->
          <div v-if="expandedPlanIds.has(plan.id)" class="trips-box">
            <p v-if="!plan.trips?.length" class="empty-state">该方案暂无趟次明细</p>
            <div v-else class="table-wrap">
              <table class="data-table">
                <thead>
                  <tr>
                    <th>趟次</th>
                    <th>调度车</th>
                    <th>搬运起终点</th>
                    <th class="num-col">数量</th>
                    <th class="num-col">路径距离</th>
                    <th>状态</th>
                    <th>途径站点 / 节点路径</th>
                    <th>操作</th>
                  </tr>
                </thead>
                <tbody>
                  <tr v-for="trip in plan.trips" :key="trip.id">
                    <td class="numeric">#{{ trip.tripNo }}</td>
                    <td class="numeric"><strong>{{ trip.truckCode }}</strong></td>
                    <td>
                      <span class="od-cell">
                        <span>{{ trip.pickupStationName || trip.pickupStationCode }}</span>
                        <ArrowRight class="icon-xs muted-icon" />
                        <span>{{ trip.dropoffStationName || trip.dropoffStationCode }}</span>
                      </span>
                    </td>
                    <td class="num-col">{{ trip.quantity }} 辆</td>
                    <td class="num-col">{{ Math.round(trip.distanceM ?? 0) }} m</td>
                    <td>
                      <span class="badge" :class="stateBadgeClass(trip.state)">
                        {{ STATE_LABELS[trip.state] ?? trip.state }}
                      </span>
                    </td>
                    <td class="route-path-cell">
                      {{ formatRouteStations(trip) }}
                    </td>
                    <td>
                      <button
                        v-if="trip.nodeIds?.length >= 2"
                        type="button"
                        class="btn btn-sm"
                        @click="openMapPreview(trip)"
                      >
                        <MapIcon class="icon-xs" />
                        <span>看路线</span>
                      </button>
                      <span v-else class="muted-text">—</span>
                    </td>
                  </tr>
                </tbody>
              </table>
            </div>
          </div>
        </article>
      </div>
    </section>

    <!-- 贴路轨迹地图预览弹窗 -->
    <Teleport to="body">
      <div v-if="previewTrip" class="modal-backdrop" @click.self="previewTrip = null">
        <section class="modal-card map-preview-modal" role="dialog" aria-modal="true" aria-label="趟次路线地图预览">
          <header class="modal-head">
            <div>
              <h2>
                趟次 #{{ previewTrip.tripNo }} · {{ previewTrip.truckCode }}（{{ previewTrip.quantity }} 辆）
              </h2>
              <p class="preview-sub">
                {{ previewTrip.pickupStationName || previewTrip.pickupStationCode }} →
                {{ previewTrip.dropoffStationName || previewTrip.dropoffStationCode }} ·
                总里程 {{ Math.round(previewTrip.distanceM ?? 0) }} m
              </p>
            </div>
            <button type="button" class="close-btn" @click="previewTrip = null">
              <X class="icon-sm" />
            </button>
          </header>

          <p class="route-banner">
            <strong>途径路线：</strong>{{ formatRouteStations(previewTrip) }}
          </p>

          <div class="preview-map-wrap">
            <CampusMapSvg
              :map="campusMap"
              :stations="stations"
              :trucks="[]"
              :speed="0"
              :selected-trip-route="previewRoute"
              :active-trip-routes="previewRoute ? [previewRoute] : []"
              :immersive="false"
            />
          </div>
        </section>
      </div>
    </Teleport>
  </div>
</template>

<style scoped>
.summary-grid {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 14px;
}

.kpi-card {
  display: flex;
  flex-direction: column;
  gap: 4px;
  padding: 16px 18px;
}

.kpi-label {
  font-size: 12.5px;
  color: var(--color-text-muted);
}

.kpi-val {
  font-size: 24px;
  font-weight: 700;
}

.text-ok {
  color: #15803d;
}

.filter-row {
  display: flex;
  align-items: flex-end;
  gap: 12px;
  flex-wrap: wrap;
}

.filter-field {
  display: flex;
  flex-direction: column;
  gap: 5px;
  font-size: 12px;
  color: #475569;
  min-width: 150px;
}

.keyword-field {
  flex: 1;
  min-width: 220px;
}

.filter-actions {
  display: inline-flex;
  gap: 8px;
}

.list-head {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-bottom: 14px;
}

.list-head h2 {
  font-size: 16px;
  font-weight: 700;
}

.plan-list {
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.plan-item {
  border: 1px solid var(--color-divider);
  border-radius: 10px;
  overflow: hidden;
  background: #ffffff;
}

.plan-summary {
  width: 100%;
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
  padding: 12px 14px;
  border: 0;
  background: var(--color-surface);
  color: var(--color-text);
  font: inherit;
  text-align: left;
  cursor: pointer;
  transition: background-color 140ms ease;
}

.plan-summary:hover {
  background: #f1f5f9;
}

.chevron {
  display: inline-flex;
  color: #64748b;
}

.plan-id {
  font-weight: 700;
  font-size: 14px;
}

.plan-metrics {
  font-size: 13px;
  color: #334155;
}

.plan-time {
  margin-left: auto;
  font-size: 12px;
  color: var(--color-text-muted);
}

.trips-box {
  padding: 8px 14px 14px;
  border-top: 1px solid var(--color-divider);
}

.od-cell {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  white-space: nowrap;
  font-weight: 500;
}

.route-path-cell {
  max-width: 340px;
  font-size: 12px;
  color: #475569;
  line-height: 1.5;
}

.muted-icon,
.muted-text {
  color: var(--color-text-muted);
}

.map-preview-modal {
  width: min(960px, 100%);
}

.modal-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 12px;
  margin-bottom: 12px;
}

.modal-head h2 {
  font-size: 16px;
  font-weight: 700;
}

.preview-sub {
  margin-top: 2px;
  font-size: 12.5px;
  color: var(--color-text-muted);
}

.close-btn {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 32px;
  height: 32px;
  border: 1px solid var(--color-divider);
  border-radius: 8px;
  background: #ffffff;
  color: #475569;
  cursor: pointer;
}

.route-banner {
  padding: 10px 12px;
  margin-bottom: 12px;
  border-radius: 8px;
  background: var(--color-surface);
  font-size: 12.5px;
  color: #334155;
}

.preview-map-wrap {
  width: 100%;
}

.icon-sm {
  width: 17px;
  height: 17px;
}

.icon-xs {
  width: 14px;
  height: 14px;
}

@media (max-width: 900px) {
  .summary-grid {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
}
</style>
