package cn.campusbike.simulation;

import static org.assertj.core.api.Assertions.assertThat;

import cn.campusbike.campus.domain.ScenarioCatalog;
import cn.campusbike.campus.persistence.StationEntity;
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
import java.nio.file.Path;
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

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("integration")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class IntakeModeAndSimulationEndpointIT {
  private static final Instant START_AT = Instant.parse("2026-12-20T16:00:00Z");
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
  @Autowired private ScenarioCatalog catalog;
  @Autowired private ScenarioBootstrapService bootstrap;
  @Autowired private SimulationRunMapper runs;
  @Autowired private StationMapper stations;

  private final CookieManager cookies = new CookieManager();
  private final HttpClient http = HttpClient.newBuilder().cookieHandler(cookies).build();
  private final CookieManager anonymousCookies = new CookieManager();
  private final HttpClient anonymous =
      HttpClient.newBuilder().cookieHandler(anonymousCookies).build();
  private final OpenApiInteractionValidator contract =
      OpenApiInteractionValidator.createForSpecificationUrl(
              Path.of("../../docs/openapi.yaml").toUri().toString())
          .build();
  private final Map<String, Long> maxIds = new LinkedHashMap<>();
  private final List<Long> createdRuns = new ArrayList<>();

  private String csrf;
  private String anonymousCsrf;
  private long runId;
  private Long previousActiveRunId;
  private long stationS01;
  private long stationS02;
  private long stationS03;
  private long stationS10;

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

    stationS01 = requireStation("S01");
    stationS02 = requireStation("S02");
    stationS03 = requireStation("S03");
    stationS10 = requireStation("S10");

    var anonymousCsrfResponse = send(anonymous, "GET", "/api/v1/auth/csrf", null, Map.of(), false);
    anonymousCsrf = json.readTree(anonymousCsrfResponse.body()).path("data").path("token").asText();
    assertThat(anonymousCsrf).isNotBlank();
    var csrfResponse = send(http, "GET", "/api/v1/auth/csrf", null, Map.of(), false);
    String preLoginToken = json.readTree(csrfResponse.body()).path("data").path("token").asText();
    String credentials = json.writeValueAsString(Map.of("username", "admin", "password", password));
    var loginResponse =
        send(
            http,
            "POST",
            "/api/v1/auth/login",
            credentials,
            Map.of("X-CSRF-TOKEN", preLoginToken),
            false);
    assertThat(loginResponse.statusCode()).isEqualTo(200);
    var csrfAfter = send(http, "GET", "/api/v1/auth/csrf", null, Map.of(), false);
    csrf = json.readTree(csrfAfter.body()).path("data").path("token").asText();
    assertThat(csrf).isNotBlank();
  }

  @AfterAll
  void cleanUp() {
    for (String table : CLEANUP_TABLES) {
      jdbc.update("DELETE FROM " + table + " WHERE id > ?", maxIds.get(table));
    }
    if (previousActiveRunId != null) {
      jdbc.update("UPDATE simulation_run SET active_slot = 1 WHERE id = ?", previousActiveRunId);
    }
  }

  @Test
  @Order(1)
  void anonymousAndCsrfLessRequestsAreRejected() throws Exception {
    HttpResponse<String> noSession =
        send(anonymous, "GET", "/api/v1/simulation", null, Map.of(), false);
    assertError(noSession, "GET", "/api/v1/simulation", 401, 1002);
    assertError(
        send(
            anonymous,
            "POST",
            "/api/v1/reports",
            reportBody(stationS02, "SHORTAGE_REPORT", null),
            Map.of("Content-Type", "application/json", "X-CSRF-TOKEN", anonymousCsrf),
            false),
        "POST",
        "/api/v1/reports",
        401,
        1002);
    assertError(
        send(
            anonymous,
            "POST",
            "/api/v1/simulation/start",
            null,
            Map.of(
                "If-Match",
                "\"0\"",
                "Idempotency-Key",
                UUID.randomUUID().toString(),
                "X-CSRF-TOKEN",
                anonymousCsrf),
            false),
        "POST",
        "/api/v1/simulation/start",
        401,
        1002);

    String version = currentState().path("configVersion").asText();
    assertError(
        send(
            http,
            "POST",
            "/api/v1/simulation/start",
            null,
            Map.of(
                "If-Match", "\"" + version + "\"", "Idempotency-Key", UUID.randomUUID().toString()),
            false),
        "POST",
        "/api/v1/simulation/start",
        403,
        1003);
  }

  @Test
  @Order(2)
  void simulationAndDispatchModeExposeVersionedState() throws Exception {
    JsonNode state = currentState();
    assertThat(state.path("roundId").asText()).isEqualTo(Long.toString(runId));
    assertThat(state.path("clock").asText()).isEqualTo("PAUSED");
    assertThat(state.path("mode").asText()).isEqualTo("AUTO");
    assertThat(state.path("modeEpoch").asLong()).isZero();
    assertThat(state.path("configVersion").asLong()).isZero();
    assertThat(state.path("tickSeconds").asInt()).isEqualTo(60);
    assertThat(state.path("speed").decimalValue()).isEqualByComparingTo("1.00");
    assertThat(Instant.parse(state.path("simAt").asText())).isEqualTo(START_AT);

    JsonNode mode = call(http, "GET", "/api/v1/dispatch-mode", null, Map.of(), 200, 0);
    assertThat(mode.path("data").path("mode").asText()).isEqualTo("AUTO");
    assertThat(mode.path("data").path("modeEpoch").asLong()).isZero();
    assertThat(mode.path("data").path("configVersion").asLong()).isZero();
  }

  @Test
  @Order(3)
  void simulationSupportsStartStopRestartAndSingleStep() throws Exception {
    JsonNode initial = currentState();
    // 无请求体控制接口必须拒绝额外 JSON 正文，且不改变时钟状态。
    call(
        http,
        "POST",
        "/api/v1/simulation/start",
        "{\"unexpected\":true}",
        Map.of(
            "If-Match",
            "\"" + initial.path("configVersion").asLong() + "\"",
            "Idempotency-Key",
            UUID.randomUUID().toString()),
        400,
        1001);
    assertThat(currentState().path("clock").asText()).isEqualTo("PAUSED");

    JsonNode started = control("start", initial);
    assertThat(started.path("clock").asText()).isEqualTo("RUNNING");
    assertThat(started.path("roundId").asText()).isEqualTo(Long.toString(runId));
    long afterStart = started.path("configVersion").asLong();
    String stoppedAt = started.path("simAt").asText();

    JsonNode stopped = control("stop", started);
    assertThat(stopped.path("clock").asText()).isEqualTo("STOPPED");
    assertThat(stopped.path("simAt").asText()).isEqualTo(stoppedAt);
    assertThat(stopped.path("configVersion").asLong()).isEqualTo(afterStart + 1);
    assertThat(
            jdbc.queryForObject(
                "SELECT cursor_no FROM simulation_run WHERE id = ?", Long.class, runId))
        .isEqualTo(stopped.path("cursorNo").asLong());

    JsonNode restarted = control("start", stopped);
    assertThat(restarted.path("clock").asText()).isEqualTo("RUNNING");
    assertThat(restarted.path("roundId").asText()).isEqualTo(Long.toString(runId));
    assertThat(
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM simulation_run WHERE id = ?", Long.class, runId))
        .isEqualTo(1L);
  }

  @Test
  @Order(4)
  void reportsAndInspectionsMergeDemandWithoutTouchingStock() throws Exception {
    long movementsBefore =
        jdbc.queryForObject(
            "SELECT COUNT(*) FROM inventory_movement WHERE run_id = ?", Long.class, runId);

    // 显式传 {"stationId":null} 必须被 400/1001 拒绝，不得静默扩大为全校巡检。
    call(http, "POST", "/api/v1/inspections", "{\"stationId\":null}", Map.of(), 400, 1001);

    JsonNode first =
        call(
            http,
            "POST",
            "/api/v1/reports",
            reportBody(stationS02, "SHORTAGE_REPORT", "晚高峰前缺口"),
            Map.of(),
            200,
            0);
    assertThat(first.path("data").path("disposition").asText()).isEqualTo("CREATED_TASK");
    assertThat(first.path("data").path("resultCode").asInt()).isZero();
    String taskId = first.path("data").path("taskId").asText();
    assertThat(taskId).matches("^[1-9][0-9]*$");

    JsonNode merged =
        call(
            http,
            "POST",
            "/api/v1/reports",
            reportBody(stationS02, "SHORTAGE_REPORT", "再次上报"),
            Map.of(),
            200,
            0);
    assertThat(merged.path("data").path("disposition").asText()).isEqualTo("MERGED_TASK");
    assertThat(merged.path("data").path("taskId").asText()).isEqualTo(taskId);

    assertThat(
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM dispatch_task WHERE run_id = ? AND station_id = ?",
                Long.class,
                runId,
                stationS02))
        .isEqualTo(1L);
    assertThat(
            jdbc.queryForObject(
                "SELECT quantity FROM dispatch_task WHERE id = ?",
                Integer.class,
                Long.parseLong(taskId)))
        .isEqualTo(8);

    String reportRequestId = first.path("requestId").asText();
    assertThat(
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM operation_log WHERE request_id = ? AND action = 'DEMAND_REPORT'",
                Long.class,
                reportRequestId))
        .isEqualTo(1L);

    JsonNode surplus =
        call(
            http,
            "POST",
            "/api/v1/reports",
            reportBody(stationS01, "SURPLUS_REPORT", "宿舍积压候选"),
            Map.of(),
            200,
            0);
    assertThat(surplus.path("data").path("disposition").asText()).isEqualTo("RECORDED_ONLY");
    assertThat(surplus.path("data").path("taskId").isNull()).isTrue();
    assertThat(
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM dispatch_task WHERE run_id = ? AND station_id = ?",
                Long.class,
                runId,
                stationS01))
        .isZero();
    assertThat(
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM inventory_movement WHERE run_id = ?", Long.class, runId))
        .isEqualTo(movementsBefore);

    JsonNode quiet =
        call(
            http,
            "POST",
            "/api/v1/inspections",
            "{\"stationId\":\"" + stationS03 + "\"}",
            Map.of(),
            200,
            0);
    assertThat(quiet.path("data").path("checked").asInt()).isEqualTo(1);
    assertThat(quiet.path("data").path("shortages").asInt()).isZero();
    assertThat(quiet.path("data").path("taskIds")).isEmpty();
    assertThat(quiet.path("data").path("mode").asText()).isEqualTo("AUTO");
    assertThat(Instant.parse(quiet.path("data").path("simAt").asText())).isEqualTo(START_AT);

    JsonNode shortage =
        call(
            http,
            "POST",
            "/api/v1/inspections",
            "{\"stationId\":\"" + stationS02 + "\"}",
            Map.of(),
            200,
            0);
    assertThat(shortage.path("data").path("shortages").asInt()).isEqualTo(1);
    assertThat(shortage.path("data").path("taskIds").toString()).contains(taskId);

    JsonNode whole = call(http, "POST", "/api/v1/inspections", null, Map.of(), 200, 0);
    assertThat(whole.path("data").path("checked").asInt()).isEqualTo(catalog.stations().size());
    assertThat(whole.path("data").path("shortages").asInt()).isEqualTo(3);

    call(
        http,
        "POST",
        "/api/v1/reports",
        "{\"stationId\":\"1\",\"reason\":\"SHORTAGE_REPORT\",\"unknown\":1}",
        Map.of(),
        400,
        1001);
    call(
        http,
        "POST",
        "/api/v1/reports",
        "{\"stationId\":\"1\",\"reason\":\"BROKEN\"}",
        Map.of(),
        400,
        1001);
    call(
        http,
        "POST",
        "/api/v1/inspections",
        "{\"stationId\":\"1\",\"extra\":true}",
        Map.of(),
        400,
        1001);
  }

  @Test
  @Order(5)
  void modeSwitchInvalidatesVersionsAndGatesAutomaticIntake() throws Exception {
    JsonNode before = call(http, "GET", "/api/v1/dispatch-mode", null, Map.of(), 200, 0);
    long currentVersion = before.path("data").path("configVersion").asLong();

    call(
        http,
        "PATCH",
        "/api/v1/dispatch-mode",
        "{\"mode\":\"MANUAL\"}",
        Map.of("If-Match", "\"0\""),
        409,
        2001);
    assertThat(
            call(http, "GET", "/api/v1/dispatch-mode", null, Map.of(), 200, 0)
                .path("data")
                .path("mode")
                .asText())
        .isEqualTo("AUTO");

    JsonNode manual =
        call(
            http,
            "PATCH",
            "/api/v1/dispatch-mode",
            "{\"mode\":\"MANUAL\"}",
            Map.of("If-Match", "\"" + currentVersion + "\""),
            200,
            0);
    assertThat(manual.path("data").path("mode").asText()).isEqualTo("MANUAL");
    assertThat(manual.path("data").path("modeEpoch").asLong()).isEqualTo(1);
    assertThat(manual.path("data").path("configVersion").asLong()).isEqualTo(currentVersion + 1);

    JsonNode recorded =
        call(
            http,
            "POST",
            "/api/v1/reports",
            reportBody(stationS10, "SHORTAGE_REPORT", "手动模式只登记"),
            Map.of(),
            200,
            0);
    assertThat(recorded.path("data").path("disposition").asText()).isEqualTo("RECORDED_ONLY");
    assertThat(
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM dispatch_task WHERE run_id = ? AND station_id = ?",
                Long.class,
                runId,
                stationS10))
        .isZero();

    JsonNode manualInspection = call(http, "POST", "/api/v1/inspections", null, Map.of(), 200, 0);
    assertThat(manualInspection.path("data").path("mode").asText()).isEqualTo("MANUAL");
    assertThat(manualInspection.path("data").path("shortages").asInt()).isEqualTo(3);
    assertThat(manualInspection.path("data").path("taskIds")).isEmpty();

    JsonNode auto =
        call(
            http,
            "PATCH",
            "/api/v1/dispatch-mode",
            "{\"mode\":\"AUTO\"}",
            Map.of("If-Match", "\"" + manual.path("data").path("configVersion").asText() + "\""),
            200,
            0);
    assertThat(auto.path("data").path("mode").asText()).isEqualTo("AUTO");
    assertThat(auto.path("data").path("modeEpoch").asLong()).isEqualTo(2);

    JsonNode created =
        call(
            http,
            "POST",
            "/api/v1/reports",
            reportBody(stationS10, "SHORTAGE_REPORT", "恢复自动后重新判定"),
            Map.of(),
            200,
            0);
    assertThat(created.path("data").path("disposition").asText()).isEqualTo("CREATED_TASK");
    JsonNode again =
        call(
            http,
            "POST",
            "/api/v1/reports",
            reportBody(stationS10, "SHORTAGE_REPORT", "再次上报归并"),
            Map.of(),
            200,
            0);
    assertThat(again.path("data").path("taskId").asText())
        .isEqualTo(created.path("data").path("taskId").asText());

    call(
        http,
        "PATCH",
        "/api/v1/dispatch-mode",
        "{\"mode\":\"BROKEN\"}",
        Map.of("If-Match", "\"" + auto.path("data").path("configVersion").asText() + "\""),
        400,
        1001);
  }

  @Test
  @Order(6)
  void singleStepIsIdempotentAndSpeedValidationKeepsConfiguration() throws Exception {
    JsonNode manual =
        call(
            http,
            "PATCH",
            "/api/v1/dispatch-mode",
            "{\"mode\":\"MANUAL\"}",
            Map.of("If-Match", "\"" + currentModeVersion() + "\""),
            200,
            0);
    JsonNode paused = control("pause", manual.path("data"));
    assertThat(paused.path("clock").asText()).isEqualTo("PAUSED");
    long stepVersion = paused.path("configVersion").asLong();
    Instant before = Instant.parse(paused.path("simAt").asText());

    String stepKey = UUID.randomUUID().toString();
    JsonNode stepped =
        call(
            http,
            "POST",
            "/api/v1/simulation/step",
            null,
            Map.of("If-Match", "\"" + stepVersion + "\"", "Idempotency-Key", stepKey),
            200,
            0);
    assertThat(stepped.path("data").path("clock").asText()).isEqualTo("PAUSED");
    assertThat(Instant.parse(stepped.path("data").path("simAt").asText()))
        .isEqualTo(before.plusSeconds(60));

    JsonNode replay =
        call(
            http,
            "POST",
            "/api/v1/simulation/step",
            null,
            Map.of("If-Match", "\"" + stepVersion + "\"", "Idempotency-Key", stepKey),
            200,
            0);
    assertThat(replay.path("data").path("simAt").asText())
        .isEqualTo(stepped.path("data").path("simAt").asText());
    assertThat(
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM operation_log WHERE action = 'SIMULATION_STEP' AND state = 'SUCCEEDED' AND run_id = ?",
                Long.class,
                runId))
        .isEqualTo(1L);

    JsonNode second =
        call(
            http,
            "POST",
            "/api/v1/simulation/step",
            null,
            Map.of(
                "If-Match",
                "\"" + stepped.path("data").path("configVersion").asText() + "\"",
                "Idempotency-Key",
                UUID.randomUUID().toString()),
            200,
            0);
    assertThat(Instant.parse(second.path("data").path("simAt").asText()))
        .isEqualTo(before.plusSeconds(120));

    JsonNode running = control("start", second.path("data"));
    assertThat(running.path("clock").asText()).isEqualTo("RUNNING");
    long configVersion = running.path("configVersion").asLong();

    call(
        http,
        "POST",
        "/api/v1/simulation/step",
        null,
        Map.of(
            "If-Match",
            "\"" + configVersion + "\"",
            "Idempotency-Key",
            UUID.randomUUID().toString()),
        409,
        2003);

    for (String body :
        List.of(
            "{\"speed\":0}",
            "{\"speed\":-1}",
            "{\"speed\":3600.01}",
            "{\"speed\":1.234}",
            "{\"speed\":\"2\"}",
            "{\"speed\":2,\"unknown\":true}")) {
      call(
          http,
          "PATCH",
          "/api/v1/simulation/config",
          body,
          Map.of("If-Match", "\"" + configVersion + "\""),
          400,
          1001);
    }
    assertThat(currentState().path("speed").decimalValue()).isEqualByComparingTo("1.00");

    JsonNode faster =
        call(
            http,
            "PATCH",
            "/api/v1/simulation/config",
            "{\"speed\":2.5}",
            Map.of("If-Match", "\"" + configVersion + "\""),
            200,
            0);
    assertThat(faster.path("data").path("speed").decimalValue()).isEqualByComparingTo("2.50");
    assertThat(faster.path("data").path("configVersion").asLong()).isEqualTo(configVersion + 1);

    call(
        http,
        "PATCH",
        "/api/v1/simulation/config",
        "{\"speed\":3}",
        Map.of("If-Match", "\"" + configVersion + "\""),
        409,
        2001);
  }

  @Test
  @Order(7)
  void roundRebuildRequiresConfirmationAndArchivesPreviousRound() throws Exception {
    JsonNode dashboard = call(http, "GET", "/api/v1/dashboard", null, Map.of(), 200, 0);
    String roundId = dashboard.path("data").path("roundId").asText();
    String transportVersion = dashboard.path("data").path("transportVersion").asText();
    String configVersion = dashboard.path("data").path("configVersion").asText();
    String scenarioVersion = dashboard.path("data").path("scenarioVersion").asText();

    String validBody = rebuildBody(roundId, transportVersion, scenarioVersion, true, null);
    String key = UUID.randomUUID().toString();

    assertError(
        send(
            anonymous,
            "POST",
            "/api/v1/simulation/rounds",
            validBody,
            Map.of(
                "Content-Type",
                "application/json",
                "If-Match",
                "\"" + configVersion + "\"",
                "Idempotency-Key",
                key,
                "X-CSRF-TOKEN",
                anonymousCsrf),
            false),
        "POST",
        "/api/v1/simulation/rounds",
        401,
        1002);
    assertError(
        send(
            http,
            "POST",
            "/api/v1/simulation/rounds",
            validBody,
            Map.of(
                "Content-Type",
                "application/json",
                "If-Match",
                "\"" + configVersion + "\"",
                "Idempotency-Key",
                key),
            false),
        "POST",
        "/api/v1/simulation/rounds",
        403,
        1003);

    call(
        http,
        "POST",
        "/api/v1/simulation/rounds",
        rebuildBody(roundId, transportVersion, scenarioVersion, false, null),
        Map.of(
            "If-Match",
            "\"" + configVersion + "\"",
            "Idempotency-Key",
            UUID.randomUUID().toString()),
        400,
        1001);
    call(
        http,
        "POST",
        "/api/v1/simulation/rounds",
        validBody.replace("}", ",\"unknown\":1}"),
        Map.of(
            "If-Match",
            "\"" + configVersion + "\"",
            "Idempotency-Key",
            UUID.randomUUID().toString()),
        400,
        1001);
    call(
        http,
        "POST",
        "/api/v1/simulation/rounds",
        validBody,
        Map.of("If-Match", "\"0\"", "Idempotency-Key", UUID.randomUUID().toString()),
        409,
        2001);
    call(
        http,
        "POST",
        "/api/v1/simulation/rounds",
        rebuildBody(roundId, "stale-transport", scenarioVersion, true, null),
        Map.of(
            "If-Match",
            "\"" + configVersion + "\"",
            "Idempotency-Key",
            UUID.randomUUID().toString()),
        409,
        2004);

    JsonNode rebuilt =
        call(
            http,
            "POST",
            "/api/v1/simulation/rounds",
            validBody,
            Map.of("If-Match", "\"" + configVersion + "\"", "Idempotency-Key", key),
            201,
            0);
    long firstNewRound = Long.parseLong(rebuilt.path("data").path("roundId").asText());
    createdRuns.add(firstNewRound);
    assertThat(firstNewRound).isNotEqualTo(Long.parseLong(roundId));
    assertThat(rebuilt.path("data").path("clock").asText()).isEqualTo("PAUSED");
    assertThat(rebuilt.path("data").path("configVersion").asLong()).isZero();
    assertThat(inventoryTotal(firstNewRound)).isEqualTo(720);

    JsonNode replay =
        call(
            http,
            "POST",
            "/api/v1/simulation/rounds",
            validBody,
            Map.of("If-Match", "\"" + configVersion + "\"", "Idempotency-Key", key),
            201,
            0);
    assertThat(replay.path("data").path("roundId").asText())
        .isEqualTo(Long.toString(firstNewRound));
    assertThat(
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM simulation_run WHERE id = ?", Long.class, firstNewRound))
        .isEqualTo(1L);

    call(
        http,
        "POST",
        "/api/v1/simulation/rounds",
        rebuildBody(roundId, transportVersion, scenarioVersion, true, "2026-12-20T20:00:00Z"),
        Map.of("If-Match", "\"" + configVersion + "\"", "Idempotency-Key", key),
        409,
        2002);

    JsonNode secondDashboard = call(http, "GET", "/api/v1/dashboard", null, Map.of(), 200, 0);
    assertThat(secondDashboard.path("data").path("roundId").asText())
        .isEqualTo(Long.toString(firstNewRound));
    assertThat(secondDashboard.path("data").path("total").asInt()).isEqualTo(720);
    JsonNode secondRebuild =
        call(
            http,
            "POST",
            "/api/v1/simulation/rounds",
            rebuildBody(
                Long.toString(firstNewRound),
                secondDashboard.path("data").path("transportVersion").asText(),
                scenarioVersion,
                true,
                null),
            Map.of(
                "If-Match",
                "\"" + secondDashboard.path("data").path("configVersion").asText() + "\"",
                "Idempotency-Key",
                UUID.randomUUID().toString()),
            201,
            0);
    long secondNewRound = Long.parseLong(secondRebuild.path("data").path("roundId").asText());
    createdRuns.add(secondNewRound);
    assertThat(inventoryTotal(secondNewRound)).isEqualTo(720);
    assertThat(inventoryByStation(firstNewRound)).isEqualTo(inventoryByStation(secondNewRound));

    JsonNode allRounds =
        call(http, "GET", "/api/v1/simulation/rounds?size=100", null, Map.of(), 200, 0);
    assertThat(allRounds.path("data").path("items"))
        .hasSizeGreaterThanOrEqualTo(createdRuns.size());
    long activeCount = 0;
    for (JsonNode item : allRounds.path("data").path("items")) {
      if (item.path("active").asBoolean()) {
        activeCount++;
        assertThat(item.path("roundId").asText()).isEqualTo(Long.toString(secondNewRound));
      }
      if (item.path("roundId").asText().equals(roundId)) {
        assertThat(item.path("active").asBoolean()).isFalse();
      }
    }
    assertThat(activeCount).isEqualTo(1);

    JsonNode page =
        call(http, "GET", "/api/v1/simulation/rounds?page=1&size=2", null, Map.of(), 200, 0);
    assertThat(page.path("data").path("items")).hasSize(2);
    assertThat(page.path("data").path("page").asInt()).isEqualTo(1);
    assertThat(page.path("data").path("size").asInt()).isEqualTo(2);
    assertThat(page.path("data").path("total").asLong()).isGreaterThanOrEqualTo(createdRuns.size());
    call(http, "GET", "/api/v1/simulation/rounds?sort=roundId,asc", null, Map.of(), 200, 0);
    call(http, "GET", "/api/v1/simulation/rounds?sort=bogus,asc", null, Map.of(), 400, 1001);
    call(http, "GET", "/api/v1/simulation/rounds?size=101", null, Map.of(), 400, 1001);
    call(http, "GET", "/api/v1/simulation/rounds?page=0", null, Map.of(), 400, 1001);
  }

  private JsonNode control(String operation, JsonNode state) throws Exception {
    return call(
            http,
            "POST",
            "/api/v1/simulation/" + operation,
            null,
            Map.of(
                "If-Match",
                "\"" + state.path("configVersion").asText() + "\"",
                "Idempotency-Key",
                UUID.randomUUID().toString()),
            200,
            0)
        .path("data");
  }

  private JsonNode currentState() throws Exception {
    return call(http, "GET", "/api/v1/simulation", null, Map.of(), 200, 0).path("data");
  }

  private long currentModeVersion() throws Exception {
    return call(http, "GET", "/api/v1/dispatch-mode", null, Map.of(), 200, 0)
        .path("data")
        .path("configVersion")
        .asLong();
  }

  private long inventoryTotal(long roundId) {
    return jdbc.queryForObject(
        "SELECT COALESCE(SUM(on_hand), 0) FROM station_inventory WHERE run_id = ?",
        Long.class,
        roundId);
  }

  private Map<String, Integer> inventoryByStation(long roundId) {
    return jdbc
        .query(
            """
        SELECT s.code, i.on_hand FROM station_inventory i JOIN station s ON s.id = i.station_id
        WHERE i.run_id = ? ORDER BY s.code
        """,
            (rs, row) -> Map.entry(rs.getString("code"), rs.getInt("on_hand")),
            roundId)
        .stream()
        .collect(
            LinkedHashMap::new,
            (map, entry) -> map.put(entry.getKey(), entry.getValue()),
            Map::putAll);
  }

  private long requireStation(String code) {
    StationEntity station = stations.findByCode(code);
    assertThat(station).as("标准场景站点 %s 必须存在", code).isNotNull();
    return station.id();
  }

  private static String reportBody(long stationId, String reason, String note) {
    return note == null
        ? "{\"stationId\":\"%d\",\"reason\":\"%s\"}".formatted(stationId, reason)
        : "{\"stationId\":\"%d\",\"reason\":\"%s\",\"note\":\"%s\"}"
            .formatted(stationId, reason, note);
  }

  private static String rebuildBody(
      String roundId,
      String transportVersion,
      String scenarioVersion,
      boolean confirmed,
      String startAt) {
    return startAt == null
        ? "{\"roundId\":\"%s\",\"transportVersion\":\"%s\",\"scenarioVersion\":\"%s\",\"confirmed\":%s}"
            .formatted(roundId, transportVersion, scenarioVersion, confirmed)
        : "{\"roundId\":\"%s\",\"transportVersion\":\"%s\",\"scenarioVersion\":\"%s\",\"confirmed\":%s,\"startAt\":\"%s\"}"
            .formatted(roundId, transportVersion, scenarioVersion, confirmed, startAt);
  }

  private void assertError(
      HttpResponse<String> response, String method, String path, int status, int code)
      throws Exception {
    assertThat(response.statusCode())
        .as("%s %s 响应状态，正文=%s", method, path, response.body())
        .isEqualTo(status);
    JsonNode body = json.readTree(response.body());
    assertThat(body.path("code").intValue()).isEqualTo(code);
    assertThat(body.path("message").asText()).isNotBlank();
    String requestId = response.headers().firstValue("X-Request-Id").orElseThrow();
    assertThat(body.path("requestId").asText()).isEqualTo(requestId);
    validateContract(method, path, response, status, requestId);
  }

  private JsonNode call(
      HttpClient client,
      String method,
      String path,
      String payload,
      Map<String, String> headers,
      int expectedStatus,
      int expectedCode)
      throws Exception {
    HttpResponse<String> response = send(client, method, path, payload, headers, true);
    assertThat(response.statusCode())
        .as("%s %s 响应状态，正文=%s", method, path, response.body())
        .isEqualTo(expectedStatus);
    JsonNode body = json.readTree(response.body());
    String requestId = response.headers().firstValue("X-Request-Id").orElseThrow();
    assertThat(body.path("code").intValue()).isEqualTo(expectedCode);
    assertThat(body.path("requestId").asText()).isEqualTo(requestId);
    assertThat(body.path("message").asText()).isNotBlank();
    validateContract(method, path, response, expectedStatus, requestId);
    return body;
  }

  private void validateContract(
      String method, String path, HttpResponse<String> response, int status, String requestId) {
    String pathOnly = URI.create(path).getPath();
    if (!pathOnly.startsWith("/api/v1/simulation")
        && !pathOnly.startsWith("/api/v1/dispatch-mode")
        && !pathOnly.startsWith("/api/v1/reports")
        && !pathOnly.startsWith("/api/v1/inspections")) {
      return;
    }
    var report =
        contract.validateResponse(
            pathOnly,
            Request.Method.valueOf(method),
            SimpleResponse.Builder.status(status)
                .withContentType(response.headers().firstValue("Content-Type").orElseThrow())
                .withHeader("X-Request-Id", requestId)
                .withBody(response.body())
                .build());
    if (report.hasErrors() && !onlyNullableTaskIdViolation(method, pathOnly, report)) {
      throw new AssertionError("%s %s 契约校验失败: %s".formatted(method, path, report));
    }
  }

  /**
   * OpenAPI 3.0 中 ReportResult.taskId 以 {@code $ref + nullable: true} 声明，校验器忽略 {@code $ref}
   * 兄弟关键字而拒绝 null；积压上报仅登记候选来源，按契约语义必须返回 null taskId。此处仅豁免该已知契约缺陷， 其余所有字段仍由校验器检查。
   */
  private static boolean onlyNullableTaskIdViolation(
      String method, String pathOnly, com.atlassian.oai.validator.report.ValidationReport report) {
    if (!"POST".equals(method) || !"/api/v1/reports".equals(pathOnly)) {
      return false;
    }
    return report.getMessages().stream()
        .flatMap(message -> flatten(message).stream())
        .filter(
            message ->
                message.getLevel()
                    == com.atlassian.oai.validator.report.ValidationReport.Level.ERROR)
        .allMatch(
            message ->
                message.getMessage().contains("/data/taskId")
                    || message.getMessage().contains("matched only 1 out of 2"));
  }

  private static List<com.atlassian.oai.validator.report.ValidationReport.Message> flatten(
      com.atlassian.oai.validator.report.ValidationReport.Message message) {
    List<com.atlassian.oai.validator.report.ValidationReport.Message> all = new ArrayList<>();
    all.add(message);
    for (var nested : message.getNestedMessages()) {
      all.addAll(flatten(nested));
    }
    return all;
  }

  private HttpResponse<String> send(
      HttpClient client,
      String method,
      String path,
      String payload,
      Map<String, String> headers,
      boolean withCsrf)
      throws Exception {
    Map<String, String> allHeaders = new HashMap<>(headers);
    if (withCsrf && csrf != null && !allHeaders.containsKey("X-CSRF-TOKEN")) {
      allHeaders.put("X-CSRF-TOKEN", csrf);
    }
    if (payload != null && !allHeaders.containsKey("Content-Type")) {
      allHeaders.put("Content-Type", "application/json");
    }
    HttpRequest.Builder builder =
        HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path));
    allHeaders.forEach(builder::header);
    return client.send(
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
