// DO NOT EDIT - generated from docs/openapi.yaml by node scripts/codegen/gen-api.mjs

export type AdminId = string;

export type AdminRole = "ADMIN";

export type ApiErrorEnvelope = {
  code:
    | 1001
    | 1002
    | 1003
    | 1004
    | 1005
    | 2001
    | 2002
    | 2003
    | 2004
    | 3001
    | 3002
    | 3003
    | 3004
    | 3005
    | 4001
    | 4002
    | 5001
    | 5002
    | 5003;
  message: Message;
  requestId: RequestId;
  data: Record<string, unknown> | null;
};

export type ApiSuccessEnvelope = {
  code: 0;
  message: Message;
  requestId: RequestId;
  data: Record<string, never>;
};

export type AuditLogItem = {
  id: EntityId;
  roundId?: NullableEntityId;
  adminId?: NullableAdminId;
  requestId: string;
  action: string;
  source?: NullableSource;
  reason?: NullableReason;
  stationId?: NullableEntityId;
  taskId?: NullableEntityId;
  planId?: NullableEntityId;
  batchId?: NullableEntityId;
  state: OpState;
  resultCode: ResultCode;
  simAt?: NullableDateTime;
  createdAt: DateTime;
  detail: Record<string, unknown>;
};

export type AuditLogPage = {
  page: number;
  size: number;
  total: number;
  items: AuditLogItem[];
};

export type AuthError = {
  code: 1001 | 1002 | 1003 | 1005 | 5001 | 5003;
  message: Message;
  requestId: RequestId;
  data: Record<string, never> | null;
};

export type AuthSuccess = {
  code: 0;
  message: Message;
  requestId: RequestId;
  data: Record<string, never>;
};

export type BatchDetail = {
  id: EntityId;
  tripId: EntityId;
  stage: Stage;
  stopNo: number;
  stationId: EntityId;
  quantity: number;
  dueAt: DateTime;
  state: BatchState;
  retryCount: number;
  retryAt?: NullableDateTime;
  resultCode: ResultCode;
  finishAt?: NullableDateTime;
  failures: BatchFailureItem[];
};

export type BatchFailureItem = {
  attemptNo: number;
  errorCode: ResultCode;
  retryable: boolean;
  detail: string;
  requestId: string;
  createdAt: DateTime;
};

export type BatchRetryAccepted = {
  id: EntityId;
  state: BatchState;
  retryCount: number;
};

export type BatchState =
  "PENDING" | "PROCESSING" | "RETRY_WAIT" | "SUCCESS" | "FAILED" | "CANCELLED";

export type BatchSummary = {
  id: EntityId;
  tripId: EntityId;
  stage: Stage;
  stopNo: number;
  stationId: EntityId;
  quantity: number;
  dueAt: DateTime;
  state: BatchState;
  retryCount: number;
  retryAt?: NullableDateTime;
  resultCode: ResultCode;
  finishAt?: NullableDateTime;
};

export type BikeState = "AT_STATION" | "IN_TRANSIT";

export type CampusMap = {
  roundId: EntityId;
  scenarioVersion: string;
  widthM: number;
  heightM: number;
  areas: MapArea[];
  nodes: MapNode[];
  edges: MapEdge[];
  stations: MapStationRef[];
  buildings: MapNode[];
};

export type Clock = "STOPPED" | "RUNNING" | "PAUSED" | "FAULTED";

export type DashboardSnapshot = {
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
  transportSummary: TransportSummary;
  stations: StationInventoryItem[];
  trucks: TruckItem[];
  activeTasks: TaskItem[];
};

export type DateTime = string;

export type DispatchModeState = {
  mode: Mode;
  modeEpoch: number;
  configVersion: number;
};

export type EntityId = string;

export type EventCreateRequest = {
  name: string;
  kind: EventKind;
  localTime: LocalTime;
  weekdays: number[];
  enabled?: boolean;
  targets: EventTargetInput[];
};

export type EventDetail = {
  id: EntityId;
  name: string;
  kind: EventKind;
  localTime: LocalTime;
  weekdays: number[];
  enabled: boolean;
  targets: EventTargetInput[];
  version: number;
};

export type EventDirection = "SUPPLY" | "DEMAND";

export type EventKind =
  "CLASS_START" | "CLASS_END" | "MEAL" | "LIBRARY_OPEN" | "LIBRARY_CLOSE";

export type EventPage = {
  page: number;
  size: number;
  total: number;
  items: EventSummary[];
};

export type EventSummary = {
  id: EntityId;
  name: string;
  kind: EventKind;
  localTime: LocalTime;
  weekdays: number[];
  enabled: boolean;
  targetCount?: number;
  version: number;
};

export type EventTargetInput = {
  stationId: EntityId;
  targetMode: TargetMode;
  targetValue: number;
  direction: EventDirection;
  rationale: string;
};

export type EventUpdateRequest = {
  name?: string;
  kind?: EventKind;
  localTime?: LocalTime;
  weekdays?: number[];
  enabled?: boolean;
  targets?: EventTargetInput[];
};

export type InspectionResult = {
  checked: number;
  shortages: number;
  simAt: DateTime;
  mode: Mode;
  taskIds?: EntityId[];
};

export type InventorySnapshot = {
  roundId: EntityId;
  simAt: DateTime;
  atStation: number;
  inTransit: number;
  total: number;
  items: StationInventoryItem[];
};

export type LocalDate = string;

export type LocalTime = string;

export type MapArea = {
  code: string;
  name: string;
  xMin: number;
  xMax: number;
  yMin: number;
  yMax: number;
};

export type MapEdge = {
  from: string;
  to: string;
  lengthM: number;
  roadType: "MAIN" | "BRANCH";
};

export type MapNode = {
  id: string;
  type: "STATION" | "BUILDING" | "JUNCTION" | "DEPOT";
  name?: string;
  area?: string | null;
  x: number;
  y: number;
};

export type MapStationRef = {
  stationId: EntityId;
  code: string;
  name: string;
  area: string;
  nodeId: string;
  buildingId: string;
};

export type Message = string;

export type Mode = "AUTO" | "MANUAL";

export type MovementKind = "INIT" | "RIDE" | "LOAD" | "UNLOAD";

export type NullableAdminId = string | null;

export type NullableDateTime = string | null;

export type NullableEntityId = string | null;

export type NullableReason =
  | "EVENT_WINDOW"
  | "THRESHOLD"
  | "SHORTAGE_REPORT"
  | "SURPLUS_REPORT"
  | "MANUAL_TASK"
  | "MANUAL_INSPECTION"
  | "EVENT_RERUN"
  | "REVERSAL"
  | null;

export type NullableSource =
  "EVENT" | "PATROL" | "REPORT" | "MANUAL" | "COMPENSATION" | null;

export type OpState = "ACCEPTED" | "SUCCEEDED" | "REJECTED" | "FAILED";

export type OperationResult = {
  requestId: string;
  action: string;
  state: OpState;
  resultCode: ResultCode;
  roundId?: NullableEntityId;
  taskId?: NullableEntityId;
  planId?: NullableEntityId;
  batchId?: NullableEntityId;
  simAt?: NullableDateTime;
  createdAt: DateTime;
  detail?: Record<string, unknown>;
};

export type Phase =
  | "READY"
  | "CLOCK"
  | "TRANSPORT"
  | "RETRY"
  | "RIDE"
  | "EVENT"
  | "DISPATCH"
  | "AUDIT";

export type PlanDetail = {
  id: EntityId;
  roundId: EntityId;
  executionKey: string;
  cycleNo: number;
  source: Source;
  state: PlanState;
  claimed: number;
  delivered: number;
  simAt: DateTime;
  finishAt?: NullableDateTime;
  cancelRequested: boolean;
  resultCode: ResultCode;
  createdAt: DateTime;
  trips: TripDetail[];
};

export type PlanEffects = {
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
};

export type PlanPage = {
  page: number;
  size: number;
  total: number;
  items: PlanSummary[];
};

export type PlanProgress = {
  id: EntityId;
  state: PlanState;
  claimed: number;
  delivered: number;
  inTransit: number;
  remaining: number;
  cancelRequested: boolean;
  resultCode: ResultCode;
  trips: TripProgressItem[];
};

export type PlanState =
  "PENDING" | "EXECUTING" | "SUCCESS" | "PARTIAL_SUCCESS" | "FAILED";

export type PlanStationEffect = {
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
};

export type PlanSummary = {
  id: EntityId;
  roundId: EntityId;
  executionKey: string;
  cycleNo: number;
  source: Source;
  state: PlanState;
  claimed: number;
  delivered: number;
  simAt: DateTime;
  finishAt?: NullableDateTime;
  cancelRequested: boolean;
  resultCode: ResultCode;
  createdAt: DateTime;
};

export type PreDispatchResult = {
  eventId: EntityId;
  eventInstanceId: string;
  items: Array<{
    stationId: EntityId;
    demandRound: number;
    taskId: NullableEntityId;
    resultCode?: ResultCode;
  }>;
};

export type Priority = 1 | 2 | 3 | 4;

export type ReadyResponse = {
  code: 0;
  message: Message;
  requestId: RequestId;
  data: {
    ready: true;
  };
};

export type Reason =
  | "EVENT_WINDOW"
  | "THRESHOLD"
  | "SHORTAGE_REPORT"
  | "SURPLUS_REPORT"
  | "MANUAL_TASK"
  | "MANUAL_INSPECTION"
  | "EVENT_RERUN"
  | "REVERSAL";

export type ReportDisposition =
  | "CREATED_TASK"
  | "MERGED_TASK"
  | "LINKED_EVENT"
  | "RECORDED_ONLY"
  | "SUPPRESSED";

export type ReportReason = "SHORTAGE_REPORT" | "SURPLUS_REPORT";

export type ReportResult = {
  taskId: NullableEntityId;
  disposition: ReportDisposition;
  resultCode: ResultCode;
  detail: string;
};

export type RequestId = string;

export type ResultCode =
  | 0
  | 1001
  | 1002
  | 1003
  | 1004
  | 1005
  | 2001
  | 2002
  | 2003
  | 2004
  | 3001
  | 3002
  | 3003
  | 3004
  | 3005
  | 4001
  | 4002
  | 5001
  | 5002
  | 5003;

export type ReversalDetail = {
  requestKey: string;
  planId?: NullableEntityId;
  taskId?: NullableEntityId;
  reasonText: string;
  lines: ReversalLineItem[];
};

export type ReversalLineItem = {
  lineNo: number;
  allocationId: NullableEntityId;
  compensationTaskId: NullableEntityId;
  state: ReverseState;
  quantity: number;
  compensated: number;
  resultCode: ResultCode;
};

export type ReversalRequest = {
  reasonText: string;
  compensate: boolean;
};

export type ReversalSummary = {
  requestKey: string;
  state: ReverseState;
  lineCount?: number;
};

export type ReverseState =
  | "REQUESTED"
  | "CANCELLED"
  | "COMPENSATING"
  | "COMPENSATED"
  | "PARTIAL"
  | "FAILED";

export type RoundRebuildRequest = {
  roundId: EntityId;
  transportVersion: string;
  scenarioVersion: string;
  startAt?: NullableDateTime;
  confirmed: boolean;
};

export type SimulationRoundItem = {
  roundId: EntityId;
  active: boolean;
  scenarioVersion: string;
  seed: number;
  clock: Clock;
  simAt: DateTime;
  startAt: DateTime;
  createdAt: DateTime;
};

export type SimulationRoundPage = {
  page: number;
  size: number;
  total: number;
  items: SimulationRoundItem[];
};

export type SimulationState = {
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
  stepTargetSimAt?: NullableDateTime;
  lastCode: ResultCode;
};

export type Source = "EVENT" | "PATROL" | "REPORT" | "MANUAL" | "COMPENSATION";

export type Stage = "LOAD" | "UNLOAD";

export type StationDetail = {
  id: EntityId;
  code: string;
  name: string;
  area: string;
  nodeCode: string;
  capacity: number;
  version: number;
  updatedAt?: DateTime;
};

export type StationInventoryItem = {
  stationId: EntityId;
  code: string;
  name: string;
  area: string;
  capacity: number;
  onHand: number;
  reservedOut: number;
  reservedIn: number;
  target: number;
  targetSource?: "BASE" | "EVENT";
  activeEventId?: NullableEntityId;
  gap: number;
  availableSurplus?: number;
  alertOpen: boolean;
  alertCycle: number;
  cooldownUntil?: NullableDateTime;
  simAt: DateTime;
};

export type StationPage = {
  page: number;
  size: number;
  total: number;
  items: StationDetail[];
};

export type StationPolicy = {
  stationId: EntityId;
  baseTarget: number;
  urgentPct: number;
  triggerPct: number;
  clearPct: number;
  cooldownMinutes: number;
  version: number;
};

export type StationRidePoint = {
  simAt: DateTime;
  out: number;
  in: number;
};

export type TargetMode = "ABSOLUTE" | "DELTA";

export type TaskAllocationItem = {
  id: EntityId;
  tripId: EntityId;
  planId: EntityId;
  taskId: EntityId;
  stationId: EntityId;
  stopNo: number;
  quantity: number;
  delivered: number;
  eta: DateTime;
};

export type TaskDetail = {
  id: EntityId;
  roundId: EntityId;
  source: Source;
  taskType: TaskType;
  eventId?: NullableEntityId;
  eventInstanceId: string | null;
  demandRound: number;
  reason: Reason;
  stationId: EntityId;
  pickupId: NullableEntityId;
  priority: Priority;
  urgency: Urgency;
  deadline: NullableDateTime;
  simAt: DateTime;
  createdAt: DateTime;
  state: TaskState;
  quantity: number;
  claimedPending: number;
  delivered: number;
  claimable: number;
  truckId: NullableEntityId;
  cancelRequested: boolean;
  resultCode: ResultCode;
  allocations: TaskAllocationItem[];
  snapshot?: Record<string, unknown>;
};

export type TaskItem = {
  id: EntityId;
  roundId: EntityId;
  source: Source;
  taskType: TaskType;
  eventId?: NullableEntityId;
  eventInstanceId: string | null;
  demandRound: number;
  reason: Reason;
  stationId: EntityId;
  pickupId: NullableEntityId;
  priority: Priority;
  urgency: Urgency;
  deadline: NullableDateTime;
  simAt: DateTime;
  createdAt: DateTime;
  state: TaskState;
  quantity: number;
  claimedPending: number;
  delivered: number;
  claimable: number;
  truckId: NullableEntityId;
  cancelRequested: boolean;
  resultCode: ResultCode;
};

export type TaskPage = {
  page: number;
  size: number;
  total: number;
  items: TaskItem[];
};

export type TaskState =
  | "WAITING"
  | "CLAIMED"
  | "EXECUTING"
  | "COMPLETED"
  | "CANCELLED"
  | "EXPIRED"
  | "FAILED";

export type TaskType = "PRE_DISPATCH" | "REPLENISH" | "COMPENSATE";

export type TransportSummary = {
  activeTrips: number;
  blockedTrips: number;
  inTransitBikes: number;
  blockedBikes: number;
  activeReservations: number;
};

export type TripAllocationSummary = {
  id: EntityId;
  taskId: EntityId;
  stopNo: number;
  stationId: EntityId;
  stationName?: string;
  quantity: number;
  delivered: number;
  eta: DateTime;
};

export type TripDetail = {
  id: EntityId;
  tripNo: number;
  truckId: EntityId;
  truckCode?: string;
  pickupId: EntityId;
  pickupName?: string;
  state: TripState;
  quantity: number;
  departAt?: NullableDateTime;
  eta: DateTime;
  finishAt?: NullableDateTime;
  distanceM: number;
  traveledM: number;
  allocations: TripAllocationSummary[];
};

export type TripProgressItem = {
  id: EntityId;
  state: TripState;
  truckId: EntityId;
  batches: BatchSummary[];
};

export type TripRoute = {
  tripId: EntityId;
  scenarioVersion: string;
  nodeIds: string[];
  edgeLengthsM: number[];
  distanceM: number;
  traveledM: number;
  pickupNodeIndex?: number;
  stops: Array<{
    stopNo: number;
    stationId: EntityId;
    stationName: string;
    nodeId: string;
    quantity: number;
  }>;
};

export type TripState =
  "RESERVED" | "DEPARTED" | "COMPLETED" | "CANCELLED" | "BLOCKED";

export type TruckCreateRequest = {
  code: string;
  nodeCode: string;
  area?: string | null;
  capacity?: number;
};

export type TruckItem = {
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
  activeTripId?: NullableEntityId;
  version: number;
};

export type TruckPage = {
  page: number;
  size: number;
  total: number;
  items: TruckItem[];
};

export type TruckState =
  "IDLE" | "TO_PICKUP" | "LOADING" | "IN_TRANSIT" | "UNLOADING" | "BLOCKED";

export type UnavailableResponse = {
  code: 5001 | 5002;
  message: Message;
  requestId: RequestId;
  data: {
    ready: false;
  };
};

export type Urgency = "HIGH" | "LOW" | "NORMAL";
