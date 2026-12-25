<script setup lang="ts">
/**
 * 调度记录视图（T-32）。
 * - 顶部按校园日期范围（换算 +08:00）、来源与方案状态筛选方案；
 * - 方案 → 趟次 → 任务分配 → 执行批次逐级展开，区分受理状态与实际送达量；
 * - 失败批次展示脱敏失败尝试、retryCount/3 额度与故障冻结载货；
 * - 活动轮次支持人工重试与撤销方案（含反向补偿追踪），历史回放只读；
 * - 已结算方案展示四项效果归因；选中趟次复用离线地图展示原版本路线；
 * - 所有跨轮次请求使用 createLatestGuard() 隔离，切换/退出回放立即作废旧轮次响应。
 */
import { computed, onBeforeUnmount, onMounted, reactive, ref } from "vue";
import {
  ApiError,
  ApiTimeoutError,
  createLatestGuard,
  type LatestGuard,
} from "../api/client";
import {
  getBatch,
  getPlan,
  getPlanProgress,
  getReversal,
  listPlans,
  retryBatch,
  revokePlan,
} from "../api/dispatch";
import {
  getCampusMap,
  getDashboard,
  getOperationResult,
  getPlanEffects,
  getTripRoute,
  listAuditLogs,
} from "../api/reporting";
import { listSimulationRounds } from "../api/simulation";
import {
  PLAN_STATES,
  SOURCES,
  type AuditLogItem,
  type AuditLogQuery,
  type BatchDetail,
  type BatchState,
  type BatchSummary,
  type CampusMap,
  type DashboardSnapshot,
  type EntityId,
  type OperationResult,
  type PlanDetail,
  type PlanEffects,
  type PlanProgress,
  type PlanQuery,
  type PlanState,
  type PlanSummary,
  type ReversalDetail,
  type ReverseState,
  type SimulationRoundItem,
  type Source,
  type Stage,
  type TripAllocationSummary,
  type TripDetail,
  type TripRoute,
  type TripState,
} from "../api/types";
import CampusMapSvg from "../components/CampusMapSvg.vue";
import ComparisonExperimentPanel from "../components/ComparisonExperimentPanel.vue";
import PlanEffectsPanel from "../components/PlanEffectsPanel.vue";
import RoundReplayBar from "../components/RoundReplayBar.vue";

/* ------------------------------ 文案字典 ------------------------------ */

const SOURCE_LABELS: Record<Source, string> = {
  EVENT: "作息事件",
  PATROL: "巡检",
  REPORT: "上报",
  MANUAL: "手动发起",
  COMPENSATION: "反向补偿",
};

const PLAN_STATE_LABELS: Record<PlanState, string> = {
  PENDING: "待执行",
  EXECUTING: "执行中",
  SUCCESS: "成功",
  PARTIAL_SUCCESS: "部分成功",
  FAILED: "失败",
};

const TRIP_STATE_LABELS: Record<TripState, string> = {
  RESERVED: "已预留",
  DEPARTED: "已发车",
  COMPLETED: "已完成",
  CANCELLED: "已取消",
  BLOCKED: "故障冻结",
};

const BATCH_STATE_LABELS: Record<BatchState, string> = {
  PENDING: "待执行",
  PROCESSING: "执行中",
  RETRY_WAIT: "等待重试",
  SUCCESS: "成功",
  FAILED: "失败",
  CANCELLED: "已取消",
};

const STAGE_LABELS: Record<Stage, string> = {
  LOAD: "装车",
  UNLOAD: "卸车",
};

const REVERSE_STATE_LABELS: Record<ReverseState, string> = {
  REQUESTED: "已请求",
  CANCELLED: "已取消",
  COMPENSATING: "补偿中",
  COMPENSATED: "已补偿",
  PARTIAL: "部分补偿",
  FAILED: "补偿失败",
};

const OP_STATE_LABELS: Record<string, string> = {
  ACCEPTED: "已受理",
  SUCCEEDED: "已成功",
  REJECTED: "已拒绝",
  FAILED: "失败",
};

const SOURCE_OPTIONS = SOURCES;
const PLAN_STATE_OPTIONS = PLAN_STATES;
const SETTLED_PLAN_STATES: readonly PlanState[] = [
  "SUCCESS",
  "PARTIAL_SUCCESS",
  "FAILED",
];
const PAGE_SIZE = 50;
const CAMPUS_TIMEZONE = "Asia/Shanghai";
const ACTIVE_ROUND_KEY = "active";
const RETRY_LIMIT = 3;

/* ------------------------------ 错误解析 ------------------------------ */

interface ErrorInfo {
  message: string;
  requestId: string;
}

function toErrorInfo(error: unknown): ErrorInfo {
  if (error instanceof ApiTimeoutError) {
    return { message: error.message, requestId: error.requestId ?? "" };
  }
  if (error instanceof ApiError) {
    return {
      message: error.message || "请求失败",
      requestId: error.requestId || "",
    };
  }
  if (error instanceof Error) {
    return { message: error.message || "请求失败", requestId: "" };
  }
  return { message: "请求失败", requestId: "" };
}

function briefError(info: ErrorInfo): string {
  return info.requestId
    ? `${info.message}（请求编号：${info.requestId}）`
    : info.message;
}

function nextIdempotencyKey(): string {
  if (
    typeof crypto !== "undefined" &&
    typeof crypto.randomUUID === "function"
  ) {
    return crypto.randomUUID();
  }
  return `records-${Date.now()}-${Math.random().toString(36).slice(2, 10)}`;
}

/* ------------------------------ 时间格式化 ------------------------------ */

function formatCampusDateTime(value: string | null | undefined): string {
  if (!value) {
    return "—";
  }
  const date = new Date(value);
  if (Number.isNaN(date.getTime())) {
    return "—";
  }
  const parts = new Intl.DateTimeFormat("en-CA", {
    timeZone: CAMPUS_TIMEZONE,
    year: "numeric",
    month: "2-digit",
    day: "2-digit",
    hour: "2-digit",
    minute: "2-digit",
    second: "2-digit",
    hourCycle: "h23",
  }).formatToParts(date);
  const lookup = new Map(parts.map((part) => [part.type, part.value]));
  return `${lookup.get("year")}-${lookup.get("month")}-${lookup.get("day")} ${lookup.get("hour")}:${lookup.get("minute")}:${lookup.get("second")}`;
}

function isValidDateKey(value: string): boolean {
  if (!/^\d{4}-\d{2}-\d{2}$/.test(value)) {
    return false;
  }
  const [year, month, day] = value.split("-").map(Number);
  const date = new Date(Date.UTC(year, month - 1, day));
  return (
    date.getUTCFullYear() === year &&
    date.getUTCMonth() === month - 1 &&
    date.getUTCDate() === day
  );
}

function nextDateKey(value: string): string {
  const [year, month, day] = value.split("-").map(Number);
  const next = new Date(Date.UTC(year, month - 1, day + 1));
  return `${next.getUTCFullYear()}-${String(next.getUTCMonth() + 1).padStart(2, "0")}-${String(next.getUTCDate()).padStart(2, "0")}`;
}

function campusDayStart(value: string): string {
  return `${value}T00:00:00+08:00`;
}

function campusDayEndExclusive(value: string): string {
  return `${nextDateKey(value)}T00:00:00+08:00`;
}

/* ------------------------------ 轮次守卫 ------------------------------ */

let currentRoundKey = ACTIVE_ROUND_KEY;
const roundGuards: LatestGuard[] = [];

function createRoundGuard(): LatestGuard {
  const guard = createLatestGuard();
  guard.setRound(currentRoundKey);
  roundGuards.push(guard);
  return guard;
}

function switchRoundKey(key: string) {
  if (key === currentRoundKey) {
    return;
  }
  currentRoundKey = key;
  for (const guard of roundGuards) {
    guard.setRound(key);
  }
}

const plansGuard = createRoundGuard();
const detailGuard = createRoundGuard();
const progressGuard = createRoundGuard();
const effectsGuard = createRoundGuard();
const mapGuard = createRoundGuard();
const dashboardGuard = createRoundGuard();
const routeGuard = createRoundGuard();
const auditGuard = createRoundGuard();
const operationGuard = createRoundGuard();
const reversalGuard = createRoundGuard();
const revokeGuard = createRoundGuard();
const roundsGuard = createRoundGuard();
const batchGuards = new Map<EntityId, LatestGuard>();
/** 按批次独立的重试守卫，避免连续重试不同批次互相作废响应。 */
const retryGuards = new Map<EntityId, LatestGuard>();
/** 模块级持久化超时待核实幂等键，收起并重新展开方案时不丢失原键。 */
const persistedBatchRetryKeys = new Map<EntityId, string>();
const persistedPlanRevokeKeys = new Map<string, string>();

const REPLAY_TRUCK_SPEED_MPS = 15 / 3.6;

function retryGuardFor(batchId: EntityId): LatestGuard {
  const existing = retryGuards.get(batchId);
  if (existing) {
    return existing;
  }
  const guard = createRoundGuard();
  retryGuards.set(batchId, guard);
  return guard;
}

function batchGuardFor(batchId: EntityId): LatestGuard {
  const existing = batchGuards.get(batchId);
  if (existing) {
    return existing;
  }
  const guard = createRoundGuard();
  batchGuards.set(batchId, guard);
  return guard;
}

/* ------------------------------ 筛选与方案列表 ------------------------------ */

const fromDate = ref("");
const toDate = ref("");
const sourceFilter = ref<Source | "">("");
const stateFilter = ref<PlanState | "">("");
const appliedFromDate = ref("");
const appliedToDate = ref("");
const appliedSource = ref<Source | "">("");
const appliedState = ref<PlanState | "">("");
const filterError = ref<string | null>(null);

const plans = ref<PlanSummary[]>([]);
const plansLoading = ref(false);
const plansError = ref<string | null>(null);

const hasActiveFilters = computed(
  () =>
    appliedFromDate.value !== "" ||
    appliedToDate.value !== "" ||
    appliedSource.value !== "" ||
    appliedState.value !== "",
);

function applyFilters() {
  if (fromDate.value && !isValidDateKey(fromDate.value)) {
    filterError.value = "起始日期格式应为 YYYY-MM-DD。";
    return;
  }
  if (toDate.value && !isValidDateKey(toDate.value)) {
    filterError.value = "结束日期格式应为 YYYY-MM-DD。";
    return;
  }
  if (fromDate.value && toDate.value && fromDate.value > toDate.value) {
    filterError.value = "起始日期不能晚于结束日期。";
    return;
  }
  filterError.value = null;
  appliedFromDate.value = fromDate.value;
  appliedToDate.value = toDate.value;
  appliedSource.value = sourceFilter.value;
  appliedState.value = stateFilter.value;
  void loadPlans();
}

function resetFilters() {
  fromDate.value = "";
  toDate.value = "";
  sourceFilter.value = "";
  stateFilter.value = "";
  appliedFromDate.value = "";
  appliedToDate.value = "";
  appliedSource.value = "";
  appliedState.value = "";
  filterError.value = null;
  void loadPlans();
}

async function loadPlans() {
  const token = plansGuard.begin();
  plansLoading.value = true;
  plansError.value = null;
  try {
    const query: PlanQuery = { page: 1, size: PAGE_SIZE };
    if (appliedFromDate.value) {
      query.from = campusDayStart(appliedFromDate.value);
    }
    if (appliedToDate.value) {
      query.to = campusDayEndExclusive(appliedToDate.value);
    }
    if (appliedSource.value) {
      query.source = appliedSource.value;
    }
    if (appliedState.value) {
      query.state = appliedState.value;
    }
    if (replayRoundId.value) {
      query.roundId = replayRoundId.value;
    }
    const result = await plansGuard.guard(token, listPlans(query));
    if (result === undefined) {
      return;
    }
    plans.value = result.items;
    if (
      expandedPlanId.value &&
      !result.items.some((plan) => plan.id === expandedPlanId.value)
    ) {
      resetExpandedState();
    }
  } catch (error) {
    if (plansGuard.isCurrent(token)) {
      plansError.value = briefError(toErrorInfo(error));
    }
  } finally {
    if (plansGuard.isCurrent(token)) {
      plansLoading.value = false;
    }
  }
}

/* ------------------------------ 历史回放状态 ------------------------------ */

const rounds = ref<SimulationRoundItem[]>([]);
const replayRoundId = ref<EntityId | null>(null);
const replayPlanId = ref<EntityId | null>(null);
const replaySimAt = ref<string | null>(null);
const replayMinSimAt = ref<string | null>(null);
const replayMaxSimAt = ref<string | null>(null);

const isReplay = computed(() => replayRoundId.value !== null);

const replayListMeta = computed(() =>
  replayRoundId.value ? `（历史回放轮次 ${replayRoundId.value}，只读）` : "",
);

async function loadRounds() {
  const token = roundsGuard.begin();
  try {
    const result = await roundsGuard.guard(
      token,
      listSimulationRounds({ page: 1, size: 100 }),
    );
    if (result === undefined) {
      return;
    }
    rounds.value = result.items;
  } catch {
    // 轮次列表失败时保留空列表，由回放控制条展示只读提示，不抛未捕获异常。
  }
}

function applyReplayBounds(round: SimulationRoundItem | null) {
  replayMinSimAt.value = round?.startAt ?? null;
  replayMaxSimAt.value = round?.simAt ?? null;
  replaySimAt.value = round?.startAt ?? round?.simAt ?? null;
}

function onSelectRound(roundId: EntityId) {
  const round = rounds.value.find((item) => item.roundId === roundId) ?? null;
  if (round?.active) {
    if (isReplay.value) {
      exitReplay();
    }
    return;
  }
  switchRoundKey(String(roundId));
  replayRoundId.value = roundId;
  replayPlanId.value =
    expandedPlanId.value &&
    plans.value.some(
      (plan) => plan.id === expandedPlanId.value && plan.roundId === roundId,
    )
      ? expandedPlanId.value
      : null;
  applyReplayBounds(round);
  resetScopedState();
  void loadPlans();
  void loadMapContext();
}

function onReplayStep(simAt: string) {
  replaySimAt.value = simAt;
}

function exitReplay() {
  if (!isReplay.value) {
    return;
  }
  replayRoundId.value = null;
  replayPlanId.value = null;
  replaySimAt.value = null;
  replayMinSimAt.value = null;
  replayMaxSimAt.value = null;
  // 先切换到活动轮次并作废所有归档轮次请求，再强制刷新活动轮次数据。
  switchRoundKey(ACTIVE_ROUND_KEY);
  resetScopedState();
  void loadPlans();
  void loadMapContext();
  void loadRounds();
}

/* ------------------------------ 方案展开 ------------------------------ */

const expandedPlanId = ref<EntityId | null>(null);
const expandedPlan = computed(
  () => plans.value.find((plan) => plan.id === expandedPlanId.value) ?? null,
);
const planDetail = ref<PlanDetail | null>(null);
const planProgress = ref<PlanProgress | null>(null);
const planEffects = ref<PlanEffects | null>(null);
const detailLoading = ref(false);
const detailError = ref<string | null>(null);
const progressLoading = ref(false);
const progressError = ref<string | null>(null);
const effectsLoading = ref(false);
const effectsError = ref<string | null>(null);

const expandedPlanState = computed(
  () => planProgress.value?.state ?? expandedPlan.value?.state ?? null,
);

const cancelRequested = computed(
  () =>
    planProgress.value?.cancelRequested ??
    expandedPlan.value?.cancelRequested ??
    false,
);

function isSettled(state: PlanState | null): boolean {
  return state !== null && SETTLED_PLAN_STATES.includes(state);
}

function planStateLabel(state: PlanState | null): string {
  return state ? PLAN_STATE_LABELS[state] : "—";
}

function invalidateExpandedGuards() {
  detailGuard.begin();
  progressGuard.begin();
  effectsGuard.begin();
  routeGuard.begin();
  reversalGuard.begin();
  revokeGuard.begin();
  for (const guard of retryGuards.values()) {
    guard.begin();
  }
  for (const guard of batchGuards.values()) {
    guard.begin();
  }
}

function resetExpandedState() {
  invalidateExpandedGuards();
  expandedPlanId.value = null;
  planDetail.value = null;
  planProgress.value = null;
  planEffects.value = null;
  detailLoading.value = false;
  detailError.value = null;
  progressLoading.value = false;
  progressError.value = null;
  effectsLoading.value = false;
  effectsError.value = null;
  expandedBatchIds.value = {};
  batchDetails.value = {};
  batchLoading.value = {};
  batchErrors.value = {};
  batchGuards.clear();
  selectedTripId.value = null;
  selectedTripRoute.value = null;
  routeLoading.value = false;
  routeError.value = null;
  routeCapturedAt.value = null;
  currentReversalKey.value = null;
  reversalDetail.value = null;
  reversalError.value = null;
  reversalLoading.value = false;
  retryUi.value = {};
  revokeUi.value = emptyRevokeUi();
}

function togglePlan(plan: PlanSummary) {
  if (expandedPlanId.value === plan.id) {
    resetExpandedState();
    if (isReplay.value) {
      replayPlanId.value = null;
    }
    return;
  }
  resetExpandedState();
  expandedPlanId.value = plan.id;
  if (isReplay.value) {
    replayPlanId.value = plan.id;
  }
  void loadPlanDetail(plan.id);
  void loadProgress(plan.id);
  if (isSettled(plan.state)) {
    void loadEffects(plan.id);
  }
}

async function loadPlanDetail(planId: EntityId) {
  const token = detailGuard.begin();
  detailLoading.value = true;
  detailError.value = null;
  try {
    const result = await detailGuard.guard(token, getPlan(planId));
    if (result === undefined) {
      return;
    }
    planDetail.value = result;
  } catch (error) {
    if (detailGuard.isCurrent(token)) {
      detailError.value = briefError(toErrorInfo(error));
    }
  } finally {
    if (detailGuard.isCurrent(token)) {
      detailLoading.value = false;
    }
  }
}

async function loadProgress(planId: EntityId) {
  const token = progressGuard.begin();
  progressLoading.value = true;
  progressError.value = null;
  try {
    const result = await progressGuard.guard(token, getPlanProgress(planId));
    if (result === undefined) {
      return;
    }
    planProgress.value = result;
  } catch (error) {
    if (progressGuard.isCurrent(token)) {
      progressError.value = briefError(toErrorInfo(error));
    }
  } finally {
    if (progressGuard.isCurrent(token)) {
      progressLoading.value = false;
    }
  }
}

async function loadEffects(planId: EntityId) {
  const token = effectsGuard.begin();
  effectsLoading.value = true;
  effectsError.value = null;
  planEffects.value = null;
  try {
    const result = await effectsGuard.guard(token, getPlanEffects(planId));
    if (result === undefined) {
      return;
    }
    planEffects.value = result;
  } catch (error) {
    if (effectsGuard.isCurrent(token)) {
      effectsError.value = briefError(toErrorInfo(error));
    }
  } finally {
    if (effectsGuard.isCurrent(token)) {
      effectsLoading.value = false;
    }
  }
}

/* ------------------------------ 趟次、分配与批次 ------------------------------ */

interface TripRow {
  id: EntityId;
  tripNo: number | null;
  truckId: EntityId;
  truckCode: string;
  pickupName: string;
  state: TripState;
  quantity: number;
  departAt: string | null;
  eta: string | null;
  finishAt: string | null;
  distanceM: number;
  traveledM: number;
  allocations: TripAllocationSummary[];
  batches: BatchSummary[];
}

const tripRows = computed<TripRow[]>(() => {
  const detailTrips: TripDetail[] = planDetail.value?.trips ?? [];
  const progressTrips = planProgress.value?.trips ?? [];
  const progressById = new Map(
    progressTrips.map((trip) => [trip.id, trip] as const),
  );
  const rows: TripRow[] = detailTrips.map((trip) => ({
    id: trip.id,
    tripNo: trip.tripNo,
    truckId: trip.truckId,
    truckCode: trip.truckCode ?? trip.truckId,
    pickupName: trip.pickupName ?? trip.pickupId,
    state: trip.state,
    quantity: trip.quantity,
    departAt: trip.departAt ?? null,
    eta: trip.eta,
    finishAt: trip.finishAt ?? null,
    distanceM: trip.distanceM,
    traveledM: trip.traveledM,
    allocations: trip.allocations,
    batches: progressById.get(trip.id)?.batches ?? [],
  }));
  const detailIds = new Set(detailTrips.map((trip) => trip.id));
  for (const trip of progressTrips) {
    if (detailIds.has(trip.id)) {
      continue;
    }
    rows.push({
      id: trip.id,
      tripNo: null,
      truckId: trip.truckId,
      truckCode: "—",
      pickupName: "—",
      state: trip.state,
      quantity: 0,
      departAt: null,
      eta: null,
      finishAt: null,
      distanceM: 0,
      traveledM: 0,
      allocations: [],
      batches: trip.batches,
    });
  }
  return rows;
});

const stationNameById = computed(() => {
  const map = new Map<EntityId, string>();
  for (const station of dashboard.value?.stations ?? []) {
    map.set(station.stationId, `${station.name}（${station.code}）`);
  }
  return map;
});

function stationLabel(stationId: EntityId): string {
  return stationNameById.value.get(stationId) ?? stationId;
}

function allocationStationLabel(allocation: TripAllocationSummary): string {
  return allocation.stationName ?? stationLabel(allocation.stationId);
}

function deliveredQuantity(trip: TripRow): number {
  return trip.allocations.reduce(
    (total, allocation) => total + allocation.delivered,
    0,
  );
}

function tripFacts(trip: TripRow): string {
  return [
    `车号 ${trip.truckCode}`,
    `分配 ${trip.quantity} 辆`,
    `已送达 ${deliveredQuantity(trip)} 辆`,
    `总里程 ${trip.distanceM} m`,
    `已行驶 ${trip.traveledM} m`,
    `预计送达 ${formatCampusDateTime(trip.eta)}`,
  ].join(" · ");
}

function batchFacts(batch: BatchSummary): string {
  const parts = [
    `批次 ${batch.id}`,
    STAGE_LABELS[batch.stage],
    `停靠 ${batch.stopNo}`,
    stationLabel(batch.stationId),
    `数量 ${batch.quantity} 辆`,
    `重试额度 ${batch.retryCount}/${RETRY_LIMIT}`,
    `截止 ${formatCampusDateTime(batch.dueAt)}`,
  ];
  if (batch.retryAt) {
    parts.push(`下次重试 ${formatCampusDateTime(batch.retryAt)}`);
  }
  return parts.join(" · ");
}

function isRetryExhausted(batch: BatchSummary): boolean {
  return batch.state === "FAILED" && batch.retryCount >= RETRY_LIMIT;
}

function auditRelationText(log: AuditLogItem): string {
  const parts: string[] = [];
  if (log.roundId) {
    parts.push(`轮次 ${log.roundId}`);
  }
  if (log.planId) {
    parts.push(`方案 ${log.planId}`);
  }
  if (log.taskId) {
    parts.push(`任务 ${log.taskId}`);
  }
  if (log.batchId) {
    parts.push(`批次 ${log.batchId}`);
  }
  if (log.stationId) {
    parts.push(`站点 ${log.stationId}`);
  }
  return parts.length > 0 ? parts.join(" · ") : "—";
}

const expandedBatchIds = ref<Record<EntityId, boolean>>({});
const batchDetails = ref<Record<EntityId, BatchDetail>>({});
const batchLoading = ref<Record<EntityId, boolean>>({});
const batchErrors = ref<Record<EntityId, string | null>>({});

function isBatchExpanded(batchId: EntityId): boolean {
  return expandedBatchIds.value[batchId] === true;
}

function batchFailureCount(batchId: EntityId): number {
  return batchDetails.value[batchId]?.failures.length ?? 0;
}

function batchFailures(batchId: EntityId) {
  return batchDetails.value[batchId]?.failures ?? [];
}

async function toggleBatch(batch: BatchSummary) {
  if (isBatchExpanded(batch.id)) {
    expandedBatchIds.value = {
      ...expandedBatchIds.value,
      [batch.id]: false,
    };
    return;
  }
  expandedBatchIds.value = { ...expandedBatchIds.value, [batch.id]: true };
  await loadBatchDetail(batch.id);
}

async function loadBatchDetail(batchId: EntityId) {
  const guard = batchGuardFor(batchId);
  const token = guard.begin();
  batchLoading.value = { ...batchLoading.value, [batchId]: true };
  batchErrors.value = { ...batchErrors.value, [batchId]: null };
  try {
    const result = await guard.guard(token, getBatch(batchId));
    if (result === undefined) {
      return;
    }
    batchDetails.value = { ...batchDetails.value, [batchId]: result };
  } catch (error) {
    if (guard.isCurrent(token)) {
      batchErrors.value = {
        ...batchErrors.value,
        [batchId]: briefError(toErrorInfo(error)),
      };
    }
  } finally {
    if (guard.isCurrent(token)) {
      batchLoading.value = { ...batchLoading.value, [batchId]: false };
    }
  }
}

/* ------------------------------ 批次人工重试 ------------------------------ */

interface RetryUiState {
  busy: boolean;
  awaitingTimeout: boolean;
  idempotencyKey: string | null;
  error: string | null;
  success: string;
}

function emptyRetryUi(): RetryUiState {
  return {
    busy: false,
    awaitingTimeout: false,
    idempotencyKey: null,
    error: null,
    success: "",
  };
}

const retryUi = ref<Record<EntityId, RetryUiState>>({});

function retryState(batchId: EntityId): RetryUiState {
  return retryUi.value[batchId] ?? emptyRetryUi();
}

function patchRetryState(batchId: EntityId, patch: Partial<RetryUiState>) {
  retryUi.value = {
    ...retryUi.value,
    [batchId]: { ...retryState(batchId), ...patch },
  };
}

function retryDisabledReason(batch: BatchSummary): string {
  if (isReplay.value) {
    return "历史回放（只读），禁止人工重试。";
  }
  if (batch.retryCount >= RETRY_LIMIT) {
    return `重试额度已用尽（${RETRY_LIMIT}/${RETRY_LIMIT}），批次已故障冻结，待处置载货不再自动重试。`;
  }
  if (batch.state !== "RETRY_WAIT") {
    return "仅等待重试（RETRY_WAIT）的失败批次可人工重试。";
  }
  if (retryState(batch.id).busy) {
    return "人工重试提交中，请稍候。";
  }
  return "";
}

function canRetry(batch: BatchSummary): boolean {
  return retryDisabledReason(batch) === "";
}

async function onRetryBatch(batch: BatchSummary) {
  const reason = retryDisabledReason(batch);
  if (reason) {
    return;
  }
  const existing = retryState(batch.id);
  const persistedKey = persistedBatchRetryKeys.get(batch.id);
  const idempotencyKey =
    (existing.awaitingTimeout && existing.idempotencyKey) ||
    persistedKey ||
    nextIdempotencyKey();
  patchRetryState(batch.id, {
    busy: true,
    error: null,
    success: "",
    idempotencyKey,
  });
  const guard = retryGuardFor(batch.id);
  const token = guard.begin();
  try {
    const result = await guard.guard(
      token,
      retryBatch(batch.id, { idempotencyKey }),
    );
    if (result === undefined) {
      return;
    }
    persistedBatchRetryKeys.delete(batch.id);
    patchRetryState(batch.id, {
      busy: false,
      awaitingTimeout: false,
      idempotencyKey: null,
      success: `已受理人工重试（第 ${result.retryCount}/${RETRY_LIMIT} 次），当前状态：${BATCH_STATE_LABELS[result.state]}。`,
    });
    if (expandedPlanId.value) {
      void loadProgress(expandedPlanId.value);
    }
    if (isBatchExpanded(batch.id)) {
      void loadBatchDetail(batch.id);
    }
  } catch (error) {
    if (!guard.isCurrent(token)) {
      return;
    }
    if (error instanceof ApiTimeoutError) {
      persistedBatchRetryKeys.set(batch.id, idempotencyKey);
      patchRetryState(batch.id, {
        busy: false,
        awaitingTimeout: true,
        idempotencyKey,
        error: `${briefError(toErrorInfo(error))} 已保留原幂等键，重试将复用原键，禁止更换新键。`,
      });
    } else {
      persistedBatchRetryKeys.delete(batch.id);
      patchRetryState(batch.id, {
        busy: false,
        awaitingTimeout: false,
        idempotencyKey: null,
        error: briefError(toErrorInfo(error)),
      });
    }
  }
}

/* ------------------------------ 撤销方案与反向补偿 ------------------------------ */

interface RevokeUiState {
  busy: boolean;
  awaitingTimeout: boolean;
  idempotencyKey: string | null;
  error: string | null;
  success: string;
}

function emptyRevokeUi(): RevokeUiState {
  return {
    busy: false,
    awaitingTimeout: false,
    idempotencyKey: null,
    error: null,
    success: "",
  };
}

const revokeReason = ref("");
const revokeCompensate = ref(false);
const revokeUi = ref<RevokeUiState>(emptyRevokeUi());
const currentReversalKey = ref<string | null>(null);
const reversalDetail = ref<ReversalDetail | null>(null);
const reversalLoading = ref(false);
const reversalError = ref<string | null>(null);

function patchRevokeUi(patch: Partial<RevokeUiState>) {
  revokeUi.value = { ...revokeUi.value, ...patch };
}

const revokeDisabledReason = computed(() => {
  if (!expandedPlan.value) {
    return "请先展开方案。";
  }
  if (isReplay.value) {
    return "历史回放（只读），禁止撤销方案。";
  }
  if (cancelRequested.value) {
    return "方案已请求撤销，未发车余量将停止，不能重复提交。";
  }
  if (revokeUi.value.busy) {
    return "撤销请求提交中，请稍候。";
  }
  return "";
});

async function submitRevoke() {
  const plan = expandedPlan.value;
  const reason = revokeDisabledReason.value;
  if (!plan) {
    return;
  }
  if (reason) {
    patchRevokeUi({ error: reason, success: "" });
    return;
  }
  const reasonText = revokeReason.value.trim();
  if (!reasonText) {
    patchRevokeUi({ error: "请填写撤销原因。", success: "" });
    return;
  }
  const existing = revokeUi.value;
  const revokeSig = `${plan.id}|${reasonText}|${revokeCompensate.value}`;
  const persistedRevokeKey = persistedPlanRevokeKeys.get(revokeSig);
  const idempotencyKey =
    (existing.awaitingTimeout && existing.idempotencyKey) ||
    persistedRevokeKey ||
    nextIdempotencyKey();
  patchRevokeUi({
    busy: true,
    error: null,
    success: "",
    idempotencyKey,
  });
  const token = revokeGuard.begin();
  try {
    const summary = await revokeGuard.guard(
      token,
      revokePlan(
        plan.id,
        { reasonText, compensate: revokeCompensate.value },
        { idempotencyKey },
      ),
    );
    if (summary === undefined) {
      return;
    }
    persistedPlanRevokeKeys.delete(revokeSig);
    patchRevokeUi({
      busy: false,
      awaitingTimeout: false,
      idempotencyKey: null,
      success: `撤销请求已受理（请求键：${summary.requestKey}，状态：${REVERSE_STATE_LABELS[summary.state]}${summary.lineCount ? `，关联 ${summary.lineCount} 条分配` : ""}）。`,
    });
    currentReversalKey.value = summary.requestKey;
    void loadReversal(summary.requestKey);
    void loadProgress(plan.id);
    void loadPlanDetail(plan.id);
  } catch (error) {
    if (!revokeGuard.isCurrent(token)) {
      return;
    }
    if (error instanceof ApiTimeoutError) {
      persistedPlanRevokeKeys.set(revokeSig, idempotencyKey);
      patchRevokeUi({
        busy: false,
        awaitingTimeout: true,
        idempotencyKey,
        error: `${briefError(toErrorInfo(error))} 已保留原幂等键，重新提交将复用原键，禁止更换新键。`,
      });
    } else {
      patchRevokeUi({
        busy: false,
        awaitingTimeout: false,
        idempotencyKey: null,
        error: briefError(toErrorInfo(error)),
      });
    }
  }
}

async function loadReversal(requestKey: string) {
  const token = reversalGuard.begin();
  reversalLoading.value = true;
  reversalError.value = null;
  try {
    const result = await reversalGuard.guard(token, getReversal(requestKey));
    if (result === undefined) {
      return;
    }
    reversalDetail.value = result;
  } catch (error) {
    if (reversalGuard.isCurrent(token)) {
      reversalError.value = briefError(toErrorInfo(error));
    }
  } finally {
    if (reversalGuard.isCurrent(token)) {
      reversalLoading.value = false;
    }
  }
}

/* ------------------------------ 轨迹路线与地图 ------------------------------ */

const campusMap = ref<CampusMap | null>(null);
const dashboard = ref<DashboardSnapshot | null>(null);
const mapLoading = ref(false);
const mapError = ref<string | null>(null);
const selectedMapStationId = ref<EntityId | null>(null);
const selectedTripId = ref<EntityId | null>(null);
const selectedTripRoute = ref<TripRoute | null>(null);
const routeLoading = ref(false);
const routeError = ref<string | null>(null);
const routeCapturedAt = ref<string | null>(null);

const mapStations = computed(() => dashboard.value?.stations ?? []);
const mapTrucks = computed(() => {
  const baseTrucks = dashboard.value?.trucks ?? [];
  const route = selectedTripRoute.value;
  if (!isReplay.value || !route) {
    return baseTrucks;
  }
  const trip = planDetail.value?.trips.find((item) => item.id === route.tripId);
  if (!trip) {
    return baseTrucks;
  }
  const startNode = route.nodeIds[0] ?? "";
  let matched = false;
  const mapped = baseTrucks.map((truck) => {
    if (truck.id !== trip.truckId) {
      return truck;
    }
    matched = true;
    return {
      ...truck,
      state: "IN_TRANSIT" as const,
      cargo: trip.quantity,
      nodeCode: startNode || truck.nodeCode,
      activeTripId: trip.id,
    };
  });
  if (!matched && startNode) {
    mapped.push({
      id: trip.truckId,
      roundId: replayRoundId.value ?? dashboard.value?.roundId ?? "0",
      code: trip.truckCode ?? `T-${trip.truckId}`,
      area: null,
      capacity: Math.max(trip.quantity, 20),
      enabled: true,
      state: "IN_TRANSIT",
      nodeCode: startNode,
      cargo: trip.quantity,
      availableAt: trip.eta,
      activeTripId: trip.id,
      version: 0,
    });
  }
  return mapped;
});
const mapTruckSpeedMps = computed(() =>
  isReplay.value && selectedTripRoute.value ? REPLAY_TRUCK_SPEED_MPS : 0,
);
const blockedTrucks = computed(() =>
  mapTrucks.value.filter((truck) => truck.state === "BLOCKED"),
);
const mapSimAt = computed(() =>
  isReplay.value ? replaySimAt.value : (dashboard.value?.simAt ?? null),
);
const mapPaused = computed(
  () => !isReplay.value && dashboard.value?.clock === "PAUSED",
);

async function loadMapContext() {
  const mapToken = mapGuard.begin();
  const dashboardToken = dashboardGuard.begin();
  mapLoading.value = true;
  mapError.value = null;
  const query = replayRoundId.value ? { roundId: replayRoundId.value } : {};
  const [mapResult, dashboardResult] = await Promise.allSettled([
    mapGuard.guard(mapToken, getCampusMap(query)),
    dashboardGuard.guard(dashboardToken, getDashboard(query)),
  ]);
  if (
    !mapGuard.isCurrent(mapToken) &&
    !dashboardGuard.isCurrent(dashboardToken)
  ) {
    return;
  }
  if (mapResult.status === "fulfilled" && mapResult.value) {
    campusMap.value = mapResult.value;
  } else if (mapResult.status === "rejected" && mapGuard.isCurrent(mapToken)) {
    mapError.value = briefError(toErrorInfo(mapResult.reason));
  }
  if (dashboardResult.status === "fulfilled" && dashboardResult.value) {
    dashboard.value = dashboardResult.value;
  } else if (dashboardResult.status === "rejected" && mapError.value === null) {
    mapError.value = briefError(toErrorInfo(dashboardResult.reason));
  }
  mapLoading.value = false;
}

function onSelectMapStation(stationId: EntityId) {
  selectedMapStationId.value =
    selectedMapStationId.value === stationId ? null : stationId;
}

async function toggleTripRoute(trip: TripRow) {
  if (selectedTripId.value === trip.id) {
    routeGuard.begin();
    selectedTripId.value = null;
    selectedTripRoute.value = null;
    routeError.value = null;
    routeLoading.value = false;
    routeCapturedAt.value = null;
    return;
  }
  selectedTripId.value = trip.id;
  selectedTripRoute.value = null;
  routeError.value = null;
  routeCapturedAt.value = trip.departAt ?? expandedPlan.value?.simAt ?? null;
  const token = routeGuard.begin();
  routeLoading.value = true;
  try {
    const result = await routeGuard.guard(token, getTripRoute(trip.id));
    if (result === undefined) {
      return;
    }
    selectedTripRoute.value = result;
  } catch (error) {
    if (routeGuard.isCurrent(token)) {
      routeError.value = briefError(toErrorInfo(error));
    }
  } finally {
    if (routeGuard.isCurrent(token)) {
      routeLoading.value = false;
    }
  }
}

/* ------------------------------ 操作核实与审计流水 ------------------------------ */

const operationRequestId = ref("");
const operationResult = ref<OperationResult | null>(null);
const operationLoading = ref(false);
const operationError = ref<string | null>(null);
const operationChecked = ref(false);

async function verifyOperation() {
  const requestId = operationRequestId.value.trim();
  if (!requestId) {
    operationError.value = "请输入操作编号（请求编号）。";
    operationResult.value = null;
    return;
  }
  const token = operationGuard.begin();
  operationLoading.value = true;
  operationError.value = null;
  operationResult.value = null;
  try {
    const result = await operationGuard.guard(
      token,
      getOperationResult(requestId),
    );
    if (result === undefined) {
      return;
    }
    operationResult.value = result;
    operationChecked.value = true;
  } catch (error) {
    if (operationGuard.isCurrent(token)) {
      operationError.value = briefError(toErrorInfo(error));
      operationChecked.value = true;
    }
  } finally {
    if (operationGuard.isCurrent(token)) {
      operationLoading.value = false;
    }
  }
}

const auditQuery = reactive({
  requestId: "",
  action: "",
  planId: "",
  taskId: "",
});
const auditItems = ref<AuditLogItem[]>([]);
const auditLoading = ref(false);
const auditError = ref<string | null>(null);
const auditChecked = ref(false);

async function queryAuditLogs() {
  const token = auditGuard.begin();
  auditLoading.value = true;
  auditError.value = null;
  try {
    const query: AuditLogQuery = { page: 1, size: PAGE_SIZE };
    if (auditQuery.requestId.trim()) {
      query.requestId = auditQuery.requestId.trim();
    }
    if (auditQuery.action.trim()) {
      query.action = auditQuery.action.trim();
    }
    if (auditQuery.planId.trim()) {
      query.planId = auditQuery.planId.trim();
    }
    if (auditQuery.taskId.trim()) {
      query.taskId = auditQuery.taskId.trim();
    }
    if (replayRoundId.value) {
      query.roundId = replayRoundId.value;
    }
    const result = await auditGuard.guard(token, listAuditLogs(query));
    if (result === undefined) {
      return;
    }
    auditItems.value = result.items;
    auditChecked.value = true;
  } catch (error) {
    if (auditGuard.isCurrent(token)) {
      auditError.value = briefError(toErrorInfo(error));
      auditChecked.value = true;
    }
  } finally {
    if (auditGuard.isCurrent(token)) {
      auditLoading.value = false;
    }
  }
}

/* ------------------------------ 轮次切换清理 ------------------------------ */

function clearAuditAndOperation() {
  operationLoading.value = false;
  operationResult.value = null;
  operationError.value = null;
  operationChecked.value = false;
  auditLoading.value = false;
  auditItems.value = [];
  auditError.value = null;
  auditChecked.value = false;
}

function resetScopedState() {
  resetExpandedState();
  plans.value = [];
  plansError.value = null;
  plansLoading.value = false;
  campusMap.value = null;
  dashboard.value = null;
  mapLoading.value = false;
  mapError.value = null;
  selectedMapStationId.value = null;
  clearAuditAndOperation();
}

/* ------------------------------ 生命周期 ------------------------------ */

onMounted(() => {
  void loadRounds();
  void loadPlans();
  void loadMapContext();
});

onBeforeUnmount(() => {
  for (const guard of roundGuards) {
    guard.reset();
  }
  batchGuards.clear();
});
</script>

<template>
  <div class="dispatch-records">
    <section class="panel filters" aria-label="调度记录筛选">
      <h2>筛选条件</h2>
      <form
        class="filter-form"
        aria-label="调度记录筛选"
        @submit.prevent="applyFilters"
      >
        <label class="field">
          <span>起始日期（Asia/Shanghai）</span>
          <input v-model="fromDate" name="fromDate" type="date" />
        </label>
        <label class="field">
          <span>结束日期（Asia/Shanghai）</span>
          <input v-model="toDate" name="toDate" type="date" />
        </label>
        <label class="field">
          <span>来源</span>
          <select v-model="sourceFilter" name="source">
            <option value="">全部来源</option>
            <option
              v-for="source in SOURCE_OPTIONS"
              :key="source"
              :value="source"
            >
              {{ SOURCE_LABELS[source] }}（{{ source }}）
            </option>
          </select>
        </label>
        <label class="field">
          <span>方案状态</span>
          <select v-model="stateFilter" name="state">
            <option value="">全部状态</option>
            <option
              v-for="state in PLAN_STATE_OPTIONS"
              :key="state"
              :value="state"
            >
              {{ PLAN_STATE_LABELS[state] }}（{{ state }}）
            </option>
          </select>
        </label>
        <div class="filter-actions">
          <button type="submit" class="primary">筛选</button>
          <button type="button" class="secondary" @click="resetFilters">
            重置
          </button>
        </div>
      </form>
      <p v-if="filterError" class="field-error" role="alert">
        {{ filterError }}
      </p>
      <p class="hint">
        校园日期按 Asia/Shanghai 换算为
        +08:00；结束日期包含当天，查询上界取次日零点。
      </p>
    </section>

    <section class="panel" aria-label="趟次路线与历史回放">
      <h2>路线与历史轮次回放</h2>
      <RoundReplayBar
        :replay-round-id="replayRoundId"
        :replay-plan-id="replayPlanId"
        :replay-sim-at="replaySimAt"
        :min-sim-at="replayMinSimAt"
        :max-sim-at="replayMaxSimAt"
        @select-round="onSelectRound"
        @step-change="onReplayStep"
        @exit-replay="exitReplay"
      />
      <p v-if="routeLoading" class="state" role="status">路线读取中…</p>
      <p v-if="routeError" class="field-error" role="alert">{{ routeError }}</p>
      <p v-if="selectedTripRoute" class="meta">
        当前路线：趟次
        <span class="numeric">{{ selectedTripRoute.tripId }}</span>
        ，去重总里程
        <span class="numeric">{{ selectedTripRoute.distanceM }}</span> m，已行驶
        <span class="numeric">{{ selectedTripRoute.traveledM }}</span> m，卸车点
        <span class="numeric">{{ selectedTripRoute.stops.length }}</span> 个。
      </p>
      <p v-else class="state">
        在下方方案详情中选择趟次“查看路线”，即可查看原版本历史路线快照。
      </p>
      <div v-if="mapLoading" class="state" role="status">地图读取中…</div>
      <div v-if="mapError" class="error-banner" role="alert">
        {{ mapError }}
      </div>
      <CampusMapSvg
        :map="campusMap"
        :stations="mapStations"
        :trucks="mapTrucks"
        :selected-station-id="selectedMapStationId"
        :selected-trip-route="selectedTripRoute"
        layout-mode="real-campus"
        :sim-at="mapSimAt"
        :paused="mapPaused"
        :route-captured-at="routeCapturedAt"
        :truck-speed-mps="mapTruckSpeedMps"
        @select-station="onSelectMapStation"
      />
    </section>

    <section class="panel" aria-label="调度方案列表">
      <header class="section-head">
        <h2>调度方案列表</h2>
        <p class="meta">
          共 <span class="numeric">{{ plans.length }}</span> 条
          <span v-if="isReplay">{{ replayListMeta }}</span>
        </p>
      </header>
      <p v-if="plansLoading" class="state" role="status">读取中…</p>
      <div v-if="plansError" class="error-banner" role="alert">
        {{ plansError }}
      </div>
      <p v-if="plans.length === 0" class="state">
        {{
          hasActiveFilters
            ? "筛选无结果：当前筛选条件下暂无调度记录。"
            : "暂无调度记录。"
        }}
      </p>
      <div v-else class="table-wrap">
        <table class="plan-table">
          <thead>
            <tr>
              <th scope="col">方案号</th>
              <th scope="col">轮次</th>
              <th scope="col" class="number-col">周期</th>
              <th scope="col">来源</th>
              <th scope="col">受理状态</th>
              <th scope="col" class="number-col">已认领（辆）</th>
              <th scope="col" class="number-col">已送达（辆）</th>
              <th scope="col">仿真时刻</th>
              <th scope="col">创建时间</th>
              <th scope="col">操作</th>
            </tr>
          </thead>
          <tbody>
            <template v-for="plan in plans" :key="plan.id">
              <tr :data-plan-id="plan.id">
                <td class="numeric">{{ plan.id }}</td>
                <td class="numeric">{{ plan.roundId }}</td>
                <td class="numeric number-col">{{ plan.cycleNo }}</td>
                <td>{{ SOURCE_LABELS[plan.source] }}</td>
                <td>
                  <span class="tag" :data-plan-state="plan.state">
                    {{ PLAN_STATE_LABELS[plan.state]
                    }}{{ plan.cancelRequested ? " · 已请求撤销" : "" }}
                  </span>
                </td>
                <td class="numeric number-col">{{ plan.claimed }}</td>
                <td class="numeric number-col">{{ plan.delivered }}</td>
                <td class="numeric">{{ formatCampusDateTime(plan.simAt) }}</td>
                <td class="numeric">
                  {{ formatCampusDateTime(plan.createdAt) }}
                </td>
                <td>
                  <button
                    type="button"
                    class="inline-btn"
                    :aria-expanded="expandedPlanId === plan.id"
                    :aria-controls="`plan-detail-${plan.id}`"
                    @click="togglePlan(plan)"
                  >
                    {{ expandedPlanId === plan.id ? "收起" : "展开" }}
                  </button>
                </td>
              </tr>
              <tr
                v-if="expandedPlanId === plan.id"
                :id="`plan-detail-${plan.id}`"
                class="detail-row"
              >
                <td colspan="10">
                  <div class="plan-detail" :data-plan-detail="plan.id">
                    <p
                      v-if="detailLoading || progressLoading"
                      class="state"
                      role="status"
                    >
                      读取中…
                    </p>
                    <div
                      v-if="detailError || progressError"
                      class="error-banner"
                      role="alert"
                    >
                      <p v-if="detailError">{{ detailError }}</p>
                      <p v-if="progressError">{{ progressError }}</p>
                    </div>

                    <section aria-label="方案受理与送达">
                      <h3>受理状态与实际送达量</h3>
                      <dl class="metrics" aria-label="方案受理与送达">
                        <div>
                          <dt>受理状态</dt>
                          <dd
                            class="numeric"
                            :data-progress-state="expandedPlanState ?? ''"
                          >
                            {{ planStateLabel(expandedPlanState) }}
                          </dd>
                        </div>
                        <div>
                          <dt>已认领（受理量，辆）</dt>
                          <dd class="numeric">
                            {{ planProgress?.claimed ?? plan.claimed }}
                          </dd>
                        </div>
                        <div>
                          <dt>实际已送达（辆）</dt>
                          <dd class="numeric">
                            {{ planProgress?.delivered ?? plan.delivered }}
                          </dd>
                        </div>
                        <div>
                          <dt>在途（辆）</dt>
                          <dd class="numeric">
                            {{ planProgress?.inTransit ?? "—" }}
                          </dd>
                        </div>
                        <div>
                          <dt>剩余未送达（辆）</dt>
                          <dd class="numeric">
                            {{ planProgress?.remaining ?? "—" }}
                          </dd>
                        </div>
                        <div>
                          <dt>撤销标记</dt>
                          <dd>
                            {{
                              cancelRequested
                                ? "已请求撤销，未发车余量将停止"
                                : "未撤销"
                            }}
                          </dd>
                        </div>
                        <div>
                          <dt>结果码</dt>
                          <dd class="numeric">
                            {{ planProgress?.resultCode ?? plan.resultCode }}
                          </dd>
                        </div>
                      </dl>
                    </section>

                    <PlanEffectsPanel
                      :effects="planEffects"
                      :loading="effectsLoading"
                      :error="effectsError"
                    />

                    <ComparisonExperimentPanel />

                    <section aria-label="趟次、任务分配与执行批次">
                      <h3>趟次、任务分配与执行批次</h3>
                      <p
                        v-if="tripRows.length === 0 && !detailLoading"
                        class="state"
                      >
                        暂无趟次。
                      </p>
                      <article
                        v-for="trip in tripRows"
                        :key="trip.id"
                        class="trip-card"
                        :data-trip-id="trip.id"
                      >
                        <header class="trip-head">
                          <strong class="numeric">
                            趟次 {{ trip.tripNo ?? "—" }}
                          </strong>
                          <span class="tag" :data-trip-state="trip.state">
                            {{ TRIP_STATE_LABELS[trip.state] }}
                          </span>
                          <span class="trip-facts numeric">
                            {{ tripFacts(trip) }}
                          </span>
                          <button
                            type="button"
                            class="inline-btn"
                            :aria-pressed="selectedTripId === trip.id"
                            @click="toggleTripRoute(trip)"
                          >
                            {{
                              selectedTripId === trip.id
                                ? "隐藏路线"
                                : "查看路线"
                            }}
                          </button>
                        </header>

                        <div
                          v-if="trip.allocations.length > 0"
                          class="table-wrap"
                        >
                          <table class="inner-table">
                            <caption>
                              任务分配
                            </caption>
                            <thead>
                              <tr>
                                <th scope="col">任务号</th>
                                <th scope="col" class="number-col">停靠序号</th>
                                <th scope="col">站点</th>
                                <th scope="col" class="number-col">
                                  分配量（辆）
                                </th>
                                <th scope="col" class="number-col">
                                  已送达（辆）
                                </th>
                                <th scope="col">预计送达</th>
                              </tr>
                            </thead>
                            <tbody>
                              <tr
                                v-for="allocation in trip.allocations"
                                :key="allocation.id"
                              >
                                <td class="numeric">{{ allocation.taskId }}</td>
                                <td class="numeric number-col">
                                  {{ allocation.stopNo }}
                                </td>
                                <td>
                                  {{ allocationStationLabel(allocation) }}
                                </td>
                                <td class="numeric number-col">
                                  {{ allocation.quantity }}
                                </td>
                                <td class="numeric number-col">
                                  {{ allocation.delivered }}
                                </td>
                                <td class="numeric">
                                  {{ formatCampusDateTime(allocation.eta) }}
                                </td>
                              </tr>
                            </tbody>
                          </table>
                        </div>

                        <div v-if="trip.batches.length > 0" class="batches">
                          <div
                            v-for="batch in trip.batches"
                            :key="batch.id"
                            class="batch"
                            :data-batch-id="batch.id"
                            :data-batch-state="batch.state"
                          >
                            <div class="batch-head">
                              <span class="batch-facts numeric">
                                {{ batchFacts(batch) }}
                              </span>
                              <span
                                class="tag"
                                :data-batch-state-label="batch.state"
                              >
                                {{ BATCH_STATE_LABELS[batch.state] }}
                              </span>
                              <button
                                type="button"
                                class="inline-btn"
                                :aria-expanded="isBatchExpanded(batch.id)"
                                @click="toggleBatch(batch)"
                              >
                                {{
                                  isBatchExpanded(batch.id)
                                    ? "收起批次详情"
                                    : "展开批次详情"
                                }}
                              </button>
                            </div>

                            <p
                              v-if="isRetryExhausted(batch)"
                              class="frozen-hint"
                              data-frozen-cargo
                            >
                              重试额度已用尽（{{ RETRY_LIMIT }}/{{
                                RETRY_LIMIT
                              }}），异常保留，冻结载货待处置，不再自动重试。
                            </p>

                            <div class="retry-row">
                              <button
                                type="button"
                                class="secondary"
                                :disabled="!canRetry(batch)"
                                :aria-describedby="
                                  !canRetry(batch)
                                    ? `retry-reason-${batch.id}`
                                    : undefined
                                "
                                @click="onRetryBatch(batch)"
                              >
                                {{
                                  retryState(batch.id).busy
                                    ? "人工重试中…"
                                    : "人工重试"
                                }}
                              </button>
                              <span
                                v-if="!canRetry(batch)"
                                :id="`retry-reason-${batch.id}`"
                                class="reason"
                                tabindex="0"
                              >
                                {{ retryDisabledReason(batch) }}
                              </span>
                              <span
                                v-if="retryState(batch.id).awaitingTimeout"
                                class="reason timeout-hint"
                                data-retry-timeout
                              >
                                原幂等键已保留，重新点击“人工重试”将复用原键。
                              </span>
                            </div>
                            <p
                              v-if="retryState(batch.id).error"
                              class="field-error"
                              role="alert"
                            >
                              {{ retryState(batch.id).error }}
                            </p>
                            <p
                              v-if="retryState(batch.id).success"
                              class="success"
                              role="status"
                            >
                              {{ retryState(batch.id).success }}
                            </p>

                            <div
                              v-if="isBatchExpanded(batch.id)"
                              class="batch-detail"
                            >
                              <p
                                v-if="batchLoading[batch.id]"
                                class="state"
                                role="status"
                              >
                                读取中…
                              </p>
                              <p
                                v-if="batchErrors[batch.id]"
                                class="field-error"
                                role="alert"
                              >
                                {{ batchErrors[batch.id] }}
                              </p>
                              <template v-if="batchDetails[batch.id]">
                                <p class="meta">
                                  脱敏失败尝试历史，共
                                  <span class="numeric">{{
                                    batchFailureCount(batch.id)
                                  }}</span>
                                  次。
                                </p>
                                <div
                                  v-if="batchFailureCount(batch.id) > 0"
                                  class="table-wrap"
                                >
                                  <table class="inner-table">
                                    <caption>
                                      失败尝试历史
                                    </caption>
                                    <thead>
                                      <tr>
                                        <th scope="col" class="number-col">
                                          尝试序号
                                        </th>
                                        <th scope="col" class="number-col">
                                          错误码
                                        </th>
                                        <th scope="col">可重试</th>
                                        <th scope="col">说明</th>
                                        <th scope="col">请求编号</th>
                                        <th scope="col">记录时间</th>
                                      </tr>
                                    </thead>
                                    <tbody>
                                      <tr
                                        v-for="failure in batchFailures(
                                          batch.id,
                                        )"
                                        :key="`${batch.id}-${failure.attemptNo}-${failure.requestId}`"
                                      >
                                        <td class="numeric number-col">
                                          {{ failure.attemptNo }}
                                        </td>
                                        <td class="numeric number-col">
                                          {{ failure.errorCode }}
                                        </td>
                                        <td>
                                          {{ failure.retryable ? "是" : "否" }}
                                        </td>
                                        <td>{{ failure.detail }}</td>
                                        <td class="numeric">
                                          {{ failure.requestId }}
                                        </td>
                                        <td class="numeric">
                                          {{
                                            formatCampusDateTime(
                                              failure.createdAt,
                                            )
                                          }}
                                        </td>
                                      </tr>
                                    </tbody>
                                  </table>
                                </div>
                                <p v-else class="state">暂无失败尝试记录。</p>
                              </template>
                            </div>
                          </div>
                        </div>
                        <p v-else class="state">暂无执行批次。</p>
                      </article>
                    </section>

                    <div
                      v-if="blockedTrucks.length > 0"
                      class="frozen-panel"
                      aria-label="故障冻结载货"
                      role="status"
                    >
                      <h3>故障冻结载货</h3>
                      <ul>
                        <li
                          v-for="truck in blockedTrucks"
                          :key="truck.id"
                          class="numeric"
                        >
                          调度车 {{ truck.code }}：故障冻结，冻结载货
                          {{ truck.cargo }} 辆，待处置。
                        </li>
                      </ul>
                    </div>

                    <section class="revoke-section" aria-label="撤销方案">
                      <h3>撤销方案</h3>
                      <p v-if="isReplay" class="hint">
                        历史回放（只读），禁止重试批次与撤销方案。
                      </p>
                      <p v-else-if="cancelRequested" class="hint">
                        方案已请求撤销，未发车余量将停止；已送达部分只能通过原分配反向补偿处理。
                      </p>
                      <form
                        class="revoke-form"
                        aria-label="撤销方案"
                        @submit.prevent="submitRevoke"
                      >
                        <label class="field">
                          <span>撤销原因</span>
                          <input
                            v-model="revokeReason"
                            name="revokeReason"
                            type="text"
                            maxlength="256"
                            :disabled="isReplay"
                          />
                        </label>
                        <label class="checkbox-field">
                          <input
                            v-model="revokeCompensate"
                            name="revokeCompensate"
                            type="checkbox"
                            :disabled="isReplay"
                          />
                          <span>对已送达分配发起反向补偿</span>
                        </label>
                        <button
                          type="submit"
                          class="primary"
                          :disabled="revokeDisabledReason !== ''"
                          :aria-describedby="
                            revokeDisabledReason !== ''
                              ? 'revoke-disabled-reason'
                              : undefined
                          "
                        >
                          {{ revokeUi.busy ? "撤销提交中…" : "撤销方案" }}
                        </button>
                        <span
                          v-if="revokeDisabledReason !== ''"
                          id="revoke-disabled-reason"
                          class="reason"
                          tabindex="0"
                        >
                          {{ revokeDisabledReason }}
                        </span>
                      </form>
                      <p v-if="revokeUi.error" class="field-error" role="alert">
                        {{ revokeUi.error }}
                      </p>
                      <p v-if="revokeUi.success" class="success" role="status">
                        {{ revokeUi.success }}
                      </p>
                      <div
                        v-if="currentReversalKey"
                        class="reversal-tracking"
                        aria-label="撤销补偿进度"
                      >
                        <h4>撤销补偿进度</h4>
                        <p class="meta">
                          撤销请求键：
                          <span class="numeric">{{ currentReversalKey }}</span>
                          <button
                            type="button"
                            class="inline-btn"
                            :disabled="reversalLoading"
                            @click="loadReversal(currentReversalKey)"
                          >
                            {{ reversalLoading ? "刷新中…" : "刷新补偿进度" }}
                          </button>
                        </p>
                        <p
                          v-if="reversalError"
                          class="field-error"
                          role="alert"
                        >
                          {{ reversalError }}
                        </p>
                        <div v-if="reversalDetail" class="table-wrap">
                          <table class="inner-table">
                            <caption>
                              {{
                                reversalDetail.reasonText
                              }}
                            </caption>
                            <thead>
                              <tr>
                                <th scope="col" class="number-col">行号</th>
                                <th scope="col">分配号</th>
                                <th scope="col">补偿任务号</th>
                                <th scope="col">状态</th>
                                <th scope="col" class="number-col">
                                  数量（辆）
                                </th>
                                <th scope="col" class="number-col">
                                  已补偿（辆）
                                </th>
                                <th scope="col" class="number-col">结果码</th>
                              </tr>
                            </thead>
                            <tbody>
                              <tr
                                v-for="line in reversalDetail.lines"
                                :key="line.lineNo"
                              >
                                <td class="numeric number-col">
                                  {{ line.lineNo }}
                                </td>
                                <td class="numeric">
                                  {{ line.allocationId ?? "—" }}
                                </td>
                                <td class="numeric">
                                  {{ line.compensationTaskId ?? "—" }}
                                </td>
                                <td>
                                  {{ REVERSE_STATE_LABELS[line.state] }}
                                </td>
                                <td class="numeric number-col">
                                  {{ line.quantity }}
                                </td>
                                <td class="numeric number-col">
                                  {{ line.compensated }}
                                </td>
                                <td class="numeric number-col">
                                  {{ line.resultCode }}
                                </td>
                              </tr>
                            </tbody>
                          </table>
                        </div>
                      </div>
                    </section>
                  </div>
                </td>
              </tr>
            </template>
          </tbody>
        </table>
      </div>
    </section>

    <section class="panel" aria-label="按操作编号核实">
      <h2>按操作编号核实</h2>
      <p class="hint">
        写操作超时或结果未知时先按请求编号核实最终状态，禁止自动重发。
      </p>
      <form
        class="inline-query-form"
        aria-label="操作核实"
        @submit.prevent="verifyOperation"
      >
        <label class="field">
          <span>请求编号</span>
          <input
            v-model="operationRequestId"
            name="operationRequestId"
            type="text"
            maxlength="64"
          />
        </label>
        <button type="submit" class="primary" :disabled="operationLoading">
          {{ operationLoading ? "核实中…" : "核实结果" }}
        </button>
      </form>
      <p v-if="operationError" class="field-error" role="alert">
        {{ operationError }}
      </p>
      <dl
        v-if="operationResult"
        class="operation-result"
        aria-label="操作核实结果"
      >
        <div>
          <dt>请求编号</dt>
          <dd class="numeric">{{ operationResult.requestId }}</dd>
        </div>
        <div>
          <dt>动作</dt>
          <dd>{{ operationResult.action }}</dd>
        </div>
        <div>
          <dt>状态</dt>
          <dd>
            {{
              OP_STATE_LABELS[operationResult.state] ?? operationResult.state
            }}
            <span class="numeric">（{{ operationResult.state }}）</span>
          </dd>
        </div>
        <div>
          <dt>结果码</dt>
          <dd class="numeric">{{ operationResult.resultCode }}</dd>
        </div>
        <div>
          <dt>轮次</dt>
          <dd class="numeric">{{ operationResult.roundId ?? "—" }}</dd>
        </div>
        <div>
          <dt>方案号</dt>
          <dd class="numeric">{{ operationResult.planId ?? "—" }}</dd>
        </div>
        <div>
          <dt>任务号</dt>
          <dd class="numeric">{{ operationResult.taskId ?? "—" }}</dd>
        </div>
        <div>
          <dt>批次号</dt>
          <dd class="numeric">{{ operationResult.batchId ?? "—" }}</dd>
        </div>
        <div>
          <dt>仿真时刻</dt>
          <dd class="numeric">
            {{ formatCampusDateTime(operationResult.simAt) }}
          </dd>
        </div>
        <div>
          <dt>真实时间</dt>
          <dd class="numeric">
            {{ formatCampusDateTime(operationResult.createdAt) }}
          </dd>
        </div>
      </dl>
      <p v-else-if="operationChecked && !operationError" class="state">
        未查询到操作记录。
      </p>
    </section>

    <section class="panel" aria-label="脱敏审计流水">
      <h2>脱敏审计流水</h2>
      <form
        class="audit-form"
        aria-label="审计流水查询"
        @submit.prevent="queryAuditLogs"
      >
        <label class="field">
          <span>请求编号</span>
          <input
            v-model="auditQuery.requestId"
            name="auditRequestId"
            type="text"
            maxlength="64"
          />
        </label>
        <label class="field">
          <span>动作</span>
          <input
            v-model="auditQuery.action"
            name="auditAction"
            type="text"
            maxlength="64"
          />
        </label>
        <label class="field">
          <span>方案编号</span>
          <input
            v-model="auditQuery.planId"
            name="auditPlanId"
            type="text"
            maxlength="64"
          />
        </label>
        <label class="field">
          <span>任务编号</span>
          <input
            v-model="auditQuery.taskId"
            name="auditTaskId"
            type="text"
            maxlength="64"
          />
        </label>
        <button type="submit" class="primary" :disabled="auditLoading">
          {{ auditLoading ? "查询中…" : "查询审计流水" }}
        </button>
      </form>
      <p v-if="auditError" class="field-error" role="alert">{{ auditError }}</p>
      <p v-if="auditItems.length === 0 && auditChecked" class="state">
        未查询到脱敏审计流水。
      </p>
      <div v-else-if="auditItems.length > 0" class="table-wrap">
        <table class="audit-table">
          <caption>
            脱敏审计流水（不展示密码、Cookie、令牌等敏感字段）
          </caption>
          <thead>
            <tr>
              <th scope="col">真实时间</th>
              <th scope="col">仿真时刻</th>
              <th scope="col">动作</th>
              <th scope="col">状态</th>
              <th scope="col" class="number-col">结果码</th>
              <th scope="col">请求编号</th>
              <th scope="col">关联</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="log in auditItems" :key="log.id">
              <td class="numeric">{{ formatCampusDateTime(log.createdAt) }}</td>
              <td class="numeric">{{ formatCampusDateTime(log.simAt) }}</td>
              <td>{{ log.action }}</td>
              <td>{{ OP_STATE_LABELS[log.state] ?? log.state }}</td>
              <td class="numeric number-col">{{ log.resultCode }}</td>
              <td class="numeric">{{ log.requestId }}</td>
              <td class="numeric">{{ auditRelationText(log) }}</td>
            </tr>
          </tbody>
        </table>
      </div>
    </section>
  </div>
</template>

<style scoped>
.dispatch-records {
  display: grid;
  gap: var(--space-4);
}

.panel {
  display: grid;
  gap: var(--space-3);
  padding: var(--space-4);
  border: 1px solid var(--color-divider);
  border-radius: var(--radius-control);
}

h2,
h3,
h4 {
  margin: 0;
  font-weight: var(--font-weight-strong);
}

h2 {
  font-size: var(--font-size-section-title);
  line-height: var(--line-height-section-title);
}

h3 {
  font-size: var(--font-size-body);
  line-height: var(--line-height-body);
}

h4 {
  font-size: var(--font-size-caption);
  line-height: var(--line-height-caption);
}

.section-head {
  display: flex;
  flex-wrap: wrap;
  align-items: baseline;
  justify-content: space-between;
  gap: var(--space-2);
}

.filter-form,
.audit-form {
  display: flex;
  flex-wrap: wrap;
  align-items: flex-end;
  gap: var(--space-3);
}

.filter-actions,
.inline-query-form,
.revoke-form,
.retry-row,
.batch-head,
.trip-head {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: var(--space-2);
}

.field {
  display: grid;
  gap: var(--space-1);
  min-width: 160px;
}

.field > span {
  color: var(--color-text-muted);
  font-size: var(--font-size-caption);
  line-height: var(--line-height-caption);
}

input,
select {
  box-sizing: border-box;
  height: var(--control-height);
  padding: 0 var(--space-3);
  border: 1px solid var(--control-border-color);
  border-radius: var(--radius-control);
  background: var(--color-bg);
  color: var(--color-text);
  font: inherit;
  font-variant-numeric: tabular-nums;
}

button {
  box-sizing: border-box;
  min-height: var(--control-height);
  padding: 0 var(--space-4);
  border-radius: var(--radius-control);
  font: inherit;
  font-weight: 500;
  cursor: pointer;
  transition:
    background-color 150ms ease,
    border-color 150ms ease;
}

button.primary {
  border: 1px solid var(--color-text);
  background: var(--color-text);
  color: var(--color-bg);
}

button.primary:hover:not(:disabled) {
  background: #2c2c2c;
}

button.secondary {
  border: 1px solid var(--control-border-color);
  background: var(--color-bg);
  color: var(--color-text);
}

button.secondary:hover:not(:disabled) {
  background: var(--color-surface);
  border-color: #525252;
}

button:disabled {
  cursor: not-allowed;
  opacity: 0.55;
}

.inline-btn {
  min-height: 0;
  padding: 2px var(--space-2);
  border: 1px solid var(--color-divider);
  background: var(--color-bg);
  color: var(--color-text);
  font-size: var(--font-size-caption);
}

.meta,
.hint,
.state {
  margin: 0;
  color: var(--color-text-muted);
  font-size: var(--font-size-caption);
  line-height: var(--line-height-caption);
}

.field-error {
  margin: 0;
  color: var(--color-shortage);
  font-size: var(--font-size-caption);
  line-height: var(--line-height-caption);
}

.success {
  margin: 0;
  color: var(--color-normal);
  font-size: var(--font-size-caption);
  line-height: var(--line-height-caption);
}

.frozen-hint {
  margin: 0;
  color: var(--color-fault);
  font-size: var(--font-size-caption);
  line-height: var(--line-height-caption);
}

.reason {
  flex: 1 1 220px;
  padding: 2px var(--space-2);
  border-radius: var(--radius-control);
  background: var(--color-surface);
  color: var(--color-text-muted);
  font-size: var(--font-size-caption);
  line-height: var(--line-height-caption);
}

.timeout-hint {
  color: var(--color-backlog);
}

.error-banner {
  padding: var(--space-3);
  border: 1px solid #f5c2be;
  border-radius: var(--radius-control);
  background: #fef2f2;
  color: var(--color-shortage);
  font-size: var(--font-size-caption);
  line-height: var(--line-height-caption);
}

.error-banner p {
  margin: 0;
}

.table-wrap {
  overflow-x: auto;
}

.plan-table,
.inner-table,
.audit-table {
  width: 100%;
  border-collapse: collapse;
  font-size: var(--font-size-body);
  line-height: var(--line-height-body);
}

.plan-table th,
.plan-table td,
.inner-table th,
.inner-table td,
.audit-table th,
.audit-table td {
  height: var(--table-row-height);
  padding: var(--space-2) var(--space-3);
  border-bottom: 1px solid var(--color-divider);
  text-align: left;
  white-space: nowrap;
}

.plan-table th,
.inner-table th,
.audit-table th {
  color: var(--color-text-muted);
  font-size: var(--font-size-caption);
  font-weight: 500;
  background: #fafafa;
}

.plan-table tbody tr:not(.detail-row) {
  transition: background-color 120ms ease;
}

.plan-table tbody tr:not(.detail-row):hover {
  background: #fafafa;
}

.number-col {
  text-align: right;
}

.tag {
  display: inline-flex;
  align-items: center;
  padding: 2px 10px;
  border: 1px solid #e5e5e5;
  border-radius: var(--radius-tag);
  background: var(--color-surface);
  color: var(--color-text);
  font-size: var(--font-size-caption);
  line-height: var(--line-height-caption);
  font-weight: 500;
}

.tag[data-plan-state="SUCCESS"] {
  border-color: #bbf7d0;
  background: #f0fdf4;
  color: var(--color-normal);
}

.tag[data-plan-state="EXECUTING"] {
  border-color: #bfdbfe;
  background: #eff6ff;
  color: var(--color-transit);
}

.tag[data-plan-state="PARTIAL_SUCCESS"] {
  border-color: #fde68a;
  background: #fffbeb;
  color: var(--color-backlog);
}

.tag[data-plan-state="FAILED"] {
  border-color: #f5c2be;
  background: #fef2f2;
  color: var(--color-shortage);
}

.detail-row > td {
  padding: 0;
  background: var(--color-surface);
}

.plan-detail {
  display: grid;
  gap: var(--space-4);
  padding: var(--space-4);
  white-space: normal;
}

.metrics {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(160px, 1fr));
  gap: var(--space-3);
  margin: 0;
  padding: var(--space-3);
  border-radius: var(--radius-control);
  background: var(--color-bg);
}

.metrics dt {
  color: var(--color-text-muted);
  font-size: var(--font-size-caption);
  line-height: var(--line-height-caption);
}

.metrics dd {
  margin: var(--space-1) 0 0;
  font-weight: var(--font-weight-strong);
}

.trip-card {
  display: grid;
  gap: var(--space-3);
  padding: var(--space-3);
  border: 1px solid var(--color-divider);
  border-radius: var(--radius-control);
  background: var(--color-bg);
}

.trip-head {
  padding-bottom: var(--space-2);
  border-bottom: 1px solid var(--color-divider);
  font-size: var(--font-size-caption);
  line-height: var(--line-height-caption);
}

.inner-table caption,
.audit-table caption {
  padding-bottom: var(--space-2);
  color: var(--color-text-muted);
  font-size: var(--font-size-caption);
  line-height: var(--line-height-caption);
  text-align: left;
}

.batches {
  display: grid;
  gap: var(--space-2);
}

.batch {
  display: grid;
  gap: var(--space-2);
  padding: var(--space-3);
  border: 1px solid var(--color-divider);
  border-radius: var(--radius-control);
}

.batch-head {
  font-size: var(--font-size-caption);
  line-height: var(--line-height-caption);
}

.batch-detail {
  padding-top: var(--space-2);
  border-top: 1px solid var(--color-divider);
}

.revoke-section,
.reversal-tracking {
  display: grid;
  gap: var(--space-2);
  padding-top: var(--space-3);
  border-top: 1px solid var(--color-divider);
}

.checkbox-field {
  display: inline-flex;
  align-items: center;
  gap: var(--space-2);
  color: var(--color-text-muted);
  font-size: var(--font-size-caption);
  line-height: var(--line-height-caption);
}

.checkbox-field input {
  height: auto;
}

.frozen-panel {
  padding: var(--space-3);
  border: 1px solid #f0abfc;
  border-radius: var(--radius-control);
  background: #fdf4ff;
  color: var(--color-fault);
}

.frozen-panel ul {
  margin: var(--space-1) 0 0;
  padding-left: var(--space-4);
}

.operation-result {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(180px, 1fr));
  gap: var(--space-3);
  margin: 0;
  padding: var(--space-3);
  border-radius: var(--radius-control);
  background: var(--color-surface);
}

.operation-result dt {
  color: var(--color-text-muted);
  font-size: var(--font-size-caption);
  line-height: var(--line-height-caption);
}

.operation-result dd {
  margin: var(--space-1) 0 0;
  font-weight: var(--font-weight-strong);
}
</style>
