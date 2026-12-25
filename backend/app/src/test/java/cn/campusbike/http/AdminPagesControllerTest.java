package cn.campusbike.http;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.servlet.HandlerExecutionChain;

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
}
