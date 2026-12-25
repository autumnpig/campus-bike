package cn.campusbike.http;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.autoconfigure.http.HttpMessageConvertersAutoConfiguration;
import org.springframework.boot.autoconfigure.jackson.JacksonAutoConfiguration;
import org.springframework.boot.autoconfigure.web.servlet.DispatcherServletAutoConfiguration;
import org.springframework.boot.autoconfigure.web.servlet.ServletWebServerFactoryAutoConfiguration;
import org.springframework.boot.autoconfigure.web.servlet.WebMvcAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestComponent;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@SpringBootTest(
    classes = AdminPageRoutingWebTest.WebConfiguration.class,
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = "spring.config.location=classpath:/application.yml")
class AdminPageRoutingWebTest {
  @LocalServerPort private int port;

  @Test
  void dispatchesEveryDiscoveredAdminPageToIndexHtml() throws Exception {
    try (HttpClient client = HttpClient.newHttpClient()) {
      for (String path : List.of("/stations", "/dispatch-records", "/reports/daily")) {
        HttpResponse<String> response =
            client.send(
                HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).GET().build(),
                HttpResponse.BodyHandlers.ofString());

        assertThat(response.statusCode()).as(path).isEqualTo(200);
        assertThat(response.headers().firstValue("Content-Type").orElse(""))
            .as(path)
            .startsWith(MediaType.TEXT_HTML_VALUE);
        assertThat(response.body()).as(path).contains("test-index-page");
      }

      HttpResponse<String> missing =
          client.send(
              HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/unknown-page"))
                  .GET()
                  .build(),
              HttpResponse.BodyHandlers.ofString());
      assertThat(missing.statusCode()).isEqualTo(404);

      HttpResponse<String> nonGet =
          client.send(
              HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/stations"))
                  .POST(HttpRequest.BodyPublishers.noBody())
                  .build(),
              HttpResponse.BodyHandlers.ofString());
      assertThat(nonGet.statusCode()).isNotEqualTo(200);
      assertThat(nonGet.body()).doesNotContain("test-index-page");
    }
  }

  @Configuration(proxyBeanMethods = false)
  @TestComponent
  @ImportAutoConfiguration({
    ServletWebServerFactoryAutoConfiguration.class,
    DispatcherServletAutoConfiguration.class,
    HttpMessageConvertersAutoConfiguration.class,
    JacksonAutoConfiguration.class,
    WebMvcAutoConfiguration.class
  })
  @Import({
    AdminPageRouteRegistry.class,
    DefaultAdminPageRouteContributor.class,
    AdminPageHandlerMapping.class,
    AdminPagesController.class,
    AdditionalPageRouteContributor.class,
    IndexPageController.class
  })
  static class WebConfiguration {}

  @TestComponent
  static class AdditionalPageRouteContributor implements AdminPageRouteContributor {
    @Override
    public List<String> adminPagePaths() {
      return List.of("/reports/daily");
    }
  }

  @RestController
  @TestComponent
  static class IndexPageController {
    @GetMapping(value = "/index.html", produces = MediaType.TEXT_HTML_VALUE)
    String index() {
      return "<!doctype html><html><body>test-index-page</body></html>";
    }
  }
}
