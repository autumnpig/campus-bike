import { afterEach, describe, expect, it, vi } from "vitest";
import { createApp, nextTick, type App } from "vue";
import EventsAndTrucksSection from "./EventsAndTrucksSection.vue";
import type {
  EventDetail,
  EventSummary,
  StationDetail,
  StationPolicy,
  TruckPage,
} from "../api/types";

interface FetchCall {
  url: string;
  method: string;
  headers: Headers;
  body: unknown;
}

interface FetchScenario {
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
  version: 1,
};

const stationEast: StationDetail = {
  id: "2",
  code: "S02",
  name: "东苑站",
  area: "EAST",
  nodeCode: "N02",
  capacity: 15,
  version: 1,
};

const policyWest: StationPolicy = {
  stationId: "1",
  baseTarget: 10,
  urgentPct: 20,
  triggerPct: 30,
  clearPct: 80,
  cooldownMinutes: 15,
  version: 1,
};

const policyEast: StationPolicy = {
  stationId: "2",
  baseTarget: 8,
  urgentPct: 20,
  triggerPct: 30,
  clearPct: 80,
  cooldownMinutes: 15,
  version: 1,
};

const eventOne: EventSummary = {
  id: "1",
  name: "早课加车",
  kind: "CLASS_START",
  localTime: "07:30:00",
  weekdays: [1, 3],
  enabled: true,
  targetCount: 1,
  version: 5,
};

const eventTwo: EventSummary = {
  id: "2",
  name: "午间调度",
  kind: "MEAL",
  localTime: "12:00:00",
  weekdays: [1, 2, 3, 4, 5],
  enabled: false,
  targetCount: 2,
  version: 2,
};

const detailOne: EventDetail = {
  id: "1",
  name: "早课加车",
  kind: "CLASS_START",
  localTime: "07:30:00",
  weekdays: [1, 3],
  enabled: true,
  targets: [
    {
      stationId: "1",
      targetMode: "DELTA",
      targetValue: 5,
      direction: "SUPPLY",
      rationale: "早课到站集中",
    },
  ],
  version: 5,
};

const emptyTrucks: TruckPage = { page: 1, size: 100, total: 0, items: [] };

function mockFetch(scenario: FetchScenario = () => null): FetchCall[] {
  const calls: FetchCall[] = [];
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
        return jsonResponse(
          envelope({
            page: 1,
            size: 100,
            total: 2,
            items: [stationWest, stationEast],
          }),
        );
      }
      const policyMatch = /^\/api\/v1\/stations\/(\d+)\/policy$/.exec(path);
      if (method === "GET" && policyMatch) {
        const policy = policyMatch[1] === "1" ? policyWest : policyEast;
        return jsonResponse(envelope(policy));
      }
      if (method === "GET" && path === "/api/v1/events") {
        const stationId = parsed.searchParams.get("stationId");
        const kind = parsed.searchParams.get("kind");
        const enabled = parsed.searchParams.get("enabled");
        let items = [eventOne, eventTwo];
        if (stationId === "1") {
          items = [eventOne];
        }
        if (kind) {
          items = items.filter((item) => item.kind === kind);
        }
        if (enabled !== null) {
          items = items.filter((item) => String(item.enabled) === enabled);
        }
        return jsonResponse(
          envelope({ page: 1, size: 100, total: items.length, items }),
        );
      }
      if (method === "GET" && path === "/api/v1/events/1") {
        return jsonResponse(envelope(detailOne));
      }
      if (method === "GET" && path === "/api/v1/trucks") {
        return jsonResponse(envelope(emptyTrucks));
      }
      if (method === "PATCH" && path === "/api/v1/events/1") {
        return jsonResponse(
          envelope({ ...detailOne, enabled: false, version: 6 }),
        );
      }
      const response = scenario(call);
      if (response) {
        return response;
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

function flushMicrotasks(): Promise<void> {
  return (async () => {
    for (let index = 0; index < 8; index += 1) {
      await Promise.resolve();
    }
    await nextTick();
    await Promise.resolve();
  })();
}

async function settle(): Promise<void> {
  await flushMicrotasks();
  await new Promise((resolve) => setTimeout(resolve, 0));
  await flushMicrotasks();
}

function normalized(text: string | null | undefined): string {
  return (text ?? "").replace(/\s+/g, " ").trim();
}

function findButton(root: ParentNode, label: string): HTMLButtonElement {
  const button = Array.from(root.querySelectorAll("button")).find((item) =>
    normalized(item.textContent).includes(label),
  );
  if (!(button instanceof HTMLButtonElement)) {
    throw new Error(`未找到按钮：${label}`);
  }
  return button;
}

function findEventRow(container: HTMLElement, name: string): HTMLElement {
  const row = Array.from(
    container.querySelectorAll<HTMLElement>(".event-table tbody tr"),
  ).find((item) => normalized(item.textContent).includes(name));
  if (!row) {
    throw new Error(`未找到事件行：${name}`);
  }
  return row;
}

function setSelect(root: ParentNode, selector: string, value: string) {
  const select = root.querySelector<HTMLSelectElement>(selector);
  if (!select) {
    throw new Error(`未找到下拉框：${selector}`);
  }
  select.value = value;
  select.dispatchEvent(new Event("change", { bubbles: true }));
}

interface Mounted {
  container: HTMLElement;
  app: App;
}

function mountSectionApp(
  container: HTMLElement,
  stationId: string | null,
): App {
  const app = createApp(EventsAndTrucksSection, { stationId });
  app.mount(container);
  return app;
}

function mountSection(stationId: string | null = null): Mounted {
  const container = document.createElement("div");
  document.body.appendChild(container);
  const app = mountSectionApp(container, stationId);
  return { container, app };
}

let mounted: Mounted | null = null;

afterEach(() => {
  mounted?.app.unmount();
  mounted?.container.remove();
  mounted = null;
  document.body.innerHTML = "";
  vi.unstubAllGlobals();
});

describe("作息事件与调度车队区块", () => {
  it("展示作息事件与车队双区块，并按选中站点筛选事件", async () => {
    const calls = mockFetch();
    mounted = mountSection("1");
    await vi.waitFor(() => {
      expect(
        mounted!.container.querySelectorAll(".event-table tbody tr"),
      ).toHaveLength(1);
    });
    const { container } = mounted;

    expect(normalized(container.textContent)).toContain("作息事件与调度车队");
    expect(normalized(container.textContent)).toContain("作息事件配置");
    expect(normalized(container.textContent)).toContain("调度车队");
    expect(normalized(container.textContent)).toContain(
      "当前按选中站点筛选事件",
    );

    const row = findEventRow(container, "早课加车");
    expect(normalized(row.textContent)).toContain("上课");
    expect(normalized(row.textContent)).toContain("07:30:00");
    expect(normalized(row.textContent)).toContain("周一、周三");
    expect(normalized(row.textContent)).toContain("已启用");

    const listCall = calls.find(
      (call) => call.method === "GET" && call.url.startsWith("/api/v1/events?"),
    );
    expect(listCall).toBeDefined();
    const params = new URL(listCall!.url, "http://127.0.0.1").searchParams;
    expect(params.get("stationId")).toBe("1");
    expect(params.get("size")).toBe("100");
  });

  it("按类型与启停筛选事件并透传查询参数", async () => {
    const calls = mockFetch();
    mounted = mountSection(null);
    await vi.waitFor(() => {
      expect(
        mounted!.container.querySelectorAll(".event-table tbody tr"),
      ).toHaveLength(2);
    });
    const { container } = mounted;

    setSelect(container, 'select[name="event-kind-filter"]', "MEAL");
    await vi.waitFor(() => {
      const matched = calls.some((call) => {
        if (call.method !== "GET" || !call.url.startsWith("/api/v1/events?")) {
          return false;
        }
        const params = new URL(call.url, "http://127.0.0.1").searchParams;
        return params.get("kind") === "MEAL";
      });
      expect(matched).toBe(true);
    });
    await vi.waitFor(() => {
      expect(container.querySelectorAll(".event-table tbody tr")).toHaveLength(
        1,
      );
    });
    expect(normalized(container.textContent)).toContain("午间调度");

    setSelect(container, 'select[name="event-enabled-filter"]', "false");
    await vi.waitFor(() => {
      const matched = calls.some((call) => {
        if (call.method !== "GET" || !call.url.startsWith("/api/v1/events?")) {
          return false;
        }
        const params = new URL(call.url, "http://127.0.0.1").searchParams;
        return (
          params.get("kind") === "MEAL" && params.get("enabled") === "false"
        );
      });
      expect(matched).toBe(true);
    });
    await settle();
  });

  it("快捷启停事件携带 If-Match 事件版本并更新状态", async () => {
    const calls = mockFetch();
    mounted = mountSection("1");
    await vi.waitFor(() => {
      expect(
        mounted!.container.querySelectorAll(".event-table tbody tr"),
      ).toHaveLength(1);
    });
    const { container } = mounted;

    const row = findEventRow(container, "早课加车");
    findButton(row, "停用").click();
    await vi.waitFor(() => {
      expect(normalized(container.textContent)).toContain(
        "已停用作息事件「早课加车」",
      );
    });
    const patchCall = calls.find(
      (call) => call.method === "PATCH" && call.url === "/api/v1/events/1",
    );
    expect(patchCall).toBeDefined();
    expect(patchCall!.headers.get("If-Match")).toBe('"5"');
    expect(patchCall!.headers.get("X-CSRF-TOKEN")).toBe("csrf-token");
    expect(patchCall!.body).toEqual({ enabled: false });

    const updatedRow = findEventRow(container, "早课加车");
    expect(normalized(updatedRow.textContent)).toContain("已停用");
    expect(findButton(updatedRow, "启用")).toBeDefined();
  });

  it("点击编辑读取事件详情并打开弹窗", async () => {
    const calls = mockFetch();
    mounted = mountSection("1");
    await vi.waitFor(() => {
      expect(
        mounted!.container.querySelectorAll(".event-table tbody tr"),
      ).toHaveLength(1);
    });
    const { container } = mounted;

    findButton(findEventRow(container, "早课加车"), "编辑").click();
    await vi.waitFor(() => {
      const nameInput =
        document.querySelector<HTMLInputElement>('input[name="name"]');
      expect(nameInput?.value).toBe("早课加车");
    });
    expect(
      calls.some(
        (call) => call.method === "GET" && call.url === "/api/v1/events/1",
      ),
    ).toBe(true);
    expect(document.querySelector('[role="dialog"]')).not.toBeNull();

    const closeButton = document.querySelector<HTMLButtonElement>(
      'button[aria-label="关闭作息事件弹窗"]',
    );
    closeButton?.click();
    await nextTick();
    await vi.waitFor(() => {
      expect(document.querySelector('[role="dialog"]')).toBeNull();
    });
  });

  it("未 stub fetch 时优雅降级，不抛未捕获异常", async () => {
    mounted = mountSection("1");
    await settle();
    vi.unstubAllGlobals();
    mounted.app.unmount();
    mounted.container.remove();

    const container = document.createElement("div");
    document.body.appendChild(container);
    const app = mountSectionApp(container, "1");
    mounted = { container, app };
    await settle();
    expect(normalized(container.textContent)).toContain("作息事件与调度车队");
    expect(container.querySelector(".event-table")).toBeNull();
  });
});
