/* eslint-disable vue/one-component-per-file -- 测试中直接创建挂载用根组件。 */
import { afterEach, describe, expect, it, vi } from "vitest";
import { createApp, h, nextTick, ref, type App } from "vue";
import StationDrawer from "./StationDrawer.vue";
import type { ReportResult, StationInventoryItem } from "../api/types";

interface FetchCall {
  path: string;
  method: string;
  headers: Headers;
  body: unknown;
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

const station: StationInventoryItem = {
  stationId: "1",
  code: "S01",
  name: "文园站",
  area: "WEST",
  capacity: 40,
  onHand: 10,
  reservedOut: 3,
  reservedIn: 1,
  target: 20,
  targetSource: "EVENT",
  activeEventId: "ev-1",
  gap: 12,
  availableSurplus: 0,
  alertOpen: true,
  alertCycle: 2,
  cooldownUntil: "2026-12-21T08:40:00+08:00",
  simAt: "2026-12-21T08:30:00+08:00",
};

let mounted: App | null = null;

afterEach(() => {
  mounted?.unmount();
  mounted = null;
  vi.unstubAllGlobals();
  document.body.innerHTML = "";
});

function mountDrawer(props: Record<string, unknown> = {}) {
  const container = document.createElement("div");
  document.body.appendChild(container);
  const app = createApp(StationDrawer, {
    open: true,
    station,
    ...props,
  });
  app.mount(container);
  mounted = app;
  return { container, app };
}

function normalizedText(container: HTMLElement): string {
  return (container.textContent ?? "").replace(/\s+/g, " ");
}

function buttonByText(container: HTMLElement, text: string): HTMLButtonElement {
  const button = Array.from(container.querySelectorAll("button")).find((item) =>
    (item.textContent ?? "").trim().includes(text),
  );
  if (!button) {
    throw new Error(`未找到按钮：${text}`);
  }
  return button;
}

async function flush(): Promise<void> {
  await nextTick();
  await new Promise((resolve) => setTimeout(resolve, 0));
  await nextTick();
}

function stubApi(options: { reportResult?: ReportResult } = {}): FetchCall[] {
  const calls: FetchCall[] = [];
  const reportResult: ReportResult = options.reportResult ?? {
    taskId: "105",
    disposition: "CREATED_TASK",
    resultCode: 0,
    detail: "已创建单站补车任务",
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
      const parsed = new URL(url, "http://127.0.0.1");
      calls.push({ path: parsed.pathname, method, headers, body });

      if (method === "GET" && parsed.pathname === "/api/v1/auth/csrf") {
        return jsonResponse(
          envelope({ header: "X-CSRF-TOKEN", token: "csrf-token" }),
        );
      }
      if (method === "POST" && parsed.pathname === "/api/v1/reports") {
        return jsonResponse(envelope(reportResult));
      }
      if (method === "POST" && parsed.pathname === "/api/v1/tasks") {
        return jsonResponse(
          envelope({
            id: "106",
            roundId: "9",
            source: "MANUAL",
            taskType: "REPLENISH",
            eventId: null,
            eventInstanceId: null,
            demandRound: 1,
            reason: "MANUAL_TASK",
            stationId: "1",
            pickupId: null,
            priority: 3,
            urgency: "NORMAL",
            deadline: null,
            simAt: "2026-12-21T08:30:00+08:00",
            createdAt: "2026-12-21T08:30:00+08:00",
            state: "WAITING",
            quantity: 12,
            claimedPending: 0,
            delivered: 0,
            claimable: 12,
            truckId: null,
            cancelRequested: false,
            resultCode: 0,
          }),
          201,
        );
      }
      return jsonResponse(
        { code: 1004, message: "未找到资源", requestId: "req-404", data: null },
        404,
        "req-404",
      );
    }),
  );
  return calls;
}

describe("站点详情侧栏", () => {
  it("展示站点只读事实、有效目标来源、告警与冷却状态", () => {
    const { container } = mountDrawer();
    const text = normalizedText(container);

    expect(text).toContain("S01 文园站");
    expect(text).toContain("西苑");
    expect(text).toContain("容量（辆）40");
    expect(text).toContain("现存量（只读，辆）10");
    expect(text).toContain("取车预留（辆）3");
    expect(text).toContain("送车预留（辆）1");
    expect(text).toContain("有效目标（辆）20（事件目标）");
    expect(text).toContain("净缺口（辆）12");
    expect(text).toContain("可供余量（辆）0");
    expect(text).toContain("告警中（第 2 轮）");
    expect(text).toContain("冷却至 12-21 08:40:00");
    expect(text).toContain("此处只读");
    expect(
      Array.from(container.querySelectorAll("button")).some((button) =>
        /修改库存|调整库存|确认执行/.test(button.textContent ?? ""),
      ),
    ).toBe(false);
  });

  it("关闭后焦点返回打开前的入口元素，且选中项由调用方保留", async () => {
    const trigger = document.createElement("button");
    trigger.textContent = "站点 S01";
    document.body.appendChild(trigger);
    trigger.focus();

    const open = ref(true);
    const container = document.createElement("div");
    document.body.appendChild(container);
    const app = createApp({
      setup() {
        return () =>
          h(StationDrawer, {
            open: open.value,
            station,
            returnFocusTo: trigger,
            onClose: () => {
              open.value = false;
            },
          });
      },
    });
    app.mount(container);
    mounted = app;

    await flush();
    expect(document.activeElement?.getAttribute("aria-label")).toBe(
      "关闭站点详情",
    );

    buttonByText(container, "关闭").click();
    await flush();

    expect(open.value).toBe(false);
    expect(
      container.querySelector('[data-testid="station-drawer"]'),
    ).toBeNull();
    expect(document.activeElement).toBe(trigger);
  });

  it("按 Escape 关闭侧栏并发出 close", async () => {
    const onClose = vi.fn();
    const { container } = mountDrawer({ onClose });

    const drawer = container.querySelector('[data-testid="station-drawer"]');
    expect(drawer).not.toBeNull();
    drawer?.dispatchEvent(
      new KeyboardEvent("keydown", { key: "Escape", bubbles: true }),
    );
    await flush();

    expect(onClose).toHaveBeenCalledTimes(1);
  });

  it("快捷上报本站缺口与积压只提交上报，不修改库存", async () => {
    const onChanged = vi.fn();
    const calls = stubApi({
      reportResult: {
        taskId: "105",
        disposition: "SUPPRESSED",
        resultCode: 0,
        detail: "已有活动事件覆盖，不重复建单",
      },
    });
    const { container } = mountDrawer({ onChanged });

    buttonByText(container, "上报本站缺口").click();
    await flush();

    const shortageCall = calls.find(
      (call) => call.method === "POST" && call.path === "/api/v1/reports",
    );
    expect(shortageCall?.body).toEqual({
      stationId: "1",
      reason: "SHORTAGE_REPORT",
      note: null,
    });
    expect(normalizedText(container)).toContain("已抑制，不生成任务");
    expect(normalizedText(container)).toContain("结果码 0");

    buttonByText(container, "上报本站积压").click();
    await flush();

    const reportCalls = calls.filter(
      (call) => call.method === "POST" && call.path === "/api/v1/reports",
    );
    expect(reportCalls).toHaveLength(2);
    expect(reportCalls[1].body).toEqual({
      stationId: "1",
      reason: "SURPLUS_REPORT",
      note: null,
    });
    expect(onChanged).toHaveBeenCalledTimes(2);
  });

  it("主动发起本站补车携带 Idempotency-Key 并展示任务号", async () => {
    const onChanged = vi.fn();
    const calls = stubApi({});
    const { container } = mountDrawer({ onChanged });

    buttonByText(container, "主动发起本站补车").click();
    await flush();

    const createCall = calls.find(
      (call) => call.method === "POST" && call.path === "/api/v1/tasks",
    );
    expect(createCall?.headers.get("Idempotency-Key")).toBeTruthy();
    expect(createCall?.body).toEqual({ stationId: "1", note: null });
    expect(normalizedText(container)).toContain(
      "已发起本站补车：任务 106，需求 12 辆。",
    );
    expect(onChanged).toHaveBeenCalledTimes(1);
  });

  it("展示 ETA 缺口拆分并在存在迟到溢出风险时醒目提示", () => {
    const { container } = mountDrawer({
      station: {
        ...station,
        emptySlots: 30,
        reservedIn: 6,
        onTimeReservedIn: 4,
        lateReservedIn: 2,
        remainingGap: 8,
        postDeadlineOverflowRisk: true,
      },
    });
    const text = normalizedText(container);
    expect(text).toContain("当前可借10 辆");
    expect(text).toContain("剩余空位30 位");
    expect(text).toContain("预计按时送达4 辆");
    expect(text).toContain("预计迟到2 辆");
    expect(text).toContain("截止前剩余缺口8 辆");
    expect(
      container.querySelector('[data-testid="overflow-risk-alert"]')
        ?.textContent,
    ).toContain("存在迟到溢出风险");
  });

  it("突发缺车上报与重复提交同一事件复用相同 Idempotency-Key 与 eventKey", async () => {
    let count = 0;
    const calls: FetchCall[] = [];
    vi.stubGlobal(
      "fetch",
      vi.fn(async (input: RequestInfo | URL, init?: RequestInit) => {
        const parsed = new URL(String(input), "http://127.0.0.1");
        const method = init?.method ?? "GET";
        const headers = new Headers(init?.headers);
        const body =
          typeof init?.body === "string" ? JSON.parse(init.body) : undefined;
        calls.push({ path: parsed.pathname, method, headers, body });

        if (method === "GET" && parsed.pathname === "/api/v1/auth/csrf") {
          return jsonResponse(
            envelope({ header: "X-CSRF-TOKEN", token: "csrf-token" }),
          );
        }
        if (method === "POST" && parsed.pathname === "/api/v1/reports") {
          count += 1;
          return jsonResponse(
            envelope({
              taskId: "105",
              disposition: count === 1 ? "CREATED_TASK" : "MERGED_TASK",
              resultCode: 0,
              deduplicated: count > 1,
              detail: count === 1 ? "已生成缺口需求" : "重复事件已忽略",
            }),
          );
        }
        return jsonResponse(envelope({}));
      }),
    );

    const { container } = mountDrawer();
    const extraInput = container.querySelector<HTMLInputElement>(
      '[data-testid="burst-extra-demand-input"]',
    )!;
    const keyInput = container.querySelector<HTMLInputElement>(
      '[data-testid="burst-event-key-input"]',
    )!;
    extraInput.value = "10";
    extraInput.dispatchEvent(new Event("input"));
    keyInput.value = "ev-burst-001";
    keyInput.dispatchEvent(new Event("input"));
    await flush();

    container
      .querySelector<HTMLButtonElement>('[data-testid="burst-submit-btn"]')
      ?.click();
    await flush();

    const replayBtn = container.querySelector<HTMLButtonElement>(
      '[data-testid="burst-replay-btn"]',
    )!;
    expect(replayBtn.disabled).toBe(false);
    replayBtn.click();
    await flush();

    const reportCalls = calls.filter(
      (c) => c.method === "POST" && c.path === "/api/v1/reports",
    );
    expect(reportCalls).toHaveLength(2);
    const firstKey = reportCalls[0].headers.get("Idempotency-Key");
    expect(firstKey).toBeTruthy();
    expect(reportCalls[1].headers.get("Idempotency-Key")).toBe(firstKey);
    expect((reportCalls[0].body as { eventKey: string }).eventKey).toBe(
      "ev-burst-001",
    );
    expect((reportCalls[1].body as { eventKey: string }).eventKey).toBe(
      "ev-burst-001",
    );
    expect(normalizedText(container)).toContain("deduplicated");
  });
});
