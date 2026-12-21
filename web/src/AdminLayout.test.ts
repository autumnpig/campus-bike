import { afterEach, describe, expect, it, vi } from "vitest";
import { createApp } from "vue";
import AdminLayout from "./AdminLayout.vue";

function mountLayout(path: string, onLogout = vi.fn()) {
  const container = document.createElement("div");
  const app = createApp(AdminLayout, {
    username: "admin",
    path,
    busy: false,
    onLogout,
  });
  app.mount(container);
  return { container, app, onLogout };
}

let mounted: ReturnType<typeof mountLayout> | null = null;

afterEach(() => {
  mounted?.app.unmount();
  mounted = null;
});

describe("管理端根壳", () => {
  it("首页挂载顶部仿真栏占位、导航与调度首页占位", () => {
    mounted = mountLayout("/");
    const { container, onLogout } = mounted;

    expect(container.querySelector("h1")?.textContent).toBe("调度首页");
    expect(
      container.querySelector('[aria-label="仿真运行状态"]'),
    ).not.toBeNull();
    expect(container.querySelector("section h2")?.textContent).toBe("校园地图");
    expect(container.textContent).toContain("暂无任务。");

    const links = Array.from(container.querySelectorAll("nav a"));
    expect(links.map((link) => link.textContent?.trim())).toEqual([
      "调度首页",
      "站点管理",
      "调度记录",
    ]);
    expect(links[0]?.getAttribute("aria-current")).toBe("page");

    container.querySelector("button")?.click();
    expect(onLogout).toHaveBeenCalledTimes(1);
  });

  it("站点管理路由挂载站点管理占位", () => {
    mounted = mountLayout("/stations");
    const { container } = mounted;

    expect(container.querySelector("h1")?.textContent).toBe("站点管理");
    expect(container.textContent).toContain("暂无站点。");
    expect(
      container
        .querySelector('nav a[aria-current="page"]')
        ?.textContent?.trim(),
    ).toBe("站点管理");
  });

  it("调度记录路由挂载调度记录占位", () => {
    mounted = mountLayout("/dispatch-records");
    const { container } = mounted;

    expect(container.querySelector("h1")?.textContent).toBe("调度记录");
    expect(container.textContent).toContain("暂无调度记录。");
    expect(
      container
        .querySelector('nav a[aria-current="page"]')
        ?.textContent?.trim(),
    ).toBe("调度记录");
  });
});
