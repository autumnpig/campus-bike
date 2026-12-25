import type { Component } from "vue";

export interface AdminPageDefinition {
  /** 唯一页面标识，例如 "dashboard"、"stations"。 */
  readonly id: string;
  /** 导航与页面 h1 标题，例如 "调度首页"。 */
  readonly name: string;
  /** 浏览器路由路径，例如 "/"、"/stations"。 */
  readonly path: string;
  /** 导航排序权重（升序）；相同时按 id 字典序稳定排序。 */
  readonly order: number;
  /** 是否作为默认首页与未知路由回退页（全局最多允许一个）。 */
  readonly isHome?: boolean;
  /** 页面根组件。 */
  readonly component: Component;
}

export interface AdminPageModule {
  readonly default?: AdminPageDefinition;
}

function normalizeRoutePath(rawPath: string): string {
  const trimmed = rawPath.trim();
  if (!trimmed.startsWith("/")) {
    throw new Error(`页面路由路径必须以 "/" 开头：${JSON.stringify(rawPath)}`);
  }
  if (trimmed.length > 1 && trimmed.endsWith("/")) {
    return trimmed.replace(/\/+$/, "") || "/";
  }
  return trimmed;
}

function assertValidDefinition(
  source: string,
  definition: AdminPageDefinition | undefined,
): AdminPageDefinition {
  if (!definition || typeof definition !== "object") {
    throw new Error(`页面注册模块缺少默认导出 AdminPageDefinition：${source}`);
  }
  if (typeof definition.id !== "string" || !definition.id.trim()) {
    throw new Error(`页面注册模块缺少有效的 id：${source}`);
  }
  if (typeof definition.name !== "string" || !definition.name.trim()) {
    throw new Error(`页面注册模块缺少有效的 name：${source}`);
  }
  if (typeof definition.path !== "string") {
    throw new Error(`页面注册模块缺少有效的 path：${source}`);
  }
  if (
    typeof definition.order !== "number" ||
    !Number.isFinite(definition.order)
  ) {
    throw new Error(`页面注册模块缺少有效的 order：${source}`);
  }
  if (!definition.component) {
    throw new Error(`页面注册模块缺少有效的 component：${source}`);
  }

  return {
    ...definition,
    id: definition.id.trim(),
    name: definition.name.trim(),
    path: normalizeRoutePath(definition.path),
  };
}

/**
 * 校验并构建按 order 升序排列的页面注册表。
 * 遇到重复 id、重复 path 或多个 isHome 时立即抛出明确错误。
 */
export function buildAdminPageRegistry(
  modules: Record<string, AdminPageModule>,
): AdminPageDefinition[] {
  const idSources = new Map<string, string>();
  const pathSources = new Map<string, string>();
  let homeSource: string | null = null;
  const pages: AdminPageDefinition[] = [];

  for (const [source, mod] of Object.entries(modules)) {
    const page = assertValidDefinition(source, mod?.default);

    const existingIdSource = idSources.get(page.id);
    if (existingIdSource) {
      throw new Error(
        `重复的页面 id "${page.id}"：${existingIdSource} 与 ${source}`,
      );
    }
    idSources.set(page.id, source);

    const existingPathSource = pathSources.get(page.path);
    if (existingPathSource) {
      throw new Error(
        `重复的页面 path "${page.path}"：${existingPathSource} 与 ${source}`,
      );
    }
    pathSources.set(page.path, source);

    if (page.isHome) {
      if (homeSource) {
        throw new Error(
          `只允许一个默认首页 (isHome: true)：${homeSource} 与 ${source}`,
        );
      }
      homeSource = source;
    }

    pages.push(page);
  }

  if (pages.length === 0) {
    throw new Error("未发现任何已注册的管理端页面模块（views/**/page.ts）");
  }

  return pages.sort((a, b) => a.order - b.order || a.id.localeCompare(b.id));
}

/** 根据当前路径匹配页面；未知路径回退到 isHome 页面、"/" 或首项。 */
export function resolveAdminPage(
  pages: readonly AdminPageDefinition[],
  path: string,
): AdminPageDefinition {
  if (pages.length === 0) {
    throw new Error("页面注册表为空，无法解析路由");
  }
  const normalized = path.trim().startsWith("/")
    ? normalizeRoutePath(path)
    : "/";
  return (
    pages.find((page) => page.path === normalized) ??
    pages.find((page) => page.isHome) ??
    pages.find((page) => page.path === "/") ??
    pages[0]
  );
}

const discoveredModules = import.meta.glob<AdminPageModule>(
  "../views/**/page.ts",
  { eager: true },
);

export const adminPages: readonly AdminPageDefinition[] =
  buildAdminPageRegistry(discoveredModules);
