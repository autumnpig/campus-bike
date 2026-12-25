import {
  get,
  patch,
  post,
  type IdempotencyOptions,
  type MatchOptions,
  type ReadOptions,
} from "./client";
import type {
  BatchDetail,
  BatchRetryAccepted,
  DispatchModeState,
  EntityId,
  InspectionRequest,
  InspectionResult,
  ManualTaskRequest,
  PlanDetail,
  PlanPage,
  PlanProgress,
  PlanQuery,
  PreDispatchRequest,
  PreDispatchResult,
  ReportRequest,
  ReportResult,
  ReversalDetail,
  ReversalRequest,
  ReversalSummary,
  TaskDetail,
  TaskItem,
  TaskPage,
  TaskQuery,
  UpdateDispatchModeRequest,
} from "./types";

/* ------------------------------ 上报与巡检 ------------------------------ */

/** POST /api/v1/reports：支持可选 Idempotency-Key 用于突发缺车与重复事件去重演示。 */
export function submitReport(
  body: ReportRequest,
  options: Partial<IdempotencyOptions> = {},
) {
  return post<ReportResult>("/reports", {
    body,
    idempotencyKey: options.idempotencyKey,
    signal: options.signal,
  });
}

/** POST /api/v1/inspections：请求体可省略或仅含 stationId。 */
export function runInspection(body: InspectionRequest = {}) {
  return post<InspectionResult>("/inspections", {
    body: body.stationId ? { stationId: body.stationId } : {},
  });
}

/* ------------------------------ 调度模式 ------------------------------ */

/** GET /api/v1/dispatch-mode */
export function getDispatchMode(options: ReadOptions = {}) {
  return get<DispatchModeState>("/dispatch-mode", options);
}

/** PATCH /api/v1/dispatch-mode */
export function updateDispatchMode(
  body: UpdateDispatchModeRequest,
  options: MatchOptions,
) {
  return patch<DispatchModeState>("/dispatch-mode", {
    body,
    ifMatch: options.ifMatch,
    signal: options.signal,
  });
}

/* ------------------------------ 统一任务池 ------------------------------ */

/** GET /api/v1/tasks */
export function listTasks(query: TaskQuery = {}, options: ReadOptions = {}) {
  return get<TaskPage>("/tasks", { query: { ...query }, ...options });
}

/** POST /api/v1/tasks：手动发起单站补车（高风险写入）。 */
export function createManualTask(
  body: ManualTaskRequest,
  options: IdempotencyOptions,
) {
  return post<TaskItem>("/tasks", {
    body,
    idempotencyKey: options.idempotencyKey,
    signal: options.signal,
  });
}

/** GET /api/v1/tasks/{id} */
export function getTask(id: EntityId, options: ReadOptions = {}) {
  return get<TaskDetail>(`/tasks/${id}`, options);
}

/** POST /api/v1/tasks/{id}/cancel */
export function cancelTask(
  id: EntityId,
  body: ReversalRequest,
  options: IdempotencyOptions,
) {
  return post<ReversalSummary>(`/tasks/${id}/cancel`, {
    body,
    idempotencyKey: options.idempotencyKey,
    signal: options.signal,
  });
}

/* ------------------------------ 执行批次 ------------------------------ */

/** GET /api/v1/batches/{id} */
export function getBatch(id: EntityId, options: ReadOptions = {}) {
  return get<BatchDetail>(`/batches/${id}`, options);
}

/** POST /api/v1/batches/{id}/retry：异步受理一次已到期失败重试。 */
export function retryBatch(id: EntityId, options: IdempotencyOptions) {
  return post<BatchRetryAccepted>(`/batches/${id}/retry`, {
    idempotencyKey: options.idempotencyKey,
    signal: options.signal,
  });
}

/* ------------------------------ 方案与撤销 ------------------------------ */

/** GET /api/v1/plans */
export function listPlans(query: PlanQuery = {}, options: ReadOptions = {}) {
  return get<PlanPage>("/plans", { query: { ...query }, ...options });
}

/** GET /api/v1/plans/{id} */
export function getPlan(id: EntityId, options: ReadOptions = {}) {
  return get<PlanDetail>(`/plans/${id}`, options);
}

/** GET /api/v1/plans/{id}/progress */
export function getPlanProgress(id: EntityId, options: ReadOptions = {}) {
  return get<PlanProgress>(`/plans/${id}/progress`, options);
}

/** POST /api/v1/plans/pre-dispatch：手动补跑窗口内作息预调度。 */
export function triggerPreDispatch(
  body: PreDispatchRequest,
  options: IdempotencyOptions,
) {
  return post<PreDispatchResult>("/plans/pre-dispatch", {
    body,
    idempotencyKey: options.idempotencyKey,
    signal: options.signal,
  });
}

/** POST /api/v1/plans/{id}/revoke */
export function revokePlan(
  id: EntityId,
  body: ReversalRequest,
  options: IdempotencyOptions,
) {
  return post<ReversalSummary>(`/plans/${id}/revoke`, {
    body,
    idempotencyKey: options.idempotencyKey,
    signal: options.signal,
  });
}

/** GET /api/v1/reversals/{requestKey} */
export function getReversal(requestKey: string, options: ReadOptions = {}) {
  return get<ReversalDetail>(
    `/reversals/${encodeURIComponent(requestKey)}`,
    options,
  );
}
