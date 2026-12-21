import { afterEach, describe, expect, it, vi } from "vitest";
import { createApp, nextTick, type App } from "vue";
import DispatchDashboardView from "./DispatchDashboardView.vue";
import type {
  CampusMap,
  DashboardSnapshot,
  StationInventoryItem,
  TaskItem,
  TripRoute,
  TruckItem,
} from "../api/types";

interface FetchCall {
  path: string;
  method: string;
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

const SIM_AT = "2026-12-21T08:30:00+08:00";

const stations: StationInventoryItem[] = [
  {
    stationId: "1",
    code: "S01",
    name: "文园站",
    area: "WEST",
    capacity: 40,
    onHand: 10,
    reservedOut: 1,
    reservedIn: 0,
    target: 20,
    targetSource: "BASE",
    gap: 11,
    availableSurplus: 0,
    alertOpen: true,
    alertCycle: 2,
    cooldownUntil: null,
    simAt: SIM_AT,
  },
  {
    stationId: "2",
    code: "S02",
    name: "东苑站",
    area: "EAST",
    capacity: 30,
    onHand: 18,
    reservedOut: 0,
    reservedIn: 0,
    target: 16,
    targetSource: "BASE",
    gap: 0,
    availableSurplus: 2,
    alertOpen: false,
    alertCycle: 0,
    cooldownUntil: null,
    simAt: SIM_AT,
  },
];

const truck: TruckItem = {
  id: "t1",
  roundId: "9",
  code: "C01",
  area: "WEST",
  capacity: 20,
  enabled: true,
  state: "IN_TRANSIT",
  nodeCode: "N01",
  cargo: 5,
  availableAt: "2026-12-21T08:00:00+08:00",
  activeTripId: "trip-7",
  version: 1,
};

const task: TaskItem = {
  id: "101",
  roundId: "9",
  source: "EVENT",
  taskType: "PRE_DISPATCH",
  eventId: "ev-1",
  eventInstanceId: "ev-inst-1",
  demandRound: 1,
  reason: "EVENT_WINDOW",
  stationId: "1",
  pickupId: "D01",
  priority: 1,
  urgency: "NORMAL",
  deadline: "2026-12-21T08:30:00+08:00",
  simAt: SIM_AT,
  createdAt: SIM_AT,
  state: "EXECUTING",
  quantity: 5,
  claimedPending: 5,
  delivered: 0,
  claimable: 0,
  truckId: "t1",
  cancelRequested: false,
  resultCode: 0,
};

const dashboard: DashboardSnapshot = {
  roundId: "9",
  activeRound: true,
  scenarioVersion: "nuist-pukou-v1",
  clock: "RUNNING",
  mode: "AUTO",
  modeEpoch: 1,
  simAt: SIM_AT,
  speed: 60,
  configVersion: 3,
  transportVersion: "tv-1",
  atStation: 700,
  inTransit: 20,
  total: 720,
  totalGap: 15,
  shortageStations: 2,
  transportSummary: {
    activeTrips: 2,
    blockedTrips: 0,
    inTransitBikes: 20,
    blockedBikes: 0,
    activeReservations: 2,
  },
  stations,
  trucks: [truck],
  activeTasks: [task],
};

const campusMap: CampusMap = {
  roundId: "9",
  scenarioVersion: "nuist-pukou-v1",
  widthM: 2440,
  heightM: 760,
  areas: [
    { code: "WEST", name: "西苑", xMin: 0, xMax: 1220, yMin: 0, yMax: 760 },
    { code: "EAST", name: "东苑", xMin: 1220, xMax: 2440, yMin: 0, yMax: 760 },
  ],
  nodes: [
    {
      id: "N01",
      type: "STATION",
      x: 200,
      y: 300,
      area: "WEST",
      name: "文园站",
    },
    {
      id: "N02",
      type: "STATION",
      x: 1800,
      y: 300,
      area: "EAST",
      name: "东苑站",
    },
    { id: "J01", type: "JUNCTION", x: 1000, y: 300 },
    { id: "D01", type: "DEPOT", x: 120, y: 120 },
  ],
  edges: [
    { from: "N01", to: "J01", lengthM: 800, roadType: "MAIN" },
    { from: "J01", to: "N02", lengthM: 800, roadType: "MAIN" },
  ],
  stations: [
    {
      stationId: "1",
      code: "S01",
      name: "文园站",
      area: "WEST",
      nodeId: "N01",
      buildingId: "B01",
    },
    {
      stationId: "2",
      code: "S02",
      name: "东苑站",
      area: "EAST",
      nodeId: "N02",
      buildingId: "B02",
    },
  ],
  buildings: [],
};

const route: TripRoute = {
  tripId: "trip-7",
  scenarioVersion: "nuist-pukou-v1",
  nodeIds: ["N01", "J01", "N02"],
  edgeLengthsM: [800, 800],
  distanceM: 1600,
  traveledM: 0,
  pickupNodeIndex: 1,
  stops: [
    {
      stopNo: 1,
      stationId: "2",
      stationName: "东苑站",
      nodeId: "N02",
      quantity: 5,
    },
  ],
};

interface ApiState {
  calls: FetchCall[];
  fail: boolean;
}

let mounted: App | null = null;

afterEach(() => {
  mounted?.unmount();
  mounted = null;
  vi.unstubAllGlobals();
  vi.useRealTimers();
});

function mountView() {
  const container = document.createElement("div");
  document.body.appendChild(container);
  const app = createApp(DispatchDashboardView);
  app.mount(container);
  mounted = app;
  return { container, app };
}

function normalizedText(container: HTMLElement): string {
  return (container.textContent ?? "").replace(/\s+/g, " ");
}

async function flush(): Promise<void> {
  await nextTick();
  await new Promise((resolve) => setTimeout(resolve, 0));
  await nextTick();
}

function stubApi(): ApiState {
  const state: ApiState = { calls: [], fail: false };
  vi.stubGlobal(
    "fetch",
    vi.fn(async (input: RequestInfo | URL, init?: RequestInit) => {
      const parsed = new URL(String(input), "http://127.0.0.1");
      const method = init?.method ?? "GET";
      state.calls.push({ path: parsed.pathname, method });

      if (method === "GET" && parsed.pathname === "/api/v1/auth/csrf") {
        return jsonResponse(
          envelope({ header: "X-CSRF-TOKEN", token: "csrf-token" }),
        );
      }
      if (
        method === "GET" &&
        (parsed.pathname === "/api/v1/dashboard" ||
          parsed.pathname === "/api/v1/map")
      ) {
        if (state.fail) {
          return jsonResponse(
            {
              code: 5001,
              message: "服务暂不可用",
              requestId: "req-refresh",
              data: null,
            },
            503,
            "req-refresh",
          );
        }
        return jsonResponse(
          envelope(
            parsed.pathname === "/api/v1/dashboard" ? dashboard : campusMap,
          ),
        );
      }
      if (
        method === "GET" &&
        parsed.pathname === "/api/v1/trips/trip-7/route"
      ) {
        return jsonResponse(envelope(route));
      }
      return jsonResponse(
        { code: 1004, message: "未找到资源", requestId: "req-404", data: null },
        404,
        "req-404",
      );
    }),
  );
  return state;
}

describe("调度首页主视图", () => {
  it("展示全校 KPI、最近更新时间、地图标题与任务池", async () => {
    const api = stubApi();
    const { container } = mountView();
    await flush();

    const counts = Array.from(container.querySelectorAll(".counts dd")).map(
      (item) => item.textContent?.trim(),
    );
    expect(counts).toEqual(["700", "20", "720", "15"]);
    const text = normalizedText(container);
    expect(text).toContain("最近成功更新");
    expect(container.querySelector("section h2")?.textContent).toBe("校园地图");
    expect(
      container.querySelectorAll('[data-testid="task-item"]'),
    ).toHaveLength(1);
    expect(text).toContain("作息事件");
    expect(text).not.toContain("暂无任务。");

    const reads = api.calls
      .filter((call) => call.method === "GET")
      .map((call) => call.path);
    expect(reads).toContain("/api/v1/dashboard");
    expect(reads).toContain("/api/v1/map");

    expect(
      Array.from(container.querySelectorAll("button")).some((button) =>
        /修改库存|调整库存|确认执行/.test(button.textContent ?? ""),
      ),
    ).toBe(false);
  });

  it("选中任务后按认领车辆的活动趟次加载路线并在地图高亮", async () => {
    const api = stubApi();
    const { container } = mountView();
    await flush();

    const taskItem = container.querySelector<HTMLButtonElement>(
      '[data-task-id="101"]',
    );
    expect(taskItem).not.toBeNull();
    taskItem?.click();
    await flush();

    expect(
      api.calls.some(
        (call) =>
          call.method === "GET" && call.path === "/api/v1/trips/trip-7/route",
      ),
    ).toBe(true);
    expect(
      container.querySelector('[data-testid="route-layer"]'),
    ).not.toBeNull();
    expect(container.querySelector('[data-route-leg="LOADED"]')).not.toBeNull();
    expect(
      container.querySelector('[data-station-id="1"].station--selected'),
    ).not.toBeNull();
    expect(
      container.querySelector('[data-testid="station-drawer"]'),
    ).toBeNull();
  });

  it("点击地图站点打开只读详情侧栏，关闭后保留选中项", async () => {
    stubApi();
    const { container } = mountView();
    await flush();

    const stationNode = container.querySelector('[data-station-id="1"]');
    expect(stationNode).not.toBeNull();
    stationNode?.dispatchEvent(new MouseEvent("click", { bubbles: true }));
    await flush();

    const drawer = container.querySelector('[data-testid="station-drawer"]');
    expect(drawer).not.toBeNull();
    expect(normalizedText(drawer as HTMLElement)).toContain("S01 文园站");
    expect(normalizedText(drawer as HTMLElement)).toContain(
      "现存量（只读，辆）10",
    );

    const closeButton = Array.from(
      (drawer as HTMLElement).querySelectorAll("button"),
    ).find((button) => (button.textContent ?? "").trim() === "关闭");
    expect(closeButton).toBeDefined();
    closeButton?.click();
    await flush();

    expect(
      container.querySelector('[data-testid="station-drawer"]'),
    ).toBeNull();
    expect(
      container.querySelector('[data-station-id="1"] .station-selection-ring'),
    ).not.toBeNull();
  });

  it("仿真 RUNNING 且页面可见时周期静默刷新，失败保留最后成功快照与请求编号", async () => {
    vi.useFakeTimers();
    const api = stubApi();
    const { container } = mountView();

    await nextTick();
    await vi.advanceTimersByTimeAsync(0);
    await nextTick();

    const initialCounts = Array.from(
      container.querySelectorAll(".counts dd"),
    ).map((item) => item.textContent?.trim());
    expect(initialCounts).toEqual(["700", "20", "720", "15"]);

    api.fail = true;
    await vi.advanceTimersByTimeAsync(5_000);
    await nextTick();
    await vi.advanceTimersByTimeAsync(0);
    await nextTick();

    const text = normalizedText(container);
    expect(text).toContain("首页数据刷新失败：服务暂不可用");
    expect(text).toContain("请求编号 req-refresh");
    expect(text).toContain("已保留最近成功数据");
    expect(text).toContain("最近成功更新");

    const retainedCounts = Array.from(
      container.querySelectorAll(".counts dd"),
    ).map((item) => item.textContent?.trim());
    expect(retainedCounts).toEqual(["700", "20", "720", "15"]);
  });

  it("首次加载失败时优雅降级：保留结构、显示读取中与请求编号，不抛未捕获异常", async () => {
    const api = stubApi();
    api.fail = true;
    const { container } = mountView();
    await flush();

    const counts = Array.from(container.querySelectorAll(".counts dd")).map(
      (item) => item.textContent?.trim(),
    );
    expect(counts).toEqual(["读取中", "读取中", "读取中", "读取中"]);
    const text = normalizedText(container);
    expect(text).toContain("首页数据刷新失败：服务暂不可用");
    expect(text).toContain("请求编号 req-refresh");
    expect(text).toContain("暂无任务。");
    expect(text).toContain("校园场景尚未初始化。");
  });
});
