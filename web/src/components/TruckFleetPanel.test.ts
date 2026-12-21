import { afterEach, describe, expect, it, vi } from "vitest";
import { createApp, nextTick, type App } from "vue";
import TruckFleetPanel from "./TruckFleetPanel.vue";
import type { StationDetail, TruckItem } from "../api/types";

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

function errorResponse(
  status: number,
  code: number,
  message: string,
  requestId: string,
  data: unknown = null,
): Response {
  return jsonResponse({ code, message, requestId, data }, status, requestId);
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

function truck(overrides: Partial<TruckItem> & { id: string }): TruckItem {
  return {
    roundId: "9",
    code: "T01",
    area: "WEST",
    capacity: 20,
    enabled: true,
    state: "IDLE",
    nodeCode: "N01",
    cargo: 0,
    availableAt: "2026-12-21T08:00:00+08:00",
    activeTripId: null,
    version: 2,
    ...overrides,
  };
}

const fleet: TruckItem[] = [
  truck({ id: "1", code: "T01", area: "WEST", capacity: 20, version: 2 }),
  truck({
    id: "2",
    code: "T02",
    area: null,
    capacity: 18,
    state: "IN_TRANSIT",
    cargo: 3,
    nodeCode: "N05",
    version: 5,
  }),
  truck({
    id: "3",
    code: "T03",
    area: "EAST",
    capacity: 10,
    enabled: false,
    version: 3,
  }),
];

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
      if (method === "GET" && parsed.pathname === "/api/v1/auth/csrf") {
        return jsonResponse(
          envelope({ header: "X-CSRF-TOKEN", token: "csrf-token" }),
        );
      }
      if (method === "GET" && parsed.pathname === "/api/v1/trucks") {
        const area = parsed.searchParams.get("area");
        const state = parsed.searchParams.get("state");
        const enabled = parsed.searchParams.get("enabled");
        const items = fleet
          .filter((item) => !area || item.area === area)
          .filter((item) => !state || item.state === state)
          .filter(
            (item) => enabled === null || String(item.enabled) === enabled,
          );
        return jsonResponse(
          envelope({ page: 1, size: 100, total: items.length, items }),
        );
      }
      const response = scenario(call);
      if (response) {
        return response;
      }
      return errorResponse(404, 1004, "未匹配的测试请求", "req-x");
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

function setInput(root: ParentNode, selector: string, value: string) {
  const input = root.querySelector<HTMLInputElement>(selector);
  if (!input) {
    throw new Error(`未找到输入框：${selector}`);
  }
  input.value = value;
  input.dispatchEvent(new Event("input", { bubbles: true }));
}

function setSelect(root: ParentNode, selector: string, value: string) {
  const select = root.querySelector<HTMLSelectElement>(selector);
  if (!select) {
    throw new Error(`未找到下拉框：${selector}`);
  }
  select.value = value;
  select.dispatchEvent(new Event("change", { bubbles: true }));
}

function submitForm(root: ParentNode, ariaLabel: string) {
  const form = root.querySelector<HTMLFormElement>(
    `form[aria-label="${ariaLabel}"]`,
  );
  if (!form) {
    throw new Error(`未找到表单：${ariaLabel}`);
  }
  form.dispatchEvent(new Event("submit", { bubbles: true, cancelable: true }));
}

function findRow(container: HTMLElement, code: string): HTMLElement {
  const row = Array.from(
    container.querySelectorAll<HTMLElement>(".truck-table tbody tr"),
  ).find((item) => normalized(item.textContent).includes(code));
  if (!row) {
    throw new Error(`未找到车队行：${code}`);
  }
  return row;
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

interface Mounted {
  container: HTMLElement;
  app: App;
}

function mountPanel(roundId: string | null = "9"): Mounted {
  const container = document.createElement("div");
  document.body.appendChild(container);
  const app = createApp(TruckFleetPanel, {
    stations: [stationWest],
    roundId,
  });
  app.mount(container);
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

describe("调度车队配置面板", () => {
  it("展示车队列表、全校区域、载货与可用时刻，并保护非空闲载货车辆", async () => {
    mockFetch();
    mounted = mountPanel();
    await vi.waitFor(() => {
      expect(
        mounted!.container.querySelectorAll(".truck-table tbody tr"),
      ).toHaveLength(3);
    });
    const { container } = mounted;

    expect(normalized(container.textContent)).toContain("T01");
    expect(normalized(container.textContent)).toContain("全校");
    expect(normalized(container.textContent)).toContain(
      "2026-12-21T08:00:00+08:00",
    );

    const rowOne = findRow(container, "T01");
    const capacityOne = rowOne.querySelector<HTMLInputElement>(
      'input[name="truck-capacity-1"]',
    );
    expect(capacityOne?.disabled).toBe(false);
    expect(findButton(rowOne, "停用").disabled).toBe(false);

    const rowTwo = findRow(container, "T02");
    const capacityTwo = rowTwo.querySelector<HTMLInputElement>(
      'input[name="truck-capacity-2"]',
    );
    expect(capacityTwo?.disabled).toBe(true);
    const disableTwo = findButton(rowTwo, "停用");
    expect(disableTwo.disabled).toBe(true);
    const lockNote = rowTwo.querySelector<HTMLElement>(".lock-note");
    expect(lockNote).not.toBeNull();
    expect(lockNote!.tabIndex).toBe(0);
    expect(normalized(lockNote!.getAttribute("aria-label"))).toContain(
      "载货 3 辆",
    );
    expect(normalized(lockNote!.textContent)).toContain(
      "仅空闲空载可改容/停用",
    );

    // 已停用的空闲车辆允许重新启用。
    const rowThree = findRow(container, "T03");
    expect(findButton(rowThree, "启用").disabled).toBe(false);
  });

  it("按区域、状态与启停筛选并透传查询参数", async () => {
    const calls = mockFetch();
    mounted = mountPanel();
    await vi.waitFor(() => {
      expect(
        mounted!.container.querySelectorAll(".truck-table tbody tr"),
      ).toHaveLength(3);
    });
    const { container } = mounted;

    setSelect(container, 'select[name="truck-state-filter"]', "IN_TRANSIT");
    await vi.waitFor(() => {
      const matched = calls.some((call) => {
        if (call.method !== "GET" || !call.url.startsWith("/api/v1/trucks?")) {
          return false;
        }
        const params = new URL(call.url, "http://127.0.0.1").searchParams;
        return params.get("state") === "IN_TRANSIT";
      });
      expect(matched).toBe(true);
    });
    await vi.waitFor(() => {
      expect(container.querySelectorAll(".truck-table tbody tr")).toHaveLength(
        1,
      );
    });
    expect(normalized(container.textContent)).toContain("T02");

    setSelect(container, 'select[name="truck-area-filter"]', "EAST");
    await vi.waitFor(() => {
      const matched = calls.some((call) => {
        if (call.method !== "GET" || !call.url.startsWith("/api/v1/trucks?")) {
          return false;
        }
        const params = new URL(call.url, "http://127.0.0.1").searchParams;
        return (
          params.get("state") === "IN_TRANSIT" && params.get("area") === "EAST"
        );
      });
      expect(matched).toBe(true);
    });
    await settle();
  });

  it("新增调度车携带 Idempotency-Key 与完整载荷", async () => {
    let posted: FetchCall | null = null;
    mockFetch((call) => {
      if (call.method === "POST" && call.url === "/api/v1/trucks") {
        posted = call;
        return jsonResponse(
          envelope(
            truck({
              id: "7",
              code: "T07",
              area: "WEST",
              capacity: 12,
              nodeCode: "N09",
              version: 1,
            }),
          ),
          201,
        );
      }
      return null;
    });
    mounted = mountPanel();
    await settle();
    const { container } = mounted;

    setInput(container, 'input[name="truck-code"]', "T07");
    setInput(container, 'input[name="truck-node"]', "N09");
    setInput(container, 'input[name="truck-new-capacity"]', "12");
    setSelect(container, 'select[name="truck-new-area"]', "WEST");
    await nextTick();
    submitForm(container, "新增调度车");

    await vi.waitFor(() => {
      expect(posted).not.toBeNull();
    });
    expect(posted!.headers.get("Idempotency-Key")).toBeTruthy();
    expect(posted!.headers.get("X-CSRF-TOKEN")).toBe("csrf-token");
    expect(posted!.body).toEqual({
      code: "T07",
      nodeCode: "N09",
      area: "WEST",
      capacity: 12,
    });
    await vi.waitFor(() => {
      expect(normalized(container.textContent)).toContain("已新增调度车 T07");
    });
  });

  it("修改容量/区域与启停携带 If-Match 车辆版本", async () => {
    const patches: FetchCall[] = [];
    mockFetch((call) => {
      if (call.method === "PATCH" && call.url === "/api/v1/trucks/1") {
        patches.push(call);
        const base = fleet[0];
        const body = call.body as Partial<TruckItem>;
        return jsonResponse(
          envelope({ ...base, ...body, version: base.version + 1 }),
        );
      }
      return null;
    });
    mounted = mountPanel();
    await vi.waitFor(() => {
      expect(
        mounted!.container.querySelectorAll(".truck-table tbody tr"),
      ).toHaveLength(3);
    });
    const { container } = mounted;

    const rowOne = findRow(container, "T01");
    setInput(rowOne, 'input[name="truck-capacity-1"]', "24");
    setSelect(rowOne, 'select[name="truck-area-1"]', "CENTRAL");
    await nextTick();
    findButton(rowOne, "保存配置").click();

    await vi.waitFor(() => {
      expect(patches).toHaveLength(1);
    });
    expect(patches[0].headers.get("If-Match")).toBe('"2"');
    expect(patches[0].body).toEqual({ capacity: 24, area: "CENTRAL" });

    await vi.waitFor(() => {
      expect(normalized(container.textContent)).toContain("已保存车辆配置");
    });
    const updatedRow = findRow(container, "T01");
    findButton(updatedRow, "停用").click();
    await vi.waitFor(() => {
      expect(patches).toHaveLength(2);
    });
    expect(patches[1].headers.get("If-Match")).toBe('"3"');
    expect(patches[1].body).toEqual({ enabled: false });
    await vi.waitFor(() => {
      expect(normalized(container.textContent)).toContain("已停用车辆");
    });
  });

  it("展示后端车辆状态冲突原因与 requestId", async () => {
    mockFetch((call) => {
      if (call.method === "PATCH" && call.url === "/api/v1/trucks/1") {
        return errorResponse(
          409,
          2003,
          "车辆非空闲或载货中，禁止变更容量",
          "req-truck-409",
        );
      }
      return null;
    });
    mounted = mountPanel();
    await vi.waitFor(() => {
      expect(
        mounted!.container.querySelectorAll(".truck-table tbody tr"),
      ).toHaveLength(3);
    });
    const { container } = mounted;
    const rowOne = findRow(container, "T01");
    setInput(rowOne, 'input[name="truck-capacity-1"]', "22");
    await nextTick();
    findButton(rowOne, "保存配置").click();
    await vi.waitFor(() => {
      const alert = rowOne.querySelector('[role="alert"]');
      expect(normalized(alert?.textContent)).toContain(
        "车辆非空闲或载货中，禁止变更容量",
      );
      expect(normalized(alert?.textContent)).toContain("req-truck-409");
    });
  });
});
