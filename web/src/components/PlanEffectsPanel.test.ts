import { afterEach, describe, expect, it } from "vitest";
import { createApp, type App } from "vue";
import type { PlanEffects } from "../api/types";
import PlanEffectsPanel from "./PlanEffectsPanel.vue";

/** MET-01 归因样例：总缺口 8 → 3、调度归因 8 → 0、RIDE -3、完成率 100%、里程 900 m。 */
const met01Effects: PlanEffects = {
  planId: "9001",
  baselineAt: "2026-12-21T08:00:00+08:00",
  finalAt: "2026-12-21T09:00:00+08:00",
  baselineShortageStations: 2,
  finalShortageStations: 1,
  attributableShortageStations: 0,
  baselineTotalGap: 8,
  finalTotalGap: 3,
  attributableTotalGap: 0,
  completionRate: 1,
  traveledM: 900,
  stations: [
    {
      stationId: "1",
      stationName: "文园西",
      baselineAt: "2026-12-21T08:00:00+08:00",
      finalAt: "2026-12-21T09:00:00+08:00",
      target: 12,
      baselineOnHand: 4,
      finalOnHand: 9,
      baselineGap: 8,
      finalGap: 3,
      planLoadDelta: 0,
      planUnloadDelta: 8,
      planNetDelta: 8,
      attributableFinalOnHand: 12,
      attributableFinalGap: 0,
      otherPlansNetDelta: 0,
      rideNetDelta: -3,
    },
  ],
};

let mounted: { container: HTMLElement; app: App } | null = null;

function mountPanel(props: {
  effects: PlanEffects | null;
  loading?: boolean;
  error?: string | null;
}) {
  const container = document.createElement("div");
  const app = createApp(PlanEffectsPanel, props);
  app.mount(container);
  mounted = { container, app };
  return container;
}

function normalized(text: string | null | undefined): string {
  return (text ?? "").replace(/\s+/g, " ").trim();
}

afterEach(() => {
  mounted?.app.unmount();
  mounted = null;
});

describe("PlanEffectsPanel 四项效果归因面板", () => {
  it("并列展示 MET-01 基线/终态/仅本方案归因指标与时刻", () => {
    const container = mountPanel({ effects: met01Effects });

    expect(normalized(container.textContent)).toContain("方案号：9001");
    expect(container.textContent).toContain("2026-12-21 08:00:00");
    expect(container.textContent).toContain("2026-12-21 09:00:00");

    const shortage = container.querySelector(
      '[data-metric="shortage-stations"]',
    );
    const shortageText = normalized(shortage?.textContent);
    expect(shortageText).toContain("缺车站数（座）");
    expect(shortageText).toContain("基线2");
    expect(shortageText).toContain("终态1");
    expect(shortageText).toContain("仅本方案归因0");

    const gap = container.querySelector('[data-metric="total-gap"]');
    const gapText = normalized(gap?.textContent);
    expect(gapText).toContain("总缺口（辆）");
    expect(gapText).toContain("基线8");
    expect(gapText).toContain("终态3");
    expect(gapText).toContain("仅本方案归因0");

    const completion = container.querySelector(
      '[data-metric="completion-rate"]',
    );
    expect(normalized(completion?.textContent)).toContain("100.0%");

    const mileage = container.querySelector('[data-metric="traveled-m"]');
    const mileageText = normalized(mileage?.textContent);
    expect(mileageText).toContain("900 m");
    expect(mileageText).toContain("已行驶去重总里程（米）");
  });

  it("逐站明细分开列示基线、本方案贡献、其他方案、骑行净变化与终态", () => {
    const container = mountPanel({ effects: met01Effects });
    const row = container.querySelector(
      '.station-effects-table tbody tr[data-station-id="1"]',
    );
    expect(row).not.toBeNull();
    const cells = Array.from(row!.querySelectorAll("td")).map((cell) =>
      normalized(cell.textContent),
    );
    expect(cells).toEqual([
      "文园西1",
      "4",
      "12",
      "8",
      "0",
      "8",
      "8",
      "0",
      "-3",
      "9",
      "3",
      "12",
      "0",
    ]);

    const headers = Array.from(
      container.querySelectorAll(".station-effects-table thead th"),
    ).map((header) => normalized(header.textContent));
    expect(headers).toContain("基线现存（辆）");
    expect(headers).toContain("目标（辆）");
    expect(headers).toContain("基线缺口（辆）");
    expect(headers).toContain("本方案装车贡献（辆）");
    expect(headers).toContain("本方案卸车贡献（辆）");
    expect(headers).toContain("本方案净变化（辆）");
    expect(headers).toContain("其他方案净变化（辆）");
    expect(headers).toContain("自然骑行净变化（辆）");
    expect(headers).toContain("终态现存（辆）");
    expect(headers).toContain("终态缺口（辆）");
  });

  it("展示读取中、错误与空数据状态", () => {
    const loading = mountPanel({ effects: null, loading: true });
    expect(loading.textContent).toContain("读取中…");
    mounted?.app.unmount();

    const errored = mountPanel({
      effects: null,
      loading: false,
      error: "方案未结算（请求编号：req-409）",
    });
    const alert = errored.querySelector('[role="alert"]');
    expect(alert?.textContent).toContain("req-409");
    mounted?.app.unmount();

    const empty = mountPanel({ effects: null });
    expect(empty.textContent).toContain("暂无效果归因数据");
    mounted = null;
  });
});
