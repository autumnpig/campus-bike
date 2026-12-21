import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { createApp, nextTick } from "vue";
import { ApiError, ApiTimeoutError } from "../api/client";
import type { DashboardSnapshot, SimulationState } from "../api/types";
import RebuildRoundDialog from "./RebuildRoundDialog.vue";
import { getDashboard } from "../api/reporting";
import { rebuildSimulationRound } from "../api/simulation";

vi.mock("../api/reporting", () => ({
  getDashboard: vi.fn(),
}));

vi.mock("../api/simulation", () => ({
  rebuildSimulationRound: vi.fn(),
}));

function baseDashboard(
  overrides: Partial<DashboardSnapshot> = {},
): DashboardSnapshot {
  return {
    roundId: "31",
    activeRound: true,
    scenarioVersion: "nuist-pukou-v1",
    clock: "PAUSED",
    mode: "AUTO",
    modeEpoch: 2,
    simAt: "2026-12-21T07:29:00+08:00",
    speed: 1,
    configVersion: 7,
    transportVersion: "tv-abc-123",
    atStation: 700,
    inTransit: 20,
    total: 720,
    totalGap: 12,
    shortageStations: 3,
    transportSummary: {
      activeTrips: 2,
      blockedTrips: 1,
      inTransitBikes: 9,
      blockedBikes: 3,
      activeReservations: 4,
    },
    stations: [],
    trucks: [],
    activeTasks: [],
    ...overrides,
  };
}

function baseSimulation(
  overrides: Partial<SimulationState> = {},
): SimulationState {
  return {
    roundId: "32",
    scenarioVersion: "nuist-pukou-v1",
    seed: 20261219,
    clock: "PAUSED",
    mode: "AUTO",
    modeEpoch: 1,
    simAt: "2026-12-21T07:29:00+08:00",
    startAt: "2026-12-21T07:29:00+08:00",
    speed: 1,
    tickSeconds: 60,
    cursorNo: 0,
    phase: "READY",
    configVersion: 1,
    lastCode: 0,
    ...overrides,
  };
}

function normalized(text: string | null | undefined): string {
  return (text ?? "").replace(/\s+/g, " ").trim();
}

function findButton(root: ParentNode, label: string): HTMLButtonElement {
  const target = Array.from(root.querySelectorAll("button")).find((button) =>
    normalized(button.textContent).includes(label),
  );
  if (!(target instanceof HTMLButtonElement)) {
    throw new Error(`未找到按钮：${label}`);
  }
  return target;
}

async function flush(): Promise<void> {
  await Promise.resolve();
  await Promise.resolve();
  await nextTick();
  await new Promise((resolve) => setTimeout(resolve, 0));
  await nextTick();
}

function mountDialog(options: {
  returnFocusTo?: HTMLElement | null;
  onClose?: () => void;
  onRebuilt?: (state: SimulationState) => void;
}) {
  const wrapper = document.createElement("div");
  document.body.appendChild(wrapper);
  const app = createApp(RebuildRoundDialog, {
    open: true,
    returnFocusTo: options.returnFocusTo ?? null,
    onClose: options.onClose ?? (() => undefined),
    onRebuilt: options.onRebuilt ?? (() => undefined),
  });
  app.mount(wrapper);
  return { wrapper, app };
}

let mounted: ReturnType<typeof mountDialog> | null = null;

beforeEach(() => {
  vi.mocked(getDashboard).mockReset();
  vi.mocked(rebuildSimulationRound).mockReset();
});

afterEach(() => {
  mounted?.app.unmount();
  mounted?.wrapper.remove();
  mounted = null;
  document.body.innerHTML = "";
});

describe("场景重建确认弹窗", () => {
  it("展示在途与故障摘要，未勾选确认禁止提交，确认后提交完整载荷", async () => {
    vi.mocked(getDashboard).mockResolvedValue(baseDashboard());
    const onRebuilt = vi.fn();
    mounted = mountDialog({ onRebuilt });
    await flush();

    const text = normalized(document.body.textContent);
    expect(text).toContain("当前轮次31");
    expect(text).toContain("在途趟次2 趟");
    expect(text).toContain("在途车辆9 辆");
    expect(text).toContain("阻塞趟次1 趟");
    expect(text).toContain("故障待处置载货3 辆");
    expect(text).toContain("活动预留4 项");
    expect(text).toContain("旧轮次数据保持只读");

    const submit = findButton(document.body, "确认重建轮次");
    expect(submit.disabled).toBe(true);

    const checkbox = document.querySelector(
      'input[type="checkbox"]',
    ) as HTMLInputElement | null;
    expect(checkbox).not.toBeNull();
    checkbox!.click();
    await nextTick();
    expect(submit.disabled).toBe(false);
    expect(document.body.textContent).toContain("2026-12-21T07:29:00+08:00");

    vi.mocked(rebuildSimulationRound).mockResolvedValue(baseSimulation());
    submit.click();
    await flush();

    expect(rebuildSimulationRound).toHaveBeenCalledTimes(1);
    const [body, options] = vi.mocked(rebuildSimulationRound).mock.calls[0];
    expect(body).toEqual({
      roundId: "31",
      transportVersion: "tv-abc-123",
      scenarioVersion: "nuist-pukou-v1",
      startAt: "2026-12-21T07:29:00+08:00",
      confirmed: true,
    });
    expect(options.ifMatch).toBe(7);
    expect(typeof options.idempotencyKey).toBe("string");
    expect(options.idempotencyKey.length).toBeGreaterThan(0);
    expect(onRebuilt).toHaveBeenCalledTimes(1);
  });

  it("快捷起点可切换，取消关闭后焦点返回触发入口按钮", async () => {
    vi.mocked(getDashboard).mockResolvedValue(baseDashboard());
    const trigger = document.createElement("button");
    trigger.type = "button";
    trigger.textContent = "场景重建入口";
    document.body.appendChild(trigger);
    trigger.focus();

    const onClose = vi.fn();
    mounted = mountDialog({ returnFocusTo: trigger, onClose });
    await flush();

    const dialog = document.querySelector('[role="dialog"]');
    expect(dialog).not.toBeNull();
    expect(document.activeElement).toBe(dialog);

    findButton(document.body, "午间下课 11:29").click();
    await nextTick();
    expect(document.body.textContent).toContain("2026-12-21T11:29:00+08:00");

    findButton(document.body, "取消").click();
    await nextTick();
    expect(onClose).toHaveBeenCalledTimes(1);
    expect(document.activeElement).toBe(trigger);
  });

  it("读取摘要失败时展示原因与请求编号并允许重试", async () => {
    vi.mocked(getDashboard)
      .mockRejectedValueOnce(
        new ApiError(503, "req-load-9", "服务暂不可用", 5003),
      )
      .mockResolvedValueOnce(baseDashboard());

    mounted = mountDialog({});
    await flush();

    const alert = document.querySelector('[role="alert"]');
    expect(alert).not.toBeNull();
    expect(normalized(alert?.textContent)).toContain("服务暂不可用");
    expect(normalized(alert?.textContent)).toContain("req-load-9");
    expect(findButton(document.body, "确认重建轮次").disabled).toBe(true);

    findButton(document.body, "重新读取").click();
    await flush();
    expect(normalized(document.body.textContent)).toContain("当前轮次31");
  });

  it("重建超时时展示待核实提示与请求编号", async () => {
    vi.mocked(getDashboard).mockResolvedValue(baseDashboard());
    vi.mocked(rebuildSimulationRound).mockRejectedValue(
      new ApiTimeoutError("POST", "/simulation/rounds", {
        requestId: "req-rb-1",
        idempotencyKey: "idem-rb-1",
        timeoutMs: 5000,
      }),
    );

    mounted = mountDialog({});
    await flush();

    const checkbox = document.querySelector(
      'input[type="checkbox"]',
    ) as HTMLInputElement;
    checkbox.click();
    await nextTick();
    findButton(document.body, "确认重建轮次").click();
    await flush();

    const alerts = Array.from(document.querySelectorAll('[role="alert"]')).map(
      (node) => normalized(node.textContent),
    );
    expect(alerts.some((text) => text.includes("结果待核实"))).toBe(true);
    expect(alerts.some((text) => text.includes("req-rb-1"))).toBe(true);
  });
});
