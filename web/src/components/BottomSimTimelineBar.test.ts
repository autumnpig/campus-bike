import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { createApp, nextTick } from "vue";
import { ApiError } from "@/api/client";
import type { SimulationState } from "@/api/types";
import { dashboardHudState } from "@/stores/dashboardHudState";
import BottomSimTimelineBar from "./BottomSimTimelineBar.vue";
import {
  getSimulation,
  jumpSimulation,
  pauseSimulation,
  startSimulation,
  stepSimulation,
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

    expect(el.querySelector('[data-jump-time="08:40"]')?.textContent).toContain(
      "开馆",
    );
    expect(el.querySelector('[data-jump-time="11:40"]')?.textContent).toContain(
      "下课",
    );
  });

  it("早课结束后仅允许跳转到未来时刻", () => {
    const el = mountBar({ simAt: "2026-12-21T08:27:00+08:00" });
    expect(el.querySelector(".dock-peak-btn")?.textContent).toContain(
      "60× 继续播放",
    );
    expect(el.querySelector('[data-jump-time="07:40"]:disabled')).toBeTruthy();
    expect(el.querySelector('[data-jump-time="08:40"]:enabled')).toBeTruthy();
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

  it("版本冲突（2001）时重新读取 configVersion 并自动重试一次", async () => {
    vi.mocked(stepSimulation).mockRejectedValueOnce(
      new ApiError(409, "req-409", "版本已更新，请重新读取", 2001),
    );
    vi.mocked(getSimulation).mockResolvedValueOnce(
      baseState({ configVersion: 9 }),
    );
    vi.mocked(stepSimulation).mockResolvedValueOnce(
      baseState({ configVersion: 10, simAt: "2026-12-21T07:31:00+08:00" }),
    );
    const el = mountBar();

    el.querySelector<HTMLButtonElement>(".dock-btn")?.click();
    await flush();
    await flush();

    expect(stepSimulation).toHaveBeenCalledTimes(2);
    expect(vi.mocked(stepSimulation).mock.calls[0][0]).toMatchObject({
      ifMatch: 5,
    });
    expect(vi.mocked(stepSimulation).mock.calls[1][0]).toMatchObject({
      ifMatch: 9,
    });
    expect(getSimulation).toHaveBeenCalledTimes(1);
    expect(dashboardHudState.configVersion).toBe(10);
    expect(dashboardHudState.simAt).toBe("2026-12-21T07:31:00+08:00");
    expect(el.textContent).not.toContain("版本已更新");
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
