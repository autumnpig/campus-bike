import { afterEach, describe, expect, it, vi } from "vitest";
import { createApp, nextTick, type App } from "vue";
import DispatchRecordsView from "./DispatchRecordsView.vue";
import type {
  AuditLogPage,
  BatchDetail,
  BatchSummary,
  CampusMap,
  DashboardSnapshot,
  OperationResult,
  PlanDetail,
  PlanEffects,
  PlanProgress,
  PlanSummary,
  ReversalDetail,
  StationInventoryItem,
  TripDetail,
  TripRoute,
  TruckItem,
} from "../api/types";

interface FetchCall {
  url: string;
  method: string;
  headers: Headers;
  body: unknown;
}

interface MockOptions {
  plans?: PlanSummary[];
  archivedPlans?: PlanSummary[];
  plansHandler?: (
    url: URL,
    call: FetchCall,
  ) => Response | Promise<Response> | null;
  retryHandler?: (
    call: FetchCall,
    attempt: number,
  ) => Response | Promise<Response>;
}

function envelope<T>(data: T, requestId = "req-ok") {
  return { code: 0, message: "ok", requestId, data };
}

function jsonResponse(
  body: unknown,
  status = 200,
  requestId = "req-ok",
): Response {
  return {
    ok: status >= 200 && status < 300,
    status,
    headers: new Headers({ "X-Request-Id": requestId }),
    json: async () => body,
  } as unknown as Response;
}

function errorResponse(
  status: number,
  code: number,
  message: string,
  requestId = "req-error",
): Response {
  return jsonResponse(
    { code, message, requestId, data: null },
    status,
    requestId,
  );
}

/* ------------------------------ 方案与执行数据 ------------------------------ */

const settledPlan: PlanSummary = {
  id: "9001",
  roundId: "100",
  executionKey: "exec-9001",
  cycleNo: 12,
  source: "EVENT",
  state: "SUCCESS",
  claimed: 12,
  delivered: 12,
  simAt: "2026-12-21T07:30:00+08:00",
  finishAt: "2026-12-21T08:00:00+08:00",
  cancelRequested: false,
  resultCode: 0,
  createdAt: "2026-12-21T07:30:05+08:00",
};

const executingPlan: PlanSummary = {
  id: "9002",
  roundId: "100",
  executionKey: "exec-9002",
  cycleNo: 13,
  source: "EVENT",
  state: "EXECUTING",
  claimed: 9,
  delivered: 4,
  simAt: "2026-12-21T08:00:00+08:00",
  finishAt: null,
  cancelRequested: false,
  resultCode: 0,
  createdAt: "2026-12-21T08:00:05+08:00",
};

const archivedPlan: PlanSummary = {
  id: "9101",
  roundId: "101",
  executionKey: "exec-9101",
  cycleNo: 3,
  source: "MANUAL",
  state: "EXECUTING",
  claimed: 5,
  delivered: 3,
  simAt: "2026-12-20T09:00:00+08:00",
  finishAt: null,
  cancelRequested: false,
  resultCode: 0,
  createdAt: "2026-12-20T08:00:05+08:00",
};

const settledTrip: TripDetail = {
  id: "7001",
  tripNo: 1,
  truckId: "501",
  truckCode: "C01",
  pickupId: "1",
  pickupName: "文园西",
  state: "COMPLETED",
  quantity: 8,
  departAt: "2026-12-21T07:35:00+08:00",
  eta: "2026-12-21T07:55:00+08:00",
  finishAt: "2026-12-21T07:55:00+08:00",
  distanceM: 900,
  traveledM: 900,
  allocations: [
    {
      id: "8001",
      taskId: "6001",
      stopNo: 1,
      stationId: "2",
      stationName: "文园东",
      quantity: 8,
      delivered: 8,
      eta: "2026-12-21T07:50:00+08:00",
    },
  ],
};

const executingTrip: TripDetail = {
  id: "7002",
  tripNo: 1,
  truckId: "502",
  truckCode: "C02",
  pickupId: "1",
  pickupName: "文园西",
  state: "DEPARTED",
  quantity: 9,
  departAt: "2026-12-21T08:10:00+08:00",
  eta: "2026-12-21T08:40:00+08:00",
  finishAt: null,
  distanceM: 1200,
  traveledM: 400,
  allocations: [
    {
      id: "8101",
      taskId: "6101",
      stopNo: 1,
      stationId: "2",
      stationName: "文园东",
      quantity: 9,
      delivered: 4,
      eta: "2026-12-21T08:40:00+08:00",
    },
  ],
};

const archivedTrip: TripDetail = {
  ...executingTrip,
  id: "7101",
  truckId: "503",
  truckCode: "C03",
  state: "BLOCKED",
  quantity: 5,
  distanceM: 800,
  traveledM: 300,
};

const settledDetail: PlanDetail = {
  ...settledPlan,
  trips: [settledTrip],
};

const executingDetail: PlanDetail = {
  ...executingPlan,
  trips: [executingTrip],
};

const archivedDetail: PlanDetail = {
  ...archivedPlan,
  trips: [archivedTrip],
};

const retryBatchSummary: BatchSummary = {
  id: "4101",
  tripId: "7002",
  stage: "LOAD",
  stopNo: 0,
  stationId: "1",
  quantity: 3,
  dueAt: "2026-12-21T08:20:00+08:00",
  state: "RETRY_WAIT",
  retryCount: 1,
  retryAt: "2026-12-21T08:31:00+08:00",
  resultCode: 5001,
  finishAt: null,
};

const successBatchSummary: BatchSummary = {
  id: "4102",
  tripId: "7002",
  stage: "UNLOAD",
  stopNo: 1,
  stationId: "2",
  quantity: 4,
  dueAt: "2026-12-21T08:40:00+08:00",
  state: "SUCCESS",
  retryCount: 0,
  retryAt: null,
  resultCode: 0,
  finishAt: "2026-12-21T08:35:00+08:00",
};

const failedBatchSummary: BatchSummary = {
  id: "4103",
  tripId: "7002",
  stage: "UNLOAD",
  stopNo: 1,
  stationId: "2",
  quantity: 2,
  dueAt: "2026-12-21T08:40:00+08:00",
  state: "FAILED",
  retryCount: 3,
  retryAt: null,
  resultCode: 5002,
  finishAt: "2026-12-21T08:45:00+08:00",
};

const archivedBatchSummary: BatchSummary = {
  ...retryBatchSummary,
  id: "4201",
  tripId: "7101",
};

const settledProgress: PlanProgress = {
  id: "9001",
  state: "SUCCESS",
  claimed: 12,
  delivered: 12,
  inTransit: 0,
  remaining: 0,
  cancelRequested: false,
  resultCode: 0,
  trips: [
    {
      id: "7001",
      state: "COMPLETED",
      truckId: "501",
      batches: [
        {
          id: "4001",
          tripId: "7001",
          stage: "LOAD",
          stopNo: 0,
          stationId: "1",
          quantity: 8,
          dueAt: "2026-12-21T07:40:00+08:00",
          state: "SUCCESS",
          retryCount: 0,
          retryAt: null,
          resultCode: 0,
          finishAt: "2026-12-21T07:40:00+08:00",
        },
      ],
    },
  ],
};

const executingProgress: PlanProgress = {
  id: "9002",
  state: "EXECUTING",
  claimed: 9,
  delivered: 4,
  inTransit: 3,
  remaining: 5,
  cancelRequested: false,
  resultCode: 0,
  trips: [
    {
      id: "7002",
      state: "DEPARTED",
      truckId: "502",
      batches: [retryBatchSummary, successBatchSummary, failedBatchSummary],
    },
  ],
};

const archivedProgress: PlanProgress = {
  id: "9101",
  state: "EXECUTING",
  claimed: 5,
  delivered: 3,
  inTransit: 0,
  remaining: 2,
  cancelRequested: false,
  resultCode: 0,
  trips: [
    {
      id: "7101",
      state: "BLOCKED",
      truckId: "503",
      batches: [archivedBatchSummary],
    },
  ],
};

const batchDetail: BatchDetail = {
  ...retryBatchSummary,
  failures: [
    {
      attemptNo: 1,
      errorCode: 5001,
      retryable: true,
      detail: "数据库连接暂时不可用",
      requestId: "req-batch-fail-1",
      createdAt: "2026-12-21T08:25:00+08:00",
    },
  ],
};

const met01Effects: PlanEffects = {
  planId: "9001",
  baselineAt: "2026-12-21T08:00:00+08:00",
  finalAt: "2026-12-21T09:00:00+08:00",
  baselineShortageStations: 2,
  finalShortageStations: 1,
  attributableShortageStations: 0,
  baselineTotalGap: 8,
  finalTotalGap: 3,
  attributableTotalGap: 0,
  completionRate: 1,
  traveledM: 900,
  stations: [
    {
      stationId: "1",
      stationName: "文园西",
      baselineAt: "2026-12-21T08:00:00+08:00",
      finalAt: "2026-12-21T09:00:00+08:00",
      target: 12,
      baselineOnHand: 4,
      finalOnHand: 9,
      baselineGap: 8,
      finalGap: 3,
      planLoadDelta: 0,
      planUnloadDelta: 8,
      planNetDelta: 8,
      attributableFinalOnHand: 12,
      attributableFinalGap: 0,
      otherPlansNetDelta: 0,
      rideNetDelta: -3,
    },
  ],
};

const reversalDetail: ReversalDetail = {
  requestKey: "rev-1",
  planId: "9001",
  taskId: null,
  reasonText: "活动结束提前撤销",
  lines: [
    {
      lineNo: 1,
      allocationId: "8001",
      compensationTaskId: "6101",
      state: "COMPENSATING",
      quantity: 3,
      compensated: 1,
      resultCode: 0,
    },
  ],
};

const operationResult: OperationResult = {
  requestId: "req-op-1",
  action: "BATCH_RETRY",
  state: "SUCCEEDED",
  resultCode: 0,
  roundId: "100",
  planId: "9002",
  taskId: "6101",
  batchId: "4101",
  simAt: "2026-12-21T08:30:00+08:00",
  createdAt: "2026-12-21T08:30:01+08:00",
};

const auditPage: AuditLogPage = {
  page: 1,
  size: 50,
  total: 1,
  items: [
    {
      id: "1",
      roundId: "100",
      adminId: "1",
      requestId: "req-audit-1",
      action: "PLAN_REVOKE",
      source: "EVENT",
      reason: null,
      stationId: null,
      taskId: null,
      planId: "9002",
      batchId: null,
      state: "SUCCEEDED",
      resultCode: 0,
      simAt: "2026-12-21T08:30:00+08:00",
      createdAt: "2026-12-21T08:30:01+08:00",
      detail: { note: "sensitive fields omitted" },
    },
  ],
};

/* ------------------------------ 地图与首页快照 ------------------------------ */

const stations: StationInventoryItem[] = [
  {
    stationId: "1",
    code: "S01",
    name: "文园西",
    area: "WEST",
    capacity: 30,
    onHand: 8,
    reservedOut: 0,
    reservedIn: 0,
    target: 12,
    gap: 4,
    alertOpen: true,
    alertCycle: 1,
    simAt: "2026-12-21T09:00:00+08:00",
  },
  {
    stationId: "2",
    code: "S02",
    name: "文园东",
    area: "WEST",
    capacity: 30,
    onHand: 14,
    reservedOut: 0,
    reservedIn: 0,
    target: 12,
    gap: 0,
    alertOpen: false,
    alertCycle: 0,
    simAt: "2026-12-21T09:00:00+08:00",
  },
];

const trucks: TruckItem[] = [
  {
    id: "501",
    roundId: "100",
    code: "C01",
    area: "WEST",
    capacity: 20,
    enabled: true,
    state: "IDLE",
    nodeCode: "N1",
    cargo: 0,
    availableAt: "2026-12-21T09:00:00+08:00",
    activeTripId: null,
    version: 1,
  },
  {
    id: "502",
    roundId: "100",
    code: "C02",
    area: "WEST",
    capacity: 20,
    enabled: true,
    state: "BLOCKED",
    nodeCode: "N2",
    cargo: 3,
    availableAt: "2026-12-21T09:00:00+08:00",
    activeTripId: null,
    version: 2,
  },
];

const campusMap: CampusMap = {
  roundId: "100",
  scenarioVersion: "nuist-pukou-v1",
  widthM: 2440,
  heightM: 760,
  areas: [
    { code: "WEST", name: "西苑", xMin: 0, xMax: 800, yMin: 0, yMax: 760 },
  ],
  nodes: [
    { id: "N1", type: "STATION", x: 200, y: 300, name: "文园西" },
    { id: "N2", type: "STATION", x: 400, y: 300, name: "文园东" },
    { id: "J1", type: "JUNCTION", x: 300, y: 250 },
  ],
  edges: [
    { from: "N1", to: "J1", lengthM: 100, roadType: "BRANCH" },
    { from: "J1", to: "N2", lengthM: 100, roadType: "BRANCH" },
  ],
  stations: [
    {
      stationId: "1",
      code: "S01",
      name: "文园西",
      area: "WEST",
      nodeId: "N1",
      buildingId: "B1",
    },
    {
      stationId: "2",
      code: "S02",
      name: "文园东",
      area: "WEST",
      nodeId: "N2",
      buildingId: "B2",
    },
  ],
  buildings: [
    { id: "B1", type: "BUILDING", x: 200, y: 312, name: "文园西" },
    { id: "B2", type: "BUILDING", x: 400, y: 312, name: "文园东" },
  ],
};

const dashboard: DashboardSnapshot = {
  roundId: "100",
  activeRound: true,
  scenarioVersion: "nuist-pukou-v1",
  clock: "PAUSED",
  mode: "AUTO",
  modeEpoch: 1,
  simAt: "2026-12-21T09:00:00+08:00",
  speed: 1,
  configVersion: 1,
  transportVersion: "t1",
  atStation: 22,
  inTransit: 0,
  total: 22,
  totalGap: 4,
  shortageStations: 1,
  transportSummary: {
    activeTrips: 0,
    blockedTrips: 1,
    inTransitBikes: 0,
    blockedBikes: 3,
    activeReservations: 0,
  },
  stations,
  trucks,
  activeTasks: [],
};

function buildRoute(tripId: string): TripRoute {
  return {
    tripId,
    scenarioVersion: "nuist-pukou-v1",
    nodeIds: ["N1", "J1", "N2"],
    edgeLengthsM: [100, 100],
    distanceM: 200,
    traveledM: 200,
    pickupNodeIndex: 0,
    stops: [
      {
        stopNo: 1,
        stationId: "2",
        stationName: "文园东",
        nodeId: "N2",
        quantity: 8,
      },
    ],
  };
}

/* ------------------------------ fetch 模拟 ------------------------------ */

function mockApi(options: MockOptions = {}): FetchCall[] {
  const calls: FetchCall[] = [];
  let retryAttempt = 0;
  const activePlans = options.plans ?? [settledPlan, executingPlan];
  const archivedPlans = options.archivedPlans ?? [archivedPlan];
  const details: Record<string, PlanDetail> = {
    "9001": settledDetail,
    "9002": executingDetail,
    "9101": archivedDetail,
  };
  const progresses: Record<string, PlanProgress> = {
    "9001": settledProgress,
    "9002": executingProgress,
    "9101": archivedProgress,
  };

  vi.stubGlobal(
    "fetch",
    vi.fn(async (input: RequestInfo | URL, init?: RequestInit) => {
      const url = String(input);
      const method = init?.method ?? "GET";
      const headers = new Headers(init?.headers);
      let body: unknown;
      if (typeof init?.body === "string") {
        body = JSON.parse(init.body);
      }
      const call: FetchCall = { url, method, headers, body };
      calls.push(call);
      const parsed = new URL(url, "http://127.0.0.1");
      const path = parsed.pathname;

      if (method === "GET" && path === "/api/v1/auth/csrf") {
        return jsonResponse(
          envelope({ header: "X-CSRF-TOKEN", token: "csrf-token" }),
        );
      }

      if (method === "GET" && path === "/api/v1/simulation/rounds") {
        return jsonResponse(
          envelope({
            page: 1,
            size: 100,
            total: 2,
            items: [
              {
                roundId: "100",
                active: true,
                scenarioVersion: "nuist-pukou-v1",
                seed: 20261219,
                clock: "PAUSED",
                simAt: "2026-12-21T09:00:00+08:00",
                startAt: "2026-12-21T07:00:00+08:00",
                createdAt: "2026-12-21T06:55:00+08:00",
              },
              {
                roundId: "101",
                active: false,
                scenarioVersion: "nuist-pukou-v1",
                seed: 20261219,
                clock: "STOPPED",
                simAt: "2026-12-20T10:00:00+08:00",
                startAt: "2026-12-20T07:00:00+08:00",
                createdAt: "2026-12-20T06:55:00+08:00",
              },
            ],
          }),
        );
      }

      if (method === "GET" && path === "/api/v1/plans") {
        const custom = options.plansHandler?.(parsed, call);
        if (custom) {
          return custom;
        }
        const roundId = parsed.searchParams.get("roundId");
        const state = parsed.searchParams.get("state");
        const source = parsed.searchParams.get("source");
        let items = roundId === "101" ? archivedPlans : activePlans;
        if (state) {
          items = items.filter((plan) => plan.state === state);
        }
        if (source) {
          items = items.filter((plan) => plan.source === source);
        }
        return jsonResponse(
          envelope({
            page: 1,
            size: 50,
            total: items.length,
            items,
          }),
        );
      }

      const detailMatch = /^\/api\/v1\/plans\/(\d+)$/.exec(path);
      if (method === "GET" && detailMatch) {
        const detail = details[detailMatch[1]];
        return detail
          ? jsonResponse(envelope(detail))
          : errorResponse(404, 1004, "方案不存在");
      }

      const progressMatch = /^\/api\/v1\/plans\/(\d+)\/progress$/.exec(path);
      if (method === "GET" && progressMatch) {
        const progress = progresses[progressMatch[1]];
        return progress
          ? jsonResponse(envelope(progress))
          : errorResponse(404, 1004, "方案不存在");
      }

      const effectsMatch = /^\/api\/v1\/plans\/(\d+)\/effects$/.exec(path);
      if (method === "GET" && effectsMatch) {
        if (effectsMatch[1] === "9001") {
          return jsonResponse(envelope(met01Effects));
        }
        return errorResponse(409, 2003, "方案尚未结算", "req-effects-409");
      }

      const revokeMatch = /^\/api\/v1\/plans\/(\d+)\/revoke$/.exec(path);
      if (method === "POST" && revokeMatch) {
        return jsonResponse(
          envelope({
            requestKey: "rev-1",
            state: "COMPENSATING",
            lineCount: 1,
          }),
        );
      }

      const reversalMatch = /^\/api\/v1\/reversals\/([^/]+)$/.exec(path);
      if (method === "GET" && reversalMatch) {
        return jsonResponse(envelope(reversalDetail));
      }

      const batchMatch = /^\/api\/v1\/batches\/(\d+)$/.exec(path);
      if (method === "GET" && batchMatch) {
        if (batchMatch[1] === "4101") {
          return jsonResponse(envelope(batchDetail));
        }
        return errorResponse(404, 1004, "批次不存在");
      }

      const retryMatch = /^\/api\/v1\/batches\/(\d+)\/retry$/.exec(path);
      if (method === "POST" && retryMatch) {
        retryAttempt += 1;
        if (options.retryHandler) {
          return options.retryHandler(call, retryAttempt);
        }
        return jsonResponse(
          envelope(
            { id: retryMatch[1], state: "PROCESSING", retryCount: 2 },
            "req-retry",
          ),
          202,
          "req-retry",
        );
      }

      if (method === "GET" && path === "/api/v1/map") {
        return jsonResponse(envelope(campusMap));
      }

      if (method === "GET" && path === "/api/v1/dashboard") {
        return jsonResponse(
          envelope({
            ...dashboard,
            roundId: parsed.searchParams.get("roundId") ?? "100",
          }),
        );
      }

      const routeMatch = /^\/api\/v1\/trips\/(\d+)\/route$/.exec(path);
      if (method === "GET" && routeMatch) {
        return jsonResponse(envelope(buildRoute(routeMatch[1])));
      }

      const operationMatch = /^\/api\/v1\/operations\/([^/]+)$/.exec(path);
      if (method === "GET" && operationMatch) {
        if (operationMatch[1] === "req-op-1") {
          return jsonResponse(envelope(operationResult));
        }
        return errorResponse(404, 1004, "操作记录不存在", "req-op-404");
      }

      if (method === "GET" && path === "/api/v1/audit-logs") {
        return jsonResponse(envelope(auditPage));
      }

      return errorResponse(404, 1004, "未匹配的测试请求", "req-x");
    }),
  );
  return calls;
}

/* ------------------------------ 工具函数 ------------------------------ */

let mounted: { container: HTMLElement; app: App } | null = null;

function mountView() {
  const container = document.createElement("div");
  document.body.appendChild(container);
  const app = createApp(DispatchRecordsView);
  app.mount(container);
  mounted = { container, app };
  return mounted;
}

async function settle() {
  for (let index = 0; index < 15; index += 1) {
    await new Promise((resolve) => setTimeout(resolve, 0));
  }
}

async function flushMicro() {
  for (let index = 0; index < 30; index += 1) {
    await Promise.resolve();
    await nextTick();
  }
}

async function flushUntil(predicate: () => boolean) {
  for (let index = 0; index < 40; index += 1) {
    await Promise.resolve();
    await nextTick();
    if (predicate()) {
      return;
    }
  }
}

function normalized(text: string | null | undefined): string {
  return (text ?? "").replace(/\s+/g, " ").trim();
}

function setInput(container: HTMLElement, selector: string, value: string) {
  const input = container.querySelector<HTMLInputElement>(selector);
  if (!input) {
    throw new Error(`未找到输入框：${selector}`);
  }
  input.value = value;
  input.dispatchEvent(new Event("input", { bubbles: true }));
}

function setSelect(container: HTMLElement, selector: string, value: string) {
  const select = container.querySelector<HTMLSelectElement>(selector);
  if (!select) {
    throw new Error(`未找到下拉框：${selector}`);
  }
  select.value = value;
  select.dispatchEvent(new Event("change", { bubbles: true }));
}

function submitForm(container: HTMLElement, ariaLabel: string) {
  const form = container.querySelector<HTMLFormElement>(
    `form[aria-label="${ariaLabel}"]`,
  );
  if (!form) {
    throw new Error(`未找到表单：${ariaLabel}`);
  }
  form.dispatchEvent(new Event("submit", { bubbles: true, cancelable: true }));
}

function findButton(root: ParentNode, label: string): HTMLButtonElement {
  const target = Array.from(root.querySelectorAll("button")).find(
    (button) => normalized(button.textContent) === label,
  );
  if (!(target instanceof HTMLButtonElement)) {
    throw new Error(`未找到按钮：${label}`);
  }
  return target;
}

function planRow(container: HTMLElement, planId: string): HTMLTableRowElement {
  const row = container.querySelector<HTMLTableRowElement>(
    `.plan-table tbody tr[data-plan-id="${planId}"]`,
  );
  if (!row) {
    throw new Error(`未找到方案行：${planId}`);
  }
  return row;
}

async function expandPlan(container: HTMLElement, planId: string) {
  findButton(planRow(container, planId), "展开").click();
  await vi.waitFor(() => {
    expect(
      container.querySelector(`[data-plan-detail="${planId}"]`),
    ).not.toBeNull();
  });
}

afterEach(() => {
  mounted?.app.unmount();
  mounted?.container.remove();
  mounted = null;
  document.body.innerHTML = "";
  vi.unstubAllGlobals();
  vi.useRealTimers();
});

/* ------------------------------ 测试用例 ------------------------------ */

describe("调度记录视图", () => {
  it("加载方案列表并按校园日期范围、来源与状态筛选", async () => {
    const calls = mockApi();
    const { container } = mountView();
    await vi.waitFor(() => {
      expect(
        container.querySelectorAll(".plan-table tbody tr[data-plan-id]"),
      ).toHaveLength(2);
    });

    const tableText = normalized(container.textContent);
    expect(tableText).toContain("9001");
    expect(tableText).toContain("9002");

    setInput(container, 'input[name="fromDate"]', "2026-12-21");
    setInput(container, 'input[name="toDate"]', "2026-12-21");
    setSelect(container, 'select[name="source"]', "EVENT");
    setSelect(container, 'select[name="state"]', "SUCCESS");
    submitForm(container, "调度记录筛选");

    await vi.waitFor(() => {
      const filtered = calls.some((call) => {
        if (call.method !== "GET" || !call.url.startsWith("/api/v1/plans?")) {
          return false;
        }
        const params = new URL(call.url, "http://127.0.0.1").searchParams;
        return (
          params.get("from") === "2026-12-21T00:00:00+08:00" &&
          params.get("to") === "2026-12-22T00:00:00+08:00" &&
          params.get("source") === "EVENT" &&
          params.get("state") === "SUCCESS"
        );
      });
      expect(filtered).toBe(true);
    });

    await vi.waitFor(() => {
      expect(
        container.querySelectorAll(".plan-table tbody tr[data-plan-id]"),
      ).toHaveLength(1);
    });
    expect(normalized(container.textContent)).toContain("9001");
    expect(normalized(container.textContent)).not.toContain("9002");
  });

  it("区分无记录与筛选无结果空态，且未 stub fetch 时优雅降级", async () => {
    mockApi({ plans: [], archivedPlans: [] });
    const first = mountView();
    await vi.waitFor(() => {
      expect(first.container.textContent).toContain("暂无调度记录。");
    });

    setSelect(first.container, 'select[name="state"]', "SUCCESS");
    submitForm(first.container, "调度记录筛选");
    await vi.waitFor(() => {
      expect(first.container.textContent).toContain(
        "筛选无结果：当前筛选条件下暂无调度记录。",
      );
    });

    first.app.unmount();
    first.container.remove();
    mounted = null;
    vi.unstubAllGlobals();

    const fresh = mountView();
    await settle();
    await flushMicro();
    expect(fresh.container.textContent).toContain("暂无调度记录。");
  });

  it("展开方案区分受理状态与实际送达量，并展示批次额度与失败历史", async () => {
    const calls = mockApi();
    const { container } = mountView();
    await vi.waitFor(() => {
      expect(
        container.querySelectorAll(".plan-table tbody tr[data-plan-id]"),
      ).toHaveLength(2);
    });

    await expandPlan(container, "9002");
    const detail = container.querySelector('[data-plan-detail="9002"]')!;
    await vi.waitFor(() => {
      expect(detail.querySelector('[data-batch-id="4103"]')).not.toBeNull();
    });

    const metricsText = normalized(
      detail.querySelector('[aria-label="方案受理与送达"]')?.textContent,
    );
    expect(metricsText).toContain("受理状态执行中");
    expect(metricsText).toContain("已认领（受理量，辆）9");
    expect(metricsText).toContain("实际已送达（辆）4");
    expect(metricsText).toContain("在途（辆）3");
    expect(metricsText).toContain("剩余未送达（辆）5");
    expect(
      detail.querySelector('[data-progress-state="EXECUTING"]'),
    ).not.toBeNull();

    const retryBatch = detail.querySelector('[data-batch-id="4101"]')!;
    expect(normalized(retryBatch.textContent)).toContain("重试额度 1/3");
    expect(
      retryBatch.querySelector('[data-batch-state-label="RETRY_WAIT"]'),
    ).not.toBeNull();

    const failedBatch = detail.querySelector('[data-batch-id="4103"]')!;
    expect(normalized(failedBatch.textContent)).toContain("重试额度 3/3");
    expect(failedBatch.textContent).toContain("重试额度已用尽");
    expect(detail.querySelector("[data-frozen-cargo]")?.textContent).toContain(
      "冻结载货待处置",
    );

    const frozenPanel = detail.querySelector('[aria-label="故障冻结载货"]');
    expect(normalized(frozenPanel?.textContent)).toContain("冻结载货 3 辆");

    // 仅 RETRY_WAIT 可重试，其余批次禁用并给出可聚焦原因。
    expect(findButton(retryBatch, "人工重试").disabled).toBe(false);
    const successRetry = findButton(
      detail.querySelector('[data-batch-id="4102"]')!,
      "人工重试",
    );
    expect(successRetry.disabled).toBe(true);
    expect(
      normalized(
        detail.querySelector('[data-batch-id="4102"] .reason')?.textContent,
      ),
    ).toContain("仅等待重试（RETRY_WAIT）");
    expect(findButton(failedBatch, "人工重试").disabled).toBe(true);

    findButton(retryBatch, "展开批次详情").click();
    await vi.waitFor(() => {
      expect(
        normalized(detail.querySelector('[data-batch-id="4101"]')?.textContent),
      ).toContain("数据库连接暂时不可用");
    });
    const failureText = normalized(
      detail.querySelector('[data-batch-id="4101"]')?.textContent,
    );
    expect(failureText).toContain("req-batch-fail-1");
    expect(failureText).toContain("脱敏失败尝试历史");
    expect(
      calls.some(
        (call) => call.method === "GET" && call.url === "/api/v1/batches/4101",
      ),
    ).toBe(true);

    // 未结算方案不请求效果归因。
    expect(
      calls.some((call) => call.url === "/api/v1/plans/9002/effects"),
    ).toBe(false);
  });

  it("人工重试携带 Idempotency-Key 与 CSRF，成功后刷新进度", async () => {
    const calls = mockApi();
    const { container } = mountView();
    await vi.waitFor(() => {
      expect(
        container.querySelectorAll(".plan-table tbody tr[data-plan-id]"),
      ).toHaveLength(2);
    });
    await expandPlan(container, "9002");
    await vi.waitFor(() => {
      expect(
        container.querySelector(
          '[data-plan-detail="9002"] [data-batch-id="4101"]',
        ),
      ).not.toBeNull();
    });

    const batch = container.querySelector(
      '[data-plan-detail="9002"] [data-batch-id="4101"]',
    )!;
    findButton(batch, "人工重试").click();

    await vi.waitFor(() => {
      expect(
        calls.some(
          (call) =>
            call.method === "POST" && call.url === "/api/v1/batches/4101/retry",
        ),
      ).toBe(true);
    });
    const retryCall = calls.find(
      (call) =>
        call.method === "POST" && call.url === "/api/v1/batches/4101/retry",
    )!;
    expect(retryCall.headers.get("X-CSRF-TOKEN")).toBe("csrf-token");
    const key = retryCall.headers.get("Idempotency-Key");
    expect(key).toBeTruthy();

    await vi.waitFor(() => {
      expect(
        container.querySelector('[data-plan-detail="9002"]')?.textContent,
      ).toContain("已受理人工重试（第 2/3 次）");
    });
  });

  it("人工重试超时后复用原 Idempotency-Key 并提示先核实", async () => {
    vi.useFakeTimers();
    const calls = mockApi({
      retryHandler: (_call, attempt) => {
        if (attempt === 1) {
          return new Promise<Response>(() => {
            // 永不返回，触发客户端 5 秒写请求超时。
          });
        }
        return jsonResponse(
          envelope(
            { id: "4101", state: "PROCESSING", retryCount: 2 },
            "req-retry-2",
          ),
          202,
          "req-retry-2",
        );
      },
    });
    const { container } = mountView();
    await flushUntil(
      () =>
        container.querySelectorAll(".plan-table tbody tr[data-plan-id]")
          .length === 2,
    );
    findButton(planRow(container, "9002"), "展开").click();
    await flushUntil(
      () =>
        container.querySelector(
          '[data-plan-detail="9002"] [data-batch-id="4101"]',
        ) !== null,
    );

    const batch = () =>
      container.querySelector(
        '[data-plan-detail="9002"] [data-batch-id="4101"]',
      )!;
    findButton(batch(), "人工重试").click();
    await flushUntil(
      () =>
        calls.filter(
          (call) =>
            call.method === "POST" && call.url === "/api/v1/batches/4101/retry",
        ).length === 1,
    );

    await vi.advanceTimersByTimeAsync(5000);
    await flushUntil(() => {
      const text = normalized(batch().textContent);
      return text.includes("结果待核实") && text.includes("原幂等键已保留");
    });
    expect(normalized(batch().textContent)).toContain("结果待核实");

    const firstKey = calls
      .filter(
        (call) =>
          call.method === "POST" && call.url === "/api/v1/batches/4101/retry",
      )[0]
      .headers.get("Idempotency-Key");
    expect(firstKey).toBeTruthy();

    findButton(batch(), "人工重试").click();
    await flushUntil(
      () =>
        calls.filter(
          (call) =>
            call.method === "POST" && call.url === "/api/v1/batches/4101/retry",
        ).length === 2,
    );
    const retryCalls = calls.filter(
      (call) =>
        call.method === "POST" && call.url === "/api/v1/batches/4101/retry",
    );
    expect(retryCalls[1].headers.get("Idempotency-Key")).toBe(firstKey);
    await flushUntil(() =>
      normalized(batch().textContent).includes("已受理人工重试（第 2/3 次）"),
    );
  });

  it("已结算方案展示 MET-01 效果归因，撤销方案携带原因与补偿选项并追踪进度", async () => {
    const calls = mockApi();
    const { container } = mountView();
    await vi.waitFor(() => {
      expect(
        container.querySelectorAll(".plan-table tbody tr[data-plan-id]"),
      ).toHaveLength(2);
    });
    await expandPlan(container, "9001");

    await vi.waitFor(() => {
      expect(
        container.querySelector(
          '[data-plan-detail="9001"] [data-metric="total-gap"]',
        ),
      ).not.toBeNull();
    });
    const detail = container.querySelector('[data-plan-detail="9001"]')!;
    const effectsText = normalized(
      detail.querySelector('[aria-label="方案效果归因对比"]')?.textContent,
    );
    expect(effectsText).toContain("方案号：9001");
    expect(effectsText).toContain("基线8");
    expect(effectsText).toContain("终态3");
    expect(effectsText).toContain("仅本方案归因0");
    expect(effectsText).toContain("100.0%");
    expect(effectsText).toContain("900 m");
    expect(effectsText).toContain("文园西");
    expect(
      calls.some((call) => call.url === "/api/v1/plans/9001/effects"),
    ).toBe(true);

    setInput(
      detail as HTMLElement,
      'input[name="revokeReason"]',
      "活动结束提前撤销",
    );
    const compensate = detail.querySelector<HTMLInputElement>(
      'input[name="revokeCompensate"]',
    )!;
    compensate.checked = true;
    compensate.dispatchEvent(new Event("change", { bubbles: true }));
    submitForm(detail as HTMLElement, "撤销方案");

    await vi.waitFor(() => {
      expect(
        calls.some(
          (call) =>
            call.method === "POST" && call.url === "/api/v1/plans/9001/revoke",
        ),
      ).toBe(true);
    });
    const revokeCall = calls.find(
      (call) =>
        call.method === "POST" && call.url === "/api/v1/plans/9001/revoke",
    )!;
    expect(revokeCall.headers.get("Idempotency-Key")).toBeTruthy();
    expect(revokeCall.headers.get("X-CSRF-TOKEN")).toBe("csrf-token");
    expect(revokeCall.body).toEqual({
      reasonText: "活动结束提前撤销",
      compensate: true,
    });

    await vi.waitFor(() => {
      expect(detail.textContent).toContain("撤销请求已受理");
      expect(detail.textContent).toContain("撤销补偿进度");
      expect(detail.textContent).toContain("补偿中");
      expect(detail.textContent).toContain("6101");
    });
    expect(
      calls.some(
        (call) =>
          call.method === "GET" && call.url === "/api/v1/reversals/rev-1",
      ),
    ).toBe(true);
  });

  it("历史回放只读禁用人工重试与撤销操作", async () => {
    const calls = mockApi();
    const { container } = mountView();
    await vi.waitFor(() => {
      expect(
        container.querySelectorAll(".plan-table tbody tr[data-plan-id]"),
      ).toHaveLength(2);
    });

    setSelect(container, 'select[name="replayRound"]', "101");
    await vi.waitFor(() => {
      expect(
        normalized(container.querySelector(".replay-banner")?.textContent),
      ).toContain("历史回放（只读）");
    });
    await vi.waitFor(() => {
      expect(container.querySelector('[data-plan-id="9101"]')).not.toBeNull();
    });

    await expandPlan(container, "9101");
    await vi.waitFor(() => {
      expect(
        container.querySelector(
          '[data-plan-detail="9101"] [data-batch-id="4201"]',
        ),
      ).not.toBeNull();
    });
    const detail = container.querySelector('[data-plan-detail="9101"]')!;
    const batch = detail.querySelector('[data-batch-id="4201"]')!;
    const retryButton = findButton(batch, "人工重试");
    expect(retryButton.disabled).toBe(true);
    expect(normalized(batch.querySelector(".reason")?.textContent)).toContain(
      "历史回放（只读），禁止人工重试。",
    );

    const revokeButton = findButton(detail as HTMLElement, "撤销方案");
    expect(revokeButton.disabled).toBe(true);
    expect(detail.textContent).toContain("历史回放（只读），禁止撤销方案。");
    expect(
      calls.some(
        (call) =>
          call.method === "POST" &&
          (call.url.includes("/retry") || call.url.includes("/revoke")),
      ),
    ).toBe(false);
  });

  it("退出回放强制刷新活动轮次并丢弃归档轮次的旧响应", async () => {
    let resolveArchived: ((value: Response) => void) | null = null;
    const archivedDeferred = new Promise<Response>((resolve) => {
      resolveArchived = resolve;
    });
    const calls = mockApi({
      plansHandler: (url) => {
        if (url.searchParams.get("roundId") === "101") {
          return archivedDeferred;
        }
        return null;
      },
    });
    const { container } = mountView();
    await vi.waitFor(() => {
      expect(
        container.querySelectorAll(".plan-table tbody tr[data-plan-id]"),
      ).toHaveLength(2);
    });

    setSelect(container, 'select[name="replayRound"]', "101");
    await vi.waitFor(() => {
      expect(
        normalized(container.querySelector(".replay-banner")?.textContent),
      ).toContain("历史回放（只读）");
    });
    expect(calls.some((call) => call.url.includes("roundId=101"))).toBe(true);

    findButton(container, "退出回放").click();
    await vi.waitFor(() => {
      expect(container.querySelector('[data-plan-id="9001"]')).not.toBeNull();
    });
    expect(container.querySelector(".replay-banner")).toBeNull();

    resolveArchived!(
      jsonResponse(
        envelope({
          page: 1,
          size: 50,
          total: 1,
          items: [{ ...archivedPlan, id: "9102" }],
        }),
      ),
    );
    await settle();
    await flushMicro();

    expect(container.querySelector('[data-plan-id="9102"]')).toBeNull();
    expect(container.querySelector('[data-plan-id="9001"]')).not.toBeNull();
    expect(normalized(container.textContent)).not.toContain("9102");
  });

  it("按操作编号核实并查询脱敏审计流水", async () => {
    const calls = mockApi();
    const { container } = mountView();
    await vi.waitFor(() => {
      expect(
        container.querySelectorAll(".plan-table tbody tr[data-plan-id]"),
      ).toHaveLength(2);
    });

    setInput(container, 'input[name="operationRequestId"]', "req-op-1");
    submitForm(container, "操作核实");
    await vi.waitFor(() => {
      expect(
        normalized(
          container.querySelector('[aria-label="操作核实结果"]')?.textContent,
        ),
      ).toContain("BATCH_RETRY");
    });
    const operationText = normalized(
      container.querySelector('[aria-label="操作核实结果"]')?.textContent,
    );
    expect(operationText).toContain("已成功");
    expect(operationText).toContain("SUCCEEDED");
    expect(operationText).toContain("4101");
    expect(operationText).toContain("2026-12-21 08:30:01");

    setInput(container, 'input[name="auditRequestId"]', "req-audit-1");
    setInput(container, 'input[name="auditAction"]', "PLAN_REVOKE");
    setInput(container, 'input[name="auditPlanId"]', "9002");
    setSelect(container, 'select[name="replayRound"]', "100");
    submitForm(container, "审计流水查询");

    await vi.waitFor(() => {
      expect(
        normalized(container.querySelector(".audit-table tbody")?.textContent),
      ).toContain("PLAN_REVOKE");
    });
    const auditText = normalized(
      container.querySelector(".audit-table tbody")?.textContent,
    );
    expect(auditText).toContain("req-audit-1");
    expect(auditText).toContain("已成功");
    expect(auditText).toContain("9002");

    const auditCall = calls.find(
      (call) =>
        call.method === "GET" && call.url.startsWith("/api/v1/audit-logs?"),
    )!;
    const params = new URL(auditCall.url, "http://127.0.0.1").searchParams;
    expect(params.get("requestId")).toBe("req-audit-1");
    expect(params.get("action")).toBe("PLAN_REVOKE");
    expect(params.get("planId")).toBe("9002");
  });

  it("选中趟次读取原版本历史路线并复用离线地图展示", async () => {
    const calls = mockApi();
    const { container } = mountView();
    await vi.waitFor(() => {
      expect(
        container.querySelectorAll(".plan-table tbody tr[data-plan-id]"),
      ).toHaveLength(2);
    });
    await expandPlan(container, "9001");
    await vi.waitFor(() => {
      expect(
        container.querySelector(
          '[data-plan-detail="9001"] [data-trip-id="7001"]',
        ),
      ).not.toBeNull();
    });

    const trip = container.querySelector(
      '[data-plan-detail="9001"] [data-trip-id="7001"]',
    )!;
    findButton(trip, "查看路线").click();

    await vi.waitFor(() => {
      const routeLayer = container.querySelector('[data-testid="route-layer"]');
      expect(routeLayer).not.toBeNull();
      expect(
        routeLayer?.querySelectorAll("[data-route-leg]").length,
      ).toBeGreaterThan(0);
    });
    expect(
      calls.some(
        (call) =>
          call.method === "GET" && call.url === "/api/v1/trips/7001/route",
      ),
    ).toBe(true);
    expect(container.textContent).toContain("去重总里程");
    expect(container.querySelector("[data-stop-badge]")?.textContent).toContain(
      "1",
    );
  });
});
