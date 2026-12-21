package cn.campusbike.dispatch;

import static org.assertj.core.api.Assertions.assertThat;

import com.atlassian.oai.validator.OpenApiInteractionValidator;
import com.atlassian.oai.validator.model.Request;
import com.atlassian.oai.validator.model.SimpleResponse;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.CookieManager;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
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
import org.yaml.snakeyaml.Yaml;

/**
 * 统一任务池、方案进度、执行批次重试与撤销补偿接口集成验证。
 *
 * <p>使用真实 MySQL 8、管理员 Session/CSRF 与 {@link OpenApiInteractionValidator}，覆盖
 * QUE-01、AUTH-02、AUTH-04、EXE-02、EXE-04、EXE-06、SAFE-05。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("integration")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class DispatchEndpointIT {
  private static final String SCENARIO_VERSION = "nuist-pukou-v1";
  private static final String TAG = Long.toString(System.nanoTime(), 36);
  private static final LocalDateTime SIM_AT = LocalDateTime.of(2026, 12, 21, 7, 45);
  private static final LocalDateTime PAST_RETRY_AT = LocalDateTime.of(2020, 1, 1, 0, 0);

  @LocalServerPort private int port;

  @Value("${CAMPUS_TEST_ADMIN_PASSWORD}")
  private String password;

  @Autowired private ObjectMapper json;
  @Autowired private JdbcTemplate jdbc;

  private final CookieManager cookies = new CookieManager();
  private final HttpClient http = HttpClient.newBuilder().cookieHandler(cookies).build();
  private final OpenApiInteractionValidator contract = normalizedContract();

  private String csrf;
  private Long previousActiveRunId;
  private long runId;
  private long adminId;
  private long stationA;
  private long stationB;
  private long stationC;
  private long stationD;
  private long truckOne;
  private long truckTwo;
  private long eventId;
  private long eventTask;
  private long patrolTask;
  private long reportTask;
  private long compensationSeedTask;
  private long retryTask;
  private long doneTask;
  private long progressTask;
  private long progressDoneTask;
  private long retryPlan;
  private long progressPlan;
  private long donePlan;
  private long exhaustPlan;
  private long retryTrip;
  private long progressActiveTrip;
  private long retryAllocation;
  private long doneAllocation;
  private long retryLoadBatch;
  private long retryUnloadBatch;
  private long exhaustBatch;
  private long maxLogIdBeforeLogin;
  private final List<String> idempotencyKeys = new ArrayList<>();

  @BeforeAll
  void setUp() throws Exception {
    adminId =
        jdbc.queryForObject(
            "SELECT id FROM admin_account WHERE username = 'admin' LIMIT 1", Long.class);
    stationA = createStation("SA" + TAG, "甲站" + TAG, "WEST", "NA" + TAG, 500);
    stationB = createStation("SB" + TAG, "乙站" + TAG, "EAST", "NB" + TAG, 500);
    stationC = createStation("SC" + TAG, "丙站" + TAG, "SOUTH", "NC" + TAG, 500);
    stationD = createStation("SD" + TAG, "丁站" + TAG, "NORTH", "ND" + TAG, 12);
    insertPolicy(stationA, 300);
    insertPolicy(stationB, 200);
    insertPolicy(stationC, 200);
    insertPolicy(stationD, 10);

    var previous =
        jdbc.query(
            "SELECT id FROM simulation_run WHERE active_slot = 1 ORDER BY id LIMIT 1",
            rs -> rs.next() ? rs.getLong("id") : null);
    previousActiveRunId = previous;
    if (previousActiveRunId != null) {
      jdbc.update("UPDATE simulation_run SET active_slot = NULL WHERE id = ?", previousActiveRunId);
    }
    runId = createRun();

    insertInventory(stationA, 316, 0, 0);
    insertInventory(stationB, 200, 4, 0);
    insertInventory(stationC, 198, 0, 0);
    insertInventory(stationD, 2, 0, 0);
    truckOne = createTruck("T1" + TAG, "TO_PICKUP", "NA" + TAG, 0);
    truckTwo = createTruck("T2" + TAG, "IN_TRANSIT", "NB" + TAG, 4);

    eventId = createEvent();
    eventTask =
        createTask(
            "task-event-" + TAG,
            "ei-event-" + TAG,
            "EVENT",
            "PRE_DISPATCH",
            "EVENT_WINDOW",
            stationA,
            null,
            null,
            1,
            SIM_AT.plusMinutes(15),
            "NORMAL",
            "WAITING",
            5,
            0,
            0,
            null);
    patrolTask =
        createTask(
            "task-patrol-" + TAG,
            null,
            "PATROL",
            "REPLENISH",
            "THRESHOLD",
            stationB,
            null,
            null,
            2,
            null,
            "HIGH",
            "WAITING",
            6,
            0,
            0,
            null);
    reportTask =
        createTask(
            "task-report-" + TAG,
            null,
            "REPORT",
            "REPLENISH",
            "SHORTAGE_REPORT",
            stationC,
            null,
            null,
            4,
            null,
            "LOW",
            "WAITING",
            3,
            0,
            0,
            null);
    compensationSeedTask =
        createTask(
            "task-comp-seed-" + TAG,
            null,
            "COMPENSATION",
            "COMPENSATE",
            "REVERSAL",
            stationC,
            stationA,
            null,
            4,
            null,
            "LOW",
            "WAITING",
            3,
            0,
            0,
            null);
    retryTask =
        createTask(
            "task-retry-" + TAG,
            null,
            "PATROL",
            "REPLENISH",
            "THRESHOLD",
            stationD,
            null,
            null,
            2,
            null,
            "HIGH",
            "CLAIMED",
            4,
            0,
            4,
            truckOne);
    doneTask =
        createTask(
            "task-done-" + TAG,
            null,
            "MANUAL",
            "REPLENISH",
            "MANUAL_TASK",
            stationC,
            null,
            null,
            3,
            null,
            "NORMAL",
            "COMPLETED",
            8,
            8,
            0,
            null);
    progressDoneTask =
        createTask(
            "task-progress-done-" + TAG,
            "ei-progress-done-" + TAG,
            "EVENT",
            "PRE_DISPATCH",
            "EVENT_WINDOW",
            stationD,
            null,
            null,
            3,
            SIM_AT.plusMinutes(15),
            "NORMAL",
            "COMPLETED",
            6,
            6,
            0,
            null);
    progressTask =
        createTask(
            "task-progress-active-" + TAG,
            "ei-progress-active-" + TAG,
            "EVENT",
            "PRE_DISPATCH",
            "EVENT_WINDOW",
            stationD,
            null,
            null,
            3,
            SIM_AT.plusMinutes(15),
            "NORMAL",
            "EXECUTING",
            4,
            0,
            4,
            truckTwo);

    retryPlan = createPlan("plan-retry-" + TAG, 100, "PATROL", "PENDING", 4, 0, null);
    progressPlan = createPlan("plan-progress-" + TAG, 101, "EVENT", "EXECUTING", 10, 6, null);
    donePlan =
        createPlan("plan-done-" + TAG, 102, "MANUAL", "SUCCESS", 8, 8, SIM_AT.plusMinutes(6));
    exhaustPlan = createPlan("plan-exhaust-" + TAG, 103, "PATROL", "PENDING", 1, 0, null);

    retryTrip =
        createTrip(
            retryPlan,
            1,
            truckOne,
            truckOne,
            stationB,
            "RESERVED",
            4,
            null,
            SIM_AT.plusMinutes(10),
            null,
            300,
            0,
            route(List.of(100)));
    createTrip(
        progressPlan,
        1,
        truckOne,
        null,
        stationB,
        "COMPLETED",
        6,
        SIM_AT.plusMinutes(1),
        SIM_AT.plusMinutes(5),
        SIM_AT.plusMinutes(5),
        500,
        500,
        route(List.of(200, 300)));
    progressActiveTrip =
        createTrip(
            progressPlan,
            2,
            truckTwo,
            truckTwo,
            stationB,
            "DEPARTED",
            4,
            SIM_AT.plusMinutes(2),
            SIM_AT.plusMinutes(10),
            null,
            400,
            200,
            route(List.of(400)));
    createTrip(
        donePlan,
        1,
        truckOne,
        null,
        stationA,
        "COMPLETED",
        8,
        SIM_AT.plusMinutes(1),
        SIM_AT.plusMinutes(6),
        SIM_AT.plusMinutes(6),
        600,
        600,
        route(List.of(600)));
    long exhaustTrip =
        createTrip(
            exhaustPlan,
            1,
            truckOne,
            null,
            stationA,
            "COMPLETED",
            1,
            SIM_AT.plusMinutes(1),
            SIM_AT.plusMinutes(2),
            SIM_AT.plusMinutes(2),
            100,
            100,
            route(List.of(100)));

    retryAllocation =
        createAllocation(
            retryTrip, retryTask, retryTask, stationD, 1, 4, 0, SIM_AT.plusMinutes(10));
    createAllocation(
        tripOf(progressPlan, 1), progressDoneTask, null, stationD, 1, 6, 6, SIM_AT.plusMinutes(5));
    createAllocation(
        progressActiveTrip, progressTask, progressTask, stationD, 1, 4, 0, SIM_AT.plusMinutes(10));
    doneAllocation =
        createAllocation(
            tripOf(donePlan, 1), doneTask, null, stationC, 1, 8, 8, SIM_AT.plusMinutes(6));

    retryLoadBatch =
        createBatch(
            retryTrip, "LOAD", 0, stationB, 4, SIM_AT, "RETRY_WAIT", 1, PAST_RETRY_AT, null, 1);
    retryUnloadBatch =
        createBatch(
            retryTrip,
            "UNLOAD",
            1,
            stationD,
            4,
            SIM_AT.plusMinutes(10),
            "PENDING",
            0,
            null,
            null,
            0);
    createBatch(
        tripOf(progressPlan, 1),
        "LOAD",
        0,
        stationB,
        6,
        SIM_AT,
        "SUCCESS",
        0,
        null,
        SIM_AT.plusMinutes(1),
        1);
    createBatch(
        tripOf(progressPlan, 1),
        "UNLOAD",
        1,
        stationD,
        6,
        SIM_AT.plusMinutes(5),
        "SUCCESS",
        0,
        null,
        SIM_AT.plusMinutes(5),
        1);
    createBatch(
        progressActiveTrip,
        "LOAD",
        0,
        stationB,
        4,
        SIM_AT,
        "SUCCESS",
        0,
        null,
        SIM_AT.plusMinutes(2),
        1);
    createBatch(
        progressActiveTrip,
        "UNLOAD",
        1,
        stationD,
        4,
        SIM_AT.plusMinutes(10),
        "PENDING",
        0,
        null,
        null,
        0);
    createBatch(
        tripOf(donePlan, 1),
        "LOAD",
        0,
        stationA,
        8,
        SIM_AT,
        "SUCCESS",
        0,
        null,
        SIM_AT.plusMinutes(1),
        1);
    createBatch(
        tripOf(donePlan, 1),
        "UNLOAD",
        1,
        stationC,
        8,
        SIM_AT.plusMinutes(6),
        "SUCCESS",
        0,
        null,
        SIM_AT.plusMinutes(6),
        1);
    exhaustBatch =
        createBatch(
            exhaustTrip, "LOAD", 0, stationA, 1, SIM_AT, "RETRY_WAIT", 3, PAST_RETRY_AT, null, 5);

    insertFailure(retryLoadBatch, 0, 3003, true, "数据库锁等待超时，待退避重试", "req-" + TAG + "-a0");
    insertFailure(
        retryLoadBatch, 1, 3003, true, "数据库锁等待超时 token=hidden-secret", "req-" + TAG + "-a1");

    maxLogIdBeforeLogin =
        jdbc.queryForObject("SELECT COALESCE(MAX(id), 0) FROM operation_log", Long.class);
    var csrfResponse = send("GET", "/api/v1/auth/csrf", null, Map.of(), false);
    String preLogin = json.readTree(csrfResponse.body()).path("data").path("token").asText();
    String credentials = json.writeValueAsString(Map.of("username", "admin", "password", password));
    var login =
        send("POST", "/api/v1/auth/login", credentials, Map.of("X-CSRF-TOKEN", preLogin), false);
    assertThat(login.statusCode()).as("登录响应=%s", login.body()).isEqualTo(200);
    var csrfAfter = send("GET", "/api/v1/auth/csrf", null, Map.of(), false);
    csrf = json.readTree(csrfAfter.body()).path("data").path("token").asText();
    assertThat(csrf).isNotBlank();
  }

  @AfterAll
  void cleanUp() {
    if (runId == 0) {
      return;
    }
    jdbc.update("DELETE FROM reversal WHERE run_id = ?", runId);
    jdbc.update(
        "DELETE FROM operation_log WHERE run_id = ? OR dedup_key LIKE ?",
        runId,
        adminId + ":" + TAG + "%");
    jdbc.update(
        "DELETE FROM operation_log WHERE id > ? AND action = 'AUTH_LOGIN'", maxLogIdBeforeLogin);
    jdbc.update(
        "DELETE FROM batch_failure WHERE batch_id IN ("
            + " SELECT b.id FROM execution_batch b"
            + " JOIN dispatch_trip t ON t.id = b.trip_id"
            + " JOIN dispatch_plan p ON p.id = t.plan_id WHERE p.run_id = ?)",
        runId);
    jdbc.update("DELETE FROM inventory_movement WHERE run_id = ?", runId);
    jdbc.update(
        "DELETE FROM execution_batch WHERE trip_id IN ("
            + " SELECT t.id FROM dispatch_trip t"
            + " JOIN dispatch_plan p ON p.id = t.plan_id WHERE p.run_id = ?)",
        runId);
    jdbc.update(
        "DELETE FROM trip_allocation WHERE task_id IN (SELECT id FROM dispatch_task WHERE run_id = ?)",
        runId);
    jdbc.update(
        "DELETE FROM dispatch_trip WHERE plan_id IN (SELECT id FROM dispatch_plan WHERE run_id = ?)",
        runId);
    jdbc.update("DELETE FROM dispatch_plan WHERE run_id = ?", runId);
    jdbc.update("DELETE FROM dispatch_task WHERE run_id = ?", runId);
    jdbc.update("DELETE FROM station_inventory WHERE run_id = ?", runId);
    jdbc.update("DELETE FROM dispatch_truck WHERE run_id = ?", runId);
    jdbc.update("DELETE FROM event_target WHERE event_id = ?", eventId);
    jdbc.update("DELETE FROM campus_event WHERE id = ?", eventId);
    jdbc.update(
        "DELETE FROM station_policy WHERE station_id IN (?, ?, ?, ?)",
        stationA,
        stationB,
        stationC,
        stationD);
    jdbc.update(
        "DELETE FROM station WHERE id IN (?, ?, ?, ?)", stationA, stationB, stationC, stationD);
    jdbc.update("DELETE FROM simulation_run WHERE id = ?", runId);
    if (previousActiveRunId != null) {
      jdbc.update("UPDATE simulation_run SET active_slot = 1 WHERE id = ?", previousActiveRunId);
    }
  }

  @Test
  @Order(1)
  void readEndpointsRequireSessionAndWritesRequireCsrf() throws Exception {
    HttpClient anonymous = HttpClient.newHttpClient();
    for (String path : List.of("/api/v1/tasks", "/api/v1/plans", "/api/v1/plans/" + retryPlan)) {
      HttpResponse<String> response =
          anonymous.send(
              HttpRequest.newBuilder(URI.create(base() + path)).GET().build(),
              HttpResponse.BodyHandlers.ofString());
      assertThat(response.statusCode()).as(path).isEqualTo(401);
      JsonNode body = json.readTree(response.body());
      assertThat(body.path("code").asInt()).isEqualTo(1002);
      validate(response, "GET", path, 401);
    }

    String key = key("csrf");
    var noCsrf =
        send(
            "POST",
            "/api/v1/tasks",
            json.writeValueAsString(Map.of("stationId", Long.toString(stationD))),
            Map.of("Idempotency-Key", key),
            false);
    assertThat(noCsrf.statusCode()).isEqualTo(403);
    assertThat(json.readTree(noCsrf.body()).path("code").asInt()).isEqualTo(1003);
    validate(noCsrf, "POST", "/api/v1/tasks", 403);
    assertThat(taskCount()).isEqualTo(8);
  }

  @Test
  @Order(2)
  void preDispatchRerunRejectsInvalidInvocationsAndIsIdempotent() throws Exception {
    int tasksBefore = taskCount();
    int stockBefore = stockSum();

    jdbc.update("UPDATE simulation_run SET clock = 'PAUSED' WHERE id = ?", runId);
    call(
        "POST",
        "/api/v1/plans/pre-dispatch",
        preDispatchBody(Long.toString(eventId), "2026-12-21"),
        Map.of("Idempotency-Key", key("pre-paused")),
        409,
        2003);
    jdbc.update("UPDATE simulation_run SET clock = 'RUNNING' WHERE id = ?", runId);

    call(
        "POST",
        "/api/v1/plans/pre-dispatch",
        preDispatchBody("999999999", "2026-12-21"),
        Map.of("Idempotency-Key", key("pre-missing")),
        404,
        1004);
    call(
        "POST",
        "/api/v1/plans/pre-dispatch",
        preDispatchBody(Long.toString(eventId), "2026-12-22"),
        Map.of("Idempotency-Key", key("pre-late")),
        409,
        3003);
    assertThat(taskCount()).isEqualTo(tasksBefore);
    assertThat(stockSum()).isEqualTo(stockBefore);

    String body = preDispatchBody(Long.toString(eventId), "2026-12-21");
    String firstKey = key("pre-ok");
    JsonNode first =
        call(
            "POST",
            "/api/v1/plans/pre-dispatch",
            body,
            Map.of("Idempotency-Key", firstKey),
            200,
            0);
    JsonNode data = first.path("data");
    assertThat(data.path("eventId").asText()).isEqualTo(Long.toString(eventId));
    assertThat(data.path("eventInstanceId").asText()).startsWith("2026-12-21:" + eventId + ":");
    assertThat(data.path("items")).hasSize(1);
    JsonNode item = data.path("items").get(0);
    assertThat(item.path("stationId").asText()).isEqualTo(Long.toString(stationA));
    assertThat(item.path("demandRound").asInt()).isEqualTo(1);
    assertThat(item.path("taskId").asText()).matches("^[1-9][0-9]*$");
    assertThat(item.path("resultCode").asInt()).isZero();
    long createdTask = item.path("taskId").asLong();

    JsonNode replay =
        call(
            "POST",
            "/api/v1/plans/pre-dispatch",
            body,
            Map.of("Idempotency-Key", firstKey),
            200,
            0);
    assertThat(replay.path("data")).isEqualTo(data);
    assertThat(taskCount()).isEqualTo(tasksBefore + 1);
    assertThat(
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM dispatch_task WHERE run_id = ? AND id = ? AND source = 'MANUAL'"
                    + " AND reason = 'EVENT_RERUN' AND task_type = 'PRE_DISPATCH'",
                Integer.class,
                runId,
                createdTask))
        .isEqualTo(1);

    call(
        "POST",
        "/api/v1/plans/pre-dispatch",
        preDispatchBody(Long.toString(eventId), "2026-12-23"),
        Map.of("Idempotency-Key", firstKey),
        409,
        2002);
  }

  @Test
  @Order(3)
  void manualTaskCreationIsIdempotentAndRejectsReusedKeyWithDifferentPayload() throws Exception {
    String body =
        json.writeValueAsString(Map.of("stationId", Long.toString(stationD), "note", "补充车辆"));
    String key = key("manual-ok");
    int tasksBefore = taskCount();

    JsonNode created = call("POST", "/api/v1/tasks", body, Map.of("Idempotency-Key", key), 201, 0);
    JsonNode data = created.path("data");
    String taskId = data.path("id").asText();
    assertThat(taskId).matches("^[1-9][0-9]*$");
    assertThat(data.path("source").asText()).isEqualTo("MANUAL");
    assertThat(data.path("taskType").asText()).isEqualTo("REPLENISH");
    assertThat(data.path("reason").asText()).isEqualTo("MANUAL_TASK");
    assertThat(data.path("stationId").asText()).isEqualTo(Long.toString(stationD));
    assertThat(data.path("state").asText()).isEqualTo("WAITING");
    assertThat(data.path("quantity").asInt()).isEqualTo(8);
    assertThat(data.path("claimable").asInt()).isEqualTo(8);
    assertThat(data.path("priority").asInt()).isEqualTo(4);
    assertThat(data.path("urgency").asText()).isEqualTo("LOW");

    JsonNode replay = call("POST", "/api/v1/tasks", body, Map.of("Idempotency-Key", key), 201, 0);
    assertThat(replay.path("data").path("id").asText()).isEqualTo(taskId);
    assertThat(taskCount()).isEqualTo(tasksBefore + 1);

    call(
        "POST",
        "/api/v1/tasks",
        json.writeValueAsString(Map.of("stationId", Long.toString(stationA), "note", "补充车辆")),
        Map.of("Idempotency-Key", key),
        409,
        2002);

    call(
        "POST",
        "/api/v1/tasks",
        json.writeValueAsString(Map.of("stationId", Long.toString(stationD), "bogus", true)),
        Map.of("Idempotency-Key", key("unknown-field")),
        400,
        1001);
    call(
        "POST",
        "/api/v1/tasks",
        json.writeValueAsString(
            Map.of("stationId", Long.toString(stationD), "note", "x".repeat(257))),
        Map.of("Idempotency-Key", key("long-note")),
        400,
        1001);
    call(
        "POST",
        "/api/v1/tasks",
        json.writeValueAsString(Map.of("stationId", Long.toString(stationD))),
        Map.of(),
        400,
        1001);
  }

  @Test
  @Order(4)
  void planQueriesExposeProgressWithoutCountingAcceptanceAsDelivery() throws Exception {
    JsonNode pending =
        call("GET", "/api/v1/plans/" + retryPlan + "/progress", null, Map.of(), 200, 0);
    JsonNode pendingData = pending.path("data");
    assertThat(pendingData.path("id").asText()).isEqualTo(Long.toString(retryPlan));
    assertThat(pendingData.path("state").asText()).isEqualTo("PENDING");
    assertThat(pendingData.path("claimed").asInt()).isEqualTo(4);
    assertThat(pendingData.path("delivered").asInt()).isZero();
    // 尚未装车的 RESERVED 趟次只计入 remaining，不得计入实际在途量 inTransit。
    assertThat(pendingData.path("inTransit").asInt()).isZero();
    assertThat(pendingData.path("remaining").asInt()).isEqualTo(4);
    assertThat(pendingData.path("cancelRequested").asBoolean()).isFalse();
    assertThat(pendingData.path("trips")).hasSize(1);
    JsonNode pendingTrip = pendingData.path("trips").get(0);
    assertThat(pendingTrip.path("id").asText()).isEqualTo(Long.toString(retryTrip));
    assertThat(pendingTrip.path("state").asText()).isEqualTo("RESERVED");
    assertThat(pendingTrip.path("truckId").asText()).isEqualTo(Long.toString(truckOne));
    assertThat(pendingTrip.path("batches")).hasSize(2);
    assertThat(pendingTrip.path("batches").get(0).path("state").asText()).isEqualTo("RETRY_WAIT");
    assertThat(pendingTrip.path("batches").get(0).path("retryCount").asInt()).isEqualTo(1);

    JsonNode partial =
        call("GET", "/api/v1/plans/" + progressPlan + "/progress", null, Map.of(), 200, 0);
    JsonNode partialData = partial.path("data");
    assertThat(partialData.path("state").asText()).isEqualTo("EXECUTING");
    assertThat(partialData.path("claimed").asInt()).isEqualTo(10);
    assertThat(partialData.path("delivered").asInt()).isEqualTo(6);
    assertThat(partialData.path("inTransit").asInt()).isEqualTo(4);
    assertThat(partialData.path("remaining").asInt()).isEqualTo(4);
    assertThat(partialData.path("trips")).hasSize(2);
    assertThat(partialData.path("trips").get(0).path("state").asText()).isEqualTo("COMPLETED");
    assertThat(partialData.path("trips").get(1).path("state").asText()).isEqualTo("DEPARTED");

    JsonNode detail = call("GET", "/api/v1/plans/" + retryPlan, null, Map.of(), 200, 0);
    JsonNode detailData = detail.path("data");
    assertThat(detailData.path("executionKey").asText()).isEqualTo("plan-retry-" + TAG);
    assertThat(detailData.path("cycleNo").asLong()).isEqualTo(100L);
    assertThat(detailData.path("source").asText()).isEqualTo("PATROL");
    assertThat(detailData.path("trips")).hasSize(1);
    JsonNode planTrip = detailData.path("trips").get(0);
    assertThat(planTrip.path("tripNo").asInt()).isEqualTo(1);
    assertThat(planTrip.path("truckCode").asText()).isEqualTo("T1" + TAG);
    assertThat(planTrip.path("pickupName").asText()).isEqualTo("乙站" + TAG);
    assertThat(planTrip.path("allocations")).hasSize(1);
    JsonNode allocation = planTrip.path("allocations").get(0);
    assertThat(allocation.path("taskId").asText()).isEqualTo(Long.toString(retryTask));
    assertThat(allocation.path("stationName").asText()).isEqualTo("丁站" + TAG);

    JsonNode batch = call("GET", "/api/v1/batches/" + retryLoadBatch, null, Map.of(), 200, 0);
    JsonNode batchData = batch.path("data");
    assertThat(batchData.path("tripId").asText()).isEqualTo(Long.toString(retryTrip));
    assertThat(batchData.path("stage").asText()).isEqualTo("LOAD");
    assertThat(batchData.path("stopNo").asInt()).isZero();
    assertThat(batchData.path("state").asText()).isEqualTo("RETRY_WAIT");
    assertThat(batchData.path("retryCount").asInt()).isEqualTo(1);
    assertThat(batchData.path("failures")).hasSize(2);
    assertThat(batchData.path("failures").get(0).path("attemptNo").asInt()).isZero();
    assertThat(batchData.path("failures").get(1).path("attemptNo").asInt()).isEqualTo(1);
    assertThat(batchData.path("failures").get(0).path("requestId").asText())
        .isEqualTo("req-" + TAG + "-a0");
    assertThat(batchData.toString()).doesNotContain("hidden-secret").contains("[REDACTED]");

    JsonNode allPlans =
        call("GET", "/api/v1/plans?roundId=" + runId + "&size=100", null, Map.of(), 200, 0);
    assertThat(allPlans.path("data").path("total").asLong()).isEqualTo(4L);
    Set<String> planIds = new HashSet<>();
    allPlans.path("data").path("items").forEach(node -> planIds.add(node.path("id").asText()));
    assertThat(planIds)
        .contains(
            Long.toString(retryPlan),
            Long.toString(progressPlan),
            Long.toString(donePlan),
            Long.toString(exhaustPlan));

    JsonNode successful =
        call("GET", "/api/v1/plans?state=SUCCESS&roundId=" + runId, null, Map.of(), 200, 0);
    assertThat(successful.path("data").path("total").asLong()).isEqualTo(1L);
    assertThat(successful.path("data").path("items").get(0).path("id").asText())
        .isEqualTo(Long.toString(donePlan));
    JsonNode sorted =
        call(
            "GET",
            "/api/v1/plans?roundId=" + runId + "&sort=createdAt,asc&size=100",
            null,
            Map.of(),
            200,
            0);
    assertThat(sorted.path("data").path("items")).hasSize(4);
    String now = Instant.now().plusSeconds(60).toString();
    String earlier = Instant.now().minusSeconds(3600).toString();
    JsonNode windowed =
        call(
            "GET",
            "/api/v1/plans?roundId=" + runId + "&from=" + earlier + "&to=" + now,
            null,
            Map.of(),
            200,
            0);
    assertThat(windowed.path("data").path("total").asLong()).isEqualTo(4L);
    call("GET", "/api/v1/plans?from=" + now + "&to=" + earlier, null, Map.of(), 400, 1001);
    call("GET", "/api/v1/plans?from=abc", null, Map.of(), 400, 1001);
    call("GET", "/api/v1/plans?state=FOO", null, Map.of(), 400, 1001);
    call("GET", "/api/v1/plans?sort=foo,asc", null, Map.of(), 400, 1001);
    call("GET", "/api/v1/plans?roundId=999999999", null, Map.of(), 400, 1001);
    call("GET", "/api/v1/plans/999999999", null, Map.of(), 404, 1004);
    call("GET", "/api/v1/plans/abc/progress", null, Map.of(), 400, 1001);
    call("GET", "/api/v1/plans/999999999/progress", null, Map.of(), 404, 1004);
    call("GET", "/api/v1/batches/999999999", null, Map.of(), 404, 1004);
    call("GET", "/api/v1/batches/abc", null, Map.of(), 400, 1001);
  }

  @Test
  @Order(5)
  void manualRetryIsAcceptedExactlyOnceAndRejectsExhaustedOrReplayedBatches() throws Exception {
    // 无请求体写接口必须拒绝非空正文，不改变批次状态。
    call(
        "POST",
        "/api/v1/batches/" + retryLoadBatch + "/retry",
        "{\"unexpected\":true}",
        Map.of("Idempotency-Key", key("retry-extra-body")),
        400,
        1001);

    String retryKey = key("retry-ok");
    JsonNode accepted =
        call(
            "POST",
            "/api/v1/batches/" + retryLoadBatch + "/retry",
            null,
            Map.of("Idempotency-Key", retryKey),
            202,
            0);
    JsonNode acceptedData = accepted.path("data");
    assertThat(acceptedData.path("id").asText()).isEqualTo(Long.toString(retryLoadBatch));
    assertThat(acceptedData.path("state").asText()).isEqualTo("PROCESSING");
    assertThat(acceptedData.path("retryCount").asInt()).isEqualTo(2);

    // 等待后台异步重试提交装车完成。
    JsonNode loaded = null;
    long deadlineNanos = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(5);
    while (System.nanoTime() < deadlineNanos) {
      loaded = call("GET", "/api/v1/batches/" + retryLoadBatch, null, Map.of(), 200, 0);
      if ("SUCCESS".equals(loaded.path("data").path("state").asText())) {
        break;
      }
      Thread.sleep(30);
    }
    assertThat(loaded).isNotNull();
    assertThat(loaded.path("data").path("state").asText()).isEqualTo("SUCCESS");
    assertThat(loaded.path("data").path("retryCount").asInt()).isEqualTo(2);
    assertThat(loaded.path("data").path("finishAt").isNull()).isFalse();

    // 即使批次已完成，同键重放仍必须返回原始 202 PROCESSING 受理快照与原尝试序号。
    JsonNode replay =
        call(
            "POST",
            "/api/v1/batches/" + retryLoadBatch + "/retry",
            null,
            Map.of("Idempotency-Key", retryKey),
            202,
            0);
    assertThat(replay.path("data").path("id").asText()).isEqualTo(Long.toString(retryLoadBatch));
    assertThat(replay.path("data").path("state").asText()).isEqualTo("PROCESSING");
    assertThat(replay.path("data").path("retryCount").asInt()).isEqualTo(2);

    JsonNode progress =
        call("GET", "/api/v1/plans/" + retryPlan + "/progress", null, Map.of(), 200, 0);
    assertThat(progress.path("data").path("state").asText()).isEqualTo("EXECUTING");
    assertThat(progress.path("data").path("delivered").asInt()).isZero();
    assertThat(progress.path("data").path("inTransit").asInt()).isEqualTo(4);
    assertThat(progress.path("data").path("remaining").asInt()).isEqualTo(4);
    assertThat(progress.path("data").path("trips").get(0).path("state").asText())
        .isEqualTo("DEPARTED");

    call(
        "POST",
        "/api/v1/batches/" + retryLoadBatch + "/retry",
        null,
        Map.of("Idempotency-Key", key("retry-done")),
        409,
        2003);
    call(
        "POST",
        "/api/v1/batches/" + exhaustBatch + "/retry",
        null,
        Map.of("Idempotency-Key", key("retry-exhausted")),
        409,
        4001);
    call(
        "POST",
        "/api/v1/batches/" + exhaustBatch + "/retry",
        null,
        Map.of("Idempotency-Key", retryKey),
        409,
        2002);
    call("POST", "/api/v1/batches/" + retryLoadBatch + "/retry", null, Map.of(), 400, 1001);

    assertThat(
            jdbc.queryForObject(
                "SELECT on_hand FROM station_inventory WHERE run_id = ? AND station_id = ?",
                Integer.class,
                runId,
                stationB))
        .isEqualTo(196);
    assertThat(
            jdbc.queryForObject(
                "SELECT cargo FROM dispatch_truck WHERE id = ?", Integer.class, truckOne))
        .isEqualTo(4);
    assertThat(stockSum()).isEqualTo(720);
    assertThat(retryUnloadBatch).isPositive();
  }

  @Test
  @Order(6)
  void taskCancellationWithCompensationRespectsRemainingCompensatableAmount() throws Exception {
    String body = json.writeValueAsString(Map.of("reasonText", "管理员撤销并回运", "compensate", true));
    String requestKey = key("cancel-comp");
    JsonNode first =
        call(
            "POST",
            "/api/v1/tasks/" + doneTask + "/cancel",
            body,
            Map.of("Idempotency-Key", requestKey),
            200,
            0);
    JsonNode summary = first.path("data");
    assertThat(summary.path("requestKey").asText()).isEqualTo(requestKey);
    assertThat(summary.path("state").asText()).isEqualTo("COMPENSATING");
    assertThat(summary.path("lineCount").asInt()).isEqualTo(1);

    JsonNode replay =
        call(
            "POST",
            "/api/v1/tasks/" + doneTask + "/cancel",
            body,
            Map.of("Idempotency-Key", requestKey),
            200,
            0);
    assertThat(replay.path("data")).isEqualTo(summary);

    JsonNode detail = call("GET", "/api/v1/reversals/" + requestKey, null, Map.of(), 200, 0);
    JsonNode detailData = detail.path("data");
    assertThat(detailData.path("requestKey").asText()).isEqualTo(requestKey);
    assertThat(detailData.path("taskId").asText()).isEqualTo(Long.toString(doneTask));
    assertThat(detailData.path("reasonText").asText()).isEqualTo("管理员撤销并回运");
    assertThat(detailData.path("lines")).hasSize(1);
    JsonNode line = detailData.path("lines").get(0);
    assertThat(line.path("lineNo").asInt()).isEqualTo(1);
    assertThat(line.path("allocationId").asText()).isEqualTo(Long.toString(doneAllocation));
    assertThat(line.path("state").asText()).isEqualTo("COMPENSATING");
    assertThat(line.path("quantity").asInt()).isEqualTo(8);
    assertThat(line.path("compensated").asInt()).isZero();
    long compensationTask = line.path("compensationTaskId").asLong();
    assertThat(compensationTask).isPositive();
    Map<String, Object> compensation =
        jdbc.queryForMap(
            "SELECT source, task_type, reason, station_id, pickup_id, quantity, state"
                + " FROM dispatch_task WHERE id = ?",
            compensationTask);
    assertThat(compensation.get("source")).isEqualTo("COMPENSATION");
    assertThat(compensation.get("task_type")).isEqualTo("COMPENSATE");
    assertThat(compensation.get("reason")).isEqualTo("REVERSAL");
    assertThat(((Number) compensation.get("station_id")).longValue()).isEqualTo(stationA);
    assertThat(((Number) compensation.get("pickup_id")).longValue()).isEqualTo(stationC);
    assertThat(((Number) compensation.get("quantity")).intValue()).isEqualTo(8);

    call(
        "POST",
        "/api/v1/tasks/" + doneTask + "/cancel",
        body,
        Map.of("Idempotency-Key", key("cancel-over")),
        409,
        4002);
    call("GET", "/api/v1/reversals/" + key("missing"), null, Map.of(), 404, 1004);

    String revokeKey = key("revoke-plan");
    JsonNode revoked =
        call(
            "POST",
            "/api/v1/plans/" + progressPlan + "/revoke",
            json.writeValueAsString(Map.of("reasonText", "停止剩余趟次", "compensate", false)),
            Map.of("Idempotency-Key", revokeKey),
            200,
            0);
    assertThat(revoked.path("data").path("requestKey").asText()).isEqualTo(revokeKey);
    assertThat(revoked.path("data").path("state").asText()).isEqualTo("CANCELLED");
    JsonNode revokedProgress =
        call("GET", "/api/v1/plans/" + progressPlan + "/progress", null, Map.of(), 200, 0);
    assertThat(revokedProgress.path("data").path("cancelRequested").asBoolean()).isTrue();
    assertThat(
            jdbc.queryForObject(
                "SELECT cancel_requested FROM dispatch_task WHERE id = ?",
                Boolean.class,
                progressTask))
        .isTrue();
    call(
        "POST",
        "/api/v1/plans/" + progressPlan + "/revoke",
        json.writeValueAsString(Map.of("reasonText", "重复撤销", "compensate", false)),
        Map.of("Idempotency-Key", key("revoke-again")),
        409,
        2003);
    call(
        "POST",
        "/api/v1/tasks/" + doneTask + "/cancel",
        json.writeValueAsString(Map.of("reasonText", "缺少补偿标记")),
        Map.of("Idempotency-Key", key("missing-compensate")),
        400,
        1001);
    assertThat(progressActiveTrip).isPositive();
  }

  @Test
  @Order(7)
  void taskPoolListsAllSourcesSupportsFiltersAndReturnsAllocations() throws Exception {
    JsonNode page =
        call("GET", "/api/v1/tasks?roundId=" + runId + "&size=100", null, Map.of(), 200, 0);
    JsonNode data = page.path("data");
    assertThat(data.path("page").asInt()).isEqualTo(1);
    assertThat(data.path("size").asInt()).isEqualTo(100);
    assertThat(data.path("total").asLong()).isGreaterThanOrEqualTo(11L);
    assertThat(data.path("items")).hasSize((int) data.path("total").asLong());
    Set<String> sources = new HashSet<>();
    data.path("items").forEach(node -> sources.add(node.path("source").asText()));
    assertThat(sources).contains("EVENT", "PATROL", "REPORT", "MANUAL", "COMPENSATION");
    int previousPriority = 0;
    for (JsonNode item : data.path("items")) {
      assertThat(item.path("priority").asInt()).isBetween(previousPriority, 4);
      previousPriority = item.path("priority").asInt();
      assertThat(item.path("claimable").asInt()).isGreaterThanOrEqualTo(0);
    }

    JsonNode eventOnly =
        call(
            "GET",
            "/api/v1/tasks?roundId=" + runId + "&source=EVENT&size=100",
            null,
            Map.of(),
            200,
            0);
    assertThat(eventOnly.path("data").path("items")).isNotEmpty();
    eventOnly
        .path("data")
        .path("items")
        .forEach(item -> assertThat(item.path("source").asText()).isEqualTo("EVENT"));

    JsonNode completed =
        call(
            "GET",
            "/api/v1/tasks?roundId=" + runId + "&state=COMPLETED&size=100",
            null,
            Map.of(),
            200,
            0);
    Set<String> completedIds = new HashSet<>();
    completed
        .path("data")
        .path("items")
        .forEach(item -> completedIds.add(item.path("id").asText()));
    assertThat(completedIds).contains(Long.toString(doneTask), Long.toString(progressDoneTask));

    JsonNode stationOnly =
        call(
            "GET",
            "/api/v1/tasks?roundId=" + runId + "&stationId=" + stationD + "&size=100",
            null,
            Map.of(),
            200,
            0);
    stationOnly
        .path("data")
        .path("items")
        .forEach(
            item -> assertThat(item.path("stationId").asText()).isEqualTo(Long.toString(stationD)));

    JsonNode highPriority =
        call(
            "GET",
            "/api/v1/tasks?roundId=" + runId + "&priority=2&size=100",
            null,
            Map.of(),
            200,
            0);
    highPriority
        .path("data")
        .path("items")
        .forEach(item -> assertThat(item.path("priority").asInt()).isEqualTo(2));

    JsonNode descending =
        call(
            "GET",
            "/api/v1/tasks?roundId=" + runId + "&sort=priority,desc&size=100",
            null,
            Map.of(),
            200,
            0);
    int previousDesc = 4;
    for (JsonNode item : descending.path("data").path("items")) {
      assertThat(item.path("priority").asInt()).isBetween(1, previousDesc);
      previousDesc = item.path("priority").asInt();
    }

    JsonNode secondPage =
        call("GET", "/api/v1/tasks?roundId=" + runId + "&page=2&size=2", null, Map.of(), 200, 0);
    assertThat(secondPage.path("data").path("page").asInt()).isEqualTo(2);
    assertThat(secondPage.path("data").path("items")).hasSize(2);

    JsonNode detail = call("GET", "/api/v1/tasks/" + retryTask, null, Map.of(), 200, 0);
    JsonNode detailData = detail.path("data");
    assertThat(detailData.path("id").asText()).isEqualTo(Long.toString(retryTask));
    assertThat(detailData.path("state").asText()).isEqualTo("EXECUTING");
    assertThat(detailData.path("claimedPending").asInt()).isEqualTo(4);
    assertThat(detailData.path("claimable").asInt()).isZero();
    assertThat(detailData.path("allocations")).hasSize(1);
    JsonNode taskAllocation = detailData.path("allocations").get(0);
    assertThat(taskAllocation.path("id").asText()).isEqualTo(Long.toString(retryAllocation));
    assertThat(taskAllocation.path("tripId").asText()).isEqualTo(Long.toString(retryTrip));
    assertThat(taskAllocation.path("planId").asText()).isEqualTo(Long.toString(retryPlan));
    assertThat(taskAllocation.path("taskId").asText()).isEqualTo(Long.toString(retryTask));
    assertThat(taskAllocation.path("stationId").asText()).isEqualTo(Long.toString(stationD));

    call("GET", "/api/v1/tasks?state=FOO", null, Map.of(), 400, 1001);
    call("GET", "/api/v1/tasks?priority=5", null, Map.of(), 400, 1001);
    call("GET", "/api/v1/tasks?page=0", null, Map.of(), 400, 1001);
    call("GET", "/api/v1/tasks?sort=foo,asc", null, Map.of(), 400, 1001);
    call("GET", "/api/v1/tasks?stationId=abc", null, Map.of(), 400, 1001);
    call("GET", "/api/v1/tasks?roundId=999999999", null, Map.of(), 400, 1001);
    call("GET", "/api/v1/tasks/999999999", null, Map.of(), 404, 1004);
    call("GET", "/api/v1/tasks/abc", null, Map.of(), 400, 1001);
    assertThat(idempotencyKeys).isNotEmpty();
  }

  private JsonNode call(
      String method,
      String path,
      String payload,
      Map<String, String> headers,
      int expectedStatus,
      int expectedCode)
      throws Exception {
    HttpResponse<String> response = send(method, path, payload, headers, true);
    assertThat(response.statusCode())
        .as("%s %s 响应状态，正文=%s", method, path, response.body())
        .isEqualTo(expectedStatus);
    JsonNode body = json.readTree(response.body());
    String requestId = response.headers().firstValue("X-Request-Id").orElseThrow();
    assertThat(body.path("requestId").asText()).isEqualTo(requestId);
    assertThat(body.path("code").intValue()).isEqualTo(expectedCode);
    assertThat(body.path("message").asText()).isNotBlank();
    validate(response, method, URI.create(path).getPath(), expectedStatus);
    return body;
  }

  private void validate(
      HttpResponse<String> response, String method, String path, int expectedStatus) {
    String requestId = response.headers().firstValue("X-Request-Id").orElseThrow();
    var report =
        contract.validateResponse(
            path,
            Request.Method.valueOf(method),
            SimpleResponse.Builder.status(expectedStatus)
                .withContentType(response.headers().firstValue("Content-Type").orElseThrow())
                .withHeader("X-Request-Id", requestId)
                .withBody(response.body())
                .build());
    assertThat(report.hasErrors())
        .withFailMessage("%s %s 契约校验失败: %s，正文=%s", method, path, report, response.body())
        .isFalse();
  }

  private HttpResponse<String> send(
      String method, String path, String payload, Map<String, String> headers, boolean csrfHeader)
      throws Exception {
    Map<String, String> allHeaders = new HashMap<>(headers);
    if (csrfHeader && !"GET".equals(method) && csrf != null) {
      allHeaders.put("X-CSRF-TOKEN", csrf);
    }
    HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(base() + path));
    allHeaders.forEach(builder::header);
    if (payload != null) {
      builder.header("Content-Type", "application/json");
    }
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

  private String base() {
    return "http://127.0.0.1:" + port;
  }

  private String key(String suffix) {
    String value = TAG + "-" + suffix;
    idempotencyKeys.add(value);
    return value;
  }

  private String preDispatchBody(String event, String localDate) throws Exception {
    return json.writeValueAsString(Map.of("eventId", event, "localDate", localDate));
  }

  private int taskCount() {
    return jdbc.queryForObject(
        "SELECT COUNT(*) FROM dispatch_task WHERE run_id = ?", Integer.class, runId);
  }

  private int stockSum() {
    int onHand =
        jdbc.queryForObject(
            "SELECT COALESCE(SUM(on_hand), 0) FROM station_inventory WHERE run_id = ?",
            Integer.class,
            runId);
    int cargo =
        jdbc.queryForObject(
            "SELECT COALESCE(SUM(cargo), 0) FROM dispatch_truck WHERE run_id = ?",
            Integer.class,
            runId);
    return onHand + cargo;
  }

  private long createStation(String code, String name, String area, String nodeCode, int capacity) {
    jdbc.update(
        "INSERT INTO station (code, name, area, node_code, capacity) VALUES (?, ?, ?, ?, ?)",
        code,
        name,
        area,
        nodeCode,
        capacity);
    return jdbc.queryForObject("SELECT id FROM station WHERE code = ?", Long.class, code);
  }

  private void insertPolicy(long stationId, int baseTarget) {
    jdbc.update(
        "INSERT INTO station_policy (station_id, base_target) VALUES (?, ?)",
        stationId,
        baseTarget);
  }

  private long createRun() {
    jdbc.update(
        "INSERT INTO simulation_run"
            + " (active_slot, clock, mode, mode_epoch, sim_at, speed, tick_seconds, seed,"
            + " scene_version, start_at, scene_snapshot, cursor_no, phase, config_version,"
            + " last_code, version)"
            + " VALUES (1, 'RUNNING', 'MANUAL', 2, ?, 2.00, 60, 20261219, ?, ?, '{}', 0,"
            + " 'READY', 3, 0, 1)",
        SIM_AT,
        SCENARIO_VERSION,
        SIM_AT);
    return jdbc.queryForObject("SELECT id FROM simulation_run WHERE active_slot = 1", Long.class);
  }

  private void insertInventory(long stationId, int onHand, int reservedOut, int reservedIn) {
    jdbc.update(
        "INSERT INTO station_inventory"
            + " (run_id, station_id, on_hand, reserved_out, reserved_in, alert_open, alert_cycle,"
            + " sim_at, version) VALUES (?, ?, ?, ?, ?, 0, 0, ?, 0)",
        runId,
        stationId,
        onHand,
        reservedOut,
        reservedIn,
        SIM_AT);
  }

  private long createTruck(String code, String state, String nodeCode, int cargo) {
    jdbc.update(
        "INSERT INTO dispatch_truck"
            + " (run_id, code, area, capacity, enabled, state, node_code, cargo, available_at,"
            + " version) VALUES (?, ?, NULL, 20, 1, ?, ?, ?, ?, 0)",
        runId,
        code,
        state,
        nodeCode,
        cargo,
        SIM_AT);
    return jdbc.queryForObject(
        "SELECT id FROM dispatch_truck WHERE run_id = ? AND code = ?", Long.class, runId, code);
  }

  private long createEvent() {
    jdbc.update(
        "INSERT INTO campus_event (name, kind, local_time, weekdays, enabled, version)"
            + " VALUES (?, 'CLASS_END', '16:00:00', 1, 1, 0)",
        "放学" + TAG);
    long id =
        jdbc.queryForObject("SELECT id FROM campus_event WHERE name = ?", Long.class, "放学" + TAG);
    jdbc.update(
        "INSERT INTO event_target"
            + " (event_id, station_id, target_mode, target_value, direction, rationale)"
            + " VALUES (?, ?, 'ABSOLUTE', 320, 'DEMAND', '测试人流')",
        id,
        stationA);
    return id;
  }

  private long createTask(
      String demandKey,
      String eventInstanceId,
      String source,
      String taskType,
      String reason,
      long stationId,
      Long pickupId,
      Long event,
      int priority,
      LocalDateTime deadline,
      String urgency,
      String state,
      int quantity,
      int delivered,
      int claimedPending,
      Long truckId) {
    jdbc.update(
        "INSERT INTO dispatch_task"
            + " (run_id, demand_key, event_instance_id, demand_round, source, task_type, reason,"
            + " station_id, pickup_id, event_id, priority, deadline, urgency, state, quantity,"
            + " delivered, claimed_pending, truck_id, cancel_requested, sim_at, result_code,"
            + " snapshot, version)"
            + " VALUES (?, ?, ?, 1, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 0, ?, 0, '{}', 0)",
        runId,
        demandKey,
        eventInstanceId,
        source,
        taskType,
        reason,
        stationId,
        pickupId,
        event,
        priority,
        deadline,
        urgency,
        state,
        quantity,
        delivered,
        claimedPending,
        truckId,
        SIM_AT);
    return jdbc.queryForObject(
        "SELECT id FROM dispatch_task WHERE run_id = ? AND demand_key = ?",
        Long.class,
        runId,
        demandKey);
  }

  private long createPlan(
      String executionKey,
      long cycleNo,
      String source,
      String state,
      int claimed,
      int delivered,
      LocalDateTime finishAt) {
    jdbc.update(
        "INSERT INTO dispatch_plan"
            + " (run_id, execution_key, cycle_no, mode_epoch, source, state, claimed, delivered,"
            + " sim_at, finish_at, cancel_requested, result_code, snapshot, version)"
            + " VALUES (?, ?, ?, 2, ?, ?, ?, ?, ?, ?, 0, 0, '{}', 0)",
        runId,
        executionKey,
        cycleNo,
        source,
        state,
        claimed,
        delivered,
        SIM_AT,
        finishAt);
    return jdbc.queryForObject(
        "SELECT id FROM dispatch_plan WHERE run_id = ? AND execution_key = ?",
        Long.class,
        runId,
        executionKey);
  }

  private long createTrip(
      long planId,
      int tripNo,
      long truckId,
      Long activeTruckId,
      long pickupId,
      String state,
      int quantity,
      LocalDateTime departAt,
      LocalDateTime eta,
      LocalDateTime finishAt,
      int distanceM,
      int traveledM,
      String route) {
    jdbc.update(
        "INSERT INTO dispatch_trip"
            + " (plan_id, trip_no, truck_id, active_truck_id, pickup_id, state, quantity,"
            + " depart_at, eta, finish_at, distance_m, traveled_m, route, version)"
            + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 0)",
        planId,
        tripNo,
        truckId,
        activeTruckId,
        pickupId,
        state,
        quantity,
        departAt,
        eta,
        finishAt,
        distanceM,
        traveledM,
        route);
    return jdbc.queryForObject(
        "SELECT id FROM dispatch_trip WHERE plan_id = ? AND trip_no = ?",
        Long.class,
        planId,
        tripNo);
  }

  private long tripOf(long planId, int tripNo) {
    return jdbc.queryForObject(
        "SELECT id FROM dispatch_trip WHERE plan_id = ? AND trip_no = ?",
        Long.class,
        planId,
        tripNo);
  }

  private long createAllocation(
      long tripId,
      long taskId,
      Long activeTaskId,
      long stationId,
      int stopNo,
      int quantity,
      int delivered,
      LocalDateTime eta) {
    jdbc.update(
        "INSERT INTO trip_allocation"
            + " (trip_id, task_id, active_task_id, station_id, stop_no, quantity, delivered, eta,"
            + " version) VALUES (?, ?, ?, ?, ?, ?, ?, ?, 0)",
        tripId,
        taskId,
        activeTaskId,
        stationId,
        stopNo,
        quantity,
        delivered,
        eta);
    return jdbc.queryForObject(
        "SELECT id FROM trip_allocation WHERE trip_id = ? AND task_id = ?",
        Long.class,
        tripId,
        taskId);
  }

  private long createBatch(
      long tripId,
      String stage,
      int stopNo,
      long stationId,
      int quantity,
      LocalDateTime dueAt,
      String state,
      int retryCount,
      LocalDateTime retryAt,
      LocalDateTime finishAt,
      long version) {
    jdbc.update(
        "INSERT INTO execution_batch"
            + " (trip_id, stage, stop_no, station_id, quantity, due_at, state, retry_count,"
            + " retry_at, result_code, finish_at, version)"
            + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, 0, ?, ?)",
        tripId,
        stage,
        stopNo,
        stationId,
        quantity,
        dueAt,
        state,
        retryCount,
        retryAt,
        finishAt,
        version);
    return jdbc.queryForObject(
        "SELECT id FROM execution_batch WHERE trip_id = ? AND stage = ? AND stop_no = ?",
        Long.class,
        tripId,
        stage,
        stopNo);
  }

  private void insertFailure(
      long batchId,
      int attemptNo,
      int errorCode,
      boolean retryable,
      String detail,
      String request) {
    jdbc.update(
        "INSERT INTO batch_failure"
            + " (batch_id, attempt_no, error_code, retryable, detail, request_id)"
            + " VALUES (?, ?, ?, ?, ?, ?)",
        batchId,
        attemptNo,
        errorCode,
        retryable,
        detail,
        request);
  }

  /**
   * 构造契约校验器。
   *
   * <p>OpenAPI 3.0.3 规范中与 {@code $ref} 并列的 {@code nullable: true} 会被常规解析器忽略，且组件内 {@code allOf}
   * 组合同时声明 {@code additionalProperties: false/true} 时，严格校验会拒绝扩展属性；此处按文档语义将可空引用按目标结构内联并保留 {@code
   * nullable}，同时合并组件级 {@code allOf} 的属性约束后交给官方校验器，不改变任何字段约束。
   */
  @SuppressWarnings("unchecked")
  private static OpenApiInteractionValidator normalizedContract() {
    try {
      String source = Files.readString(Path.of("../../docs/openapi.yaml"));
      Map<String, Object> root = new LinkedHashMap<>((Map<String, Object>) new Yaml().load(source));
      Map<String, Object> components = (Map<String, Object>) root.get("components");
      Map<String, Object> schemas = (Map<String, Object>) components.get("schemas");
      for (String name : new ArrayList<>(schemas.keySet())) {
        flattenAllOf(schemas, name, new HashSet<>());
      }
      Map<String, Object> normalized = (Map<String, Object>) normalizeNullable(root, schemas);
      return OpenApiInteractionValidator.createForInlineApiSpecification(
              new Yaml().dump(normalized))
          .build();
    } catch (IOException failure) {
      throw new IllegalStateException("无法读取 OpenAPI 契约", failure);
    }
  }

  @SuppressWarnings("unchecked")
  private static Map<String, Object> flattenAllOf(
      Map<String, Object> schemas, String name, Set<String> visiting) {
    Object raw = schemas.get(name);
    if (!(raw instanceof Map<?, ?> rawSchema)) {
      return null;
    }
    Map<String, Object> schema = (Map<String, Object>) rawSchema;
    Object allOf = schema.get("allOf");
    if (!(allOf instanceof List<?> parts) || !visiting.add(name)) {
      return schema;
    }
    Map<String, Object> merged = new LinkedHashMap<>();
    merged.put("type", "object");
    Map<String, Object> properties = new LinkedHashMap<>();
    List<Object> required = new ArrayList<>();
    boolean additional = false;
    for (Object part : parts) {
      if (!(part instanceof Map<?, ?> partRaw)) {
        continue;
      }
      Map<String, Object> resolved = (Map<String, Object>) partRaw;
      if (resolved.get("$ref") instanceof String ref && ref.startsWith("#/components/schemas/")) {
        String baseName = ref.substring("#/components/schemas/".length());
        Object base = schemas.get(baseName);
        if (base instanceof Map<?, ?> baseRaw && ((Map<?, ?>) baseRaw).get("allOf") != null) {
          resolved = flattenAllOf(schemas, baseName, visiting);
        } else if (base instanceof Map<?, ?> baseRaw) {
          resolved = (Map<String, Object>) baseRaw;
        }
      }
      if (resolved == null) {
        continue;
      }
      if (resolved.get("properties") instanceof Map<?, ?> props) {
        properties.putAll((Map<String, Object>) props);
      }
      if (resolved.get("required") instanceof List<?> req) {
        for (Object item : req) {
          if (!required.contains(item)) {
            required.add(item);
          }
        }
      }
      Object additionalProperties = resolved.get("additionalProperties");
      if (Boolean.TRUE.equals(additionalProperties) || additionalProperties instanceof Map<?, ?>) {
        additional = true;
      }
    }
    merged.put("properties", properties);
    if (!required.isEmpty()) {
      merged.put("required", required);
    }
    merged.put("additionalProperties", additional);
    if (schema.get("description") != null) {
      merged.put("description", schema.get("description"));
    }
    schemas.put(name, merged);
    return merged;
  }

  @SuppressWarnings("unchecked")
  private static Object normalizeNullable(Object node, Map<String, Object> schemas) {
    if (node instanceof Map<?, ?> raw) {
      Map<String, Object> map = new LinkedHashMap<>();
      for (Map.Entry<?, ?> entry : raw.entrySet()) {
        map.put(String.valueOf(entry.getKey()), normalizeNullable(entry.getValue(), schemas));
      }
      if (map.get("$ref") instanceof String ref
          && Boolean.TRUE.equals(map.get("nullable"))
          && ref.startsWith("#/components/schemas/")) {
        Object nullable = map.remove("nullable");
        map.remove("$ref");
        Object target = schemas.get(ref.substring("#/components/schemas/".length()));
        if (target instanceof Map<?, ?> targetRaw) {
          Map<String, Object> inlined =
              new LinkedHashMap<>((Map<String, Object>) normalizeNullable(targetRaw, schemas));
          inlined.putAll(map);
          inlined.put("nullable", nullable);
          return inlined;
        }
      }
      return map;
    }
    if (node instanceof List<?> list) {
      List<Object> normalized = new ArrayList<>();
      for (Object item : list) {
        normalized.add(normalizeNullable(item, schemas));
      }
      return normalized;
    }
    return node;
  }

  private String route(List<Integer> edgeLengths) throws Exception {
    Map<String, Object> value = new LinkedHashMap<>();
    value.put("pickupNodeIndex", 0);
    value.put("distanceM", edgeLengths.stream().mapToInt(Integer::intValue).sum());
    value.put("nodeIds", List.of("NA" + TAG, "NB" + TAG));
    value.put("edgeLengthsM", edgeLengths);
    value.put("stops", List.of());
    return json.writeValueAsString(value);
  }
}
