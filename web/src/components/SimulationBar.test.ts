import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { createApp, nextTick } from "vue";
import { ApiTimeoutError } from "../api/client";
import type { SimulationState } from "../api/types";
import SimulationBar from "./SimulationBar.vue";
import {
  getSimulation,
  pauseSimulation,
  stepSimulation,
} from "../api/simulation";
import { updateDispatchMode } from "../api/dispatch";

vi.mock("../api/simulation", () => ({
  getSimulation: vi.fn(),
  startSimulation: vi.fn(),
  pauseSimulation: vi.fn(),
  stopSimulation: vi.fn(),
  stepSimulation: vi.fn(),
  updateSimulationConfig: vi.fn(),
  rebuildSimulationRound: vi.fn(),
}));

vi.mock("../api/dispatch", () => ({
  updateDispatchMode: vi.fn(),
}));

function baseState(overrides: Partial<SimulationState> = {}): SimulationState {
  return {
    roundId: "101",
    scenarioVersion: "nuist-pukou-v1",
    seed: 20261219,
    clock: "PAUSED",
    mode: "AUTO",
    modeEpoch: 1,
    simAt: "2026-12-21T07:30:00+08:00",
    startAt: "2026-12-21T07:29:00+08:00",
    speed: 1,
    tickSeconds: 60,
    cursorNo: 1,
    phase: "CLOCK",
    configVersion: 12,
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

function mountBar() {
  const container = document.createElement("div");
  document.body.appendChild(container);
  const app = createApp(SimulationBar);
  app.mount(container);
  return { container, app };
}

async function openPanel(container: HTMLElement): Promise<HTMLElement> {
  const details = container.querySelector("details");
  if (!(details instanceof HTMLDetailsElement)) {
    throw new Error("未找到仿真控制折叠面板");
  }
  details.open = true;
  details.dispatchEvent(new Event("toggle"));
  await nextTick();
  const panel = details.querySelector(".control-panel");
  if (!(panel instanceof HTMLElement)) {
    throw new Error("仿真控制面板未展开");
  }
  return panel;
}

let mounted: ReturnType<typeof mountBar> | null = null;

beforeEach(() => {
  vi.mocked(getSimulation).mockReset();
  vi.mocked(pauseSimulation).mockReset();
  vi.mocked(stepSimulation).mockReset();
  vi.mocked(updateDispatchMode).mockReset();
});

afterEach(() => {
  mounted?.app.unmount();
  mounted?.container.remove();
  mounted = null;
  document.body.innerHTML = "";
});

describe("顶部仿真状态与控制栏", () => {
  it("非 PAUSED 状态禁用单步并呈现可聚焦的原因说明", async () => {
    vi.mocked(getSimulation).mockResolvedValue(baseState({ clock: "RUNNING" }));
    mounted = mountBar();
    await flush();

    expect(mounted.container.textContent).toContain("运行中");
    const panel = await openPanel(mounted.container);
    const stepButton = findButton(panel, "单步 60 秒");

    expect(stepButton.disabled).toBe(true);
    expect(stepButton.getAttribute("title")).toContain("暂停");
    const reasonId = stepButton.getAttribute("aria-describedby");
    expect(reasonId).toBeTruthy();
    const reason = panel.querySelector(`#${reasonId}`);
    expect(reason).not.toBeNull();
    expect(reason?.getAttribute("tabindex")).toBe("0");

    (reason as HTMLElement).focus();
    expect(document.activeElement).toBe(reason);
  });

  it("PAUSED 下点击单步携带 If-Match 与 Idempotency-Key", async () => {
    vi.mocked(getSimulation).mockResolvedValue(
      baseState({ clock: "PAUSED", configVersion: 12 }),
    );
    vi.mocked(stepSimulation).mockResolvedValue(
      baseState({
        clock: "PAUSED",
        configVersion: 13,
        simAt: "2026-12-21T07:31:00+08:00",
      }),
    );
    mounted = mountBar();
    await flush();

    const panel = await openPanel(mounted.container);
    const stepButton = findButton(panel, "单步 60 秒");
    expect(stepButton.disabled).toBe(false);
    stepButton.click();
    await flush();

    expect(stepSimulation).toHaveBeenCalledTimes(1);
    const options = vi.mocked(stepSimulation).mock.calls[0][0];
    expect(options.ifMatch).toBe(12);
    expect(typeof options.idempotencyKey).toBe("string");
    expect(options.idempotencyKey.length).toBeGreaterThan(0);

    expect(mounted.container.textContent).toContain("07:31:00");
    expect(mounted.container.textContent).toContain("最近更新");
  });

  it("手动模式显示在途趟次继续运输提示", async () => {
    vi.mocked(getSimulation).mockResolvedValue(
      baseState({ clock: "RUNNING", mode: "MANUAL" }),
    );
    mounted = mountBar();
    await flush();

    expect(mounted.container.textContent).toContain("手动发起");
    const hint = mounted.container.querySelector(".manual-hint");
    expect(hint).not.toBeNull();
    expect(normalized(hint?.textContent)).toContain("在途趟次继续运输");
    expect(normalized(hint?.textContent)).toContain("不再自动生成与发车");
  });

  it("切换调度模式携带 If-Match 并更新展示", async () => {
    vi.mocked(getSimulation).mockResolvedValue(
      baseState({ clock: "RUNNING", mode: "AUTO", configVersion: 5 }),
    );
    vi.mocked(updateDispatchMode).mockResolvedValue({
      mode: "MANUAL",
      modeEpoch: 2,
      configVersion: 6,
    });
    mounted = mountBar();
    await flush();

    const panel = await openPanel(mounted.container);
    findButton(panel, "切换为手动发起").click();
    await flush();

    expect(updateDispatchMode).toHaveBeenCalledWith(
      { mode: "MANUAL" },
      { ifMatch: 5 },
    );
    expect(mounted.container.textContent).toContain("手动发起");
    expect(mounted.container.textContent).toContain("在途趟次继续运输");
  });

  it("写请求超时展示待核实提示与请求编号", async () => {
    vi.mocked(getSimulation).mockResolvedValue(
      baseState({ clock: "RUNNING", configVersion: 9 }),
    );
    vi.mocked(pauseSimulation).mockRejectedValue(
      new ApiTimeoutError("POST", "/simulation/pause", {
        requestId: "req-timeout-1",
        idempotencyKey: "idem-1",
        timeoutMs: 5000,
      }),
    );
    mounted = mountBar();
    await flush();

    const panel = await openPanel(mounted.container);
    findButton(panel, "暂停").click();
    await flush();

    const alert = panel.querySelector('[role="alert"]');
    expect(alert).not.toBeNull();
    expect(normalized(alert?.textContent)).toContain("结果待核实");
    expect(normalized(alert?.textContent)).toContain("req-timeout-1");
  });

  it("加载失败时保持占位状态且不抛异常", async () => {
    vi.mocked(getSimulation).mockRejectedValue(new Error("network down"));
    mounted = mountBar();
    await flush();

    expect(mounted.container.textContent).toContain("暂无轮次");
    expect(mounted.container.textContent).toContain("尚未初始化");
  });
});
