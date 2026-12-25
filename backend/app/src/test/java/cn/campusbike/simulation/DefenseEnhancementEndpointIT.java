package cn.campusbike.simulation;

import static org.assertj.core.api.Assertions.assertThat;

import cn.campusbike.campus.persistence.StationMapper;
import cn.campusbike.simulation.application.ScenarioBootstrapService;
import cn.campusbike.simulation.persistence.SimulationRunEntity;
import cn.campusbike.simulation.persistence.SimulationRunMapper;
import com.atlassian.oai.validator.OpenApiInteractionValidator;
import com.atlassian.oai.validator.model.Request;
import com.atlassian.oai.validator.model.SimpleResponse;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.CookieManager;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.TestMethodOrder;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;

@SpringBootTest(
    classes = cn.campusbike.CampusBikeApplication.class,
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("integration")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class DefenseEnhancementEndpointIT {
  private static final Instant START_AT = Instant.parse("2026-12-20T23:29:00Z");
  private static final List<String> CLEANUP_TABLES =
      List.of(
          "operation_log",
          "batch_failure",
          "reversal",
          "trip_allocation",
          "inventory_movement",
          "execution_batch",
          "dispatch_trip",
          "dispatch_plan",
          "dispatch_task",
          "dispatch_truck",
          "station_inventory",
          "simulation_run",
          "event_target",
          "campus_event",
          "station_policy",
          "station");

  @LocalServerPort private int port;

  @Value("${CAMPUS_TEST_ADMIN_PASSWORD}")
  private String password;

  @Autowired private ObjectMapper json;
  @Autowired private JdbcTemplate jdbc;
  @Autowired private ScenarioBootstrapService bootstrap;
  @Autowired private SimulationRunMapper runs;
  @Autowired private StationMapper stations;

  private final CookieManager cookies = new CookieManager();
  private final HttpClient http = HttpClient.newBuilder().cookieHandler(cookies).build();
  private final OpenApiInteractionValidator contract =
      OpenApiInteractionValidator.createFor("../../docs/openapi.yaml").build();
  private final Map<String, Long> maxIds = new LinkedHashMap<>();
  private final List<Long> createdRuns = new ArrayList<>();
  private String csrf;
  private long runId;
  private Long previousActiveRunId;

  @BeforeAll
  void setUp() throws Exception {
    assertThat(jdbc.queryForObject("SELECT VERSION()", String.class)).startsWith("8.");
    for (String table : CLEANUP_TABLES) {
      maxIds.put(
          table, jdbc.queryForObject("SELECT COALESCE(MAX(id), 0) FROM " + table, Long.class));
    }
    SimulationRunEntity previous = runs.findActive();
    if (previous != null) {
      previousActiveRunId = previous.id();
      jdbc.update("UPDATE simulation_run SET active_slot = NULL WHERE id = ?", previous.id());
    }
    if (runs.countRounds() == 0) {
      long seeded = bootstrap.bootstrapIfEmpty();
      createdRuns.add(seeded);
      jdbc.update("UPDATE simulation_run SET active_slot = NULL WHERE id = ?", seeded);
    }
    runId = bootstrap.initializeStandardRound(bootstrap.prepareStandardRound(START_AT));
    createdRuns.add(runId);

    var csrfResponse = send("GET", "/api/v1/auth/csrf", null, Map.of());
    String preLogin = json.readTree(csrfResponse.body()).path("data").path("token").asText();
    String credentials = json.writeValueAsString(Map.of("username", "admin", "password", password));
    var login = send("POST", "/api/v1/auth/login", credentials, Map.of("X-CSRF-TOKEN", preLogin));
    assertThat(login.statusCode()).isEqualTo(200);
    var refresh = send("GET", "/api/v1/auth/csrf", null, Map.of());
    csrf = json.readTree(refresh.body()).path("data").path("token").asText();
    assertThat(csrf).isNotBlank();
  }

  @AfterAll
  void cleanUp() {
    for (String table : CLEANUP_TABLES) {
      jdbc.update("DELETE FROM " + table + " WHERE id > ?", maxIds.get(table));
    }
    if (previousActiveRunId != null) {
      jdbc.update("UPDATE simulation_run SET active_slot = 1 WHERE id = ?", previousActiveRunId);
    } else if (!createdRuns.isEmpty()) {
      jdbc.update("UPDATE simulation_run SET active_slot = 1 WHERE id = ?", createdRuns.getFirst());
    }
  }

  @Test
  @Order(1)
  void inventoryExposesEtaGapDonorReserveAndTernaryConservation() throws Exception {
    JsonNode data = call("GET", "/api/v1/inventory", null, Map.of(), 200).path("data");
    assertThat(data.path("conservation").path("conserved").asBoolean()).isTrue();
    assertThat(data.path("conservation").path("total").asInt()).isEqualTo(720);
    assertThat(data.path("conservation").path("expectedTotal").asInt()).isEqualTo(720);
    assertThat(data.path("conservation").path("riding").asInt()).isZero();
    JsonNode item = data.path("items").get(0);
    assertThat(item.has("onTimeReservedIn")).isTrue();
    assertThat(item.has("lateReservedIn")).isTrue();
    assertThat(item.has("remainingGap")).isTrue();
    assertThat(item.has("postDeadlineOverflowRisk")).isTrue();
    assertThat(item.has("donorReservedBorrow")).isTrue();
    assertThat(item.has("donorAvailableSupply")).isTrue();
  }

  @Test
  @Order(2)
  void reportIdempotencyAndExtraDemandOverHttp() throws Exception {
    JsonNode state = call("GET", "/api/v1/simulation", null, Map.of(), 200).path("data");
    JsonNode started =
        call(
                "POST",
                "/api/v1/simulation/start",
                null,
                Map.of(
                    "If-Match",
                    "\"" + state.path("configVersion").asLong() + "\"",
                    "Idempotency-Key",
                    UUID.randomUUID().toString()),
                200)
            .path("data");
    assertThat(started.path("clock").asText()).isEqualTo("RUNNING");

    JsonNode inventory = call("GET", "/api/v1/inventory", null, Map.of(), 200).path("data");
    long stationId = 0;
    for (JsonNode item : inventory.path("items")) {
      if (item.path("remainingGap").asInt() > 0) {
        stationId = Long.parseLong(item.path("stationId").asText());
        break;
      }
    }
    assertThat(stationId).isPositive();
    String body =
        "{\"stationId\":\"%d\",\"reason\":\"SHORTAGE_REPORT\",\"note\":\"http突发缺车\","
                .formatted(stationId)
            + "\"eventKey\":\"surge-http-0745\",\"extraDemand\":2,\"dueMinutes\":30}";
    String key = UUID.randomUUID().toString();
    JsonNode first =
        call("POST", "/api/v1/reports", body, Map.of("Idempotency-Key", key), 200).path("data");
    assertThat(first.path("deduplicated").asBoolean()).isFalse();
    assertThat(first.path("taskId").asText()).matches("^[1-9][0-9]*$");
    assertThat(first.path("remainingGap").asInt()).isGreaterThan(0);
    String taskId = first.path("taskId").asText();
    JsonNode replay =
        call("POST", "/api/v1/reports", body, Map.of("Idempotency-Key", key), 200).path("data");
    assertThat(replay.path("deduplicated").asBoolean()).isTrue();
    assertThat(replay.path("taskId").asText()).isEqualTo(taskId);

    JsonNode task = call("GET", "/api/v1/tasks/" + taskId, null, Map.of(), 200).path("data");
    assertThat(task.path("onTimeReservedIn").asInt()).isGreaterThanOrEqualTo(0);
    assertThat(task.path("remainingGap").asInt()).isGreaterThanOrEqualTo(0);
    assertThat(task.path("decisionRationale").isObject()).isTrue();
    assertThat(task.path("deadlineAt").asText()).isNotBlank();
    call("GET", "/api/v1/tasks?size=20", null, Map.of(), 200);
  }

  @Test
  @Order(3)
  void jumpMovementsAndExperimentEndpointsValidateAgainstOpenApi() throws Exception {
    JsonNode state = call("GET", "/api/v1/simulation", null, Map.of(), 200).path("data");
    if ("RUNNING".equals(state.path("clock").asText())) {
      state =
          call(
                  "POST",
                  "/api/v1/simulation/pause",
                  null,
                  Map.of(
                      "If-Match",
                      "\"" + state.path("configVersion").asLong() + "\"",
                      "Idempotency-Key",
                      UUID.randomUUID().toString()),
                  200)
              .path("data");
    }
    JsonNode jumped =
        call("POST", "/api/v1/simulation/jump", "{\"targetTime\":\"07:30\"}", Map.of(), 200)
            .path("data");
    assertThat(Instant.parse(jumped.path("simAt").asText()))
        .isEqualTo(Instant.parse("2026-12-20T23:30:00Z"));
    assertThat(jumped.path("conservation").path("conserved").asBoolean()).isTrue();
    assertThat(
            jumped.path("conservation").path("atStation").asLong()
                + jumped.path("conservation").path("riding").asLong()
                + jumped.path("conservation").path("inTransit").asLong())
        .isEqualTo(720);
    assertThat(jumped.path("conserved").asBoolean()).isTrue();
    assertThat(jumped.path("total").asLong()).isEqualTo(720);

    JsonNode movements =
        call("GET", "/api/v1/simulation/movements?limit=10", null, Map.of(), 200).path("data");
    assertThat(movements.path("studentMovements").isArray()).isTrue();
    assertThat(movements.path("dispatchMovements").isArray()).isTrue();
    assertThat(movements.path("studentFlows").isArray()).isTrue();

    JsonNode comparison =
        call(
                "POST",
                "/api/v1/experiments/compare",
                "{\"seed\":20261219,\"windowStart\":\"07:30\",\"windowEnd\":\"08:30\"}",
                Map.of(),
                200)
            .path("data");
    assertThat(comparison.path("scenarios")).hasSize(3);
    assertThat(comparison.path("limitationsNote").asText()).contains("不宣称全局最优");
    JsonNode latest =
        call("GET", "/api/v1/experiments/compare/latest", null, Map.of(), 200).path("data");
    assertThat(latest).isEqualTo(comparison);

    call("GET", "/api/v1/dashboard", null, Map.of(), 200);
  }

  private JsonNode call(
      String method, String path, String payload, Map<String, String> headers, int expectedStatus)
      throws Exception {
    HttpResponse<String> response = send(method, path, payload, headers);
    assertThat(response.statusCode())
        .as("%s %s 响应状态，正文=%s", method, path, response.body())
        .isEqualTo(expectedStatus);
    JsonNode body = json.readTree(response.body());
    assertThat(body.path("code").asInt()).isZero();
    String requestId = response.headers().firstValue("X-Request-Id").orElseThrow();
    assertThat(body.path("requestId").asText()).isEqualTo(requestId);
    String pathOnly = URI.create(path).getPath();
    var report =
        contract.validateResponse(
            pathOnly,
            Request.Method.valueOf(method),
            SimpleResponse.Builder.status(expectedStatus)
                .withContentType(response.headers().firstValue("Content-Type").orElseThrow())
                .withHeader("X-Request-Id", requestId)
                .withBody(response.body())
                .build());
    if (report.hasErrors()) {
      throw new AssertionError("%s %s 契约校验失败: %s".formatted(method, path, report));
    }
    return body;
  }

  private HttpResponse<String> send(
      String method, String path, String payload, Map<String, String> headers) throws Exception {
    Map<String, String> allHeaders = new HashMap<>(headers);
    if (csrf != null && !allHeaders.containsKey("X-CSRF-TOKEN")) {
      allHeaders.put("X-CSRF-TOKEN", csrf);
    }
    if (payload != null && !allHeaders.containsKey("Content-Type")) {
      allHeaders.put("Content-Type", "application/json");
    }
    HttpRequest.Builder builder =
        HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path));
    allHeaders.forEach(builder::header);
    return http.send(
        builder
            .method(
                method,
                payload == null
                    ? HttpRequest.BodyPublishers.noBody()
                    : HttpRequest.BodyPublishers.ofString(payload))
            .build(),
        HttpResponse.BodyHandlers.ofString());
  }
}
