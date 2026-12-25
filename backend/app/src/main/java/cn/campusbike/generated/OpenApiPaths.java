// DO NOT EDIT - generated from docs/openapi.yaml by node scripts/codegen/gen-api.mjs
package cn.campusbike.generated;

import java.util.List;
import javax.annotation.processing.Generated;

/** OpenAPI 路径常量（由离线代码生成器同步自 docs/openapi.yaml）。 */
@Generated("scripts/codegen/gen-api.mjs")
public final class OpenApiPaths {
  public static final String AUDIT_LOGS = "/api/v1/audit-logs";
  public static final String AUTH_CSRF = "/api/v1/auth/csrf";
  public static final String AUTH_LOGIN = "/api/v1/auth/login";
  public static final String AUTH_LOGOUT = "/api/v1/auth/logout";
  public static final String AUTH_ME = "/api/v1/auth/me";
  public static final String BATCHES_BY_ID = "/api/v1/batches/{id}";
  public static final String BATCHES_BY_ID_RETRY = "/api/v1/batches/{id}/retry";
  public static final String DASHBOARD = "/api/v1/dashboard";
  public static final String DISPATCH_MODE = "/api/v1/dispatch-mode";
  public static final String EVENTS = "/api/v1/events";
  public static final String EVENTS_BY_ID = "/api/v1/events/{id}";
  public static final String EXPERIMENTS_COMPARE = "/api/v1/experiments/compare";
  public static final String EXPERIMENTS_COMPARE_LATEST = "/api/v1/experiments/compare/latest";
  public static final String HEALTH = "/api/v1/health";
  public static final String INSPECTIONS = "/api/v1/inspections";
  public static final String INVENTORY = "/api/v1/inventory";
  public static final String MAP = "/api/v1/map";
  public static final String OPERATIONS_BY_REQUEST_ID = "/api/v1/operations/{requestId}";
  public static final String PLANS = "/api/v1/plans";
  public static final String PLANS_PRE_DISPATCH = "/api/v1/plans/pre-dispatch";
  public static final String PLANS_BY_ID = "/api/v1/plans/{id}";
  public static final String PLANS_BY_ID_EFFECTS = "/api/v1/plans/{id}/effects";
  public static final String PLANS_BY_ID_PROGRESS = "/api/v1/plans/{id}/progress";
  public static final String PLANS_BY_ID_REVOKE = "/api/v1/plans/{id}/revoke";
  public static final String REPORTS = "/api/v1/reports";
  public static final String REVERSALS_BY_REQUEST_KEY = "/api/v1/reversals/{requestKey}";
  public static final String SIMULATION = "/api/v1/simulation";
  public static final String SIMULATION_CONFIG = "/api/v1/simulation/config";
  public static final String SIMULATION_JUMP = "/api/v1/simulation/jump";
  public static final String SIMULATION_MOVEMENTS = "/api/v1/simulation/movements";
  public static final String SIMULATION_PAUSE = "/api/v1/simulation/pause";
  public static final String SIMULATION_ROUNDS = "/api/v1/simulation/rounds";
  public static final String SIMULATION_START = "/api/v1/simulation/start";
  public static final String SIMULATION_STEP = "/api/v1/simulation/step";
  public static final String SIMULATION_STOP = "/api/v1/simulation/stop";
  public static final String STATIONS = "/api/v1/stations";
  public static final String STATIONS_BY_ID = "/api/v1/stations/{id}";
  public static final String STATIONS_BY_ID_POLICY = "/api/v1/stations/{id}/policy";
  public static final String STATIONS_BY_ID_RIDES = "/api/v1/stations/{id}/rides";
  public static final String TASKS = "/api/v1/tasks";
  public static final String TASKS_BY_ID = "/api/v1/tasks/{id}";
  public static final String TASKS_BY_ID_CANCEL = "/api/v1/tasks/{id}/cancel";
  public static final String TRIPS_BY_ID_ROUTE = "/api/v1/trips/{id}/route";
  public static final String TRUCKS = "/api/v1/trucks";
  public static final String TRUCKS_BY_ID = "/api/v1/trucks/{id}";

  public static final List<String> ALL =
      List.of(
          AUDIT_LOGS,
          AUTH_CSRF,
          AUTH_LOGIN,
          AUTH_LOGOUT,
          AUTH_ME,
          BATCHES_BY_ID,
          BATCHES_BY_ID_RETRY,
          DASHBOARD,
          DISPATCH_MODE,
          EVENTS,
          EVENTS_BY_ID,
          EXPERIMENTS_COMPARE,
          EXPERIMENTS_COMPARE_LATEST,
          HEALTH,
          INSPECTIONS,
          INVENTORY,
          MAP,
          OPERATIONS_BY_REQUEST_ID,
          PLANS,
          PLANS_PRE_DISPATCH,
          PLANS_BY_ID,
          PLANS_BY_ID_EFFECTS,
          PLANS_BY_ID_PROGRESS,
          PLANS_BY_ID_REVOKE,
          REPORTS,
          REVERSALS_BY_REQUEST_KEY,
          SIMULATION,
          SIMULATION_CONFIG,
          SIMULATION_JUMP,
          SIMULATION_MOVEMENTS,
          SIMULATION_PAUSE,
          SIMULATION_ROUNDS,
          SIMULATION_START,
          SIMULATION_STEP,
          SIMULATION_STOP,
          STATIONS,
          STATIONS_BY_ID,
          STATIONS_BY_ID_POLICY,
          STATIONS_BY_ID_RIDES,
          TASKS,
          TASKS_BY_ID,
          TASKS_BY_ID_CANCEL,
          TRIPS_BY_ID_ROUTE,
          TRUCKS,
          TRUCKS_BY_ID);

  private OpenApiPaths() {}
}
