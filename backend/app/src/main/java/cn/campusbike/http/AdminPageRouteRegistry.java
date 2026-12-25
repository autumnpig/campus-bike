package cn.campusbike.http;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

/** 管理页面路由注册表。启动时自动收集全部 {@link AdminPageRouteContributor} Bean，校验路径格式合法、未被保留路径占用且无重复冲突。 */
@Component
public class AdminPageRouteRegistry {
  private static final int MAX_PATH_LENGTH = 64;
  private static final Pattern VALID_PATH =
      Pattern.compile("^/[a-z0-9]+(?:-[a-z0-9]+)*(?:/[a-z0-9]+(?:-[a-z0-9]+)*)*$");
  private static final Set<String> RESERVED_EXACT_PATHS = Set.of("/", "/index.html");
  private static final Set<String> RESERVED_PREFIXES = Set.of("/api/", "/assets/");
  private static final Set<String> RESERVED_EXACT_PREFIXES = Set.of("/api", "/assets");

  private final Set<String> paths;

  public AdminPageRouteRegistry(List<AdminPageRouteContributor> contributors) {
    this.paths = Collections.unmodifiableSet(collect(contributors));
  }

  /** 返回按 Contributor 声明顺序排列的只读管理页路径集合。 */
  public Set<String> paths() {
    return paths;
  }

  public boolean isAdminPage(String path) {
    return paths.contains(path);
  }

  private static Set<String> collect(List<AdminPageRouteContributor> contributors) {
    Map<String, String> ownerByPath = new LinkedHashMap<>();
    if (contributors == null) {
      return Set.of();
    }
    for (AdminPageRouteContributor contributor : contributors) {
      if (contributor == null) {
        throw new IllegalStateException("管理页路由贡献者不能为空");
      }
      String owner = contributor.getClass().getSimpleName();
      List<String> declared = contributor.adminPagePaths();
      if (declared == null) {
        throw new IllegalStateException("管理页路由贡献者 " + owner + " 返回了空路由列表");
      }
      for (String path : declared) {
        validateFormat(path, owner);
        String existingOwner = ownerByPath.putIfAbsent(path, owner);
        if (existingOwner != null) {
          throw new IllegalStateException(
              "管理页路由重复: " + path + "（贡献者: " + existingOwner + ", " + owner + "）");
        }
      }
    }
    return new LinkedHashSet<>(ownerByPath.keySet());
  }

  private static void validateFormat(String path, String owner) {
    if (path == null || path.isBlank()) {
      throw new IllegalStateException("管理页路由不能为空（贡献者: " + owner + "）");
    }
    if (path.length() > MAX_PATH_LENGTH) {
      throw new IllegalStateException(
          "管理页路由过长: " + path + "（贡献者: " + owner + "，上限 " + MAX_PATH_LENGTH + "）");
    }
    if (RESERVED_EXACT_PATHS.contains(path)
        || RESERVED_EXACT_PREFIXES.contains(path)
        || RESERVED_PREFIXES.stream().anyMatch(path::startsWith)) {
      throw new IllegalStateException("管理页路由不得占用静态资源或接口保留路径: " + path + "（贡献者: " + owner + "）");
    }
    if (!VALID_PATH.matcher(path).matches()) {
      throw new IllegalStateException(
          "管理页路由格式非法: " + path + "（贡献者: " + owner + "，需匹配 " + VALID_PATH.pattern() + "）");
    }
  }
}
