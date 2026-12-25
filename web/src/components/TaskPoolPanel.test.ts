import { afterEach, describe, expect, it, vi } from "vitest";
import { createApp, nextTick, type App } from "vue";
import TaskPoolPanel from "./TaskPoolPanel.vue";
import type {
  InspectionResult,
  ReportResult,
  ReversalSummary,
  StationInventoryItem,
  TaskItem,
  TruckItem,
} from "../api/types";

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
    cooldownUntil: "2026-12-21T08:40:00+08:00",
    simAt: "2026-12-21T08:30:00+08:00",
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
    targetSource: "EVENT",
    gap: 0,
    availableSurplus: 2,
    alertOpen: false,
    alertCycle: 0,
    cooldownUntil: null,
    simAt: "2026-12-21T08:30:00+08:00",
  },
];

const trucks: TruckItem[] = [
  {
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
  },
];

const taskEvent: TaskItem = {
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
  simAt: "2026-12-21T08:20:00+08:00",
  createdAt: "2026-12-21T08:20:00+08:00",
  state: "WAITING",
  quantity: 5,
  claimedPending: 2,
  delivered: 1,
  claimable: 2,
  truckId: "t1",
  cancelRequested: false,
  resultCode: 0,
};

const taskReport: TaskItem = {
  ...taskEvent,
  id: "102",
  source: "REPORT",
  taskType: "REPLENISH",
  eventId: null,
  eventInstanceId: null,
  demandRound: 1,
  reason: "SHORTAGE_REPORT",
  stationId: "2",
  pickupId: null,
  priority: 2,
  urgency: "HIGH",
  deadline: null,
  state: "CLAIMED",
  quantity: 3,
  claimedPending: 0,
  delivered: 0,
  claimable: 3,
  truckId: null,
  resultCode: 3005,
};

const inspectionResult: InspectionResult = {
  checked: 24,
  shortages: 3,
  simAt: "2026-12-21T08:30:00+08:00",
  mode: "AUTO",
  taskIds: ["103"],
};

let mounted: App | null = null;

afterEach(() => {
  mounted?.unmount();
  mounted = null;
  vi.unstubAllGlobals();
  vi.useRealTimers();
});

function mountPanel(props: Record<string, unknown> = {}) {
  const container = document.createElement("div");
  const app = createApp(TaskPoolPanel, {
    tasks: [taskEvent, taskReport],
    stations,
    trucks,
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

function submitByButtonText(container: HTMLElement, text: string): void {
  const button = buttonByText(container, text);
  const form = button.closest("form");
  if (!form) {
    throw new Error(`按钮不在表单中：${text}`);
  }
  form.dispatchEvent(new Event("submit", { bubbles: true, cancelable: true }));
}

async function flush(): Promise<void> {
  await nextTick();
  await new Promise((resolve) => setTimeout(resolve, 0));
  await nextTick();
}

function stubApi(options: {
  calls?: FetchCall[];
  onCancel?: (call: FetchCall) => Response | Promise<Response>;
  onManual?: (call: FetchCall) => Response | Promise<Response>;
  reportResult?: ReportResult;
  reversal?: ReversalSummary;
}): FetchCall[] {
  const calls = options.calls ?? [];
  const reportResult: ReportResult = options.reportResult ?? {
    taskId: "103",
    disposition: "MERGED_TASK",
    resultCode: 0,
    detail: "已归并至现有缺口任务",
  };
  const reversal: ReversalSummary = options.reversal ?? {
    requestKey: "rk-1",
    state: "CANCELLED",
    lineCount: 2,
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
      const call: FetchCall = {
        path: parsed.pathname,
        method,
        headers,
        body,
      };
      calls.push(call);

      if (method === "GET" && parsed.pathname === "/api/v1/auth/csrf") {
        return jsonResponse(
          envelope({ header: "X-CSRF-TOKEN", token: "csrf-token" }),
        );
      }
      if (method === "POST" && parsed.pathname === "/api/v1/inspections") {
        return jsonResponse(envelope(inspectionResult));
      }
      if (method === "POST" && parsed.pathname === "/api/v1/reports") {
        return jsonResponse(envelope(reportResult));
      }
      if (method === "POST" && parsed.pathname === "/api/v1/tasks") {
        if (options.onManual) {
          return options.onManual(call);
        }
        return jsonResponse(
          envelope({
            ...taskReport,
            id: "104",
            source: "MANUAL",
            reason: "MANUAL_TASK",
            state: "WAITING",
          }),
          201,
        );
      }
      const cancelMatch = /^\/api\/v1\/tasks\/([^/]+)\/cancel$/.exec(
        parsed.pathname,
      );
      if (method === "POST" && cancelMatch) {
        if (options.onCancel) {
          return options.onCancel(call);
        }
        return jsonResponse(envelope(reversal));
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

describe("统一任务池面板", () => {
  it("空任务时保留“暂无任务。”并区分加载中与错误状态", () => {
    const { container } = mountPanel({
      tasks: [],
      loading: true,
      error: { message: "服务暂不可用", requestId: "req-pool-1" },
    });

    expect(normalizedText(container)).toContain("读取中…");
    expect(normalizedText(container)).toContain("暂无任务。");
    expect(normalizedText(container)).toContain("服务暂不可用");
    expect(normalizedText(container)).toContain("请求编号 req-pool-1");
  });

  it("按后端顺序渲染任务字段，点击或键盘选中时发出 select-task", async () => {
    const onSelectTask = vi.fn();
    const { container } = mountPanel({ onSelectTask });

    const items = Array.from(
      container.querySelectorAll<HTMLButtonElement>(
        '[data-testid="task-item"]',
      ),
    );
    expect(items.map((item) => item.getAttribute("data-task-id"))).toEqual([
      "101",
      "102",
    ]);

    const firstText = normalizedText(items[0]);
    expect(firstText).toContain("作息事件");
    expect(firstText).toContain("S01 文园站");
    expect(firstText).toContain("截止 12-21 08:30:00");
    expect(firstText).toContain("需求 5");
    expect(firstText).toContain("已认领未完成 2");
    expect(firstText).toContain("已送达 1");
    expect(firstText).toContain("可认领 2");
    expect(firstText).toContain("认领车辆 C01（载货）");
    expect(firstText).toContain("等待认领");

    const secondText = normalizedText(items[1]);
    expect(secondText).toContain("管理员上报");
    expect(secondText).toContain("高紧急");
    expect(secondText).toContain("未认领车辆");
    expect(secondText).toContain("已认领");
    expect(secondText).toContain("结果码 3005");

    items[1].focus();
    items[1].click();
    await flush();
    expect(onSelectTask).toHaveBeenCalledWith("102");
    expect(
      Array.from(container.querySelectorAll("button")).some((button) =>
        /修改库存|调整库存|确认执行/.test(button.textContent ?? ""),
      ),
    ).toBe(false);
  });

  it("无可行路线或结果码说明可通过状态区展示", () => {
    const { container } = mountPanel({
      tasks: [],
      routeNotice: "选中任务尚未被车辆认领，暂无在途路线。",
    });
    expect(normalizedText(container)).toContain(
      "选中任务尚未被车辆认领，暂无在途路线。",
    );
  });

  it("主动巡检调用 POST /inspections，展示巡检摘要并触发刷新", async () => {
    const onRefresh = vi.fn();
    const calls = stubApi({});
    const { container } = mountPanel({ onRefresh });

    buttonByText(container, "主动巡检").click();
    await flush();

    const inspectCall = calls.find(
      (call) => call.path === "/api/v1/inspections",
    );
    expect(inspectCall?.method).toBe("POST");
    expect(inspectCall?.headers.get("X-CSRF-TOKEN")).toBe("csrf-token");
    expect(normalizedText(container)).toContain(
      "巡检完成：检查 24 站，缺车 3 站（模式 AUTO）。",
    );
    expect(onRefresh).toHaveBeenCalledTimes(1);
  });

  it("上报缺口/积压时提交站点、类型与备注并展示处置结果", async () => {
    const onRefresh = vi.fn();
    const calls = stubApi({});
    const { container } = mountPanel({ onRefresh });

    buttonByText(container, "上报缺口/积压").click();
    await flush();

    const stationSelect = container.querySelector<HTMLSelectElement>(
      'select[aria-label="上报站点"]',
    );
    const reasonSelect = container.querySelector<HTMLSelectElement>(
      'select[aria-label="上报类型"]',
    );
    const noteInput = container.querySelector<HTMLInputElement>(
      'input[aria-label="上报备注"]',
    );
    expect(stationSelect).not.toBeNull();
    expect(reasonSelect).not.toBeNull();
    expect(noteInput).not.toBeNull();
    if (!stationSelect || !reasonSelect || !noteInput) {
      return;
    }
    stationSelect.value = "2";
    stationSelect.dispatchEvent(new Event("change"));
    reasonSelect.value = "SURPLUS_REPORT";
    reasonSelect.dispatchEvent(new Event("change"));
    noteInput.value = "车棚满位，可调出 2 辆";
    noteInput.dispatchEvent(new Event("input"));
    await flush();

    submitByButtonText(container, "提交上报");
    await flush();

    const reportCall = calls.find((call) => call.path === "/api/v1/reports");
    expect(reportCall?.method).toBe("POST");
    expect(reportCall?.body).toEqual({
      stationId: "2",
      reason: "SURPLUS_REPORT",
      note: "车棚满位，可调出 2 辆",
    });
    expect(normalizedText(container)).toContain("已归并现有任务");
    expect(normalizedText(container)).toContain("结果码 0");
    expect(onRefresh).toHaveBeenCalledTimes(1);
  });

  it("主动发起单站补车携带 Idempotency-Key 并展示创建结果", async () => {
    const onRefresh = vi.fn();
    const calls = stubApi({});
    const { container } = mountPanel({ onRefresh });

    buttonByText(container, "主动发起补车").click();
    await flush();

    const stationSelect = container.querySelector<HTMLSelectElement>(
      'select[aria-label="补车站点"]',
    );
    const noteInput = container.querySelector<HTMLInputElement>(
      'input[aria-label="补车备注"]',
    );
    expect(stationSelect).not.toBeNull();
    expect(noteInput).not.toBeNull();
    if (!stationSelect || !noteInput) {
      return;
    }
    stationSelect.value = "2";
    stationSelect.dispatchEvent(new Event("change"));
    noteInput.value = "东苑午后下课";
    noteInput.dispatchEvent(new Event("input"));
    await flush();

    submitByButtonText(container, "提交补车任务");
    await flush();

    const createCall = calls.find(
      (call) => call.method === "POST" && call.path === "/api/v1/tasks",
    );
    expect(createCall?.headers.get("Idempotency-Key")).toBeTruthy();
    expect(createCall?.body).toEqual({
      stationId: "2",
      note: "东苑午后下课",
    });
    expect(normalizedText(container)).toContain("已发起补车：任务 104");
    expect(onRefresh).toHaveBeenCalledTimes(1);
  });

  it("取消选中任务超时后沿用原 Idempotency-Key 重试，不更换新键", async () => {
    vi.useFakeTimers();
    const onRefresh = vi.fn();
    const cancelCalls: FetchCall[] = [];
    let cancelAttempt = 0;
    stubApi({
      onCancel: (call) => {
        cancelCalls.push(call);
        cancelAttempt += 1;
        if (cancelAttempt === 1) {
          return new Promise<Response>(() => {
            // 第一次永不返回，触发 5 秒写超时。
          });
        }
        return jsonResponse(
          envelope({ requestKey: "rk-2", state: "CANCELLED", lineCount: 1 }),
        );
      },
    });
    const { container } = mountPanel({
      selectedTaskId: "101",
      onRefresh,
    });

    buttonByText(container, "取消/撤销选中任务").click();
    await nextTick();

    const reasonInput = container.querySelector<HTMLInputElement>(
      'input[aria-label="撤销原因"]',
    );
    const compensate = container.querySelector<HTMLInputElement>(
      'input[type="checkbox"]',
    );
    expect(reasonInput).not.toBeNull();
    expect(compensate).not.toBeNull();
    if (!reasonInput || !compensate) {
      return;
    }
    reasonInput.value = "临时交通管制";
    reasonInput.dispatchEvent(new Event("input"));
    compensate.checked = true;
    compensate.dispatchEvent(new Event("change"));
    await nextTick();

    submitByButtonText(container, "提交撤销");
    await vi.advanceTimersByTimeAsync(5_000);
    await nextTick();

    expect(cancelCalls).toHaveLength(1);
    const firstKey = cancelCalls[0].headers.get("Idempotency-Key");
    expect(firstKey).toBeTruthy();
    expect(normalizedText(container)).toContain("结果待核实");
    expect(normalizedText(container)).toContain("禁止更换新键");
    expect(buttonByText(container, "按原幂等键重试撤销")).toBeTruthy();

    submitByButtonText(container, "按原幂等键重试撤销");
    await vi.advanceTimersByTimeAsync(0);
    await nextTick();

    expect(cancelCalls).toHaveLength(2);
    expect(cancelCalls[1].headers.get("Idempotency-Key")).toBe(firstKey);
    expect(cancelCalls[1].body).toEqual({
      reasonText: "临时交通管制",
      compensate: true,
    });
    expect(normalizedText(container)).toContain("撤销已受理");
    expect(onRefresh).toHaveBeenCalledTimes(1);
  });

  it("3003 结果码显示可读原因、超时明细并将原始码收纳在折叠技术详情", () => {
    const { container } = mountPanel({
      tasks: [
        {
          id: "901",
          roundId: "9",
          source: "EVENT",
          taskType: "PRE_DISPATCH",
          eventId: "ev-1",
          eventInstanceId: "ev-inst-1",
          demandRound: 1,
          reason: "EVENT_WINDOW",
          stationId: "1",
          pickupId: null,
          priority: 1,
          urgency: "HIGH",
          deadline: "2026-12-21T08:00:00+08:00",
          deadlineAt: "2026-12-21T08:00:00+08:00",
          estimatedCompletionAt: "2026-12-21T08:06:00+08:00",
          overtimeMinutes: 6,
          simAt: "2026-12-21T07:50:00+08:00",
          createdAt: "2026-12-21T07:50:00+08:00",
          state: "FAILED",
          quantity: 10,
          claimedPending: 0,
          delivered: 0,
          claimable: 10,
          truckId: null,
          cancelRequested: false,
          resultCode: 3003,
          decisionSummary: {
            supplyStationName: "东苑站",
            supplySelectionReason: "本区余量充足",
            reservedFutureDemand: 4,
            shortestPathDistanceM: 1200,
            truckCapacity: 20,
          },
        },
      ],
    });
    const reasonBox = container.querySelector(
      '[data-testid="task-3003-reason"]',
    );
    expect(reasonBox).not.toBeNull();
    expect(reasonBox?.textContent).toContain("剩余时间不足，无法按期完成运输");
    expect(reasonBox?.textContent).toContain("预计超时 6 分钟");
    const details = reasonBox?.querySelector("details");
    expect(details).not.toBeNull();
    expect(details?.open).toBe(false);
    expect(details?.textContent).toContain("技术详情");
    expect(details?.textContent).toContain("3003");
    const basis = container.querySelector(
      '[data-testid="task-decision-basis"]',
    );
    expect(basis?.textContent).toContain("供车站 东苑站");
    expect(basis?.textContent).toContain("最短路 1200 m");
  });
});
