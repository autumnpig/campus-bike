import {
  get,
  patch,
  post,
  type MatchAndIdempotencyOptions,
  type MatchOptions,
  type ReadOptions,
} from "./client";
import type {
  PageQuery,
  RoundRebuildRequest,
  SimulationConfigRequest,
  SimulationRoundPage,
  SimulationState,
} from "./types";

/** GET /api/v1/simulation */
export function getSimulation(options: ReadOptions = {}) {
  return get<SimulationState>("/simulation", options);
}

/** PATCH /api/v1/simulation/config */
export function updateSimulationConfig(
  body: SimulationConfigRequest,
  options: MatchOptions,
) {
  return patch<SimulationState>("/simulation/config", {
    body,
    ifMatch: options.ifMatch,
    signal: options.signal,
  });
}

/** POST /api/v1/simulation/start：启动或恢复。 */
export function startSimulation(options: MatchAndIdempotencyOptions) {
  return post<SimulationState>("/simulation/start", {
    ifMatch: options.ifMatch,
    idempotencyKey: options.idempotencyKey,
    signal: options.signal,
  });
}

/** POST /api/v1/simulation/pause */
export function pauseSimulation(options: MatchAndIdempotencyOptions) {
  return post<SimulationState>("/simulation/pause", {
    ifMatch: options.ifMatch,
    idempotencyKey: options.idempotencyKey,
    signal: options.signal,
  });
}

/** POST /api/v1/simulation/stop */
export function stopSimulation(options: MatchAndIdempotencyOptions) {
  return post<SimulationState>("/simulation/stop", {
    ifMatch: options.ifMatch,
    idempotencyKey: options.idempotencyKey,
    signal: options.signal,
  });
}

/** POST /api/v1/simulation/step：仅 PAUSED 允许，推进 60 仿真秒。 */
export function stepSimulation(options: MatchAndIdempotencyOptions) {
  return post<SimulationState>("/simulation/step", {
    ifMatch: options.ifMatch,
    idempotencyKey: options.idempotencyKey,
    signal: options.signal,
  });
}

/** GET /api/v1/simulation/rounds */
export function listSimulationRounds(
  query: PageQuery = {},
  options: ReadOptions = {},
) {
  return get<SimulationRoundPage>("/simulation/rounds", {
    query: { ...query },
    ...options,
  });
}

/** POST /api/v1/simulation/rounds：确认在途摘要后归档并初始化新轮次。 */
export function rebuildSimulationRound(
  body: RoundRebuildRequest,
  options: MatchAndIdempotencyOptions,
) {
  return post<SimulationState>("/simulation/rounds", {
    body,
    ifMatch: options.ifMatch,
    idempotencyKey: options.idempotencyKey,
    signal: options.signal,
  });
}
