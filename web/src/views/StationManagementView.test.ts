import { afterEach, describe, expect, it, vi } from "vitest";
import { createApp, type App } from "vue";
import StationManagementView from "./StationManagementView.vue";
import type {
  InventorySnapshot,
  StationDetail,
  StationPolicy,
  StationRides,
} from "../api/types";

interface FetchCall {
  url: string;
  method: string;
  headers: Headers;
  body: unknown;
}

interface PatchScenario {
  (call: FetchCall): Response | null;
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

const stationWest: StationDetail = {
  id: "1",
  code: "S01",
  name: "西苑站",
  area: "WEST",
  nodeCode: "N01",
  capacity: 20,
  version: 3,
};

const stationEast: StationDetail = {
  id: "2",
  code: "S02",
  name: "东苑站",
  area: "EAST",
  nodeCode: "N02",
  capacity: 15,
  version: 5,
};

const policyWest: StationPolicy = {
  stationId: "1",
  baseTarget: 10,
  urgentPct: 20,
  triggerPct: 30,
  clearPct: 80,
  cooldownMinutes: 15,
  version: 4,
};

const policyEast: StationPolicy = {
  stationId: "2",
  baseTarget: 8,
  urgentPct: 25,
  triggerPct: 35,
  clearPct: 85,
  cooldownMinutes: 10,
  version: 6,
};

const inventorySnapshot: InventorySnapshot = {
  roundId: "9",
  simAt: "2026-12-21T08:30:00+08:00",
  atStation: 16,
  inTransit: 4,
  total: 20,
  items: [
    {
      stationId: "1",
      code: "S01",
      name: "西苑站",
      area: "WEST",
      capacity: 20,
      onHand: 7,
      reservedOut: 2,
      reservedIn: 1,
      target: 10,
      targetSource: "BASE",
      gap: 4,
      alertOpen: false,
      alertCycle: 0,
      simAt: "2026-12-21T08:30:00+08:00",
    },
    {
      stationId: "2",
      code: "S02",
      name: "东苑站",
      area: "EAST",
      capacity: 15,
      onHand: 9,
      reservedOut: 1,
      reservedIn: 0,
      target: 8,
      targetSource: "BASE",
      gap: 0,
      alertOpen: false,
      alertCycle: 0,
      simAt: "2026-12-21T08:30:00+08:00",
    },
  ],
};

const ridesWest: StationRides = {
  roundId: "9",
  stationId: "1",
  items: [
    { simAt: "2026-12-21T08:05:00+08:00", out: 2, in: 1 },
    { simAt: "2026-12-21T08:00:00+08:00", out: 1, in: 0 },
  ],
};

const ridesEast: StationRides = {
  roundId: "9",
  stationId: "2",
  items: [],
};

function mountView() {
  const container = document.createElement("div");
  const app = createApp(StationManagementView);
  app.mount(container);
  return { container, app };
}

interface MockOptions {
  onStationPatch?: PatchScenario;
  onPolicyPatch?: PatchScenario;
}

function mockApi(options: MockOptions = {}): FetchCall[] {
  const calls: FetchCall[] = [];
  const stations = [stationWest, stationEast];
  const policies: Record<string, StationPolicy> = {
    "1": policyWest,
    "2": policyEast,
  };
  const rides: Record<string, StationRides> = {
    "1": ridesWest,
    "2": ridesEast,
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

      if (method === "GET" && path === "/api/v1/stations") {
        const keyword = parsed.searchParams.get("keyword");
        const area = parsed.searchParams.get("area");
        const items = stations.filter((station) => {
          const matchKeyword =
            !keyword ||
            station.name.includes(keyword) ||
            station.code.includes(keyword);
          const matchArea = !area || station.area === area;
          return matchKeyword && matchArea;
        });
        return jsonResponse(
          envelope({ page: 1, size: 100, total: items.length, items }),
        );
      }

      if (method === "GET" && path === "/api/v1/inventory") {
        return jsonResponse(envelope(inventorySnapshot));
      }

      const policyMatch = /^\/api\/v1\/stations\/(\d+)\/policy$/.exec(path);
      if (method === "GET" && policyMatch) {
        const policy = policies[policyMatch[1]];
        return policy
          ? jsonResponse(envelope(policy))
          : jsonResponse(
              {
                code: 1004,
                message: "站点不存在",
                requestId: "req-404",
                data: null,
              },
              404,
              "req-404",
            );
      }

      const ridesMatch = /^\/api\/v1\/stations\/(\d+)\/rides$/.exec(path);
      if (method === "GET" && ridesMatch) {
        const data = rides[ridesMatch[1]];
        return data
          ? jsonResponse(envelope(data))
          : jsonResponse(
              {
                code: 1004,
                message: "站点不存在",
                requestId: "req-404",
                data: null,
              },
              404,
              "req-404",
            );
      }

      if (method === "PATCH" && policyMatch) {
        return (
          options.onPolicyPatch?.(call) ??
          jsonResponse(
            envelope({
              ...policies[policyMatch[1]],
              ...(body as Partial<StationPolicy>),
              version: policies[policyMatch[1]].version + 1,
            }),
          )
        );
      }

      const stationMatch = /^\/api\/v1\/stations\/(\d+)$/.exec(path);
      if (method === "PATCH" && stationMatch) {
        return (
          options.onStationPatch?.(call) ??
          jsonResponse(
            envelope({
              ...stations.find((item) => item.id === stationMatch[1]),
              ...(body as Partial<StationDetail>),
              version: 4,
            }),
          )
        );
      }

      return jsonResponse(
        {
          code: 1004,
          message: "未匹配的测试请求",
          requestId: "req-x",
          data: null,
        },
        404,
        "req-x",
      );
    }),
  );
  return calls;
}

async function settle() {
  for (let index = 0; index < 10; index += 1) {
    await new Promise((resolve) => setTimeout(resolve, 0));
  }
}

async function mountLoaded(options: MockOptions = {}) {
  const calls = mockApi(options);
  const mounted = mountView();
  await vi.waitFor(() => {
    expect(mounted.container.querySelector(".station-table")).not.toBeNull();
  });
  await vi.waitFor(() => {
    expect(
      mounted.container.querySelectorAll(".rides-chart tbody tr"),
    ).toHaveLength(2);
  });
  await vi.waitFor(() => {
    const text = mounted.container.textContent ?? "";
    expect(text).toContain("20% /");
  });
  await settle();
  return { ...mounted, calls };
}

function setInput(container: HTMLElement, selector: string, value: string) {
  const input = container.querySelector<HTMLInputElement>(selector);
  if (!input) {
    throw new Error(`未找到输入框：${selector}`);
  }
  input.value = value;
  input.dispatchEvent(new Event("input", { bubbles: true }));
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

let mounted: { container: HTMLElement; app: App } | null = null;

afterEach(() => {
  mounted?.app.unmount();
  mounted = null;
  vi.unstubAllGlobals();
  vi.useRealTimers();
});

describe("站点管理主视图", () => {
  it("加载站点列表、只读库存、策略阈值、当天借还曲线与占位区块", async () => {
    const loaded = await mountLoaded();
    mounted = loaded;
    const { container, calls } = loaded;

    const rows = Array.from(
      container.querySelectorAll(".station-table tbody tr"),
    );
    expect(rows).toHaveLength(2);
    const westText = rows[0]?.textContent?.replace(/\s+/g, " ") ?? "";
    expect(westText).toContain("S01");
    expect(westText).toContain("西苑站");
    expect(westText).toContain("西苑");
    expect(westText).toContain("20");
    expect(westText).toContain("7");
    expect(westText).toContain("2");
    expect(westText).toContain("1");
    expect(westText).toContain("10");
    expect(westText).toContain("20% / 30% / 80%");

    const eastText = rows[1]?.textContent?.replace(/\s+/g, " ") ?? "";
    expect(eastText).toContain("S02");
    expect(eastText).toContain("东苑站");
    expect(eastText).toContain("15");
    expect(eastText).toContain("9");
    expect(eastText).toContain("8");
    expect(eastText).toContain("25% / 35% / 85%");

    // 库存严格只读：列表与只读快照区域都没有可提交库存的输入控件。
    expect(
      container.querySelectorAll(
        ".station-table input, .station-table select, .station-table textarea",
      ),
    ).toHaveLength(0);
    expect(container.querySelector('input[name="onHand"]')).toBeNull();
    expect(
      container.querySelectorAll(
        ".inventory-readonly input, .inventory-readonly textarea",
      ),
    ).toHaveLength(0);
    expect(container.textContent).toContain("库存与预留仅只读展示");

    // 借还曲线使用当天范围并限定轮次。
    const ridesCall = calls.find(
      (call) => call.method === "GET" && call.url.includes("/stations/1/rides"),
    );
    expect(ridesCall).toBeDefined();
    const ridesUrl = new URL(ridesCall!.url, "http://127.0.0.1");
    expect(ridesUrl.searchParams.get("roundId")).toBe("9");
    expect(ridesUrl.searchParams.get("simFrom")).toBeTruthy();
    expect(ridesUrl.searchParams.get("simTo")).toBeTruthy();

    const chartRows = Array.from(
      container.querySelectorAll(".rides-chart tbody tr"),
    );
    expect(chartRows).toHaveLength(2);
    expect(chartRows[0]?.querySelectorAll("td")[1]?.textContent?.trim()).toBe(
      "1",
    );
    expect(chartRows[1]?.querySelectorAll("td")[1]?.textContent?.trim()).toBe(
      "2",
    );

    expect(container.textContent).toContain("作息事件与调度车队");
  });

  it("按关键字与苑区筛选站点并透传查询参数", async () => {
    const loaded = await mountLoaded();
    mounted = loaded;
    const { container, calls } = loaded;

    const select = container.querySelector<HTMLSelectElement>(
      'select[name="area"]',
    );
    expect(select).not.toBeNull();
    select!.value = "WEST";
    select!.dispatchEvent(new Event("change", { bubbles: true }));

    await vi.waitFor(() => {
      const matched = calls.some((call) => {
        if (
          call.method !== "GET" ||
          !call.url.startsWith("/api/v1/stations?")
        ) {
          return false;
        }
        const params = new URL(call.url, "http://127.0.0.1").searchParams;
        return params.get("area") === "WEST";
      });
      expect(matched).toBe(true);
    });

    await vi.waitFor(() => {
      expect(
        container.querySelectorAll(".station-table tbody tr"),
      ).toHaveLength(1);
    });

    setInput(container, 'input[name="keyword"]', "西");
    submitForm(container, "站点筛选");

    await vi.waitFor(() => {
      const matched = calls.some((call) => {
        if (
          call.method !== "GET" ||
          !call.url.startsWith("/api/v1/stations?")
        ) {
          return false;
        }
        const params = new URL(call.url, "http://127.0.0.1").searchParams;
        return params.get("keyword") === "西" && params.get("area") === "WEST";
      });
      expect(matched).toBe(true);
    });
    await settle();
    const rows = container.querySelectorAll(".station-table tbody tr");
    expect(rows).toHaveLength(1);
    expect(rows[0]?.textContent).toContain("西苑站");
  });

  it("编辑站名与容量时携带 If-Match 且不提交库存字段", async () => {
    const loaded = await mountLoaded();
    mounted = loaded;
    const { container, calls } = loaded;

    setInput(container, 'input[name="name"]', "西苑主站");
    setInput(container, 'input[name="capacity"]', "24");
    submitForm(container, "编辑站点信息");

    await vi.waitFor(() => {
      const patchCall = calls.find(
        (call) => call.method === "PATCH" && call.url === "/api/v1/stations/1",
      );
      expect(patchCall).toBeDefined();
    });
    const patchCall = calls.find(
      (call) => call.method === "PATCH" && call.url === "/api/v1/stations/1",
    )!;
    expect(patchCall.headers.get("If-Match")).toBe('"3"');
    expect(patchCall.headers.get("X-CSRF-TOKEN")).toBe("csrf-token");
    expect(patchCall.body).toEqual({ name: "西苑主站", capacity: 24 });
    expect(patchCall.body).not.toHaveProperty("onHand");

    await vi.waitFor(() => {
      expect(container.textContent).toContain("已保存站点");
    });
    expect(container.textContent).toContain("西苑主站");
  });

  it("编辑策略时携带策略版本 If-Match", async () => {
    const loaded = await mountLoaded();
    mounted = loaded;
    const { container, calls } = loaded;

    setInput(container, 'input[name="baseTarget"]', "12");
    setInput(container, 'input[name="urgentPct"]', "25");
    setInput(container, 'input[name="triggerPct"]', "35");
    setInput(container, 'input[name="clearPct"]', "85");
    setInput(container, 'input[name="cooldownMinutes"]', "20");
    submitForm(container, "编辑站点策略");

    await vi.waitFor(() => {
      const patchCall = calls.find(
        (call) =>
          call.method === "PATCH" && call.url === "/api/v1/stations/1/policy",
      );
      expect(patchCall).toBeDefined();
    });
    const patchCall = calls.find(
      (call) =>
        call.method === "PATCH" && call.url === "/api/v1/stations/1/policy",
    )!;
    expect(patchCall.headers.get("If-Match")).toBe('"4"');
    expect(patchCall.headers.get("X-CSRF-TOKEN")).toBe("csrf-token");
    expect(patchCall.body).toEqual({
      baseTarget: 12,
      urgentPct: 25,
      triggerPct: 35,
      clearPct: 85,
      cooldownMinutes: 20,
    });

    await vi.waitFor(() => {
      expect(container.textContent).toContain("已保存站点目标与阈值策略");
    });
  });

  it("本地拒绝非法容量并提示字段错误，不发送写请求", async () => {
    const loaded = await mountLoaded();
    mounted = loaded;
    const { container, calls } = loaded;

    setInput(container, 'input[name="capacity"]', "0");
    submitForm(container, "编辑站点信息");
    await settle();

    expect(container.textContent).toContain("容量必须为不小于 1 的整数");
    const patchCalls = calls.filter((call) => call.method === "PATCH");
    expect(patchCalls).toHaveLength(0);
  });

  it("展示后端 400/1001 容量错误原因与 requestId", async () => {
    const loaded = await mountLoaded({
      onStationPatch: () =>
        jsonResponse(
          {
            code: 1001,
            message: "容量低于当前库存",
            requestId: "req-400",
            data: { fields: { capacity: "容量不得小于现有车辆数" } },
          },
          400,
          "req-400",
        ),
    });
    mounted = loaded;
    const { container, calls } = loaded;

    setInput(container, 'input[name="capacity"]', "1");
    submitForm(container, "编辑站点信息");
    await vi.waitFor(() => {
      expect(calls.some((call) => call.method === "PATCH")).toBe(true);
    });
    await vi.waitFor(() => {
      const alert = container.querySelector(
        'form[aria-label="编辑站点信息"] [role="alert"]',
      );
      expect(alert?.textContent).toContain("容量低于当前库存");
      expect(alert?.textContent).toContain("req-400");
    });
  });

  it("展示后端 409/2001 版本冲突原因与 requestId", async () => {
    const loaded = await mountLoaded({
      onPolicyPatch: () =>
        jsonResponse(
          {
            code: 2001,
            message: "策略版本已更新，请刷新后重试",
            requestId: "req-409",
            data: null,
          },
          409,
          "req-409",
        ),
    });
    mounted = loaded;
    const { container, calls } = loaded;

    setInput(container, 'input[name="baseTarget"]', "11");
    submitForm(container, "编辑站点策略");
    await vi.waitFor(() => {
      expect(calls.some((call) => call.method === "PATCH")).toBe(true);
    });
    await vi.waitFor(() => {
      const alert = container.querySelector(
        'form[aria-label="编辑站点策略"] [role="alert"]',
      );
      expect(alert?.textContent).toContain("策略版本已更新，请刷新后重试");
      expect(alert?.textContent).toContain("req-409");
    });
  });

  it("筛选无结果时保留明确空态，且未 stub fetch 时不产生未捕获异常", async () => {
    const loaded = await mountLoaded();
    mounted = loaded;
    const { container } = loaded;

    setInput(container, 'input[name="keyword"]', "不存在的站点");
    submitForm(container, "站点筛选");
    await vi.waitFor(() => {
      expect(container.textContent).toContain("暂无站点。");
    });

    mounted.app.unmount();
    mounted = null;
    vi.unstubAllGlobals();

    const freshContainer = document.createElement("div");
    const freshApp = createApp(StationManagementView);
    freshApp.mount(freshContainer);
    mounted = { container: freshContainer, app: freshApp };
    await settle();
    expect(freshContainer.textContent).toContain("暂无站点。");
  });
});
