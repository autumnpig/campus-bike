package cn.campusbike.http;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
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
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@SpringBootTest(
    classes = GlobalExceptionHandlerTest.HttpConfiguration.class,
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = "spring.config.location=classpath:/application.yml")
class GlobalExceptionHandlerTest {
  @LocalServerPort private int port;
  @Autowired private ObjectMapper json;

  @ParameterizedTest
  @ValueSource(strings = {"{\"count\":1,\"unknown\":true}", "{", "{\"count\":{}}"})
  void rejectsUnknownFieldsAndMalformedJson(String body) throws Exception {
    try (HttpClient client = HttpClient.newHttpClient()) {
      var response =
          client.send(
              request("/contract-body")
                  .header("Content-Type", "application/json")
                  .POST(HttpRequest.BodyPublishers.ofString(body))
                  .build(),
              HttpResponse.BodyHandlers.ofString());
      assertThat(assertEnvelope(response, 400, 1001).isNull()).isTrue();
    }
  }

  @ParameterizedTest
  @ValueSource(strings = {"/contract-quantity", "/contract-quantity?count=private-value"})
  void rejectsMissingParametersAndTypeMismatches(String path) throws Exception {
    var response = get(path);
    assertThat(assertEnvelope(response, 400, 1001).isNull()).isTrue();
    assertThat(response.body()).doesNotContain("private-value");
  }

  @Test
  void wrapsMvcRejectionsForUnsupportedMethodAndContentType() throws Exception {
    assertEnvelope(get("/contract-body"), 400, 1001);
    try (HttpClient client = HttpClient.newHttpClient()) {
      var response =
          client.send(
              request("/contract-body")
                  .header("Content-Type", "text/plain")
                  .POST(HttpRequest.BodyPublishers.ofString("unsupported"))
                  .build(),
              HttpResponse.BodyHandlers.ofString());
      assertThat(assertEnvelope(response, 400, 1001).isNull()).isTrue();
    }
  }

  @Test
  void preservesStructuredBusinessErrorData() throws Exception {
    var data = assertEnvelope(get("/contract-quantity?count=0"), 400, 1001);
    assertThat(data.path("fields").path("count").asText()).isEqualTo("数量必须大于零");
  }

  @Test
  void mapsMissingAndStaleIfMatchHeaders() throws Exception {
    assertEnvelope(get("/contract-version"), 400, 1001);
    try (HttpClient client = HttpClient.newHttpClient()) {
      var response =
          client.send(
              request("/contract-version").header("If-Match", "\"6\"").GET().build(),
              HttpResponse.BodyHandlers.ofString());
      assertThat(assertEnvelope(response, 409, 2001).path("currentVersion").longValue())
          .isEqualTo(7);
    }
  }

  @Test
  void hidesUnexpectedExceptionDetails() throws Exception {
    var response = get("/contract-failure");
    assertThat(assertEnvelope(response, 500, 5003).isNull()).isTrue();
    assertThat(response.body()).doesNotContain("private-value", "IllegalStateException");
  }

  @Test
  void reportsUnknownApiPathsAsNotFound() throws Exception {
    assertThat(assertEnvelope(get("/unknown-path"), 404, 1004).isNull()).isTrue();
  }

  private HttpResponse<String> get(String path) throws Exception {
    try (HttpClient client = HttpClient.newHttpClient()) {
      return client.send(request(path).GET().build(), HttpResponse.BodyHandlers.ofString());
    }
  }

  private HttpRequest.Builder request(String path) {
    return HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/v1" + path));
  }

  private JsonNode assertEnvelope(HttpResponse<String> response, int status, int code)
      throws Exception {
    assertThat(response.statusCode()).isEqualTo(status);
    String requestId =
        response.headers().firstValue(RequestIdFilter.REQUEST_ID_HEADER).orElseThrow();
    assertThat(UUID.fromString(requestId).toString()).isEqualTo(requestId);
    JsonNode body = json.readTree(response.body());
    assertThat(body.size()).isEqualTo(4);
    assertThat(body.path("code").intValue()).isEqualTo(code);
    assertThat(body.path("message").asText()).isNotBlank();
    assertThat(body.path("requestId").asText()).isEqualTo(requestId);
    return body.required("data");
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
  @Import({GlobalExceptionHandler.class, RequestIdFilter.class, ContractController.class})
  static class HttpConfiguration {}

  @RestController
  @TestComponent
  static class ContractController {
    @PostMapping("/api/v1/contract-body")
    Quantity body(@RequestBody Quantity quantity) {
      return quantity;
    }

    @GetMapping("/api/v1/contract-quantity")
    Quantity quantity(@RequestParam int count) {
      if (count < 1) {
        throw new ApiException(
            ErrorCode.INVALID_ARGUMENT, "数量无效", Map.of("fields", Map.of("count", "数量必须大于零")));
      }
      return new Quantity(count);
    }

    @GetMapping("/api/v1/contract-version")
    void updateVersion(@RequestHeader(value = "If-Match", required = false) String version) {
      IfMatchHeader.requireCurrent(IfMatchHeader.parse(version), 7);
    }

    @GetMapping("/api/v1/contract-failure")
    void unexpected() {
      throw new IllegalStateException("private-value");
    }
  }

  record Quantity(int count) {}
}
