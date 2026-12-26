import { afterEach, describe, expect, it, vi } from "vitest";
import { createApp, nextTick } from "vue";
import { runComparisonExperiment } from "@/api/reporting";
import ComparisonExperimentPanel from "./ComparisonExperimentPanel.vue";

vi.mock("@/api/reporting", () => ({
  runComparisonExperiment: vi.fn(),
}));

let mounted: { app: ReturnType<typeof createApp>; el: HTMLElement } | null =
  null;

afterEach(() => {
  mounted?.app.unmount();
  mounted?.el.remove();
  mounted = null;
  vi.clearAllMocks();
});

async function flush() {
  await Promise.resolve();
  await nextTick();
  await new Promise((r) => setTimeout(r, 0));
  await nextTick();
}

describe("ComparisonExperimentPanel", () => {
  it("触发三组同条件对照实验并展示无调度/固定搬运/自动调度及局限说明", async () => {
    vi.mocked(runComparisonExperiment).mockResolvedValue({
      conditions: {
        seed: 20261219,
        windowStart: "2026-12-21T07:30:00+08:00",
        windowEnd: "2026-12-21T08:30:00+08:00",
        windowMinutes: 60,
        initialBikesTotal: 720,
        stationCount: 18,
        truckCount: 3,
        truckCapacityTotal: 60,
        scenarioVersion: "nuist-pukou-v1",
        fixedRebalanceRule: "每 10 分钟固定搬运",
        autoDispatchRule: "Dijkstra 最短路径 + 多趟贪心",
        metricDefinitions: "shortageMinutes 累计分钟数",
      },
      scenarios: [
        {
          key: "NO_DISPATCH",
          label: "无调度",
          algorithmNote: "不派车",
          borrowFailures: 42,
          returnFailures: 18,
          shortageMinutes: 190,
          relocatedBikes: 0,
          truckDistanceMeters: 0,
          finalAtStation: 720,
          finalInTransit: 0,
          stations: [],
        },
        {
          key: "FIXED_REBALANCE",
          label: "固定搬运",
          algorithmNote: "固定规则",
          borrowFailures: 21,
          returnFailures: 9,
          shortageMinutes: 105,
          relocatedBikes: 48,
          truckDistanceMeters: 6400,
          finalAtStation: 720,
          finalInTransit: 0,
          stations: [],
        },
        {
          key: "AUTO_DISPATCH",
          label: "自动调度",
          algorithmNote: "Dijkstra 最短路径 + 多趟贪心",
          borrowFailures: 7,
          returnFailures: 2,
          shortageMinutes: 32,
          relocatedBikes: 62,
          truckDistanceMeters: 5800,
          finalAtStation: 720,
          finalInTransit: 0,
          stations: [],
        },
      ],
      stations: [],
      unimprovedStations: [],
      capacityLimitedStations: ["S01"],
      limitationsNote: "贪心不保证全局最优",
    });

    const el = document.createElement("div");
    document.body.appendChild(el);
    const app = createApp(ComparisonExperimentPanel);
    app.mount(el);
    mounted = { app, el };

    expect(
      el.querySelector('[data-testid="algorithm-limitation-note"]')
        ?.textContent,
    ).toContain("不宣称全局最优");

    el.querySelector<HTMLButtonElement>(
      '[data-testid="run-comparison-btn"]',
    )?.click();
    await flush();

    expect(runComparisonExperiment).toHaveBeenCalledWith({
      seed: 20261219,
      windowStart: "07:30",
      windowEnd: "08:30",
    });
    const text = el.textContent ?? "";
    expect(text).toContain("无调度");
    expect(text).toContain("固定搬运（规则对照）");
    expect(text).toContain("自动调度");
    expect(text).toContain("42 次");
    expect(text).toContain("5800 m");
    expect(text).toContain("种子 20261219");
    expect(text).toContain("S01");
    expect(text).toContain("自动调度期间曾低于目标或发生借还失败的站点：S01");
    expect(text).not.toContain("运力受限/仍有失败站点");
  });
});
