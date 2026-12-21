import { afterEach, describe, expect, it, vi } from "vitest";
import { createApp, nextTick, type App } from "vue";
import EventEditorModal from "./EventEditorModal.vue";
import type { EventDetail, StationDetail, StationPolicy } from "../api/types";

interface FetchCall {
  url: string;
  method: string;
  headers: Headers;
  body: unknown;
}

interface FetchScenario {
  (call: FetchCall): Response | Promise<Response> | null;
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

const stationEast: StationDetail = {
  id: "2",
  code: "S02",
  name: "东苑站",
  area: "EAST",
  nodeCode: "N02",
  capacity: 15,
  version: 1,
};

const policies: Record<string, StationPolicy> = {
  "1": {
    stationId: "1",
    baseTarget: 10,
    urgentPct: 20,
    triggerPct: 30,
    clearPct: 80,
    cooldownMinutes: 15,
    version: 1,
  },
  "2": {
    stationId: "2",
    baseTarget: 8,
    urgentPct: 20,
    triggerPct: 30,
    clearPct: 80,
    cooldownMinutes: 15,
    version: 1,
  },
};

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

function setCheckbox(root: ParentNode, selector: string, checked: boolean) {
  const checkbox = root.querySelector<HTMLInputElement>(selector);
  if (!checkbox) {
    throw new Error(`未找到复选框：${selector}`);
  }
  checkbox.checked = checked;
  checkbox.dispatchEvent(new Event("change", { bubbles: true }));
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

function normalized(text: string | null | undefined): string {
  return (text ?? "").replace(/\s+/g, " ").trim();
}

interface Mounted {
  wrapper: HTMLElement;
  app: App;
}

function mountModal(
  options: {
    eventId?: string | null;
    returnFocusTo?: HTMLElement | null;
    onSaved?: (detail: EventDetail) => void;
    onClose?: () => void;
  } = {},
): Mounted {
  const wrapper = document.createElement("div");
  document.body.appendChild(wrapper);
  const app = createApp(EventEditorModal, {
    open: true,
    eventId: options.eventId ?? null,
    stations: [stationWest, stationEast],
    policies,
    defaultStationId: "1",
    returnFocusTo: options.returnFocusTo ?? null,
    onSaved: options.onSaved ?? (() => undefined),
    onClose: options.onClose ?? (() => undefined),
  });
  app.mount(wrapper);
  return { wrapper, app };
}

let mounted: Mounted | null = null;

afterEach(() => {
  mounted?.app.unmount();
  mounted = null;
  document.body.innerHTML = "";
  vi.unstubAllGlobals();
  vi.useRealTimers();
});

function fillMinimalForm(root: ParentNode) {
  setInput(root, 'input[name="name"]', "早课加车");
  setInput(root, 'input[name="target-value-0"]', "6");
  setInput(root, 'input[name="target-rationale-0"]', "早课到站集中");
}

describe("作息事件编辑弹窗", () => {
  it("新增事件：DELTA 有效值实时预览、weekdays 1–7 转换、Idempotency-Key 与载荷", async () => {
    const onSaved = vi.fn();
    let posted: FetchCall | null = null;
    mockFetch((call) => {
      if (call.method === "POST" && call.url === "/api/v1/events") {
        posted = call;
        return jsonResponse(
          envelope({
            id: "21",
            name: "早课加车",
            kind: "CLASS_END",
            localTime: "07:30:00",
            weekdays: [1, 2, 3, 4, 7],
            enabled: true,
            targets: [
              {
                stationId: "1",
                targetMode: "DELTA",
                targetValue: 5,
                direction: "SUPPLY",
                rationale: "早课集中",
              },
            ],
            version: 1,
          }),
          201,
        );
      }
      return null;
    });
    mounted = mountModal({ onSaved });
    await settle();

    const dialog = document.querySelector('[role="dialog"]');
    expect(dialog).not.toBeNull();

    setInput(document.body, 'input[name="name"]', "早课加车");
    setSelect(document.body, 'select[name="kind"]', "CLASS_END");
    setInput(document.body, 'input[name="localTime"]', "07:30:00");
    await nextTick();
    expect(normalized(document.body.textContent)).toContain("提前 30 分钟生效");
    expect(normalized(document.body.textContent)).toContain("07:00:00");

    // 默认周一至周五；取消周五并加入周日，验证 1–7 数值转换。
    setCheckbox(document.body, 'input[name="weekday-5"]', false);
    setCheckbox(document.body, 'input[name="weekday-7"]', true);
    await nextTick();

    setSelect(document.body, 'select[name="target-station-0"]', "1");
    setSelect(document.body, 'select[name="target-direction-0"]', "SUPPLY");
    setSelect(document.body, 'select[name="target-mode-0"]', "DELTA");
    setInput(document.body, 'input[name="target-value-0"]', "5");
    await nextTick();
    expect(normalized(document.body.textContent)).toContain(
      "基础目标 10 + 调整量 5 = 15",
    );

    // 超出容量时实时告警。
    setInput(document.body, 'input[name="target-value-0"]', "15");
    await nextTick();
    expect(normalized(document.body.textContent)).toContain(
      "有效目标 25 超过站点容量 20，超出 [0, 20] 范围",
    );

    setInput(document.body, 'input[name="target-value-0"]', "5");
    setInput(document.body, 'input[name="target-rationale-0"]', "早课集中");
    await nextTick();
    submitForm(document.body, "作息事件表单");

    await vi.waitFor(() => {
      expect(onSaved).toHaveBeenCalledTimes(1);
    });
    expect(posted).not.toBeNull();
    const idempotencyKey = posted!.headers.get("Idempotency-Key");
    expect(idempotencyKey).toBeTruthy();
    expect(posted!.headers.get("X-CSRF-TOKEN")).toBe("csrf-token");
    expect(posted!.body).toEqual({
      name: "早课加车",
      kind: "CLASS_END",
      localTime: "07:30:00",
      weekdays: [1, 2, 3, 4, 7],
      enabled: true,
      targets: [
        {
          stationId: "1",
          targetMode: "DELTA",
          targetValue: 5,
          direction: "SUPPLY",
          rationale: "早课集中",
        },
      ],
    });
  });

  it("编辑事件：读取详情并以 If-Match 携带事件版本提交", async () => {
    const onSaved = vi.fn();
    let patched: FetchCall | null = null;
    const detail: EventDetail = {
      id: "9",
      name: "原作息事件",
      kind: "MEAL",
      localTime: "12:00:00",
      weekdays: [1, 3],
      enabled: true,
      targets: [
        {
          stationId: "1",
          targetMode: "ABSOLUTE",
          targetValue: 14,
          direction: "DEMAND",
          rationale: "午间到站",
        },
      ],
      version: 7,
    };
    mockFetch((call) => {
      if (call.method === "GET" && call.url === "/api/v1/events/9") {
        return jsonResponse(envelope(detail));
      }
      if (call.method === "PATCH" && call.url === "/api/v1/events/9") {
        patched = call;
        return jsonResponse(
          envelope({ ...detail, name: "修改后的作息事件", version: 8 }),
        );
      }
      return null;
    });
    mounted = mountModal({ eventId: "9", onSaved });
    await vi.waitFor(() => {
      const nameInput =
        document.querySelector<HTMLInputElement>('input[name="name"]');
      expect(nameInput?.value).toBe("原作息事件");
    });

    expect(normalized(document.body.textContent)).toContain("编辑作息事件");
    expect(normalized(document.body.textContent)).toContain("绝对值 14");
    setInput(document.body, 'input[name="name"]', "修改后的作息事件");
    await nextTick();
    submitForm(document.body, "作息事件表单");

    await vi.waitFor(() => {
      expect(onSaved).toHaveBeenCalledTimes(1);
    });
    expect(patched).not.toBeNull();
    expect(patched!.headers.get("If-Match")).toBe('"7"');
    expect(patched!.headers.get("X-CSRF-TOKEN")).toBe("csrf-token");
    expect(patched!.headers.get("Idempotency-Key")).toBeNull();
    expect(patched!.body).toEqual({
      name: "修改后的作息事件",
      kind: "MEAL",
      localTime: "12:00:00",
      weekdays: [1, 3],
      enabled: true,
      targets: [
        {
          stationId: "1",
          targetMode: "ABSOLUTE",
          targetValue: 14,
          direction: "DEMAND",
          rationale: "午间到站",
        },
      ],
    });
  });

  it("展示 409/2004 同站同日同截止冲突原因、字段错误与 requestId", async () => {
    mockFetch((call) => {
      if (call.method === "POST" && call.url === "/api/v1/events") {
        return errorResponse(
          409,
          2004,
          "同站同日同截止时刻已存在作息事件",
          "req-conflict-9",
          { fields: { localTime: "该截止时刻与已有事件冲突" } },
        );
      }
      return null;
    });
    const onSaved = vi.fn();
    mounted = mountModal({ onSaved });
    await settle();
    fillMinimalForm(document.body);
    await nextTick();
    submitForm(document.body, "作息事件表单");

    await vi.waitFor(() => {
      const alert = document.querySelector('[role="alert"]');
      expect(alert).not.toBeNull();
      const text = normalized(alert?.textContent);
      expect(text).toContain("同站同日同截止时刻已存在作息事件");
      expect(text).toContain("2004");
      expect(text).toContain("req-conflict-9");
      expect(text).toContain("该截止时刻与已有事件冲突");
    });
    expect(onSaved).not.toHaveBeenCalled();
  });

  it("写请求超时后保持原 Idempotency-Key，重试不使用新键", async () => {
    vi.useFakeTimers();
    const postedKeys: string[] = [];
    mockFetch((call) => {
      if (call.method === "POST" && call.url === "/api/v1/events") {
        postedKeys.push(call.headers.get("Idempotency-Key") ?? "");
        return new Promise<Response>(() => undefined);
      }
      return null;
    });
    const onSaved = vi.fn();
    mounted = mountModal({ onSaved });
    await flushMicrotasks();
    fillMinimalForm(document.body);
    await nextTick();
    submitForm(document.body, "作息事件表单");
    await flushMicrotasks();

    await vi.advanceTimersByTimeAsync(5000);
    await flushMicrotasks();
    expect(postedKeys).toHaveLength(1);
    expect(postedKeys[0]).toBeTruthy();
    expect(normalized(document.body.textContent)).toContain("超时");
    expect(normalized(document.body.textContent)).toContain(postedKeys[0]);

    // 原样重试：复用原幂等键；再次超时后仍保持待核实。
    submitForm(document.body, "作息事件表单");
    await flushMicrotasks();
    expect(postedKeys).toHaveLength(2);
    expect(postedKeys[1]).toBe(postedKeys[0]);
    await vi.advanceTimersByTimeAsync(5000);
    await flushMicrotasks();

    // 修改内容后用新键重发被阻止。
    setInput(document.body, 'input[name="name"]', "另一个事件");
    await nextTick();
    submitForm(document.body, "作息事件表单");
    await flushMicrotasks();
    expect(postedKeys).toHaveLength(2);
    expect(normalized(document.body.textContent)).toContain("仍在核实中");
    expect(onSaved).not.toHaveBeenCalled();
  });

  it("Escape 关闭回归触发按钮，并实现 Tab 焦点陷阱", async () => {
    const trigger = document.createElement("button");
    trigger.type = "button";
    trigger.textContent = "新增作息事件入口";
    document.body.appendChild(trigger);
    trigger.focus();

    const onClose = vi.fn();
    mockFetch();
    mounted = mountModal({ returnFocusTo: trigger, onClose });
    await settle();

    const dialog = document.querySelector<HTMLElement>('[role="dialog"]');
    expect(dialog).not.toBeNull();
    expect(document.activeElement).toBe(dialog);

    const selector =
      'button:not([disabled]), input:not([disabled]), select:not([disabled]), textarea:not([disabled]), [tabindex]:not([tabindex="-1"])';
    const focusables = Array.from(
      dialog!.querySelectorAll<HTMLElement>(selector),
    );
    expect(focusables.length).toBeGreaterThan(1);
    const first = focusables[0];
    const last = focusables[focusables.length - 1];

    first.focus();
    dialog!.dispatchEvent(
      new KeyboardEvent("keydown", {
        key: "Tab",
        shiftKey: true,
        bubbles: true,
        cancelable: true,
      }),
    );
    expect(document.activeElement).toBe(last);

    last.focus();
    dialog!.dispatchEvent(
      new KeyboardEvent("keydown", {
        key: "Tab",
        bubbles: true,
        cancelable: true,
      }),
    );
    expect(document.activeElement).toBe(first);

    dialog!.dispatchEvent(
      new KeyboardEvent("keydown", {
        key: "Escape",
        bubbles: true,
        cancelable: true,
      }),
    );
    await nextTick();
    expect(onClose).toHaveBeenCalledTimes(1);
    expect(document.activeElement).toBe(trigger);
  });
});
