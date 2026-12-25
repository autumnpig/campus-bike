package cn.campusbike.http;

import java.util.List;
import org.springframework.stereotype.Component;

/** 现有管理页面的默认路由贡献者，路径与行为与改造前完全一致。 */
@Component
public class DefaultAdminPageRouteContributor implements AdminPageRouteContributor {
  static final List<String> DEFAULT_PATHS = List.of("/stations", "/dispatch-records");

  @Override
  public List<String> adminPagePaths() {
    return DEFAULT_PATHS;
  }
}
