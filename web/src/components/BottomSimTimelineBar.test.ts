import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { createApp, nextTick } from "vue";
import { ApiError } from "@/api/client";
import type { SimulationState } from "@/api/types";
import { dashboardHudState } from "@/stores/dashboardHudState";
import BottomSimTimelineBar from "./BottomSimTimelineBar.vue";
import {
  jumpSimulation,
  pauseSimulation,
  startSimulation,
  updateSimulationConfig,
} from "@/api/simulation";

vi.mock("@/api/simulation", () => ({
  getSimulation: vi.fn(),
  startSimulation: vi.fn(),
  pauseSimulation: vi.fn(),
  stopSimulation: vi.fn(),
  stepSimulation: vi.fn(),
  jumpSimulation: vi.fn(),
  updateSimulationConfig: vi.fn(),
  rebuildSimulationRound: vi.fn(),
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
    configVersion: 5,
    lastCode: 0,
    ...overrides,
  };
}

let mounted: { app: ReturnType<typeof createApp>; el: HTMLElement } | null =
  null;

function mountBar(props: Record<string, unknown> = {}) {
  const el = document.createElement("div");
  document.body.appendChild(el);
  const app = createApp(BottomSimTimelineBar, {
    simAt: "2026-12-21T07:30:00+08:00",
    ...props,
  });
  app.mount(el);
  mounted = { app, el };
  return el;
}

async function flush() {
  await Promise.resolve();
  await nextTick();
  await new Promise((r) => setTimeout(r, 0));
  await nextTick();
}

beforeEach(() => {
  dashboardHudState.clock = "PAUSED";
  dashboardHudState.speed = 1;
  dashboardHudState.configVersion = 5;
  dashboardHudState.simAt = "2026-12-21T07:30:00+08:00";
  vi.clearAllMocks();
});

afterEach(() => {
  mounted?.app.unmount();
  mounted?.el.remove();
  mounted = null;
});

describe("BottomSimTimelineBar", () => {
  it("展示统一倍速选项 [1, 2, 5, 10, 60, 300, 600]（含 10×、60×）", () => {
    const el = mountBar();
    const speedLabels = Array.from(el.querySelectorAll(".speed-pill")).map(
      (b) => b.textContent?.trim(),
    );
    expect(speedLabels).toEqual([
      "1×",
      "2×",
      "5×",
      "10×",
      "60×",
      "300×",
      "600×",
    ]);
  });

  it("点击播放早高峰切换为 60× 并启动仿真", async () => {
    vi.mocked(updateSimulationConfig).mockResolvedValue(
      baseState({ speed: 60, configVersion: 6 }),
    );
    vi.mocked(startSimulation).mockResolvedValue(
      baseState({ clock: "RUNNING", speed: 60, configVersion: 7 }),
    );
    const el = mountBar();

    const peakBtn = el.querySelector<HTMLButtonElement>(
      '[data-testid="play-morning-peak-btn"]',
    );
    expect(peakBtn).not.toBeNull();
    peakBtn?.click();
    await flush();

    expect(updateSimulationConfig).toHaveBeenCalledWith(
      { speed: 60 },
      { ifMatch: 5 },
    );
    expect(startSimulation).toHaveBeenCalledTimes(1);
  });

  it("时间轴关键时刻可点击跳转，404 时友好降级提示不崩溃", async () => {
    vi.mocked(jumpSimulation).mockRejectedValueOnce(
      new ApiError(404, "req-404", "Not Found"),
    );
    const el = mountBar();

    const jumpBtn = el.querySelector<HTMLButtonElement>(
      '[data-jump-time="07:40"]',
    );
    expect(jumpBtn).not.toBeNull();
    expect(jumpBtn?.textContent).toContain("07:40 早高峰");
    jumpBtn?.click();
    await flush();

    expect(jumpSimulation).toHaveBeenCalledWith(
      { targetTime: "07:40" },
      expect.objectContaining({ ifMatch: 5 }),
    );
    expect(el.textContent).toContain("跳转接口暂不可用");

    expect(el.querySelector('[data-jump-time="09:50"]')?.textContent).toContain(
      "09:50 下课前",
    );
    expect(el.querySelector('[data-jump-time="10:00"]')?.textContent).toContain(
      "派车决策时刻",
    );
  });

  it("播放中点击跳转时先自动暂停再调用 jumpSimulation", async () => {
    dashboardHudState.clock = "RUNNING";
    vi.mocked(pauseSimulation).mockResolvedValueOnce(
      baseState({ clock: "PAUSED", configVersion: 6 }),
    );
    vi.mocked(jumpSimulation).mockResolvedValueOnce(
      baseState({
        clock: "PAUSED",
        configVersion: 7,
        simAt: "2026-12-21T07:40:00+08:00",
      }),
    );
    const el = mountBar();

    el.querySelector<HTMLButtonElement>('[data-jump-time="07:40"]')?.click();
    await flush();

    expect(pauseSimulation).toHaveBeenCalledWith(
      expect.objectContaining({ ifMatch: 5 }),
    );
    expect(jumpSimulation).toHaveBeenCalledWith(
      { targetTime: "07:40" },
      expect.objectContaining({ ifMatch: 6 }),
    );
    expect(el.textContent).toContain("已跳转至 07:40 早高峰");
  });

  it("切换关键事件自动暂停开关会发出 update:autoPause 事件", async () => {
    const onUpdateAutoPause = vi.fn();
    const el = mountBar({
      autoPause: false,
      "onUpdate:autoPause": onUpdateAutoPause,
    });
    const checkbox = el.querySelector<HTMLInputElement>(
      '[data-testid="auto-pause-toggle"]',
    );
    expect(checkbox).not.toBeNull();
    if (!checkbox) return;
    checkbox.checked = true;
    checkbox.dispatchEvent(new Event("change"));
    await nextTick();
    expect(onUpdateAutoPause).toHaveBeenCalledWith(true);
  });
});
