import { describe, expect, it } from "vitest";
import { defineComponent } from "vue";
import {
  adminPages,
  buildAdminPageRegistry,
  resolveAdminPage,
  type AdminPageModule,
} from "../registry";

const StubView = defineComponent({ template: "<div />" });

function makeModule(
  overrides: Partial<{
    id: string;
    name: string;
    path: string;
    order: number;
    isHome: boolean;
  }> = {},
): AdminPageModule {
  return {
    default: {
      id: overrides.id ?? "sample",
      name: overrides.name ?? "示例页",
      path: overrides.path ?? "/sample",
      order: overrides.order ?? 10,
      isHome: overrides.isHome,
      component: StubView,
    },
  };
}

describe("页面约定式注册表", () => {
  it("自动发现并按顺序注册现有 3 个管理端页面", () => {
    expect(
      adminPages.map((page) => ({
        id: page.id,
        name: page.name,
        path: page.path,
        order: page.order,
        isHome: Boolean(page.isHome),
      })),
    ).toEqual([
      {
        id: "dashboard",
        name: "调度首页",
        path: "/",
        order: 10,
        isHome: true,
      },
      {
        id: "stations",
        name: "站点管理",
        path: "/stations",
        order: 20,
        isHome: false,
      },
      {
        id: "dispatch-records",
        name: "调度记录",
        path: "/dispatch-records",
        order: 30,
        isHome: false,
      },
    ]);
  });

  it("按 order 升序排序，order 相同时按 id 字典序稳定排序", () => {
    const pages = buildAdminPageRegistry({
      "../views/c/page.ts": makeModule({
        id: "zeta",
        path: "/zeta",
        order: 20,
      }),
      "../views/b/page.ts": makeModule({
        id: "alpha",
        path: "/alpha",
        order: 20,
      }),
      "../views/a/page.ts": makeModule({
        id: "home",
        path: "/",
        order: 10,
        isHome: true,
      }),
    });

    expect(pages.map((page) => page.id)).toEqual(["home", "alpha", "zeta"]);
  });

  it("正确匹配路由、归一化尾斜杠，并对未知路径回退到默认首页", () => {
    expect(resolveAdminPage(adminPages, "/").id).toBe("dashboard");
    expect(resolveAdminPage(adminPages, "/stations").id).toBe("stations");
    expect(resolveAdminPage(adminPages, "/stations/").id).toBe("stations");
    expect(resolveAdminPage(adminPages, "/dispatch-records").id).toBe(
      "dispatch-records",
    );
    expect(resolveAdminPage(adminPages, "/not-found").id).toBe("dashboard");
    expect(resolveAdminPage(adminPages, "invalid-relative").id).toBe(
      "dashboard",
    );
  });

  it("重复 path 时抛出包含路径与来源文件的明确错误", () => {
    expect(() =>
      buildAdminPageRegistry({
        "../views/a/page.ts": makeModule({ id: "a", path: "/dup" }),
        "../views/b/page.ts": makeModule({ id: "b", path: "/dup/" }),
      }),
    ).toThrow(/重复的页面 path "\/dup".*a\/page\.ts.*b\/page\.ts/);
  });

  it("重复 id 时抛出包含标识与来源文件的明确错误", () => {
    expect(() =>
      buildAdminPageRegistry({
        "../views/a/page.ts": makeModule({ id: "same", path: "/a" }),
        "../views/b/page.ts": makeModule({ id: "same", path: "/b" }),
      }),
    ).toThrow(/重复的页面 id "same".*a\/page\.ts.*b\/page\.ts/);
  });

  it("多个 isHome 标记时抛出明确错误", () => {
    expect(() =>
      buildAdminPageRegistry({
        "../views/a/page.ts": makeModule({
          id: "a",
          path: "/",
          isHome: true,
        }),
        "../views/b/page.ts": makeModule({
          id: "b",
          path: "/b",
          isHome: true,
        }),
      }),
    ).toThrow(/isHome/);
  });

  it("空注册表、缺少默认导出或非法 path 时抛出明确错误", () => {
    expect(() => buildAdminPageRegistry({})).toThrow(/未发现任何已注册/);
    expect(() =>
      buildAdminPageRegistry({
        "../views/broken/page.ts": {},
      }),
    ).toThrow(/缺少默认导出/);
    expect(() =>
      buildAdminPageRegistry({
        "../views/bad-path/page.ts": makeModule({
          id: "bad",
          path: "stations",
        }),
      }),
    ).toThrow(/必须以 "\/" 开头/);
  });
});
