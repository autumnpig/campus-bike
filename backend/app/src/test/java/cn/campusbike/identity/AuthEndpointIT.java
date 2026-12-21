package cn.campusbike.identity;

import static org.assertj.core.api.Assertions.assertThat;

import com.atlassian.oai.validator.OpenApiInteractionValidator;
import com.atlassian.oai.validator.model.Request;
import com.atlassian.oai.validator.model.SimpleResponse;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zaxxer.hikari.HikariDataSource;
import java.net.CookieManager;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("integration")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@ExtendWith(OutputCaptureExtension.class)
class AuthEndpointIT {
  @LocalServerPort private int port;

  @Value("${CAMPUS_TEST_ADMIN_PASSWORD}")
  private String password;

  @Value("${campus.identity.login-max-attempts}")
  private int maxAttempts;

  @Autowired private ObjectMapper json;
  @Autowired private JdbcTemplate jdbc;
  @Autowired private HikariDataSource dataSource;
  private final CookieManager cookies = new CookieManager();
  private final HttpClient http = HttpClient.newBuilder().cookieHandler(cookies).build();
  private final OpenApiInteractionValidator contract =
      OpenApiInteractionValidator.createForSpecificationUrl(
              Path.of("../../docs/openapi.yaml").toUri().toString())
          .build();

  @Test
  void protectsBusinessRequestsAndRotatesAndRevokesTheSession(CapturedOutput logs)
      throws Exception {
    request("GET", "/health", null, null, 200, 0);
    request("GET", "/tasks", null, null, 401, 1002);
    String credentials = credentials("admin", password);

    var csrfResponse = send("GET", "/auth/csrf", null, null);
    String cookie = csrfResponse.headers().firstValue("Set-Cookie").orElseThrow();
    assertThat(cookie.contains("HttpOnly") && cookie.contains("SameSite=Lax")).isTrue();
    var anonymousCookie = cookies.getCookieStore().getCookies().getFirst().toString();
    var csrf = body(csrfResponse, 200, 0).path("data");
    assertThat(csrf.path("header").asText()).isEqualTo("X-CSRF-TOKEN");
    String beforeLogin = csrf.path("token").asText();
    assertThat(beforeLogin).isNotBlank();
    request("POST", "/auth/login", credentials, null, 403, 1003);
    body(send("POST", "/auth/login?_csrf=" + beforeLogin, credentials, null), 403, 1003);
    var plainLogin =
        HttpRequest.newBuilder(uri("/auth/login"))
            .header("Content-Type", "text/plain")
            .header("X-CSRF-TOKEN", beforeLogin)
            .POST(HttpRequest.BodyPublishers.ofString("invalid"))
            .build();
    body(http.send(plainLogin, HttpResponse.BodyHandlers.ofString()), 400, 1001);

    request("POST", "/auth/login", credentials(" ", ""), beforeLogin, 400, 1001);
    request("POST", "/auth/login", "{", beforeLogin, 400, 1001);
    request("POST", "/auth/login", "{\"username\":1,\"password\":false}", beforeLogin, 400, 1001);
    request(
        "POST",
        "/auth/login",
        "{\"username\":\"admin\",\"password\":\"x\",\"role\":\"ADMIN\"}",
        beforeLogin,
        400,
        1001);
    var badPassword =
        request(
            "POST", "/auth/login", credentials("admin", password + "!"), beforeLogin, 401, 1002);
    var unknownUser =
        request("POST", "/auth/login", credentials("unknown", password), beforeLogin, 401, 1002);
    assertThat(badPassword.path("message")).isEqualTo(unknownUser.path("message"));

    var login = request("POST", "/auth/login", credentials, beforeLogin, 200, 0);
    var account = login.path("data");
    assertThat(account.path("role").asText()).isEqualTo("ADMIN");
    assertThat(account.path("id").asText()).matches("[1-9][0-9]*");
    assertThat(cookies.getCookieStore().getCookies().getFirst().toString().equals(anonymousCookie))
        .isFalse();
    assertThat(
            request("GET", "/auth/me", null, null, 200, 0).path("data").path("username").asText())
        .isEqualTo("admin");
    request("POST", "/inspections", "{}", null, 403, 1003);
    request("POST", "/auth/logout", null, beforeLogin, 403, 1003);

    String afterLogin =
        request("GET", "/auth/csrf", null, null, 200, 0).path("data").path("token").asText();
    request("POST", "/auth/logout", null, beforeLogin, 403, 1003);
    String oldSession = cookies.getCookieStore().getCookies().getFirst().toString();
    var oldSessionRequest =
        HttpRequest.newBuilder(uri("/auth/me")).header("Cookie", oldSession).build();
    try (var otherClient = HttpClient.newHttpClient()) {
      body(otherClient.send(oldSessionRequest, HttpResponse.BodyHandlers.ofString()), 200, 0);
    }
    var logout = request("POST", "/auth/logout", null, afterLogin, 200, 0);
    assertThat(logout.path("data").path("loggedOut").asBoolean()).isTrue();
    try (var otherClient = HttpClient.newHttpClient()) {
      body(otherClient.send(oldSessionRequest, HttpResponse.BodyHandlers.ofString()), 401, 1002);
    }
    request("GET", "/tasks", null, null, 401, 1002);
    request("POST", "/inspections", "{}", afterLogin, 403, 1003);

    assertThat(
            jdbc.queryForObject(
                "SELECT action FROM operation_log WHERE request_id = ?",
                String.class,
                login.path("requestId").asText()))
        .isEqualTo("AUTH_LOGIN");
    assertThat(
            jdbc.queryForObject(
                "SELECT action FROM operation_log WHERE request_id = ?",
                String.class,
                logout.path("requestId").asText()))
        .isEqualTo("AUTH_LOGOUT");
    assertThat(
            jdbc.queryForObject(
                "SELECT result_code FROM operation_log WHERE request_id = ?",
                Integer.class,
                badPassword.path("requestId").asText()))
        .isEqualTo(1002);

    String newToken =
        request("GET", "/auth/csrf", null, null, 200, 0).path("data").path("token").asText();
    request("POST", "/auth/login", credentials, newToken, 200, 0);
    String finalToken =
        request("GET", "/auth/csrf", null, null, 200, 0).path("data").path("token").asText();
    for (int attempt = 4; attempt < maxAttempts; attempt++) {
      request("POST", "/auth/login", credentials("admin", password + "!"), finalToken, 401, 1002);
    }
    request("POST", "/auth/login", credentials, finalToken, 429, 1005);

    dataSource.close();
    var logoutDuringOutage = request("POST", "/auth/logout", null, finalToken, 503, 5001);
    request("GET", "/auth/me", null, null, 401, 1002);
    String log = logs.getAll();
    assertThat(log.contains(password) || log.contains(finalToken)).isFalse();
    assertThat(log)
        .contains(
            "会话已撤销，退出审计写入失败",
            "adminId=" + account.path("id").asText(),
            "requestId=" + logoutDuringOutage.path("requestId").asText());
  }

  private String credentials(String username, String secret) throws Exception {
    return json.writeValueAsString(Map.of("username", username, "password", secret));
  }

  private JsonNode request(
      String method, String path, String payload, String token, int status, int code)
      throws Exception {
    return body(send(method, path, payload, token), status, code);
  }

  private HttpResponse<String> send(String method, String path, String payload, String token)
      throws Exception {
    var request = HttpRequest.newBuilder(uri(path));
    if (token != null) {
      request.header("X-CSRF-TOKEN", token);
    }
    if (payload != null) {
      request.header("Content-Type", "application/json");
    }
    return http.send(
        request
            .method(
                method,
                payload == null
                    ? HttpRequest.BodyPublishers.noBody()
                    : HttpRequest.BodyPublishers.ofString(payload))
            .build(),
        HttpResponse.BodyHandlers.ofString());
  }

  private JsonNode body(HttpResponse<String> response, int status, int code) throws Exception {
    assertThat(response.statusCode()).isEqualTo(status);
    JsonNode body = json.readTree(response.body());
    String requestId = response.headers().firstValue("X-Request-Id").orElseThrow();
    assertThat(body.path("requestId").asText()).isEqualTo(requestId);
    assertThat(body.path("code").intValue()).isEqualTo(code);
    String path = response.uri().getPath();
    if (path.startsWith("/api/v1/auth/")) {
      var report =
          contract.validateResponse(
              path,
              Request.Method.valueOf(response.request().method()),
              SimpleResponse.Builder.status(status)
                  .withContentType(response.headers().firstValue("Content-Type").orElseThrow())
                  .withHeader("X-Request-Id", requestId)
                  .withBody(response.body())
                  .build());
      assertThat(report.hasErrors()).withFailMessage(report.toString()).isFalse();
    }
    return body;
  }

  private URI uri(String path) {
    return URI.create("http://127.0.0.1:" + port + "/api/v1" + path);
  }
}
