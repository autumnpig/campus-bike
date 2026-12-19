import { mount } from "@vue/test-utils";
import { describe, expect, it } from "vitest";
import ServiceStatus from "./ServiceStatus.vue";

describe("服务状态", () => {
  it.each([
    ["checking", "正在检查服务状态"],
    ["ready", "服务已就绪"],
    ["unavailable", "服务暂不可用"],
  ] as const)("显示 %s 的状态说明", (state, message) => {
    const component = mount(ServiceStatus, { props: { state } });
    expect(component.get('[role="status"]').text()).toBe(message);
    component.unmount();
  });
});
