import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { createApp, defineComponent, h, nextTick, ref } from "vue";
import type { SimulationRoundItem, SimulationRoundPage } from "../api/types";
import { listSimulationRounds } from "../api/simulation";
import RoundReplayBar from "./RoundReplayBar.vue";

vi.mock("../api/simulation", () => ({
  listSimulationRounds: vi.fn(),
}));

const activeRound: SimulationRoundItem = {
  roundId: "100",
  active: true,
  scenarioVersion: "nuist-pukou-v1",
  seed: 20261219,
  clock: "PAUSED",
  simAt: "2026-12-21T09:00:00+08:00",
  startAt: "2026-12-21T07:00:00+08:00",
  createdAt: "2026-12-21T06:55:00+08:00",
};

const archivedRound: SimulationRoundItem = {
  roundId: "101",
  active: false,
  scenarioVersion: "nuist-pukou-v1",
  seed: 20261219,
  clock: "STOPPED",
  simAt: "2026-12-20T09:00:00+08:00",
  startAt: "2026-12-20T07:00:00+08:00",
  createdAt: "2026-12-20T06:55:00+08:00",
};

function roundsPage(): SimulationRoundPage {
  return {
    page: 1,
    size: 100,
    total: 2,
    items: [activeRound, archivedRound],
  };
}

interface BarProps {
  replayRoundId?: string | null;
  replayPlanId?: string | null;
  replaySimAt?: string | null;
  minSimAt?: string | null;
  maxSimAt?: string | null;
}

interface EmittedEvent {
  type: "select-round" | "step-change" | "exit-replay";
  payload?: unknown;
}

async function flush(): Promise<void> {
  for (let index = 0; index < 6; index += 1) {
    await Promise.resolve();
    await nextTick();
  }
}

function normalized(text: string | null | undefined): string {
  return (text ?? "").replace(/\s+/g, " ").trim();
}

let mounted: {
  container: HTMLElement;
  app: ReturnType<typeof createApp>;
  events: EmittedEvent[];
  update: (next: BarProps) => Promise<void>;
} | null = null;

function mountBar(initialProps: BarProps = {}) {
  const events: EmittedEvent[] = [];
  const propsRef = ref<BarProps>({ ...initialProps });
  const wrapper = defineComponent({
    setup() {
      return () =>
        h(RoundReplayBar, {
          ...propsRef.value,
          "onSelect-round": (roundId: string) =>
            events.push({ type: "select-round", payload: roundId }),
          "onStep-change": (simAt: string) =>
            events.push({ type: "step-change", payload: simAt }),
          "onExit-replay": () => events.push({ type: "exit-replay" }),
        });
    },
  });
  const container = document.createElement("div");
  document.body.appendChild(container);
  const app = createApp(wrapper);
  app.mount(container);
  mounted = {
    container,
    app,
    events,
    update: async (next: BarProps) => {
      propsRef.value = { ...propsRef.value, ...next };
      await flush();
    },
  };
  return mounted;
}

function findButton(container: HTMLElement, label: string): HTMLButtonElement {
  const target = Array.from(container.querySelectorAll("button")).find(
    (button) => normalized(button.textContent) === label,
  );
  if (!(target instanceof HTMLButtonElement)) {
    throw new Error(`未找到按钮：${label}`);
  }
  return target;
}

beforeEach(() => {
  vi.mocked(listSimulationRounds).mockReset();
  vi.mocked(listSimulationRounds).mockResolvedValue(roundsPage());
});

afterEach(() => {
  mounted?.app.unmount();
  mounted?.container.remove();
  mounted = null;
  document.body.innerHTML = "";
  vi.useRealTimers();
});

describe("RoundReplayBar 历史轮次回放控制条", () => {
  it("展示当前活动轮次与历史归档轮次，选择归档发出 select-round", async () => {
    const view = mountBar();
    await flush();

    expect(listSimulationRounds).toHaveBeenCalledTimes(1);
    expect(normalized(view.container.textContent)).toContain(
      "当前为活动轮次；选择历史归档轮次进入只读回放。",
    );

    const select = view.container.querySelector<HTMLSelectElement>(
      'select[name="replayRound"]',
    );
    expect(select).not.toBeNull();
    expect(Array.from(select!.options).map((option) => option.value)).toEqual([
      "100",
      "101",
    ]);
    expect(select!.value).toBe("100");
    expect(normalized(select!.textContent)).toContain("当前活动轮次");
    expect(normalized(select!.textContent)).toContain("历史归档");

    select!.value = "101";
    select!.dispatchEvent(new Event("change", { bubbles: true }));
    await flush();

    expect(view.events).toEqual([{ type: "select-round", payload: "101" }]);
    // 未进入回放前不渲染回放控制按钮。
    expect(view.container.querySelector(".replay-banner")).toBeNull();
  });

  it("回放模式标识只读、轮次、方案号与时刻，并步进发出 step-change", async () => {
    const view = mountBar({
      replayRoundId: "101",
      replayPlanId: "9001",
      replaySimAt: "2026-12-20T07:30:00+08:00",
      minSimAt: "2026-12-20T07:30:00+08:00",
      maxSimAt: "2026-12-20T07:32:00+08:00",
    });
    await flush();

    const banner = normalized(
      view.container.querySelector(".replay-banner")?.textContent,
    );
    expect(banner).toContain("历史回放（只读）");
    expect(banner).toContain("回放轮次：101");
    expect(banner).toContain("回放方案号：9001");
    expect(banner).toContain("当前步进时刻：");
    expect(banner).toContain("2026-12-20 07:30:00");

    const prev = findButton(view.container, "上一步");
    const next = findButton(view.container, "下一步");
    const play = findButton(view.container, "播放");
    const pause = findButton(view.container, "暂停");
    expect(prev.disabled).toBe(true);
    expect(next.disabled).toBe(false);
    expect(play.disabled).toBe(false);
    expect(pause.disabled).toBe(true);

    next.click();
    await flush();
    expect(view.events).toEqual([
      { type: "step-change", payload: "2026-12-20T07:31:00+08:00" },
    ]);

    await view.update({
      replaySimAt: "2026-12-20T07:31:00+08:00",
    });
    expect(prev.disabled).toBe(false);
    prev.click();
    await flush();
    expect(view.events[1]).toEqual({
      type: "step-change",
      payload: "2026-12-20T07:30:00+08:00",
    });

    // 到达终点后下一步与播放禁用。
    await view.update({ replaySimAt: "2026-12-20T07:32:00+08:00" });
    expect(findButton(view.container, "下一步").disabled).toBe(true);
    expect(findButton(view.container, "播放").disabled).toBe(true);
    expect(normalized(view.container.textContent)).toContain("已到达回放终点");
  });

  it("播放按仿真秒推进并在到达终点后自动暂停，暂停停止定时步进", async () => {
    vi.useFakeTimers();
    const view = mountBar({
      replayRoundId: "101",
      replayPlanId: "9001",
      replaySimAt: "2026-12-20T07:30:00+08:00",
      minSimAt: "2026-12-20T07:30:00+08:00",
      maxSimAt: "2026-12-20T07:32:00+08:00",
    });
    await flush();

    findButton(view.container, "播放").click();
    await flush();
    expect(findButton(view.container, "暂停").disabled).toBe(false);

    await vi.advanceTimersByTimeAsync(800);
    await flush();
    expect(view.events).toEqual([
      { type: "step-change", payload: "2026-12-20T07:31:00+08:00" },
    ]);

    await vi.advanceTimersByTimeAsync(800);
    await flush();
    expect(view.events[1]).toEqual({
      type: "step-change",
      payload: "2026-12-20T07:32:00+08:00",
    });
    expect(findButton(view.container, "暂停").disabled).toBe(true);
    // 父组件收到终点 step-change 后播放与下一步禁用。
    await view.update({ replaySimAt: "2026-12-20T07:32:00+08:00" });
    expect(findButton(view.container, "播放").disabled).toBe(true);

    // 无后续定时器触发。
    await vi.advanceTimersByTimeAsync(1600);
    await flush();
    expect(view.events).toHaveLength(2);
  });

  it("点击退出回放发出 exit-replay，退出后回到活动轮次界面", async () => {
    const view = mountBar({
      replayRoundId: "101",
      replayPlanId: "9001",
      replaySimAt: "2026-12-20T07:30:00+08:00",
      minSimAt: "2026-12-20T07:30:00+08:00",
      maxSimAt: "2026-12-20T07:32:00+08:00",
    });
    await flush();

    findButton(view.container, "退出回放").click();
    await flush();
    expect(view.events).toEqual([{ type: "exit-replay" }]);

    await view.update({
      replayRoundId: null,
      replayPlanId: null,
      replaySimAt: null,
      minSimAt: null,
      maxSimAt: null,
    });
    expect(view.container.querySelector(".replay-banner")).toBeNull();
    expect(normalized(view.container.textContent)).toContain("当前为活动轮次");
  });

  it("轮次列表读取失败时优雅降级且不抛未捕获异常", async () => {
    vi.mocked(listSimulationRounds).mockRejectedValue(
      new Error("network down"),
    );
    const view = mountBar();
    await flush();
    expect(view.container.textContent).toContain("暂无轮次");
    expect(view.container.textContent).toContain("轮次列表读取失败");
  });
});
