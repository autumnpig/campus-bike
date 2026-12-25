package cn.campusbike.http;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.core.Ordered;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.servlet.HandlerExecutionChain;
import org.springframework.web.servlet.mvc.method.RequestMappingInfo;

class AdminPagesControllerTest {

  @Test
  void forwardsToIndexHtmlWithUnchangedDefaultResponse() throws Exception {
    AdminPagesController controller = new AdminPagesController();
    MockHttpServletRequest request = new MockHttpServletRequest("GET", "/stations");
    MockHttpServletResponse response = new MockHttpServletResponse();

    controller.handleRequest(request, response);

    assertThat(response.getForwardedUrl()).isEqualTo("/index.html");
    assertThat(response.getStatus()).isEqualTo(200);
    assertThat(response.getContentType()).isNull();
    assertThat(response.getContentAsString()).isEmpty();
    assertThat(response.isCommitted()).isFalse();
  }

  @Test
  void mapsEveryDiscoveredRouteToTheSameController() throws Exception {
    AdminPageRouteRegistry registry =
        new AdminPageRouteRegistry(
            List.of(new DefaultAdminPageRouteContributor(), () -> List.of("/reports")));
    AdminPagesController controller = new AdminPagesController();
    AdminPageHandlerMapping mapping = new AdminPageHandlerMapping(registry, controller);

    assertThat(mapping.getHandlerMap().keySet())
        .containsExactlyInAnyOrder("/stations", "/dispatch-records", "/reports");
    for (String path : registry.paths()) {
      HandlerExecutionChain chain = mapping.getHandler(new MockHttpServletRequest("GET", path));
      assertThat(chain).as("path %s", path).isNotNull();
      assertThat(chain.getHandler()).isSameAs(controller);
    }
    assertThat(mapping.getHandler(new MockHttpServletRequest("GET", "/unknown"))).isNull();
    assertThat(mapping.getOrder()).isEqualTo(AdminPageHandlerMapping.ORDER);
  }

  @Test
  void registryBeanAutoDiscoverySeesAllRoutePathsInHandlerMap() {
    AdminPageRouteRegistry registry =
        new AdminPageRouteRegistry(List.of(new DefaultAdminPageRouteContributor()));
    AdminPageHandlerMapping mapping =
        new AdminPageHandlerMapping(registry, new AdminPagesController());

    Map<String, Object> handlerMap = mapping.getHandlerMap();
    assertThat(handlerMap.keySet()).containsExactlyInAnyOrderElementsOf(registry.paths());
  }

  @Test
  void onlyGetAndHeadRequestsAreMappedToAdminPages() throws Exception {
    AdminPageRouteRegistry registry =
        new AdminPageRouteRegistry(List.of(new DefaultAdminPageRouteContributor()));
    AdminPagesController controller = new AdminPagesController();
    AdminPageHandlerMapping mapping = new AdminPageHandlerMapping(registry, controller);

    for (String method : List.of("GET", "HEAD")) {
      HandlerExecutionChain chain =
          mapping.getHandler(new MockHttpServletRequest(method, "/stations"));
      assertThat(chain).as("method %s", method).isNotNull();
      assertThat(chain.getHandler()).isSameAs(controller);
    }
    for (String method : List.of("POST", "PUT", "DELETE", "PATCH")) {
      assertThat(mapping.getHandler(new MockHttpServletRequest(method, "/stations")))
          .as("method %s must not be hijacked by admin page mapping", method)
          .isNull();
      assertThat(mapping.getHandler(new MockHttpServletRequest(method, "/dispatch-records")))
          .as("method %s must not be hijacked by admin page mapping", method)
          .isNull();
    }
    assertThat(AdminPageHandlerMapping.ORDER)
        .isBetween(1, Ordered.LOWEST_PRECEDENCE - 2)
        .isGreaterThan(0);
  }

  @Test
  void rejectsDiscoveredPagePathConflictingWithExistingMvcMapping() {
    AdminPageRouteRegistry registry =
        new AdminPageRouteRegistry(List.of(new DefaultAdminPageRouteContributor()));
    AdminPageHandlerMapping mapping =
        new AdminPageHandlerMapping(registry, new AdminPagesController());

    assertThatIllegalStateException()
        .isThrownBy(
            () ->
                mapping.validateNoMvcConflicts(
                    List.of(
                        RequestMappingInfo.paths("/stations").methods(RequestMethod.GET).build())))
        .withMessageContaining("管理页路由与现有 MVC 控制器路径冲突")
        .withMessageContaining("/stations");

    assertThatIllegalStateException()
        .isThrownBy(
            () ->
                mapping.validateNoMvcConflicts(
                    List.of(
                        RequestMappingInfo.paths("/{page}").methods(RequestMethod.GET).build())))
        .withMessageContaining("/dispatch-records");

    assertThatCode(
            () ->
                mapping.validateNoMvcConflicts(
                    List.of(
                        RequestMappingInfo.paths("/api/v1/stations/{id}")
                            .methods(RequestMethod.GET)
                            .build())))
        .doesNotThrowAnyException();
  }
}
