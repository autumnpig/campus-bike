/**
 * 与 docs/openapi.yaml 严格对齐的传输类型与枚举字典。
 * 主键一律使用正十进制字符串；时间使用带偏移的 ISO 8601 字符串。
 */

export type EntityId = string;
export type AdminId = string;
export type DateTime = string;
export type LocalDate = string;
export type LocalTime = string;

export const ADMIN_ROLES = ["ADMIN"] as const;
export type AdminRole = (typeof ADMIN_ROLES)[number];

export const MODES = ["AUTO", "MANUAL"] as const;
export type Mode = (typeof MODES)[number];

export const CLOCKS = ["STOPPED", "RUNNING", "PAUSED", "FAULTED"] as const;
export type Clock = (typeof CLOCKS)[number];

export const EVENT_KINDS = [
  "CLASS_START",
  "CLASS_END",
  "MEAL",
  "LIBRARY_OPEN",
  "LIBRARY_CLOSE",
] as const;
export type EventKind = (typeof EVENT_KINDS)[number];

export const TARGET_MODES = ["ABSOLUTE", "DELTA"] as const;
export type TargetMode = (typeof TARGET_MODES)[number];

export const EVENT_DIRECTIONS = ["SUPPLY", "DEMAND"] as const;
export type EventDirection = (typeof EVENT_DIRECTIONS)[number];

export const BIKE_STATES = ["AT_STATION", "IN_TRANSIT"] as const;
export type BikeState = (typeof BIKE_STATES)[number];

export const TRUCK_STATES = [
  "IDLE",
  "TO_PICKUP",
  "LOADING",
  "IN_TRANSIT",
  "UNLOADING",
  "BLOCKED",
] as const;
export type TruckState = (typeof TRUCK_STATES)[number];

export const SOURCES = [
  "EVENT",
  "PATROL",
  "REPORT",
  "MANUAL",
  "COMPENSATION",
] as const;
export type Source = (typeof SOURCES)[number];

export const TASK_TYPES = ["PRE_DISPATCH", "REPLENISH", "COMPENSATE"] as const;
export type TaskType = (typeof TASK_TYPES)[number];

export const REASONS = [
  "EVENT_WINDOW",
  "THRESHOLD",
  "SHORTAGE_REPORT",
  "SURPLUS_REPORT",
  "MANUAL_TASK",
  "MANUAL_INSPECTION",
  "EVENT_RERUN",
  "REVERSAL",
] as const;
export type Reason = (typeof REASONS)[number];

export const REPORT_REASONS = ["SHORTAGE_REPORT", "SURPLUS_REPORT"] as const;
export type ReportReason = (typeof REPORT_REASONS)[number];

export const REPORT_DISPOSITIONS = [
  "CREATED_TASK",
  "MERGED_TASK",
  "LINKED_EVENT",
  "RECORDED_ONLY",
  "SUPPRESSED",
  "DEDUPLICATED",
] as const;
export type ReportDisposition = (typeof REPORT_DISPOSITIONS)[number];

export const URGENCIES = ["HIGH", "LOW", "NORMAL"] as const;
export type Urgency = (typeof URGENCIES)[number];

export const TASK_STATES = [
  "WAITING",
  "CLAIMED",
  "EXECUTING",
  "COMPLETED",
  "CANCELLED",
  "EXPIRED",
  "FAILED",
] as const;
export type TaskState = (typeof TASK_STATES)[number];

export const PLAN_STATES = [
  "PENDING",
  "EXECUTING",
  "SUCCESS",
  "PARTIAL_SUCCESS",
  "FAILED",
] as const;
export type PlanState = (typeof PLAN_STATES)[number];

export const TRIP_STATES = [
  "RESERVED",
  "DEPARTED",
  "COMPLETED",
  "CANCELLED",
  "BLOCKED",
] as const;
export type TripState = (typeof TRIP_STATES)[number];

export const STAGES = ["LOAD", "UNLOAD"] as const;
export type Stage = (typeof STAGES)[number];

export const BATCH_STATES = [
  "PENDING",
  "PROCESSING",
  "RETRY_WAIT",
  "SUCCESS",
  "FAILED",
  "CANCELLED",
] as const;
export type BatchState = (typeof BATCH_STATES)[number];

export const MOVEMENT_KINDS = ["INIT", "RIDE", "LOAD", "UNLOAD"] as const;
export type MovementKind = (typeof MOVEMENT_KINDS)[number];

export const REVERSE_STATES = [
  "REQUESTED",
  "CANCELLED",
  "COMPENSATING",
  "COMPENSATED",
  "PARTIAL",
  "FAILED",
] as const;
export type ReverseState = (typeof REVERSE_STATES)[number];

export const OP_STATES = [
  "ACCEPTED",
  "SUCCEEDED",
  "REJECTED",
  "FAILED",
] as const;
export type OpState = (typeof OP_STATES)[number];

export const PRIORITIES = [1, 2, 3, 4] as const;
export type Priority = (typeof PRIORITIES)[number];

export const PHASES = [
  "READY",
  "CLOCK",
  "TRANSPORT",
  "RETRY",
  "RIDE",
  "EVENT",
  "DISPATCH",
  "AUDIT",
] as const;
export type Phase = (typeof PHASES)[number];

export const RESULT_CODES = [
  0, 1001, 1002, 1003, 1004, 1005, 2001, 2002, 2003, 2004, 3001, 3002, 3003,
  3004, 3005, 4001, 4002, 5001, 5002, 5003,
] as const;
export type ResultCode = (typeof RESULT_CODES)[number];

export const TARGET_SOURCES = ["BASE", "EVENT"] as const;
export type TargetSource = (typeof TARGET_SOURCES)[number];

export const MAP_NODE_TYPES = [
  "STATION",
  "BUILDING",
  "JUNCTION",
  "DEPOT",
] as const;
export type MapNodeType = (typeof MAP_NODE_TYPES)[number];

export const ROAD_TYPES = ["MAIN", "BRANCH"] as const;
export type RoadType = (typeof ROAD_TYPES)[number];

/** 通用分页结构，page 从 1 开始，size 上限 100。 */
export interface Paged<T> {
  page: number;
  size: number;
  total: number;
  items: T[];
}

/* -------------------------------------------------------------------------- */
/* 认证与会话                                                                 */
/* -------------------------------------------------------------------------- */

export interface Administrator {
  id: AdminId;
  username: "admin";
  role: AdminRole;
}

export interface LoginResult {
  id: AdminId;
  role: AdminRole;
}

export interface CsrfCredentials {
  header: "X-CSRF-TOKEN";
  token: string;
}

export interface HealthData {
  ready: boolean;
}

export interface LoginRequest {
  username: string;
  password: string;
}

/* -------------------------------------------------------------------------- */
/* 站点、库存与阈值策略                                                       */
/* -------------------------------------------------------------------------- */

export interface StationDetail {
  id: EntityId;
  code: string;
  name: string;
  area: string;
  nodeCode: string;
  capacity: number;
  version: number;
  updatedAt?: DateTime;
}

export type StationPage = Paged<StationDetail>;

export interface StationPolicy {
  stationId: EntityId;
  baseTarget: number;
  urgentPct: number;
  triggerPct: number;
  clearPct: number;
  cooldownMinutes: number;
  version: number;
}

export interface UpdateStationRequest {
  name?: string;
  capacity?: number;
}

export interface UpdateStationPolicyRequest {
  baseTarget?: number;
  urgentPct?: number;
  triggerPct?: number;
  clearPct?: number;
  cooldownMinutes?: number;
}

export interface StationInventoryItem {
  stationId: EntityId;
  code: string;
  name: string;
  area: string;
  capacity: number;
  onHand: number;
  reservedOut: number;
  reservedIn: number;
  target: number;
  targetSource?: TargetSource;
  activeEventId?: EntityId | null;
  gap: number;
  availableSurplus?: number;
  /** 预约调入中预计可在截止前按时送达的数量（可选新字段）。 */
  onTimeReservedIn?: number;
  /** 预约调入中预计截止后才送达的迟到数量（可选新字段）。 */
  lateReservedIn?: number;
  /** 扣除按时送达后的截止前剩余缺口（可选新字段）。 */
  remainingGap?: number;
  /** 截止后是否存在迟到调入导致的溢出风险（可选新字段）。 */
  postDeadlineOverflowRisk?: boolean;
  /** 扣除按时/迟到预约调入后的预计溢出辆数（可选新字段）。 */
  projectedOverflow?: number;
  /** 供车站未来窗口预留借出量（可选新字段）。 */
  donorReservedBorrow?: number;
  /** 供车站扣除预留借出后的真实可供调出量（可选新字段）。 */
  donorAvailableSupply?: number;
  /** 站点当前预计空位（可选新字段，缺省按 capacity - onHand 计算）。 */
  emptySlots?: number;
  alertOpen: boolean;
  alertCycle: number;
  cooldownUntil?: DateTime | null;
  simAt: DateTime;
}

export interface InventorySnapshot {
  roundId: EntityId;
  simAt: DateTime;
  atStation: number;
  inTransit: number;
  total: number;
  items: StationInventoryItem[];
}

export interface StationRidePoint {
  simAt: DateTime;
  out: number;
  in: number;
}

export interface StationRides {
  roundId: EntityId;
  stationId: EntityId;
  items: StationRidePoint[];
}

/* -------------------------------------------------------------------------- */
/* 作息事件与调度车队                                                         */
/* -------------------------------------------------------------------------- */

export interface EventTargetInput {
  stationId: EntityId;
  targetMode: TargetMode;
  targetValue: number;
  direction: EventDirection;
  rationale: string;
}

export interface EventCreateRequest {
  name: string;
  kind: EventKind;
  localTime: LocalTime;
  weekdays: number[];
  enabled?: boolean;
  targets: EventTargetInput[];
}

export interface EventUpdateRequest {
  name?: string;
  kind?: EventKind;
  localTime?: LocalTime;
  weekdays?: number[];
  enabled?: boolean;
  targets?: EventTargetInput[];
}

export interface EventSummary {
  id: EntityId;
  name: string;
  kind: EventKind;
  localTime: LocalTime;
  weekdays: number[];
  enabled: boolean;
  targetCount?: number;
  version: number;
}

export interface EventDetail {
  id: EntityId;
  name: string;
  kind: EventKind;
  localTime: LocalTime;
  weekdays: number[];
  enabled: boolean;
  targets: EventTargetInput[];
  version: number;
}

export type EventPage = Paged<EventSummary>;

export interface TruckCreateRequest {
  code: string;
  nodeCode: string;
  area?: string | null;
  capacity?: number;
}

export interface UpdateTruckRequest {
  capacity?: number;
  area?: string | null;
  enabled?: boolean;
}

export interface TruckItem {
  id: EntityId;
  roundId: EntityId;
  code: string;
  area: string | null;
  capacity: number;
  enabled: boolean;
  state: TruckState;
  nodeCode: string;
  cargo: number;
  availableAt: DateTime;
  activeTripId?: EntityId | null;
  version: number;
}

export type TruckPage = Paged<TruckItem>;

/* -------------------------------------------------------------------------- */
/* 上报、巡检、模式与任务池                                                   */
/* -------------------------------------------------------------------------- */

export interface ReportRequest {
  stationId: EntityId;
  reason: ReportReason;
  note?: string | null;
  /** 突发缺车注入额外需求辆数（可选演示字段）。 */
  extraDemand?: number;
  /** 事件幂等编号（可选演示字段）。 */
  eventKey?: string;
  /** 期望完成分钟数（可选演示字段）。 */
  dueMinutes?: number;
}

export interface ReportResult {
  taskId: EntityId | null;
  disposition: ReportDisposition;
  resultCode: ResultCode;
  detail: string;
  /** 重复事件去重标记（可选新字段）。 */
  deduplicated?: boolean;
  /** 上报后站点的剩余净缺口（可选新字段）。 */
  remainingGap?: number;
  /** 回传的事件编号（可选新字段）。 */
  eventKey?: string;
}

export interface InspectionRequest {
  stationId?: EntityId;
}

export interface InspectionResult {
  checked: number;
  shortages: number;
  simAt: DateTime;
  mode: Mode;
  taskIds?: EntityId[];
}

export interface DispatchModeState {
  mode: Mode;
  modeEpoch: number;
  configVersion: number;
}

export interface UpdateDispatchModeRequest {
  mode: Mode;
}

export interface TaskItem {
  id: EntityId;
  roundId: EntityId;
  source: Source;
  taskType: TaskType;
  eventId?: EntityId | null;
  eventInstanceId: string | null;
  demandRound: number;
  reason: Reason;
  stationId: EntityId;
  pickupId: EntityId | null;
  priority: Priority;
  urgency: Urgency;
  deadline: DateTime | null;
  simAt: DateTime;
  createdAt: DateTime;
  state: TaskState;
  quantity: number;
  claimedPending: number;
  delivered: number;
  claimable: number;
  truckId: EntityId | null;
  cancelRequested: boolean;
  resultCode: ResultCode;
  /** 可读失败/结果原因（与后端 failureReasonText 对齐）。 */
  failureReasonText?: string | null;
  /** 截止时间（新字段别名，缺省回退 deadline）。 */
  deadlineAt?: DateTime | null;
  /** 预计卸车完成时间（3003 超时说明字段）。 */
  estimatedCompletionAt?: DateTime | null;
  /** 预计超时分钟数（3003 超时说明字段）。 */
  overtimeMinutes?: number | null;
  /** 调度决策依据明细（与后端 decisionRationale 对齐）。 */
  decisionRationale?: DecisionRationale | null;
  /** 预约调入中按时送达数量。 */
  onTimeReservedIn?: number;
  /** 预约调入中迟到送达数量。 */
  lateReservedIn?: number;
  /** 扣除按时送达后的截止前剩余缺口。 */
  remainingGap?: number;
  /** 截止后是否存在迟到调入导致的溢出风险。 */
  postDeadlineOverflowRisk?: boolean;
  /** 预计溢出辆数。 */
  projectedOverflow?: number;
  /** 可读原因描述（旧别名，优先使用 failureReasonText）。 */
  reasonText?: string | null;
  /** 调度决策依据摘要（旧别名，优先使用 decisionRationale）。 */
  decisionSummary?: TaskDecisionSummary | null;
}

export interface DecisionRationale {
  targetStock: number;
  currentStock: number;
  reservedOut: number;
  reservedIn: number;
  onTimeReservedIn: number;
  lateReservedIn: number;
  remainingGap: number;
  postDeadlineOverflowRisk: boolean;
  donorStationCode?: string | null;
  donorReservedBorrow: number;
  donorAvailableSupply: number;
  donorDistanceM: number;
  truckCode?: string | null;
  truckCapacity: number;
  plannedQuantity: number;
  estimatedCompletionAt?: DateTime | null;
  overtimeMinutes: number;
  strategy: string;
  greedyNote: string;
  sameAreaPreferred: boolean;
}

export interface TaskDecisionSummary {
  supplyStationCode?: string;
  supplyStationName?: string;
  supplySelectionReason?: string;
  reservedFutureDemand?: number;
  shortestPathDistanceM?: number;
  truckCapacity?: number;
  strategyNote?: string;
}

export type TaskPage = Paged<TaskItem>;

export interface TaskAllocationItem {
  id: EntityId;
  tripId: EntityId;
  planId: EntityId;
  taskId: EntityId;
  stationId: EntityId;
  stopNo: number;
  quantity: number;
  delivered: number;
  eta: DateTime;
}

export interface TaskDetail extends TaskItem {
  allocations: TaskAllocationItem[];
  snapshot?: Record<string, unknown>;
}

export interface ManualTaskRequest {
  stationId: EntityId;
  note?: string | null;
}

/* -------------------------------------------------------------------------- */
/* 批次、方案、趟次与撤销补偿                                                 */
/* -------------------------------------------------------------------------- */

export interface BatchFailureItem {
  attemptNo: number;
  errorCode: ResultCode;
  retryable: boolean;
  detail: string;
  requestId: string;
  createdAt: DateTime;
}

export interface BatchSummary {
  id: EntityId;
  tripId: EntityId;
  stage: Stage;
  stopNo: number;
  stationId: EntityId;
  quantity: number;
  dueAt: DateTime;
  state: BatchState;
  retryCount: number;
  retryAt?: DateTime | null;
  resultCode: ResultCode;
  finishAt?: DateTime | null;
}

export interface BatchDetail extends BatchSummary {
  failures: BatchFailureItem[];
}

export interface BatchRetryAccepted {
  id: EntityId;
  state: BatchState;
  retryCount: number;
}

export interface PlanSummary {
  id: EntityId;
  roundId: EntityId;
  executionKey: string;
  cycleNo: number;
  source: Source;
  state: PlanState;
  claimed: number;
  delivered: number;
  simAt: DateTime;
  finishAt?: DateTime | null;
  cancelRequested: boolean;
  resultCode: ResultCode;
  createdAt: DateTime;
}

export type PlanPage = Paged<PlanSummary>;

export interface TripAllocationSummary {
  id: EntityId;
  taskId: EntityId;
  stopNo: number;
  stationId: EntityId;
  stationName?: string;
  quantity: number;
  delivered: number;
  eta: DateTime;
}

export interface TripDetail {
  id: EntityId;
  tripNo: number;
  truckId: EntityId;
  truckCode?: string;
  pickupId: EntityId;
  pickupName?: string;
  state: TripState;
  quantity: number;
  departAt?: DateTime | null;
  eta: DateTime;
  finishAt?: DateTime | null;
  distanceM: number;
  traveledM: number;
  failureReasonText?: string | null;
  deadlineAt?: DateTime | null;
  estimatedCompletionAt?: DateTime | null;
  overtimeMinutes?: number | null;
  decisionRationale?: DecisionRationale | null;
  allocations: TripAllocationSummary[];
}

export interface PlanDetail extends PlanSummary {
  trips: TripDetail[];
}

export interface TripProgressItem {
  id: EntityId;
  state: TripState;
  truckId: EntityId;
  batches: BatchSummary[];
}

export interface PlanProgress {
  id: EntityId;
  state: PlanState;
  claimed: number;
  delivered: number;
  inTransit: number;
  remaining: number;
  cancelRequested: boolean;
  resultCode: ResultCode;
  trips: TripProgressItem[];
}

export interface PreDispatchRequest {
  eventId: EntityId;
  localDate: LocalDate;
}

export interface PreDispatchItem {
  stationId: EntityId;
  demandRound: number;
  taskId: EntityId | null;
  resultCode?: ResultCode;
}

export interface PreDispatchResult {
  eventId: EntityId;
  eventInstanceId: string;
  items: PreDispatchItem[];
}

export interface ReversalRequest {
  reasonText: string;
  compensate: boolean;
}

export interface ReversalSummary {
  requestKey: string;
  state: ReverseState;
  lineCount?: number;
}

export interface ReversalLineItem {
  lineNo: number;
  allocationId: EntityId | null;
  compensationTaskId: EntityId | null;
  state: ReverseState;
  quantity: number;
  compensated: number;
  resultCode: ResultCode;
}

export interface ReversalDetail {
  requestKey: string;
  planId?: EntityId | null;
  taskId?: EntityId | null;
  reasonText: string;
  lines: ReversalLineItem[];
}

/* -------------------------------------------------------------------------- */
/* 仿真控制与轮次                                                             */
/* -------------------------------------------------------------------------- */

export interface SimulationState {
  roundId: EntityId;
  scenarioVersion: string;
  seed: number;
  clock: Clock;
  mode: Mode;
  modeEpoch: number;
  simAt: DateTime;
  startAt: DateTime;
  speed: number;
  tickSeconds: 60;
  cursorNo: number;
  phase: Phase;
  configVersion: number;
  stepTargetSimAt?: DateTime | null;
  lastCode: ResultCode;
  atStation?: number;
  riding?: number;
  inTransit?: number;
  total?: number;
  expectedTotal?: number;
  conserved?: boolean;
  conservation?: ConservationSummary;
}

export interface SimulationConfigRequest {
  speed: number;
}

export interface SimulationRoundItem {
  roundId: EntityId;
  active: boolean;
  scenarioVersion: string;
  seed: number;
  clock: Clock;
  simAt: DateTime;
  startAt: DateTime;
  createdAt: DateTime;
}

export type SimulationRoundPage = Paged<SimulationRoundItem>;

export interface RoundRebuildRequest {
  roundId: EntityId;
  transportVersion: string;
  scenarioVersion: string;
  startAt?: DateTime | null;
  confirmed: boolean;
}

/* -------------------------------------------------------------------------- */
/* 首页聚合、地图、路线、效果与审计                                           */
/* -------------------------------------------------------------------------- */

export interface TransportSummary {
  activeTrips: number;
  blockedTrips: number;
  inTransitBikes: number;
  blockedBikes: number;
  activeReservations: number;
}

export interface ConservationSummary {
  atStation: number;
  riding: number;
  inTransit: number;
  total: number;
  expectedTotal?: number;
  conserved: boolean;
}

export interface StudentMovementItem {
  id: string;
  movementId: number;
  kind: "BORROW" | "RETURN";
  stationId: EntityId;
  stationName?: string | null;
  fromStationId: EntityId;
  toStationId: EntityId;
  delta: number;
  reasonLabel: string;
  simTime: DateTime;
}

export interface DispatchMovementItem {
  id: string;
  movementId: number;
  batchId?: EntityId | null;
  tripId?: EntityId | null;
  truckId?: EntityId | null;
  truckCode?: string | null;
  stationId: EntityId;
  stationName?: string | null;
  kind: "LOAD" | "UNLOAD";
  delta: number;
  reasonLabel: string;
  simTime: DateTime;
}

export interface StudentFlowRecord {
  fromStationId: EntityId;
  fromStationCode?: string | null;
  fromStationName?: string | null;
  toStationId: EntityId;
  toStationCode?: string | null;
  toStationName?: string | null;
  mode: "RIDE" | "WALK";
  rideCount: number;
  walkCount: number;
  totalCount: number;
}

export interface SimulationMovementItem {
  id: string;
  movementId?: number;
  kind:
    | "BORROW"
    | "RETURN"
    | "STUDENT_BORROW"
    | "STUDENT_RETURN"
    | "DISPATCH_LOAD"
    | "DISPATCH_UNLOAD"
    | MovementKind;
  stationId: EntityId;
  stationName?: string | null;
  fromStationId?: EntityId | null;
  toStationId?: EntityId | null;
  batchId?: EntityId | null;
  tripId?: EntityId | null;
  taskId?: EntityId | null;
  truckId?: EntityId | null;
  truckCode?: string | null;
  mode?: "WALK" | "RIDE";
  delta: number;
  reasonLabel?: string;
  label?: string;
  simTime?: DateTime;
  simAt: DateTime;
}

export interface SimulationMovementsResponse {
  roundId?: EntityId;
  simAt?: DateTime;
  since?: DateTime | null;
  limit?: number;
  studentMovements?: StudentMovementItem[];
  dispatchMovements?: DispatchMovementItem[];
  studentFlows?: StudentFlowRecord[];
  note?: string;
  /** 兼容旧结构（可选）。 */
  fromSimAt?: DateTime | null;
  toSimAt?: DateTime | null;
  items?: SimulationMovementItem[];
}

export type SimulationJumpPreset =
  "MORNING_PEAK" | "CLASS_END" | "DECISION_MOMENT";

export interface SimulationJumpRequest {
  /** 目标仿真时间（HH:mm 或带偏移的 ISO 8601）。 */
  targetTime?: string;
  /** 预设潮汐时刻。 */
  preset?: SimulationJumpPreset;
}

export interface ExperimentCompareRequest {
  seed?: number;
  windowStart?: string;
  windowEnd?: string;
}

export interface ExperimentConditions {
  seed: number;
  windowStart: string;
  windowEnd: string;
  windowMinutes: number;
  initialBikesTotal: number;
  stationCount: number;
  truckCount: number;
  truckCapacityTotal: number;
  scenarioVersion: string;
  fixedRebalanceRule: string;
  autoDispatchRule: string;
  metricDefinitions: string;
}

export interface ExperimentStationMetrics {
  stationCode: string;
  stationName: string;
  area: string;
  capacity: number;
  baseTarget: number;
  initialOnHand: number;
  borrowFailures: number;
  returnFailures: number;
  shortageMinutes: number;
  relocatedBikesIn: number;
  relocatedBikesOut: number;
  finalOnHand: number;
}

export interface ExperimentScenarioSummary {
  key: "NO_DISPATCH" | "FIXED_REBALANCE" | "AUTO_DISPATCH";
  label: string;
  algorithmNote: string;
  borrowFailures: number;
  returnFailures: number;
  shortageMinutes: number;
  relocatedBikes: number;
  truckDistanceMeters: number;
  finalAtStation: number;
  finalInTransit: number;
  stations: ExperimentStationMetrics[];
}

export interface ExperimentImprovement {
  borrowFailuresReduced: number;
  returnFailuresReduced: number;
  shortageMinutesReduced: number;
  autoRelocatedBikesIn: number;
  autoRelocatedBikesOut: number;
  improved: boolean;
  capacityLimited: boolean;
}

export interface ExperimentStationImprovement {
  stationCode: string;
  stationName: string;
  area: string;
  capacity: number;
  baseTarget: number;
  initialOnHand: number;
  noDispatch: ExperimentStationMetrics;
  fixedRebalance: ExperimentStationMetrics;
  autoDispatch: ExperimentStationMetrics;
  improvement: ExperimentImprovement;
}

export interface ExperimentCompareResult {
  conditions: ExperimentConditions;
  scenarios: ExperimentScenarioSummary[];
  stations: ExperimentStationImprovement[];
  unimprovedStations: string[];
  capacityLimitedStations: string[];
  limitationsNote: string;
}

export interface DashboardSnapshot {
  roundId: EntityId;
  activeRound: boolean;
  scenarioVersion: string;
  clock: Clock;
  mode: Mode;
  modeEpoch: number;
  simAt: DateTime;
  speed: number;
  configVersion: number;
  transportVersion: string;
  atStation: number;
  inTransit: number;
  total: number;
  totalGap: number;
  shortageStations: number;
  conservation?: ConservationSummary;
  transportSummary: TransportSummary;
  stations: StationInventoryItem[];
  trucks: TruckItem[];
  activeTasks: TaskItem[];
}

export interface MapNode {
  id: string;
  type: MapNodeType;
  name?: string;
  area?: string | null;
  x: number;
  y: number;
}

export interface MapEdge {
  from: string;
  to: string;
  lengthM: number;
  roadType: RoadType;
}

export interface MapArea {
  code: string;
  name: string;
  xMin: number;
  xMax: number;
  yMin: number;
  yMax: number;
}

export interface MapStationRef {
  stationId: EntityId;
  code: string;
  name: string;
  area: string;
  nodeId: string;
  buildingId: string;
}

export interface CampusMap {
  roundId: EntityId;
  scenarioVersion: string;
  widthM: number;
  heightM: number;
  areas: MapArea[];
  nodes: MapNode[];
  edges: MapEdge[];
  stations: MapStationRef[];
  buildings: MapNode[];
}

export interface TripRouteStop {
  stopNo: number;
  stationId: EntityId;
  stationName: string;
  nodeId: string;
  quantity: number;
}

export interface TripRoute {
  tripId: EntityId;
  scenarioVersion: string;
  nodeIds: string[];
  edgeLengthsM: number[];
  distanceM: number;
  traveledM: number;
  pickupNodeIndex?: number;
  stops: TripRouteStop[];
}

export interface PlanStationEffect {
  stationId: EntityId;
  stationName: string;
  baselineAt: DateTime;
  finalAt: DateTime;
  target: number;
  baselineOnHand: number;
  finalOnHand: number;
  baselineGap: number;
  finalGap: number;
  planLoadDelta: number;
  planUnloadDelta: number;
  planNetDelta: number;
  attributableFinalOnHand: number;
  attributableFinalGap: number;
  otherPlansNetDelta: number;
  rideNetDelta: number;
}

export interface PlanEffects {
  planId: EntityId;
  baselineAt: DateTime;
  finalAt: DateTime;
  baselineShortageStations: number;
  finalShortageStations: number;
  attributableShortageStations: number;
  baselineTotalGap: number;
  finalTotalGap: number;
  attributableTotalGap: number;
  completionRate: number;
  traveledM: number;
  stations: PlanStationEffect[];
}

export interface AuditLogItem {
  id: EntityId;
  roundId?: EntityId | null;
  adminId?: AdminId | null;
  requestId: string;
  action: string;
  source?: Source | null;
  reason?: Reason | null;
  stationId?: EntityId | null;
  taskId?: EntityId | null;
  planId?: EntityId | null;
  batchId?: EntityId | null;
  state: OpState;
  resultCode: ResultCode;
  simAt?: DateTime | null;
  createdAt: DateTime;
  detail: Record<string, unknown>;
}

export type AuditLogPage = Paged<AuditLogItem>;

export interface OperationResult {
  requestId: string;
  action: string;
  state: OpState;
  resultCode: ResultCode;
  roundId?: EntityId | null;
  taskId?: EntityId | null;
  planId?: EntityId | null;
  batchId?: EntityId | null;
  simAt?: DateTime | null;
  createdAt: DateTime;
  detail?: Record<string, unknown>;
}

/* -------------------------------------------------------------------------- */
/* 查询参数                                                                   */
/* -------------------------------------------------------------------------- */

export interface PageQuery {
  page?: number;
  size?: number;
  sort?: string;
}

export interface StationQuery extends PageQuery {
  keyword?: string;
  area?: string;
}

export interface InventoryQuery {
  stationId?: EntityId;
  roundId?: EntityId;
}

export interface StationRidesQuery {
  simFrom: DateTime;
  simTo: DateTime;
  roundId?: EntityId;
}

export interface EventQuery extends PageQuery {
  kind?: EventKind;
  enabled?: boolean;
  stationId?: EntityId;
}

export interface TruckQuery extends PageQuery {
  area?: string;
  enabled?: boolean;
  state?: TruckState;
  roundId?: EntityId;
}

export interface TaskQuery extends PageQuery {
  state?: TaskState;
  source?: Source;
  taskType?: TaskType;
  priority?: Priority;
  stationId?: EntityId;
  truckId?: EntityId;
  roundId?: EntityId;
}

export interface PlanQuery extends PageQuery {
  state?: PlanState;
  source?: Source;
  from?: DateTime;
  to?: DateTime;
  roundId?: EntityId;
}

export interface AuditLogQuery extends PageQuery {
  planId?: EntityId;
  taskId?: EntityId;
  requestId?: string;
  action?: string;
  from?: DateTime;
  to?: DateTime;
  roundId?: EntityId;
}

export interface RoundQuery {
  roundId?: EntityId;
}
