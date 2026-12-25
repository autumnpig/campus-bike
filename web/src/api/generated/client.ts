// DO NOT EDIT - generated from docs/openapi.yaml by node scripts/codegen/gen-api.mjs

import type {
  AdminId,
  AdminRole,
  ApiSuccessEnvelope,
  AuditLogPage,
  AuthSuccess,
  BatchDetail,
  BatchRetryAccepted,
  CampusMap,
  DashboardSnapshot,
  DateTime,
  DispatchModeState,
  EntityId,
  EventCreateRequest,
  EventDetail,
  EventKind,
  EventPage,
  EventUpdateRequest,
  ExperimentComparison,
  InspectionResult,
  InventorySnapshot,
  LocalDate,
  Mode,
  MovementsView,
  OperationResult,
  PlanDetail,
  PlanEffects,
  PlanPage,
  PlanProgress,
  PlanState,
  PreDispatchResult,
  Priority,
  ReadyResponse,
  ReportReason,
  ReportResult,
  ReversalDetail,
  ReversalRequest,
  ReversalSummary,
  RoundRebuildRequest,
  SimulationRoundPage,
  SimulationState,
  Source,
  StationDetail,
  StationPage,
  StationPolicy,
  StationRidePoint,
  TaskDetail,
  TaskItem,
  TaskPage,
  TaskState,
  TaskType,
  TripRoute,
  TruckCreateRequest,
  TruckItem,
  TruckPage,
  TruckState,
} from "./schema";

export type HttpMethod =
  "GET" | "POST" | "PUT" | "PATCH" | "DELETE" | "HEAD" | "OPTIONS";

export interface OpenApiOperations {
  cancelTask: {
    method: "POST";
    path: "/api/v1/tasks/{id}/cancel";
    requiresCsrf: true;
    pathParams: {
      id: EntityId;
    };
    query: never;
    headers: {
      "Idempotency-Key": string;
    };
    body: ReversalRequest;
    request: {
      pathParams: {
        id: EntityId;
      };
      headers: {
        "Idempotency-Key": string;
      };
      body: ReversalRequest;
      signal?: AbortSignal;
    };
    response: ApiSuccessEnvelope & {
      data?: ReversalSummary;
    };
  };
  compareExperiments: {
    method: "POST";
    path: "/api/v1/experiments/compare";
    requiresCsrf: true;
    pathParams: never;
    query: never;
    headers: never;
    body: {
      seed?: number;
      windowStart?: string;
      windowEnd?: string;
    };
    request: {
      body?: {
        seed?: number;
        windowStart?: string;
        windowEnd?: string;
      };
      signal?: AbortSignal;
    };
    response: ApiSuccessEnvelope & {
      data?: ExperimentComparison;
    };
  };
  createEvent: {
    method: "POST";
    path: "/api/v1/events";
    requiresCsrf: true;
    pathParams: never;
    query: never;
    headers: {
      "Idempotency-Key": string;
    };
    body: EventCreateRequest;
    request: {
      headers: {
        "Idempotency-Key": string;
      };
      body: EventCreateRequest;
      signal?: AbortSignal;
    };
    response: ApiSuccessEnvelope & {
      data?: EventDetail;
    };
  };
  createManualTask: {
    method: "POST";
    path: "/api/v1/tasks";
    requiresCsrf: true;
    pathParams: never;
    query: never;
    headers: {
      "Idempotency-Key": string;
    };
    body: {
      stationId: EntityId;
      note?: string | null;
    };
    request: {
      headers: {
        "Idempotency-Key": string;
      };
      body: {
        stationId: EntityId;
        note?: string | null;
      };
      signal?: AbortSignal;
    };
    response: ApiSuccessEnvelope & {
      data?: TaskItem;
    };
  };
  createTruck: {
    method: "POST";
    path: "/api/v1/trucks";
    requiresCsrf: true;
    pathParams: never;
    query: never;
    headers: {
      "Idempotency-Key": string;
    };
    body: TruckCreateRequest;
    request: {
      headers: {
        "Idempotency-Key": string;
      };
      body: TruckCreateRequest;
      signal?: AbortSignal;
    };
    response: ApiSuccessEnvelope & {
      data?: TruckItem;
    };
  };
  getBatch: {
    method: "GET";
    path: "/api/v1/batches/{id}";
    requiresCsrf: false;
    pathParams: {
      id: EntityId;
    };
    query: never;
    headers: never;
    body: undefined;
    request: {
      pathParams: {
        id: EntityId;
      };
      signal?: AbortSignal;
    };
    response: ApiSuccessEnvelope & {
      data?: BatchDetail;
    };
  };
  getCampusMap: {
    method: "GET";
    path: "/api/v1/map";
    requiresCsrf: false;
    pathParams: never;
    query: {
      roundId?: EntityId;
    };
    headers: never;
    body: undefined;
    request: {
      query?: {
        roundId?: EntityId;
      };
      signal?: AbortSignal;
    };
    response: ApiSuccessEnvelope & {
      data?: CampusMap;
    };
  };
  getCsrf: {
    method: "GET";
    path: "/api/v1/auth/csrf";
    requiresCsrf: false;
    pathParams: never;
    query: never;
    headers: never;
    body: undefined;
    request: {
      signal?: AbortSignal;
    };
    response: AuthSuccess & {
      data?: {
        header: "X-CSRF-TOKEN";
        token: string;
      };
    };
  };
  getCurrentAdmin: {
    method: "GET";
    path: "/api/v1/auth/me";
    requiresCsrf: false;
    pathParams: never;
    query: never;
    headers: never;
    body: undefined;
    request: {
      signal?: AbortSignal;
    };
    response: AuthSuccess & {
      data?: {
        id: AdminId;
        username: "admin";
        role: AdminRole;
      };
    };
  };
  getDashboard: {
    method: "GET";
    path: "/api/v1/dashboard";
    requiresCsrf: false;
    pathParams: never;
    query: {
      roundId?: EntityId;
    };
    headers: never;
    body: undefined;
    request: {
      query?: {
        roundId?: EntityId;
      };
      signal?: AbortSignal;
    };
    response: ApiSuccessEnvelope & {
      data?: DashboardSnapshot;
    };
  };
  getDispatchMode: {
    method: "GET";
    path: "/api/v1/dispatch-mode";
    requiresCsrf: false;
    pathParams: never;
    query: never;
    headers: never;
    body: undefined;
    request: {
      signal?: AbortSignal;
    };
    response: ApiSuccessEnvelope & {
      data?: DispatchModeState;
    };
  };
  getEvent: {
    method: "GET";
    path: "/api/v1/events/{id}";
    requiresCsrf: false;
    pathParams: {
      id: EntityId;
    };
    query: never;
    headers: never;
    body: undefined;
    request: {
      pathParams: {
        id: EntityId;
      };
      signal?: AbortSignal;
    };
    response: ApiSuccessEnvelope & {
      data?: EventDetail;
    };
  };
  getHealth: {
    method: "GET";
    path: "/api/v1/health";
    requiresCsrf: false;
    pathParams: never;
    query: never;
    headers: never;
    body: undefined;
    request: {
      signal?: AbortSignal;
    };
    response: ReadyResponse;
  };
  getInventory: {
    method: "GET";
    path: "/api/v1/inventory";
    requiresCsrf: false;
    pathParams: never;
    query: {
      stationId?: EntityId;
      roundId?: EntityId;
    };
    headers: never;
    body: undefined;
    request: {
      query?: {
        stationId?: EntityId;
        roundId?: EntityId;
      };
      signal?: AbortSignal;
    };
    response: ApiSuccessEnvelope & {
      data?: InventorySnapshot;
    };
  };
  getLatestExperimentComparison: {
    method: "GET";
    path: "/api/v1/experiments/compare/latest";
    requiresCsrf: false;
    pathParams: never;
    query: never;
    headers: never;
    body: undefined;
    request: {
      signal?: AbortSignal;
    };
    response: ApiSuccessEnvelope & {
      data?: ExperimentComparison;
    };
  };
  getOperationResult: {
    method: "GET";
    path: "/api/v1/operations/{requestId}";
    requiresCsrf: false;
    pathParams: {
      requestId: string;
    };
    query: never;
    headers: never;
    body: undefined;
    request: {
      pathParams: {
        requestId: string;
      };
      signal?: AbortSignal;
    };
    response: ApiSuccessEnvelope & {
      data?: OperationResult;
    };
  };
  getPlan: {
    method: "GET";
    path: "/api/v1/plans/{id}";
    requiresCsrf: false;
    pathParams: {
      id: EntityId;
    };
    query: never;
    headers: never;
    body: undefined;
    request: {
      pathParams: {
        id: EntityId;
      };
      signal?: AbortSignal;
    };
    response: ApiSuccessEnvelope & {
      data?: PlanDetail;
    };
  };
  getPlanEffects: {
    method: "GET";
    path: "/api/v1/plans/{id}/effects";
    requiresCsrf: false;
    pathParams: {
      id: EntityId;
    };
    query: never;
    headers: never;
    body: undefined;
    request: {
      pathParams: {
        id: EntityId;
      };
      signal?: AbortSignal;
    };
    response: ApiSuccessEnvelope & {
      data?: PlanEffects;
    };
  };
  getPlanProgress: {
    method: "GET";
    path: "/api/v1/plans/{id}/progress";
    requiresCsrf: false;
    pathParams: {
      id: EntityId;
    };
    query: never;
    headers: never;
    body: undefined;
    request: {
      pathParams: {
        id: EntityId;
      };
      signal?: AbortSignal;
    };
    response: ApiSuccessEnvelope & {
      data?: PlanProgress;
    };
  };
  getReversal: {
    method: "GET";
    path: "/api/v1/reversals/{requestKey}";
    requiresCsrf: false;
    pathParams: {
      requestKey: string;
    };
    query: never;
    headers: never;
    body: undefined;
    request: {
      pathParams: {
        requestKey: string;
      };
      signal?: AbortSignal;
    };
    response: ApiSuccessEnvelope & {
      data?: ReversalDetail;
    };
  };
  getSimulation: {
    method: "GET";
    path: "/api/v1/simulation";
    requiresCsrf: false;
    pathParams: never;
    query: never;
    headers: never;
    body: undefined;
    request: {
      signal?: AbortSignal;
    };
    response: ApiSuccessEnvelope & {
      data?: SimulationState;
    };
  };
  getSimulationMovements: {
    method: "GET";
    path: "/api/v1/simulation/movements";
    requiresCsrf: false;
    pathParams: never;
    query: {
      since?: string;
      limit?: number;
    };
    headers: never;
    body: undefined;
    request: {
      query?: {
        since?: string;
        limit?: number;
      };
      signal?: AbortSignal;
    };
    response: ApiSuccessEnvelope & {
      data?: MovementsView;
    };
  };
  getStation: {
    method: "GET";
    path: "/api/v1/stations/{id}";
    requiresCsrf: false;
    pathParams: {
      id: EntityId;
    };
    query: never;
    headers: never;
    body: undefined;
    request: {
      pathParams: {
        id: EntityId;
      };
      signal?: AbortSignal;
    };
    response: ApiSuccessEnvelope & {
      data?: StationDetail;
    };
  };
  getStationPolicy: {
    method: "GET";
    path: "/api/v1/stations/{id}/policy";
    requiresCsrf: false;
    pathParams: {
      id: EntityId;
    };
    query: never;
    headers: never;
    body: undefined;
    request: {
      pathParams: {
        id: EntityId;
      };
      signal?: AbortSignal;
    };
    response: ApiSuccessEnvelope & {
      data?: StationPolicy;
    };
  };
  getStationRides: {
    method: "GET";
    path: "/api/v1/stations/{id}/rides";
    requiresCsrf: false;
    pathParams: {
      id: EntityId;
    };
    query: {
      simFrom: DateTime;
      simTo: DateTime;
      roundId?: EntityId;
    };
    headers: never;
    body: undefined;
    request: {
      pathParams: {
        id: EntityId;
      };
      query: {
        simFrom: DateTime;
        simTo: DateTime;
        roundId?: EntityId;
      };
      signal?: AbortSignal;
    };
    response: ApiSuccessEnvelope & {
      data?: {
        roundId: EntityId;
        stationId: EntityId;
        items: StationRidePoint[];
      };
    };
  };
  getTask: {
    method: "GET";
    path: "/api/v1/tasks/{id}";
    requiresCsrf: false;
    pathParams: {
      id: EntityId;
    };
    query: never;
    headers: never;
    body: undefined;
    request: {
      pathParams: {
        id: EntityId;
      };
      signal?: AbortSignal;
    };
    response: ApiSuccessEnvelope & {
      data?: TaskDetail;
    };
  };
  getTripRoute: {
    method: "GET";
    path: "/api/v1/trips/{id}/route";
    requiresCsrf: false;
    pathParams: {
      id: EntityId;
    };
    query: never;
    headers: never;
    body: undefined;
    request: {
      pathParams: {
        id: EntityId;
      };
      signal?: AbortSignal;
    };
    response: ApiSuccessEnvelope & {
      data?: TripRoute;
    };
  };
  jumpSimulation: {
    method: "POST";
    path: "/api/v1/simulation/jump";
    requiresCsrf: true;
    pathParams: never;
    query: never;
    headers: never;
    body: {
      targetTime?: string;
      preset?: "MORNING_PEAK" | "CLASS_END" | "DECISION_MOMENT";
    };
    request: {
      body: {
        targetTime?: string;
        preset?: "MORNING_PEAK" | "CLASS_END" | "DECISION_MOMENT";
      };
      signal?: AbortSignal;
    };
    response: ApiSuccessEnvelope & {
      data?: SimulationState;
    };
  };
  listAuditLogs: {
    method: "GET";
    path: "/api/v1/audit-logs";
    requiresCsrf: false;
    pathParams: never;
    query: {
      planId?: EntityId;
      taskId?: EntityId;
      requestId?: string;
      action?: string;
      from?: DateTime;
      to?: DateTime;
      roundId?: EntityId;
      page?: number;
      size?: number;
      sort?: string;
    };
    headers: never;
    body: undefined;
    request: {
      query?: {
        planId?: EntityId;
        taskId?: EntityId;
        requestId?: string;
        action?: string;
        from?: DateTime;
        to?: DateTime;
        roundId?: EntityId;
        page?: number;
        size?: number;
        sort?: string;
      };
      signal?: AbortSignal;
    };
    response: ApiSuccessEnvelope & {
      data?: AuditLogPage;
    };
  };
  listEvents: {
    method: "GET";
    path: "/api/v1/events";
    requiresCsrf: false;
    pathParams: never;
    query: {
      kind?: EventKind;
      enabled?: boolean;
      stationId?: EntityId;
      page?: number;
      size?: number;
      sort?: string;
    };
    headers: never;
    body: undefined;
    request: {
      query?: {
        kind?: EventKind;
        enabled?: boolean;
        stationId?: EntityId;
        page?: number;
        size?: number;
        sort?: string;
      };
      signal?: AbortSignal;
    };
    response: ApiSuccessEnvelope & {
      data?: EventPage;
    };
  };
  listPlans: {
    method: "GET";
    path: "/api/v1/plans";
    requiresCsrf: false;
    pathParams: never;
    query: {
      state?: PlanState;
      source?: Source;
      from?: DateTime;
      to?: DateTime;
      roundId?: EntityId;
      page?: number;
      size?: number;
      sort?: string;
    };
    headers: never;
    body: undefined;
    request: {
      query?: {
        state?: PlanState;
        source?: Source;
        from?: DateTime;
        to?: DateTime;
        roundId?: EntityId;
        page?: number;
        size?: number;
        sort?: string;
      };
      signal?: AbortSignal;
    };
    response: ApiSuccessEnvelope & {
      data?: PlanPage;
    };
  };
  listSimulationRounds: {
    method: "GET";
    path: "/api/v1/simulation/rounds";
    requiresCsrf: false;
    pathParams: never;
    query: {
      page?: number;
      size?: number;
      sort?: string;
    };
    headers: never;
    body: undefined;
    request: {
      query?: {
        page?: number;
        size?: number;
        sort?: string;
      };
      signal?: AbortSignal;
    };
    response: ApiSuccessEnvelope & {
      data?: SimulationRoundPage;
    };
  };
  listStations: {
    method: "GET";
    path: "/api/v1/stations";
    requiresCsrf: false;
    pathParams: never;
    query: {
      keyword?: string;
      area?: string;
      page?: number;
      size?: number;
      sort?: string;
    };
    headers: never;
    body: undefined;
    request: {
      query?: {
        keyword?: string;
        area?: string;
        page?: number;
        size?: number;
        sort?: string;
      };
      signal?: AbortSignal;
    };
    response: ApiSuccessEnvelope & {
      data?: StationPage;
    };
  };
  listTasks: {
    method: "GET";
    path: "/api/v1/tasks";
    requiresCsrf: false;
    pathParams: never;
    query: {
      state?: TaskState;
      source?: Source;
      taskType?: TaskType;
      priority?: Priority;
      stationId?: EntityId;
      truckId?: EntityId;
      roundId?: EntityId;
      page?: number;
      size?: number;
      sort?: string;
    };
    headers: never;
    body: undefined;
    request: {
      query?: {
        state?: TaskState;
        source?: Source;
        taskType?: TaskType;
        priority?: Priority;
        stationId?: EntityId;
        truckId?: EntityId;
        roundId?: EntityId;
        page?: number;
        size?: number;
        sort?: string;
      };
      signal?: AbortSignal;
    };
    response: ApiSuccessEnvelope & {
      data?: TaskPage;
    };
  };
  listTrucks: {
    method: "GET";
    path: "/api/v1/trucks";
    requiresCsrf: false;
    pathParams: never;
    query: {
      area?: string;
      enabled?: boolean;
      state?: TruckState;
      roundId?: EntityId;
      page?: number;
      size?: number;
      sort?: string;
    };
    headers: never;
    body: undefined;
    request: {
      query?: {
        area?: string;
        enabled?: boolean;
        state?: TruckState;
        roundId?: EntityId;
        page?: number;
        size?: number;
        sort?: string;
      };
      signal?: AbortSignal;
    };
    response: ApiSuccessEnvelope & {
      data?: TruckPage;
    };
  };
  login: {
    method: "POST";
    path: "/api/v1/auth/login";
    requiresCsrf: true;
    pathParams: never;
    query: never;
    headers: never;
    body: {
      username: string;
      password: string;
    };
    request: {
      body: {
        username: string;
        password: string;
      };
      signal?: AbortSignal;
    };
    response: AuthSuccess & {
      data?: {
        id: AdminId;
        role: AdminRole;
      };
    };
  };
  logout: {
    method: "POST";
    path: "/api/v1/auth/logout";
    requiresCsrf: true;
    pathParams: never;
    query: never;
    headers: never;
    body: undefined;
    request: {
      signal?: AbortSignal;
    };
    response: AuthSuccess & {
      data?: {
        loggedOut: true;
      };
    };
  };
  pauseSimulation: {
    method: "POST";
    path: "/api/v1/simulation/pause";
    requiresCsrf: true;
    pathParams: never;
    query: never;
    headers: {
      "If-Match": string;
      "Idempotency-Key": string;
    };
    body: undefined;
    request: {
      headers: {
        "If-Match": string;
        "Idempotency-Key": string;
      };
      signal?: AbortSignal;
    };
    response: ApiSuccessEnvelope & {
      data?: SimulationState;
    };
  };
  rebuildSimulationRound: {
    method: "POST";
    path: "/api/v1/simulation/rounds";
    requiresCsrf: true;
    pathParams: never;
    query: never;
    headers: {
      "If-Match": string;
      "Idempotency-Key": string;
    };
    body: RoundRebuildRequest;
    request: {
      headers: {
        "If-Match": string;
        "Idempotency-Key": string;
      };
      body: RoundRebuildRequest;
      signal?: AbortSignal;
    };
    response: ApiSuccessEnvelope & {
      data?: SimulationState;
    };
  };
  retryBatch: {
    method: "POST";
    path: "/api/v1/batches/{id}/retry";
    requiresCsrf: true;
    pathParams: {
      id: EntityId;
    };
    query: never;
    headers: {
      "Idempotency-Key": string;
    };
    body: undefined;
    request: {
      pathParams: {
        id: EntityId;
      };
      headers: {
        "Idempotency-Key": string;
      };
      signal?: AbortSignal;
    };
    response: ApiSuccessEnvelope & {
      data?: BatchRetryAccepted;
    };
  };
  revokePlan: {
    method: "POST";
    path: "/api/v1/plans/{id}/revoke";
    requiresCsrf: true;
    pathParams: {
      id: EntityId;
    };
    query: never;
    headers: {
      "Idempotency-Key": string;
    };
    body: ReversalRequest;
    request: {
      pathParams: {
        id: EntityId;
      };
      headers: {
        "Idempotency-Key": string;
      };
      body: ReversalRequest;
      signal?: AbortSignal;
    };
    response: ApiSuccessEnvelope & {
      data?: ReversalSummary;
    };
  };
  runInspection: {
    method: "POST";
    path: "/api/v1/inspections";
    requiresCsrf: true;
    pathParams: never;
    query: never;
    headers: never;
    body: {
      stationId?: EntityId;
    };
    request: {
      body?: {
        stationId?: EntityId;
      };
      signal?: AbortSignal;
    };
    response: ApiSuccessEnvelope & {
      data?: InspectionResult;
    };
  };
  startSimulation: {
    method: "POST";
    path: "/api/v1/simulation/start";
    requiresCsrf: true;
    pathParams: never;
    query: never;
    headers: {
      "If-Match": string;
      "Idempotency-Key": string;
    };
    body: undefined;
    request: {
      headers: {
        "If-Match": string;
        "Idempotency-Key": string;
      };
      signal?: AbortSignal;
    };
    response: ApiSuccessEnvelope & {
      data?: SimulationState;
    };
  };
  stepSimulation: {
    method: "POST";
    path: "/api/v1/simulation/step";
    requiresCsrf: true;
    pathParams: never;
    query: never;
    headers: {
      "If-Match": string;
      "Idempotency-Key": string;
    };
    body: undefined;
    request: {
      headers: {
        "If-Match": string;
        "Idempotency-Key": string;
      };
      signal?: AbortSignal;
    };
    response: ApiSuccessEnvelope & {
      data?: SimulationState;
    };
  };
  stopSimulation: {
    method: "POST";
    path: "/api/v1/simulation/stop";
    requiresCsrf: true;
    pathParams: never;
    query: never;
    headers: {
      "If-Match": string;
      "Idempotency-Key": string;
    };
    body: undefined;
    request: {
      headers: {
        "If-Match": string;
        "Idempotency-Key": string;
      };
      signal?: AbortSignal;
    };
    response: ApiSuccessEnvelope & {
      data?: SimulationState;
    };
  };
  submitReport: {
    method: "POST";
    path: "/api/v1/reports";
    requiresCsrf: true;
    pathParams: never;
    query: never;
    headers: {
      "Idempotency-Key"?: string;
    };
    body: {
      stationId: EntityId;
      reason: ReportReason;
      note?: string | null;
      extraDemand?: number;
      eventKey?: string;
      dueMinutes?: number;
    };
    request: {
      headers?: {
        "Idempotency-Key"?: string;
      };
      body: {
        stationId: EntityId;
        reason: ReportReason;
        note?: string | null;
        extraDemand?: number;
        eventKey?: string;
        dueMinutes?: number;
      };
      signal?: AbortSignal;
    };
    response: ApiSuccessEnvelope & {
      data?: ReportResult;
    };
  };
  triggerPreDispatch: {
    method: "POST";
    path: "/api/v1/plans/pre-dispatch";
    requiresCsrf: true;
    pathParams: never;
    query: never;
    headers: {
      "Idempotency-Key": string;
    };
    body: {
      eventId: EntityId;
      localDate: LocalDate;
    };
    request: {
      headers: {
        "Idempotency-Key": string;
      };
      body: {
        eventId: EntityId;
        localDate: LocalDate;
      };
      signal?: AbortSignal;
    };
    response: ApiSuccessEnvelope & {
      data?: PreDispatchResult;
    };
  };
  updateDispatchMode: {
    method: "PATCH";
    path: "/api/v1/dispatch-mode";
    requiresCsrf: true;
    pathParams: never;
    query: never;
    headers: {
      "If-Match": string;
    };
    body: {
      mode: Mode;
    };
    request: {
      headers: {
        "If-Match": string;
      };
      body: {
        mode: Mode;
      };
      signal?: AbortSignal;
    };
    response: ApiSuccessEnvelope & {
      data?: DispatchModeState;
    };
  };
  updateEvent: {
    method: "PATCH";
    path: "/api/v1/events/{id}";
    requiresCsrf: true;
    pathParams: {
      id: EntityId;
    };
    query: never;
    headers: {
      "If-Match": string;
    };
    body: EventUpdateRequest;
    request: {
      pathParams: {
        id: EntityId;
      };
      headers: {
        "If-Match": string;
      };
      body: EventUpdateRequest;
      signal?: AbortSignal;
    };
    response: ApiSuccessEnvelope & {
      data?: EventDetail;
    };
  };
  updateSimulationConfig: {
    method: "PATCH";
    path: "/api/v1/simulation/config";
    requiresCsrf: true;
    pathParams: never;
    query: never;
    headers: {
      "If-Match": string;
    };
    body: {
      speed: number;
    };
    request: {
      headers: {
        "If-Match": string;
      };
      body: {
        speed: number;
      };
      signal?: AbortSignal;
    };
    response: ApiSuccessEnvelope & {
      data?: SimulationState;
    };
  };
  updateStation: {
    method: "PATCH";
    path: "/api/v1/stations/{id}";
    requiresCsrf: true;
    pathParams: {
      id: EntityId;
    };
    query: never;
    headers: {
      "If-Match": string;
    };
    body: {
      name?: string;
      capacity?: number;
    };
    request: {
      pathParams: {
        id: EntityId;
      };
      headers: {
        "If-Match": string;
      };
      body: {
        name?: string;
        capacity?: number;
      };
      signal?: AbortSignal;
    };
    response: ApiSuccessEnvelope & {
      data?: StationDetail;
    };
  };
  updateStationPolicy: {
    method: "PATCH";
    path: "/api/v1/stations/{id}/policy";
    requiresCsrf: true;
    pathParams: {
      id: EntityId;
    };
    query: never;
    headers: {
      "If-Match": string;
    };
    body: {
      baseTarget?: number;
      urgentPct?: number;
      triggerPct?: number;
      clearPct?: number;
      cooldownMinutes?: number;
    };
    request: {
      pathParams: {
        id: EntityId;
      };
      headers: {
        "If-Match": string;
      };
      body: {
        baseTarget?: number;
        urgentPct?: number;
        triggerPct?: number;
        clearPct?: number;
        cooldownMinutes?: number;
      };
      signal?: AbortSignal;
    };
    response: ApiSuccessEnvelope & {
      data?: StationPolicy;
    };
  };
  updateTruck: {
    method: "PATCH";
    path: "/api/v1/trucks/{id}";
    requiresCsrf: true;
    pathParams: {
      id: EntityId;
    };
    query: never;
    headers: {
      "If-Match": string;
    };
    body: {
      capacity?: number;
      area?: string | null;
      enabled?: boolean;
    };
    request: {
      pathParams: {
        id: EntityId;
      };
      headers: {
        "If-Match": string;
      };
      body: {
        capacity?: number;
        area?: string | null;
        enabled?: boolean;
      };
      signal?: AbortSignal;
    };
    response: ApiSuccessEnvelope & {
      data?: TruckItem;
    };
  };
}

export type OpenApiOperationId = keyof OpenApiOperations;

export interface OpenApiOperationMeta {
  readonly method: HttpMethod;
  readonly path: string;
  readonly tag: string;
  readonly requiresCsrf: boolean;
  readonly bodyRequired: boolean;
}

export const OPENAPI_OPERATION_META: Readonly<
  Record<OpenApiOperationId, OpenApiOperationMeta>
> = {
  cancelTask: {
    method: "POST",
    path: "/api/v1/tasks/{id}/cancel",
    tag: "Dispatch",
    requiresCsrf: true,
    bodyRequired: true,
  },
  compareExperiments: {
    method: "POST",
    path: "/api/v1/experiments/compare",
    tag: "Reporting",
    requiresCsrf: true,
    bodyRequired: false,
  },
  createEvent: {
    method: "POST",
    path: "/api/v1/events",
    tag: "Campus",
    requiresCsrf: true,
    bodyRequired: true,
  },
  createManualTask: {
    method: "POST",
    path: "/api/v1/tasks",
    tag: "Dispatch",
    requiresCsrf: true,
    bodyRequired: true,
  },
  createTruck: {
    method: "POST",
    path: "/api/v1/trucks",
    tag: "Campus",
    requiresCsrf: true,
    bodyRequired: true,
  },
  getBatch: {
    method: "GET",
    path: "/api/v1/batches/{id}",
    tag: "Dispatch",
    requiresCsrf: false,
    bodyRequired: false,
  },
  getCampusMap: {
    method: "GET",
    path: "/api/v1/map",
    tag: "Reporting",
    requiresCsrf: false,
    bodyRequired: false,
  },
  getCsrf: {
    method: "GET",
    path: "/api/v1/auth/csrf",
    tag: "Auth",
    requiresCsrf: false,
    bodyRequired: false,
  },
  getCurrentAdmin: {
    method: "GET",
    path: "/api/v1/auth/me",
    tag: "Auth",
    requiresCsrf: false,
    bodyRequired: false,
  },
  getDashboard: {
    method: "GET",
    path: "/api/v1/dashboard",
    tag: "Reporting",
    requiresCsrf: false,
    bodyRequired: false,
  },
  getDispatchMode: {
    method: "GET",
    path: "/api/v1/dispatch-mode",
    tag: "Dispatch",
    requiresCsrf: false,
    bodyRequired: false,
  },
  getEvent: {
    method: "GET",
    path: "/api/v1/events/{id}",
    tag: "Campus",
    requiresCsrf: false,
    bodyRequired: false,
  },
  getHealth: {
    method: "GET",
    path: "/api/v1/health",
    tag: "Auth",
    requiresCsrf: false,
    bodyRequired: false,
  },
  getInventory: {
    method: "GET",
    path: "/api/v1/inventory",
    tag: "Inventory",
    requiresCsrf: false,
    bodyRequired: false,
  },
  getLatestExperimentComparison: {
    method: "GET",
    path: "/api/v1/experiments/compare/latest",
    tag: "Reporting",
    requiresCsrf: false,
    bodyRequired: false,
  },
  getOperationResult: {
    method: "GET",
    path: "/api/v1/operations/{requestId}",
    tag: "Reporting",
    requiresCsrf: false,
    bodyRequired: false,
  },
  getPlan: {
    method: "GET",
    path: "/api/v1/plans/{id}",
    tag: "Dispatch",
    requiresCsrf: false,
    bodyRequired: false,
  },
  getPlanEffects: {
    method: "GET",
    path: "/api/v1/plans/{id}/effects",
    tag: "Reporting",
    requiresCsrf: false,
    bodyRequired: false,
  },
  getPlanProgress: {
    method: "GET",
    path: "/api/v1/plans/{id}/progress",
    tag: "Dispatch",
    requiresCsrf: false,
    bodyRequired: false,
  },
  getReversal: {
    method: "GET",
    path: "/api/v1/reversals/{requestKey}",
    tag: "Dispatch",
    requiresCsrf: false,
    bodyRequired: false,
  },
  getSimulation: {
    method: "GET",
    path: "/api/v1/simulation",
    tag: "Simulation",
    requiresCsrf: false,
    bodyRequired: false,
  },
  getSimulationMovements: {
    method: "GET",
    path: "/api/v1/simulation/movements",
    tag: "Simulation",
    requiresCsrf: false,
    bodyRequired: false,
  },
  getStation: {
    method: "GET",
    path: "/api/v1/stations/{id}",
    tag: "Campus",
    requiresCsrf: false,
    bodyRequired: false,
  },
  getStationPolicy: {
    method: "GET",
    path: "/api/v1/stations/{id}/policy",
    tag: "Campus",
    requiresCsrf: false,
    bodyRequired: false,
  },
  getStationRides: {
    method: "GET",
    path: "/api/v1/stations/{id}/rides",
    tag: "Inventory",
    requiresCsrf: false,
    bodyRequired: false,
  },
  getTask: {
    method: "GET",
    path: "/api/v1/tasks/{id}",
    tag: "Dispatch",
    requiresCsrf: false,
    bodyRequired: false,
  },
  getTripRoute: {
    method: "GET",
    path: "/api/v1/trips/{id}/route",
    tag: "Reporting",
    requiresCsrf: false,
    bodyRequired: false,
  },
  jumpSimulation: {
    method: "POST",
    path: "/api/v1/simulation/jump",
    tag: "Simulation",
    requiresCsrf: true,
    bodyRequired: true,
  },
  listAuditLogs: {
    method: "GET",
    path: "/api/v1/audit-logs",
    tag: "Reporting",
    requiresCsrf: false,
    bodyRequired: false,
  },
  listEvents: {
    method: "GET",
    path: "/api/v1/events",
    tag: "Campus",
    requiresCsrf: false,
    bodyRequired: false,
  },
  listPlans: {
    method: "GET",
    path: "/api/v1/plans",
    tag: "Dispatch",
    requiresCsrf: false,
    bodyRequired: false,
  },
  listSimulationRounds: {
    method: "GET",
    path: "/api/v1/simulation/rounds",
    tag: "Simulation",
    requiresCsrf: false,
    bodyRequired: false,
  },
  listStations: {
    method: "GET",
    path: "/api/v1/stations",
    tag: "Campus",
    requiresCsrf: false,
    bodyRequired: false,
  },
  listTasks: {
    method: "GET",
    path: "/api/v1/tasks",
    tag: "Dispatch",
    requiresCsrf: false,
    bodyRequired: false,
  },
  listTrucks: {
    method: "GET",
    path: "/api/v1/trucks",
    tag: "Campus",
    requiresCsrf: false,
    bodyRequired: false,
  },
  login: {
    method: "POST",
    path: "/api/v1/auth/login",
    tag: "Auth",
    requiresCsrf: true,
    bodyRequired: true,
  },
  logout: {
    method: "POST",
    path: "/api/v1/auth/logout",
    tag: "Auth",
    requiresCsrf: true,
    bodyRequired: false,
  },
  pauseSimulation: {
    method: "POST",
    path: "/api/v1/simulation/pause",
    tag: "Simulation",
    requiresCsrf: true,
    bodyRequired: false,
  },
  rebuildSimulationRound: {
    method: "POST",
    path: "/api/v1/simulation/rounds",
    tag: "Simulation",
    requiresCsrf: true,
    bodyRequired: true,
  },
  retryBatch: {
    method: "POST",
    path: "/api/v1/batches/{id}/retry",
    tag: "Dispatch",
    requiresCsrf: true,
    bodyRequired: false,
  },
  revokePlan: {
    method: "POST",
    path: "/api/v1/plans/{id}/revoke",
    tag: "Dispatch",
    requiresCsrf: true,
    bodyRequired: true,
  },
  runInspection: {
    method: "POST",
    path: "/api/v1/inspections",
    tag: "Dispatch",
    requiresCsrf: true,
    bodyRequired: false,
  },
  startSimulation: {
    method: "POST",
    path: "/api/v1/simulation/start",
    tag: "Simulation",
    requiresCsrf: true,
    bodyRequired: false,
  },
  stepSimulation: {
    method: "POST",
    path: "/api/v1/simulation/step",
    tag: "Simulation",
    requiresCsrf: true,
    bodyRequired: false,
  },
  stopSimulation: {
    method: "POST",
    path: "/api/v1/simulation/stop",
    tag: "Simulation",
    requiresCsrf: true,
    bodyRequired: false,
  },
  submitReport: {
    method: "POST",
    path: "/api/v1/reports",
    tag: "Dispatch",
    requiresCsrf: true,
    bodyRequired: true,
  },
  triggerPreDispatch: {
    method: "POST",
    path: "/api/v1/plans/pre-dispatch",
    tag: "Dispatch",
    requiresCsrf: true,
    bodyRequired: true,
  },
  updateDispatchMode: {
    method: "PATCH",
    path: "/api/v1/dispatch-mode",
    tag: "Dispatch",
    requiresCsrf: true,
    bodyRequired: true,
  },
  updateEvent: {
    method: "PATCH",
    path: "/api/v1/events/{id}",
    tag: "Campus",
    requiresCsrf: true,
    bodyRequired: true,
  },
  updateSimulationConfig: {
    method: "PATCH",
    path: "/api/v1/simulation/config",
    tag: "Simulation",
    requiresCsrf: true,
    bodyRequired: true,
  },
  updateStation: {
    method: "PATCH",
    path: "/api/v1/stations/{id}",
    tag: "Campus",
    requiresCsrf: true,
    bodyRequired: true,
  },
  updateStationPolicy: {
    method: "PATCH",
    path: "/api/v1/stations/{id}/policy",
    tag: "Campus",
    requiresCsrf: true,
    bodyRequired: true,
  },
  updateTruck: {
    method: "PATCH",
    path: "/api/v1/trucks/{id}",
    tag: "Campus",
    requiresCsrf: true,
    bodyRequired: true,
  },
};

export type OpenApiRequestOptions<K extends OpenApiOperationId> =
  OpenApiOperations[K]["request"];

type HasRequiredKeys<T> = [
  {
    [K in keyof T]-?: Record<string, never> extends Pick<T, K> ? never : K;
  }[keyof T],
] extends [never]
  ? false
  : true;

type OperationNeedsOptions<K extends OpenApiOperationId> = K extends unknown
  ? HasRequiredKeys<OpenApiOperations[K]["request"]>
  : never;

export type OpenApiCallTuple<
  K extends OpenApiOperationId = OpenApiOperationId,
> = {
  [P in K]: OperationNeedsOptions<P> extends true
    ? [operationId: P, options: OpenApiRequestOptions<P>]
    : [operationId: P, options?: OpenApiRequestOptions<P>];
}[K];

export interface OpenApiClientConfig {
  csrfHandling?: "client" | "fetcher";
  csrfTokenProvider?: () =>
    string | null | undefined | Promise<string | null | undefined>;
}

export interface OpenApiRequestInit {
  method: HttpMethod;
  url: string;
  headers: Record<string, string>;
  body?: unknown;
  signal?: AbortSignal;
}

export type OpenApiFetcher = <T>(init: OpenApiRequestInit) => Promise<T>;

function buildUrl(
  template: string,
  pathParams?: Record<string, unknown>,
  query?: Record<string, unknown>,
): string {
  const resolved = template.replace(/\{([^}]+)\}/g, (_, key: string) => {
    const value = pathParams?.[key];
    if (value === undefined || value === null) {
      throw new Error(`Missing required path parameter: ${key}`);
    }
    return encodeURIComponent(String(value));
  });
  if (!query) return resolved;
  const search = new URLSearchParams();
  for (const [k, v] of Object.entries(query)) {
    if (v === undefined || v === null) continue;
    search.set(k, String(v));
  }
  const qs = search.toString();
  return qs ? `${resolved}?${qs}` : resolved;
}

export function createOpenApiClient(
  fetcher: OpenApiFetcher,
  config: OpenApiClientConfig = {},
) {
  return {
    async call<T extends OpenApiCallTuple>(
      ...args: T
    ): Promise<OpenApiOperations[T[0]]["response"]> {
      const [operationId, rawOptions] = args;
      const options = (rawOptions ?? {}) as Record<string, unknown>;
      const meta = OPENAPI_OPERATION_META[operationId];
      const url = buildUrl(
        meta.path,
        options.pathParams as Record<string, unknown> | undefined,
        options.query as Record<string, unknown> | undefined,
      );
      const headers: Record<string, string> = {};
      if (options.headers && typeof options.headers === "object") {
        for (const [k, v] of Object.entries(
          options.headers as Record<string, unknown>,
        )) {
          if (v !== undefined && v !== null) headers[k] = String(v);
        }
      }
      if (meta.bodyRequired && options.body === undefined) {
        throw new Error(
          `Missing required request body for operation: ${String(operationId)}`,
        );
      }
      const csrfHandling = config.csrfHandling ?? "client";
      if (meta.requiresCsrf && csrfHandling !== "fetcher") {
        const providedCsrf = headers["X-CSRF-TOKEN"]?.trim();
        if (!providedCsrf) {
          const token = (await config.csrfTokenProvider?.())?.trim();
          if (!token) {
            throw new Error(
              `Missing X-CSRF-TOKEN for CSRF-protected operation: ${String(operationId)}`,
            );
          }
          headers["X-CSRF-TOKEN"] = token;
        }
      }
      return fetcher<OpenApiOperations[T[0]]["response"]>({
        method: meta.method,
        url,
        headers,
        body: options.body,
        signal: options.signal as AbortSignal | undefined,
      });
    },
  };
}
