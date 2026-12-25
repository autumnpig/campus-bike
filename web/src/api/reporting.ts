import { get, post, type ReadOptions } from "./client";
import type {
  AuditLogPage,
  AuditLogQuery,
  CampusMap,
  DashboardSnapshot,
  EntityId,
  ExperimentCompareRequest,
  ExperimentCompareResult,
  OperationResult,
  PlanEffects,
  RoundQuery,
  TripRoute,
} from "./types";

/** GET /api/v1/audit-logs */
export function listAuditLogs(
  query: AuditLogQuery = {},
  options: ReadOptions = {},
) {
  return get<AuditLogPage>("/audit-logs", {
    query: { ...query },
    ...options,
  });
}

/** GET /api/v1/operations/{requestId}：写操作超时或结果未知时先核实。 */
export function getOperationResult(
  requestId: string,
  options: ReadOptions = {},
) {
  return get<OperationResult>(
    `/operations/${encodeURIComponent(requestId)}`,
    options,
  );
}

/** GET /api/v1/dashboard */
export function getDashboard(
  query: RoundQuery = {},
  options: ReadOptions = {},
) {
  return get<DashboardSnapshot>("/dashboard", {
    query: { ...query },
    ...options,
  });
}

/** GET /api/v1/map */
export function getCampusMap(
  query: RoundQuery = {},
  options: ReadOptions = {},
) {
  return get<CampusMap>("/map", { query: { ...query }, ...options });
}

/** GET /api/v1/trips/{id}/route */
export function getTripRoute(id: EntityId, options: ReadOptions = {}) {
  return get<TripRoute>(`/trips/${id}/route`, options);
}

/** GET /api/v1/plans/{id}/effects */
export function getPlanEffects(id: EntityId, options: ReadOptions = {}) {
  return get<PlanEffects>(`/plans/${id}/effects`, options);
}

/** POST /api/v1/experiments/compare：同条件三组对照实验（无调度 / 固定搬运 / 自动调度）。 */
export function runComparisonExperiment(
  body: ExperimentCompareRequest = {},
  options: ReadOptions = {},
) {
  return post<ExperimentCompareResult>("/experiments/compare", {
    body,
    signal: options.signal,
  });
}

/** GET /api/v1/experiments/compare/latest：读取最近一次对照实验结果。 */
export function getLatestComparisonExperiment(options: ReadOptions = {}) {
  return get<ExperimentCompareResult>("/experiments/compare/latest", options);
}
