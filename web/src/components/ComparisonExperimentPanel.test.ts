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
      seed: 20261219,
      periodLabel: "07:30-09:30",
      scenarioVersion: "nuist-pukou-v1",
      totalBikes: 720,
      stationCount: 18,
      truckCount: 3,
      groups: [
        {
          key: "NO_DISPATCH",
          label: "无调度",
          borrowFailures: 42,
          returnFailures: 18,
          shortageMinutes: 190,
          movedBikes: 0,
          travelDistanceM: 0,
        },
        {
          key: "FIXED_SCHEDULE",
          label: "固定搬运",
          borrowFailures: 21,
          returnFailures: 9,
          shortageMinutes: 105,
          movedBikes: 48,
          travelDistanceM: 6400,
        },
        {
          key: "AUTO_DISPATCH",
          label: "自动调度",
          borrowFailures: 7,
          returnFailures: 2,
          shortageMinutes: 32,
          movedBikes: 62,
          travelDistanceM: 5800,
        },
      ],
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

    expect(runComparisonExperiment).toHaveBeenCalledTimes(1);
    const text = el.textContent ?? "";
    expect(text).toContain("无调度");
    expect(text).toContain("固定搬运（规则对照）");
    expect(text).toContain("自动调度");
    expect(text).toContain("42 次");
    expect(text).toContain("5800 m");
    expect(text).toContain("种子 20261219");
  });
});
