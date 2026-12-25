package cn.campusbike.http;

import org.springframework.core.Ordered;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.handler.AbstractUrlHandlerMapping;

/** 将注册表中的管理页路径映射到 {@link AdminPagesController}，不依赖控制器上的硬编码路径注解。 */
@Component
public class AdminPageHandlerMapping extends AbstractUrlHandlerMapping {
  public static final int ORDER = Ordered.HIGHEST_PRECEDENCE + 50;

  public AdminPageHandlerMapping(AdminPageRouteRegistry registry, AdminPagesController controller) {
    setOrder(ORDER);
    for (String path : registry.paths()) {
      if (getHandlerMap().containsKey(path)) {
        throw new IllegalStateException("管理页路由重复注册: " + path);
      }
      registerHandler(path, controller);
    }
  }
}
