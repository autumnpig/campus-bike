package cn.campusbike.http;

import java.util.List;

/** 后端垂直切片页面路由贡献者。各业务域可声明独立的 Contributor Bean，由 {@link AdminPageRouteRegistry} 在启动时自动收集并校验。 */
@FunctionalInterface
public interface AdminPageRouteContributor {

  /** 返回该业务域负责的 GET 管理页面路径，路径必须以 {@code /} 开头且为小写 kebab-case。 */
  List<String> adminPagePaths();
}
