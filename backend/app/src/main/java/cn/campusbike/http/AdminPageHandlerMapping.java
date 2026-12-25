package cn.campusbike.http;

import jakarta.servlet.http.HttpServletRequest;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.Set;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.Ordered;
import org.springframework.http.server.PathContainer;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.handler.AbstractUrlHandlerMapping;
import org.springframework.web.servlet.mvc.method.RequestMappingInfo;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;
import org.springframework.web.util.pattern.PathPattern;
import org.springframework.web.util.pattern.PathPatternParser;

/**
 * 将注册表中的管理页路径映射到 {@link AdminPagesController}，不依赖控制器上的硬编码路径注解。
 *
 * <p>仅匹配 GET/HEAD 请求；顺序位于标准 RequestMappingHandlerMapping 之后，并在启动时显式校验注册表路径与已有 MVC
 * 控制器路径无冲突，冲突立即拒绝启动，避免静默遮蔽现有控制器或扩大公开白名单。
 */
@Component
public class AdminPageHandlerMapping extends AbstractUrlHandlerMapping
    implements SmartInitializingSingleton {
  /** 位于标准 RequestMappingHandlerMapping（order=0）之后、静态资源 HandlerMapping 之前。 */
  public static final int ORDER = Ordered.LOWEST_PRECEDENCE - 1000;

  private final AdminPageRouteRegistry registry;
  private final ObjectProvider<RequestMappingHandlerMapping> mvcMappings;

  @Autowired
  public AdminPageHandlerMapping(
      AdminPageRouteRegistry registry,
      AdminPagesController controller,
      ObjectProvider<RequestMappingHandlerMapping> mvcMappings) {
    this.registry = registry;
    this.mvcMappings = mvcMappings;
    registerAdminPageRoutes(registry, controller);
  }

  AdminPageHandlerMapping(AdminPageRouteRegistry registry, AdminPagesController controller) {
    this.registry = registry;
    this.mvcMappings = null;
    registerAdminPageRoutes(registry, controller);
  }

  private void registerAdminPageRoutes(
      AdminPageRouteRegistry registry, AdminPagesController controller) {
    setOrder(ORDER);
    for (String path : registry.paths()) {
      if (getHandlerMap().containsKey(path)) {
        throw new IllegalStateException("管理页路由重复注册: " + path);
      }
      registerHandler(path, controller);
    }
  }

  @Override
  protected Object getHandlerInternal(HttpServletRequest request) throws Exception {
    String method = request.getMethod();
    if (!"GET".equals(method) && !"HEAD".equals(method)) {
      return null;
    }
    return super.getHandlerInternal(request);
  }

  @Override
  public void afterSingletonsInstantiated() {
    if (mvcMappings == null) {
      return;
    }
    RequestMappingHandlerMapping mvc = mvcMappings.getIfAvailable();
    if (mvc != null) {
      validateNoMvcConflicts(mvc.getHandlerMethods().keySet());
    }
  }

  void validateNoMvcConflicts(Collection<RequestMappingInfo> mvcInfos) {
    Set<String> conflicts = new LinkedHashSet<>();
    PathPatternParser parser = PathPatternParser.defaultInstance;
    for (RequestMappingInfo info : mvcInfos) {
      for (String pattern : info.getPatternValues()) {
        PathPattern mvcPattern;
        try {
          mvcPattern = parser.parse(pattern);
        } catch (IllegalArgumentException ignored) {
          for (String pagePath : registry.paths()) {
            if (pagePath.equals(pattern)) {
              conflicts.add(pagePath + " <-> " + pattern);
            }
          }
          continue;
        }
        for (String pagePath : registry.paths()) {
          if (mvcPattern.matches(PathContainer.parsePath(pagePath))) {
            conflicts.add(pagePath + " <-> " + pattern);
          }
        }
      }
    }
    if (!conflicts.isEmpty()) {
      throw new IllegalStateException("管理页路由与现有 MVC 控制器路径冲突，拒绝启动: " + String.join(", ", conflicts));
    }
  }
}
