import { afterEach, describe, expect, it } from "vitest";
import { createApp, type App } from "vue";
import StationRidesChart from "./StationRidesChart.vue";
import type { StationRidePoint } from "../api/types";

function mountChart(props: {
  points: StationRidePoint[];
  loading?: boolean;
  error?: string | null;
}) {
  const container = document.createElement("div");
  const app = createApp(StationRidesChart, props);
  app.mount(container);
  return { container, app };
}

let mounted: { container: HTMLElement; app: App } | null = null;

afterEach(() => {
  mounted?.app.unmount();
  mounted = null;
});

describe("当天模拟借还曲线", () => {
  it("加载中显示读取占位", () => {
    mounted = mountChart({ points: [], loading: true });
    expect(
      mounted.container.querySelector('[role="status"]')?.textContent,
    ).toContain("读取中");
    expect(mounted.container.querySelector("table")).toBeNull();
  });

  it("请求失败时展示错误原因", () => {
    mounted = mountChart({
      points: [],
      error: "借还曲线读取失败（请求编号：req-1）",
    });
    expect(
      mounted.container.querySelector('[role="alert"]')?.textContent,
    ).toContain("借还曲线读取失败");
  });

  it("空数据时显示明确空态", () => {
    mounted = mountChart({ points: [] });
    expect(mounted.container.textContent).toContain("当天暂无模拟借还记录。");
    expect(mounted.container.querySelector("table")).toBeNull();
  });

  it("按仿真分钟升序渲染借出与归还，并汇总当天次数", () => {
    mounted = mountChart({
      points: [
        { simAt: "2026-12-21T08:05:00+08:00", out: 2, in: 1 },
        { simAt: "2026-12-21T08:00:00+08:00", out: 1, in: 0 },
      ],
    });
    const { container } = mounted;

    const rows = Array.from(container.querySelectorAll("tbody tr"));
    expect(rows).toHaveLength(2);
    const outValues = rows.map((row) =>
      row.querySelectorAll("td")[1]?.textContent?.trim(),
    );
    const inValues = rows.map((row) =>
      row.querySelectorAll("td")[2]?.textContent?.trim(),
    );
    expect(outValues).toEqual(["1", "2"]);
    expect(inValues).toEqual(["0", "1"]);

    const summary = container.querySelector(".summary")?.textContent ?? "";
    expect(summary).toContain("借出");
    expect(summary).toContain("3");
    expect(summary).toContain("归还");
    expect(summary).toContain("1");

    // jsdom 无真实布局与画布，图表宿主仍保留，且不应抛出异常。
    expect(
      container.querySelector('[data-testid="rides-chart-host"]'),
    ).not.toBeNull();
  });
});
