import { afterEach, describe, expect, it, vi } from "vitest";
import { createApp, nextTick } from "vue";
import type { SimulationMovementItem } from "@/api/types";
import MovementLedgerPanel from "./MovementLedgerPanel.vue";

const sampleMovements: SimulationMovementItem[] = [
  {
    id: "m1",
    kind: "STUDENT_BORROW",
    stationId: "1",
    stationName: "文园站",
    delta: -1,
    simAt: "2026-12-21T07:40:00+08:00",
  },
  {
    id: "m2",
    kind: "STUDENT_RETURN",
    stationId: "2",
    stationName: "明德楼站",
    delta: 1,
    simAt: "2026-12-21T07:41:00+08:00",
  },
  {
    id: "m3",
    kind: "DISPATCH_LOAD",
    stationId: "3",
    stationName: "东苑站",
    truckCode: "C01",
    taskId: "t-100",
    delta: -12,
    simAt: "2026-12-21T07:42:00+08:00",
  },
  {
    id: "m4",
    kind: "DISPATCH_UNLOAD",
    stationId: "1",
    stationName: "文园站",
    truckCode: "C01",
    taskId: "t-100",
    delta: 12,
    simAt: "2026-12-21T07:45:00+08:00",
  },
];

let mounted: { app: ReturnType<typeof createApp>; el: HTMLElement } | null =
  null;

afterEach(() => {
  mounted?.app.unmount();
  mounted?.el.remove();
  mounted = null;
});

describe("MovementLedgerPanel", () => {
  it("分开展示学生借还记录与调度运输记录，点击可定位站点或任务", async () => {
    const onSelectStation = vi.fn();
    const onSelectTask = vi.fn();
    const el = document.createElement("div");
    document.body.appendChild(el);
    const app = createApp(MovementLedgerPanel, {
      movements: sampleMovements,
      onSelectStation,
      onSelectTask,
    });
    app.mount(el);
    mounted = { app, el };

    const studentText =
      el.querySelector('[data-testid="student-ledger-list"]')?.textContent ??
      "";
    expect(studentText).toContain("学生借车 −1");
    expect(studentText).toContain("学生还车 +1");
    expect(studentText).not.toContain("调度装车");

    el.querySelector<HTMLButtonElement>(
      '[data-testid="student-ledger-list"] button',
    )?.click();
    expect(onSelectStation).toHaveBeenCalledWith("1");

    el.querySelector<HTMLButtonElement>(
      '[data-testid="ledger-tab-dispatch"]',
    )?.click();
    await nextTick();

    const dispatchText =
      el.querySelector('[data-testid="dispatch-ledger-list"]')?.textContent ??
      "";
    expect(dispatchText).toContain("调度装车 −12");
    expect(dispatchText).toContain("调度卸车 +12");

    el.querySelector<HTMLButtonElement>(
      '[data-testid="dispatch-ledger-list"] button',
    )?.click();
    expect(onSelectStation).toHaveBeenCalledWith("3");
    expect(onSelectTask).toHaveBeenCalledWith("t-100");
  });
});
