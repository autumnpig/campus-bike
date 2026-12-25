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
  InspectionResult,
  InventorySnapshot,
  LocalDate,
  Mode,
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
    pathParams: {
      id: EntityId;
    };
    query: never;
    headers: {
      "Idempotency-Key": string;
    };
    body: ReversalRequest;
    response: ApiSuccessEnvelope & {
      data?: ReversalSummary;
    };
  };
  createEvent: {
    method: "POST";
    path: "/api/v1/events";
    pathParams: never;
    query: never;
    headers: {
      "Idempotency-Key": string;
    };
    body: EventCreateRequest;
    response: ApiSuccessEnvelope & {
      data?: EventDetail;
    };
  };
  createManualTask: {
    method: "POST";
    path: "/api/v1/tasks";
    pathParams: never;
    query: never;
    headers: {
      "Idempotency-Key": string;
    };
    body: {
      stationId: EntityId;
      note?: string | null;
    };
    response: ApiSuccessEnvelope & {
      data?: TaskItem;
    };
  };
  createTruck: {
    method: "POST";
    path: "/api/v1/trucks";
    pathParams: never;
    query: never;
    headers: {
      "Idempotency-Key": string;
    };
    body: TruckCreateRequest;
    response: ApiSuccessEnvelope & {
      data?: TruckItem;
    };
  };
  getBatch: {
    method: "GET";
    path: "/api/v1/batches/{id}";
    pathParams: {
      id: EntityId;
    };
    query: never;
    headers: never;
    body: undefined;
    response: ApiSuccessEnvelope & {
      data?: BatchDetail;
    };
  };
  getCampusMap: {
    method: "GET";
    path: "/api/v1/map";
    pathParams: never;
    query: {
      roundId?: EntityId;
    };
    headers: never;
    body: undefined;
    response: ApiSuccessEnvelope & {
      data?: CampusMap;
    };
  };
  getCsrf: {
    method: "GET";
    path: "/api/v1/auth/csrf";
    pathParams: never;
    query: never;
    headers: never;
    body: undefined;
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
    pathParams: never;
    query: never;
    headers: never;
    body: undefined;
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
    pathParams: never;
    query: {
      roundId?: EntityId;
    };
    headers: never;
    body: undefined;
    response: ApiSuccessEnvelope & {
      data?: DashboardSnapshot;
    };
  };
  getDispatchMode: {
    method: "GET";
    path: "/api/v1/dispatch-mode";
    pathParams: never;
    query: never;
    headers: never;
    body: undefined;
    response: ApiSuccessEnvelope & {
      data?: DispatchModeState;
    };
  };
  getEvent: {
    method: "GET";
    path: "/api/v1/events/{id}";
    pathParams: {
      id: EntityId;
    };
    query: never;
    headers: never;
    body: undefined;
    response: ApiSuccessEnvelope & {
      data?: EventDetail;
    };
  };
  getHealth: {
    method: "GET";
    path: "/api/v1/health";
    pathParams: never;
    query: never;
    headers: never;
    body: undefined;
    response: ReadyResponse;
  };
  getInventory: {
    method: "GET";
    path: "/api/v1/inventory";
    pathParams: never;
    query: {
      stationId?: EntityId;
      roundId?: EntityId;
    };
    headers: never;
    body: undefined;
    response: ApiSuccessEnvelope & {
      data?: InventorySnapshot;
    };
  };
  getOperationResult: {
    method: "GET";
    path: "/api/v1/operations/{requestId}";
    pathParams: {
      requestId: string;
    };
    query: never;
    headers: never;
    body: undefined;
    response: ApiSuccessEnvelope & {
      data?: OperationResult;
    };
  };
  getPlan: {
    method: "GET";
    path: "/api/v1/plans/{id}";
    pathParams: {
      id: EntityId;
    };
    query: never;
    headers: never;
    body: undefined;
    response: ApiSuccessEnvelope & {
      data?: PlanDetail;
    };
  };
  getPlanEffects: {
    method: "GET";
    path: "/api/v1/plans/{id}/effects";
    pathParams: {
      id: EntityId;
    };
    query: never;
    headers: never;
    body: undefined;
    response: ApiSuccessEnvelope & {
      data?: PlanEffects;
    };
  };
  getPlanProgress: {
    method: "GET";
    path: "/api/v1/plans/{id}/progress";
    pathParams: {
      id: EntityId;
    };
    query: never;
    headers: never;
    body: undefined;
    response: ApiSuccessEnvelope & {
      data?: PlanProgress;
    };
  };
  getReversal: {
    method: "GET";
    path: "/api/v1/reversals/{requestKey}";
    pathParams: {
      requestKey: string;
    };
    query: never;
    headers: never;
    body: undefined;
    response: ApiSuccessEnvelope & {
      data?: ReversalDetail;
    };
  };
  getSimulation: {
    method: "GET";
    path: "/api/v1/simulation";
    pathParams: never;
    query: never;
    headers: never;
    body: undefined;
    response: ApiSuccessEnvelope & {
      data?: SimulationState;
    };
  };
  getStation: {
    method: "GET";
    path: "/api/v1/stations/{id}";
    pathParams: {
      id: EntityId;
    };
    query: never;
    headers: never;
    body: undefined;
    response: ApiSuccessEnvelope & {
      data?: StationDetail;
    };
  };
  getStationPolicy: {
    method: "GET";
    path: "/api/v1/stations/{id}/policy";
    pathParams: {
      id: EntityId;
    };
    query: never;
    headers: never;
    body: undefined;
    response: ApiSuccessEnvelope & {
      data?: StationPolicy;
    };
  };
  getStationRides: {
    method: "GET";
    path: "/api/v1/stations/{id}/rides";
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
    pathParams: {
      id: EntityId;
    };
    query: never;
    headers: never;
    body: undefined;
    response: ApiSuccessEnvelope & {
      data?: TaskDetail;
    };
  };
  getTripRoute: {
    method: "GET";
    path: "/api/v1/trips/{id}/route";
    pathParams: {
      id: EntityId;
    };
    query: never;
    headers: never;
    body: undefined;
    response: ApiSuccessEnvelope & {
      data?: TripRoute;
    };
  };
  listAuditLogs: {
    method: "GET";
    path: "/api/v1/audit-logs";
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
    response: ApiSuccessEnvelope & {
      data?: AuditLogPage;
    };
  };
  listEvents: {
    method: "GET";
    path: "/api/v1/events";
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
    response: ApiSuccessEnvelope & {
      data?: EventPage;
    };
  };
  listPlans: {
    method: "GET";
    path: "/api/v1/plans";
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
    response: ApiSuccessEnvelope & {
      data?: PlanPage;
    };
  };
  listSimulationRounds: {
    method: "GET";
    path: "/api/v1/simulation/rounds";
    pathParams: never;
    query: {
      page?: number;
      size?: number;
      sort?: string;
    };
    headers: never;
    body: undefined;
    response: ApiSuccessEnvelope & {
      data?: SimulationRoundPage;
    };
  };
  listStations: {
    method: "GET";
    path: "/api/v1/stations";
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
    response: ApiSuccessEnvelope & {
      data?: StationPage;
    };
  };
  listTasks: {
    method: "GET";
    path: "/api/v1/tasks";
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
    response: ApiSuccessEnvelope & {
      data?: TaskPage;
    };
  };
  listTrucks: {
    method: "GET";
    path: "/api/v1/trucks";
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
    response: ApiSuccessEnvelope & {
      data?: TruckPage;
    };
  };
  login: {
    method: "POST";
    path: "/api/v1/auth/login";
    pathParams: never;
    query: never;
    headers: never;
    body: {
      username: string;
      password: string;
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
    pathParams: never;
    query: never;
    headers: never;
    body: undefined;
    response: AuthSuccess & {
      data?: {
        loggedOut: true;
      };
    };
  };
  pauseSimulation: {
    method: "POST";
    path: "/api/v1/simulation/pause";
    pathParams: never;
    query: never;
    headers: {
      "If-Match": string;
      "Idempotency-Key": string;
    };
    body: undefined;
    response: ApiSuccessEnvelope & {
      data?: SimulationState;
    };
  };
  rebuildSimulationRound: {
    method: "POST";
    path: "/api/v1/simulation/rounds";
    pathParams: never;
    query: never;
    headers: {
      "If-Match": string;
      "Idempotency-Key": string;
    };
    body: RoundRebuildRequest;
    response: ApiSuccessEnvelope & {
      data?: SimulationState;
    };
  };
  retryBatch: {
    method: "POST";
    path: "/api/v1/batches/{id}/retry";
    pathParams: {
      id: EntityId;
    };
    query: never;
    headers: {
      "Idempotency-Key": string;
    };
    body: undefined;
    response: ApiSuccessEnvelope & {
      data?: BatchRetryAccepted;
    };
  };
  revokePlan: {
    method: "POST";
    path: "/api/v1/plans/{id}/revoke";
    pathParams: {
      id: EntityId;
    };
    query: never;
    headers: {
      "Idempotency-Key": string;
    };
    body: ReversalRequest;
    response: ApiSuccessEnvelope & {
      data?: ReversalSummary;
    };
  };
  runInspection: {
    method: "POST";
    path: "/api/v1/inspections";
    pathParams: never;
    query: never;
    headers: never;
    body: {
      stationId?: EntityId;
    };
    response: ApiSuccessEnvelope & {
      data?: InspectionResult;
    };
  };
  startSimulation: {
    method: "POST";
    path: "/api/v1/simulation/start";
    pathParams: never;
    query: never;
    headers: {
      "If-Match": string;
      "Idempotency-Key": string;
    };
    body: undefined;
    response: ApiSuccessEnvelope & {
      data?: SimulationState;
    };
  };
  stepSimulation: {
    method: "POST";
    path: "/api/v1/simulation/step";
    pathParams: never;
    query: never;
    headers: {
      "If-Match": string;
      "Idempotency-Key": string;
    };
    body: undefined;
    response: ApiSuccessEnvelope & {
      data?: SimulationState;
    };
  };
  stopSimulation: {
    method: "POST";
    path: "/api/v1/simulation/stop";
    pathParams: never;
    query: never;
    headers: {
      "If-Match": string;
      "Idempotency-Key": string;
    };
    body: undefined;
    response: ApiSuccessEnvelope & {
      data?: SimulationState;
    };
  };
  submitReport: {
    method: "POST";
    path: "/api/v1/reports";
    pathParams: never;
    query: never;
    headers: never;
    body: {
      stationId: EntityId;
      reason: ReportReason;
      note?: string | null;
    };
    response: ApiSuccessEnvelope & {
      data?: ReportResult;
    };
  };
  triggerPreDispatch: {
    method: "POST";
    path: "/api/v1/plans/pre-dispatch";
    pathParams: never;
    query: never;
    headers: {
      "Idempotency-Key": string;
    };
    body: {
      eventId: EntityId;
      localDate: LocalDate;
    };
    response: ApiSuccessEnvelope & {
      data?: PreDispatchResult;
    };
  };
  updateDispatchMode: {
    method: "PATCH";
    path: "/api/v1/dispatch-mode";
    pathParams: never;
    query: never;
    headers: {
      "If-Match": string;
    };
    body: {
      mode: Mode;
    };
    response: ApiSuccessEnvelope & {
      data?: DispatchModeState;
    };
  };
  updateEvent: {
    method: "PATCH";
    path: "/api/v1/events/{id}";
    pathParams: {
      id: EntityId;
    };
    query: never;
    headers: {
      "If-Match": string;
    };
    body: EventUpdateRequest;
    response: ApiSuccessEnvelope & {
      data?: EventDetail;
    };
  };
  updateSimulationConfig: {
    method: "PATCH";
    path: "/api/v1/simulation/config";
    pathParams: never;
    query: never;
    headers: {
      "If-Match": string;
    };
    body: {
      speed: number;
    };
    response: ApiSuccessEnvelope & {
      data?: SimulationState;
    };
  };
  updateStation: {
    method: "PATCH";
    path: "/api/v1/stations/{id}";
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
    response: ApiSuccessEnvelope & {
      data?: StationDetail;
    };
  };
  updateStationPolicy: {
    method: "PATCH";
    path: "/api/v1/stations/{id}/policy";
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
    response: ApiSuccessEnvelope & {
      data?: StationPolicy;
    };
  };
  updateTruck: {
    method: "PATCH";
    path: "/api/v1/trucks/{id}";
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
}

export const OPENAPI_OPERATION_META: Readonly<
  Record<OpenApiOperationId, OpenApiOperationMeta>
> = {
  cancelTask: {
    method: "POST",
    path: "/api/v1/tasks/{id}/cancel",
    tag: "Dispatch",
  },
  createEvent: { method: "POST", path: "/api/v1/events", tag: "Campus" },
  createManualTask: { method: "POST", path: "/api/v1/tasks", tag: "Dispatch" },
  createTruck: { method: "POST", path: "/api/v1/trucks", tag: "Campus" },
  getBatch: { method: "GET", path: "/api/v1/batches/{id}", tag: "Dispatch" },
  getCampusMap: { method: "GET", path: "/api/v1/map", tag: "Reporting" },
  getCsrf: { method: "GET", path: "/api/v1/auth/csrf", tag: "Auth" },
  getCurrentAdmin: { method: "GET", path: "/api/v1/auth/me", tag: "Auth" },
  getDashboard: { method: "GET", path: "/api/v1/dashboard", tag: "Reporting" },
  getDispatchMode: {
    method: "GET",
    path: "/api/v1/dispatch-mode",
    tag: "Dispatch",
  },
  getEvent: { method: "GET", path: "/api/v1/events/{id}", tag: "Campus" },
  getHealth: { method: "GET", path: "/api/v1/health", tag: "Auth" },
  getInventory: { method: "GET", path: "/api/v1/inventory", tag: "Inventory" },
  getOperationResult: {
    method: "GET",
    path: "/api/v1/operations/{requestId}",
    tag: "Reporting",
  },
  getPlan: { method: "GET", path: "/api/v1/plans/{id}", tag: "Dispatch" },
  getPlanEffects: {
    method: "GET",
    path: "/api/v1/plans/{id}/effects",
    tag: "Reporting",
  },
  getPlanProgress: {
    method: "GET",
    path: "/api/v1/plans/{id}/progress",
    tag: "Dispatch",
  },
  getReversal: {
    method: "GET",
    path: "/api/v1/reversals/{requestKey}",
    tag: "Dispatch",
  },
  getSimulation: {
    method: "GET",
    path: "/api/v1/simulation",
    tag: "Simulation",
  },
  getStation: { method: "GET", path: "/api/v1/stations/{id}", tag: "Campus" },
  getStationPolicy: {
    method: "GET",
    path: "/api/v1/stations/{id}/policy",
    tag: "Campus",
  },
  getStationRides: {
    method: "GET",
    path: "/api/v1/stations/{id}/rides",
    tag: "Inventory",
  },
  getTask: { method: "GET", path: "/api/v1/tasks/{id}", tag: "Dispatch" },
  getTripRoute: {
    method: "GET",
    path: "/api/v1/trips/{id}/route",
    tag: "Reporting",
  },
  listAuditLogs: {
    method: "GET",
    path: "/api/v1/audit-logs",
    tag: "Reporting",
  },
  listEvents: { method: "GET", path: "/api/v1/events", tag: "Campus" },
  listPlans: { method: "GET", path: "/api/v1/plans", tag: "Dispatch" },
  listSimulationRounds: {
    method: "GET",
    path: "/api/v1/simulation/rounds",
    tag: "Simulation",
  },
  listStations: { method: "GET", path: "/api/v1/stations", tag: "Campus" },
  listTasks: { method: "GET", path: "/api/v1/tasks", tag: "Dispatch" },
  listTrucks: { method: "GET", path: "/api/v1/trucks", tag: "Campus" },
  login: { method: "POST", path: "/api/v1/auth/login", tag: "Auth" },
  logout: { method: "POST", path: "/api/v1/auth/logout", tag: "Auth" },
  pauseSimulation: {
    method: "POST",
    path: "/api/v1/simulation/pause",
    tag: "Simulation",
  },
  rebuildSimulationRound: {
    method: "POST",
    path: "/api/v1/simulation/rounds",
    tag: "Simulation",
  },
  retryBatch: {
    method: "POST",
    path: "/api/v1/batches/{id}/retry",
    tag: "Dispatch",
  },
  revokePlan: {
    method: "POST",
    path: "/api/v1/plans/{id}/revoke",
    tag: "Dispatch",
  },
  runInspection: {
    method: "POST",
    path: "/api/v1/inspections",
    tag: "Dispatch",
  },
  startSimulation: {
    method: "POST",
    path: "/api/v1/simulation/start",
    tag: "Simulation",
  },
  stepSimulation: {
    method: "POST",
    path: "/api/v1/simulation/step",
    tag: "Simulation",
  },
  stopSimulation: {
    method: "POST",
    path: "/api/v1/simulation/stop",
    tag: "Simulation",
  },
  submitReport: { method: "POST", path: "/api/v1/reports", tag: "Dispatch" },
  triggerPreDispatch: {
    method: "POST",
    path: "/api/v1/plans/pre-dispatch",
    tag: "Dispatch",
  },
  updateDispatchMode: {
    method: "PATCH",
    path: "/api/v1/dispatch-mode",
    tag: "Dispatch",
  },
  updateEvent: { method: "PATCH", path: "/api/v1/events/{id}", tag: "Campus" },
  updateSimulationConfig: {
    method: "PATCH",
    path: "/api/v1/simulation/config",
    tag: "Simulation",
  },
  updateStation: {
    method: "PATCH",
    path: "/api/v1/stations/{id}",
    tag: "Campus",
  },
  updateStationPolicy: {
    method: "PATCH",
    path: "/api/v1/stations/{id}/policy",
    tag: "Campus",
  },
  updateTruck: { method: "PATCH", path: "/api/v1/trucks/{id}", tag: "Campus" },
};

export type OpenApiRequestOptions<K extends OpenApiOperationId> = {
  pathParams?: OpenApiOperations[K]["pathParams"];
  query?: OpenApiOperations[K]["query"];
  headers?: OpenApiOperations[K]["headers"];
  body?: OpenApiOperations[K]["body"];
  signal?: AbortSignal;
};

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

export function createOpenApiClient(fetcher: OpenApiFetcher) {
  return {
    call<K extends OpenApiOperationId>(
      operationId: K,
      options: OpenApiRequestOptions<K> = {},
    ): Promise<OpenApiOperations[K]["response"]> {
      const meta = OPENAPI_OPERATION_META[operationId];
      const url = buildUrl(
        meta.path,
        options.pathParams as Record<string, unknown> | undefined,
        options.query as Record<string, unknown> | undefined,
      );
      const headers: Record<string, string> = {};
      if (options.headers) {
        for (const [k, v] of Object.entries(
          options.headers as Record<string, unknown>,
        )) {
          if (v !== undefined && v !== null) headers[k] = String(v);
        }
      }
      return fetcher<OpenApiOperations[K]["response"]>({
        method: meta.method,
        url,
        headers,
        body: options.body,
        signal: options.signal,
      });
    },
  };
}
