import { describe, expect, it } from "vitest";
import { createApp } from "vue";
import ServiceStatus from "./ServiceStatus.vue";

describe("服务状态", () => {
  it.each([
    ["checking", "正在检查服务状态"],
    ["ready", "服务已就绪"],
    ["unavailable", "服务暂不可用"],
  ] as const)("显示 %s 的状态说明", (state, message) => {
    const container = document.createElement("div");
    const app = createApp(ServiceStatus, { state });
    app.mount(container);
    expect(container.querySelector('[role="status"]')?.textContent).toBe(
      message,
    );
    app.unmount();
  });

  it("展示构建版本号、构建时间与场景版本", () => {
    const container = document.createElement("div");
    const app = createApp(ServiceStatus, {
      state: "ready",
      buildVersion: "1.2.3",
      buildTime: "2026-12-26 00:05",
      scenarioVersion: "nuist-pukou-v1",
    });
    app.mount(container);
    const meta = container.querySelector('[data-testid="build-version-meta"]');
    expect(meta?.textContent).toContain("v1.2.3");
    expect(meta?.textContent).toContain("2026-12-26 00:05");
    expect(meta?.textContent).toContain("nuist-pukou-v1");
    app.unmount();
  });
});
