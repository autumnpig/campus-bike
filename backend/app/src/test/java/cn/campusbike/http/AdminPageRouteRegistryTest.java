package cn.campusbike.http;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class AdminPageRouteRegistryTest {

  @Test
  void discoversRoutesFromAllContributorsInDeclarationOrder() {
    AdminPageRouteRegistry registry =
        new AdminPageRouteRegistry(
            List.of(
                new DefaultAdminPageRouteContributor(),
                () -> List.of("/dispatch-records-extra", "/reports/daily")));

    assertThat(registry.paths())
        .containsExactly(
            "/stations", "/dispatch-records", "/dispatch-records-extra", "/reports/daily");
    assertThat(registry.isAdminPage("/stations")).isTrue();
    assertThat(registry.isAdminPage("/unknown")).isFalse();
  }

  @Test
  void defaultContributorKeepsAllExistingAdminPagePaths() {
    assertThat(new DefaultAdminPageRouteContributor().adminPagePaths())
        .containsExactly("/stations", "/dispatch-records");
  }

  @Test
  void returnsUnmodifiablePathView() {
    AdminPageRouteRegistry registry =
        new AdminPageRouteRegistry(List.of(new DefaultAdminPageRouteContributor()));
    Set<String> paths = registry.paths();

    assertThat(paths).isUnmodifiable();
  }

  @Test
  void allowsEmptyContributorList() {
    assertThat(new AdminPageRouteRegistry(List.of()).paths()).isEmpty();
    assertThat(new AdminPageRouteRegistry(null).paths()).isEmpty();
  }

  @Test
  void rejectsDuplicatePathAcrossContributors() {
    AdminPageRouteRegistry registryContribution =
        new AdminPageRouteRegistry(List.of(() -> List.of("/a")));

    assertThatIllegalStateException()
        .isThrownBy(
            () ->
                new AdminPageRouteRegistry(
                    List.of(
                        new DefaultAdminPageRouteContributor(),
                        () -> List.of("/reports", "/stations"),
                        () -> List.of("/other"))))
        .withMessageContaining("管理页路由重复")
        .withMessageContaining("/stations");
    assertThat(registryContribution.paths()).containsExactly("/a");
  }

  @Test
  void rejectsDuplicatePathWithinSingleContributor() {
    assertThatIllegalStateException()
        .isThrownBy(
            () -> new AdminPageRouteRegistry(List.of(() -> List.of("/stations", "/stations"))))
        .withMessageContaining("管理页路由重复")
        .withMessageContaining("/stations");
  }

  @Test
  void rejectsNullContributor() {
    List<AdminPageRouteContributor> contributors = new ArrayList<>();
    contributors.add(null);

    assertThatIllegalStateException()
        .isThrownBy(() -> new AdminPageRouteRegistry(contributors))
        .withMessageContaining("管理页路由贡献者不能为空");
  }

  @Test
  void rejectsNullDeclaredList() {
    AdminPageRouteContributor broken =
        new AdminPageRouteContributor() {
          @Override
          public List<String> adminPagePaths() {
            return null;
          }
        };

    assertThatIllegalStateException()
        .isThrownBy(() -> new AdminPageRouteRegistry(List.of(broken)))
        .withMessageContaining("返回了空路由列表");
  }

  @Test
  void rejectsNullPath() {
    List<String> paths = new ArrayList<>();
    paths.add(null);

    assertThatIllegalStateException()
        .isThrownBy(() -> new AdminPageRouteRegistry(List.of(() -> paths)))
        .withMessageContaining("管理页路由不能为空");
  }

  @ParameterizedTest
  @ValueSource(strings = {"", " "})
  void rejectsBlankPath(String path) {
    assertThatIllegalStateException()
        .isThrownBy(() -> new AdminPageRouteRegistry(List.of(() -> List.of(path))))
        .withMessageContaining("管理页路由不能为空");
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "stations",
        "/stations/",
        "//stations",
        "/Stations",
        "/stations_x",
        "/stations?tab=1",
        "/stations#top",
        "/a b",
        "/../stations",
        "/stations/{id}",
        "/stations/*",
        "/stations//detail",
        "-/stations"
      })
  void rejectsInvalidPathFormat(String path) {
    assertThatIllegalStateException()
        .isThrownBy(() -> new AdminPageRouteRegistry(List.of(() -> List.of(path))))
        .withMessageContaining("管理页路由格式非法");
  }

  @Test
  void rejectsOverlongPath() {
    String path = "/" + "a".repeat(64);

    assertThatIllegalStateException()
        .isThrownBy(() -> new AdminPageRouteRegistry(List.of(() -> List.of(path))))
        .withMessageContaining("管理页路由过长");
  }

  @ParameterizedTest
  @ValueSource(strings = {"/", "/index.html", "/assets", "/assets/app.js", "/api", "/api/v1/tasks"})
  void rejectsReservedStaticAndApiPaths(String path) {
    assertThatIllegalStateException()
        .isThrownBy(() -> new AdminPageRouteRegistry(List.of(() -> List.of(path))))
        .withMessageContaining("管理页路由不得占用静态资源或接口保留路径");
  }
}
