package cn.campusbike.http;

import static org.assertj.core.api.Assertions.assertThat;

import cn.campusbike.identity.api.IdentitySecurity;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.util.AntPathMatcher;

class AdminPageSecurityWhitelistTest {
  private static final AntPathMatcher PATHS = new AntPathMatcher();

  @Test
  void defaultWhitelistPreservesEveryLegacyPermittedGetPath() {
    AdminPageRouteRegistry registry =
        new AdminPageRouteRegistry(List.of(new DefaultAdminPageRouteContributor()));

    assertThat(IdentitySecurity.permittedGetPaths(registry))
        .containsExactly(
            "/api/v1/health",
            "/api/v1/auth/csrf",
            "/",
            "/index.html",
            "/assets/**",
            "/stations",
            "/dispatch-records");
  }

  @Test
  void discoveredPageRoutesAreMappedAndWhitelistedConsistently() {
    AdminPageRouteRegistry registry =
        new AdminPageRouteRegistry(
            List.of(
                new DefaultAdminPageRouteContributor(), () -> List.of("/reports", "/ops/board")));
    AdminPageHandlerMapping mapping =
        new AdminPageHandlerMapping(registry, new AdminPagesController());
    List<String> whitelist = IdentitySecurity.permittedGetPaths(registry);

    Set<String> mappedPaths = mapping.getHandlerMap().keySet();
    assertThat(mappedPaths).containsExactlyInAnyOrderElementsOf(registry.paths());
    for (String path : registry.paths()) {
      assertThat(whitelist).as("whitelist must include %s", path).contains(path);
      assertThat(mappedPaths).as("handler mapping must include %s", path).contains(path);
      assertThat(whitelist.stream().anyMatch(pattern -> PATHS.match(pattern, path)))
          .as("permitted GET pattern must match %s", path)
          .isTrue();
    }
    assertThat(whitelist).doesNotHaveDuplicates();
  }

  @Test
  void whitelistNeverOpensBusinessApiOrCatchAllWildcards() {
    AdminPageRouteRegistry registry =
        new AdminPageRouteRegistry(
            List.of(new DefaultAdminPageRouteContributor(), () -> List.of("/reports")));
    List<String> whitelist = IdentitySecurity.permittedGetPaths(registry);

    assertThat(whitelist).doesNotContain("/api/**", "/api/v1/**", "/**");
    assertThat(whitelist.stream().filter(path -> path.contains("*"))).containsExactly("/assets/**");
    for (String pattern : whitelist) {
      if (!pattern.startsWith("/api/v1/")) {
        assertThat(PATHS.match(pattern, "/api/v1/tasks")).as(pattern).isFalse();
      }
    }
  }
}
