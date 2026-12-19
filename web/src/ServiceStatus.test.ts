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
});
