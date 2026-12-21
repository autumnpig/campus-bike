package cn.campusbike.reporting;

import static org.assertj.core.api.Assertions.assertThat;

import cn.campusbike.campus.domain.ScenarioCatalog;
import cn.campusbike.http.OperationLogEntity;
import cn.campusbike.http.OperationLogMapper;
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
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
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

/**
 * 报表与只读接口集成验证。
 *
 * <p>使用真实 MySQL 8、管理员 Session/CSRF 与 {@link OpenApiInteractionValidator}，覆盖 MET-01、SAFE-06 与 UI-01。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("integration")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class ReportingEndpointIT {
  private static final String SCENARIO_VERSION = "nuist-pukou-v1";
  private static final String TAG = Long.toString(System.nanoTime(), 36);
  private static final LocalDateTime BASELINE_SIM = LocalDateTime.of(2026, 12, 20, 8, 0);
  private static final LocalDateTime FINAL_SIM = LocalDateTime.of(2026, 12, 20, 8, 10);
  private static final LocalDateTime ARCHIVE_SIM = LocalDateTime.of(2026, 12, 19, 9, 0);
  private static final LocalDateTime AUDIT_REAL_1 = LocalDateTime.of(2026, 12, 20, 10, 0);
  private static final LocalDateTime AUDIT_REAL_2 = LocalDateTime.of(2026, 12, 20, 10, 5);
  private static final LocalDateTime AUDIT_REAL_3 = LocalDateTime.of(2026, 12, 20, 10, 7, 30);

  @LocalServerPort private int port;

  @Value("${CAMPUS_TEST_ADMIN_PASSWORD}")
  private String password;

  @Autowired private ObjectMapper json;
  @Autowired private JdbcTemplate jdbc;
  @Autowired private OperationLogMapper operationLogMapper;

  private final CookieManager cookies = new CookieManager();
  private final HttpClient http = HttpClient.newBuilder().cookieHandler(cookies).build();
  private final OpenApiInteractionValidator contract =
      OpenApiInteractionValidator.createForSpecificationUrl(
              Path.of("../../docs/openapi.yaml").toUri().toString())
          .build();

  private String csrf;
  private Long previousActiveRunId;
  private long stationA;
  private long stationB;
  private long runActive;
  private long runArchived;
  private long truckId;
  private long taskWaitingId;
  private long taskDoneId;
  private long planMainId;
  private long planOtherId;
  private long planPendingId;
  private long tripMainId;
  private long tripActiveId;
  private long tripOtherId;
  private long batchRetryId;
  private long adminId;
  private String requestAuditOne;
  private String requestAuditTwo;
  private String requestMissing;
  private long auditRowOneId;
  private long auditRowTwoId;
  private long auditRowThreeId;
  private long maxLogIdBeforeLogin;
  private final List<Long> createdCatalogStations = new ArrayList<>();

  @BeforeAll
  void setUp() throws Exception {
    ensureCatalogStations();
    String codeA = "SA" + TAG;
    String codeB = "SB" + TAG;
    String nodeA = "JA" + TAG;
    String nodeB = "JB" + TAG;
    stationA = createStation(codeA, "甲站" + TAG, "WEST", nodeA, 60);
    stationB = createStation(codeB, "乙站" + TAG, "EAST", nodeB, 60);
    jdbc.update("INSERT INTO station_policy (station_id, base_target) VALUES (?, ?)", stationA, 22);
    jdbc.update("INSERT INTO station_policy (station_id, base_target) VALUES (?, ?)", stationB, 22);

    var previous =
        jdbc.query(
            "SELECT id FROM simulation_run WHERE active_slot = 1 ORDER BY id LIMIT 1",
            rs -> rs.next() ? rs.getLong("id") : null);
    previousActiveRunId = previous;
    if (previousActiveRunId != null) {
      jdbc.update("UPDATE simulation_run SET active_slot = NULL WHERE id = ?", previousActiveRunId);
    }

    runActive = createRun(1, "FAULTED", "AUTO", 3, BASELINE_SIM, 4, 5, 7);
    runArchived = createRun(null, "STOPPED", "MANUAL", 1, ARCHIVE_SIM, 2, 1, 1);

    jdbc.update(
        "INSERT INTO station_inventory"
            + " (run_id, station_id, on_hand, reserved_out, reserved_in, alert_open, alert_cycle,"
            + " sim_at, version)"
            + " VALUES (?, ?, ?, ?, ?, 0, 0, ?, 0)",
        runActive,
        stationA,
        14,
        1,
        1,
        BASELINE_SIM);
    jdbc.update(
        "INSERT INTO station_inventory"
            + " (run_id, station_id, on_hand, reserved_out, reserved_in, alert_open, alert_cycle,"
            + " sim_at, version)"
            + " VALUES (?, ?, ?, ?, ?, 0, 0, ?, 0)",
        runActive,
        stationB,
        30,
        2,
        0,
        BASELINE_SIM);
    jdbc.update(
        "INSERT INTO station_inventory"
            + " (run_id, station_id, on_hand, reserved_out, reserved_in, alert_open, alert_cycle,"
            + " sim_at, version)"
            + " VALUES (?, ?, ?, 0, 0, 0, 0, ?, 0)",
        runArchived,
        stationA,
        20,
        ARCHIVE_SIM);
    jdbc.update(
        "INSERT INTO station_inventory"
            + " (run_id, station_id, on_hand, reserved_out, reserved_in, alert_open, alert_cycle,"
            + " sim_at, version)"
            + " VALUES (?, ?, ?, 0, 0, 0, 0, ?, 0)",
        runArchived,
        stationB,
        25,
        ARCHIVE_SIM);

    String truckCode = "T" + TAG;
    jdbc.update(
        "INSERT INTO dispatch_truck"
            + " (run_id, code, area, capacity, enabled, state, node_code, cargo, available_at, version)"
            + " VALUES (?, ?, NULL, 20, 1, 'TO_PICKUP', ?, 0, ?, 2)",
        runActive,
        truckCode,
        nodeA,
        BASELINE_SIM);
    truckId =
        jdbc.queryForObject(
            "SELECT id FROM dispatch_truck WHERE run_id = ? AND code = ?",
            Long.class,
            runActive,
            truckCode);

    taskWaitingId =
        createTask(
            runActive,
            "task-waiting-" + TAG,
            "PATROL",
            "REPLENISH",
            "THRESHOLD",
            stationA,
            stationB,
            null,
            2,
            BASELINE_SIM.plusMinutes(10),
            "HIGH",
            "CLAIMED",
            8,
            0,
            0,
            truckId,
            BASELINE_SIM);
    taskDoneId =
        createTask(
            runActive,
            "task-done-" + TAG,
            "REPORT",
            "REPLENISH",
            "SHORTAGE_REPORT",
            stationB,
            null,
            null,
            3,
            null,
            "NORMAL",
            "COMPLETED",
            8,
            0,
            8,
            truckId,
            BASELINE_SIM);

    planMainId =
        createPlan(
            runActive,
            "exec-main-" + TAG,
            10,
            "PATROL",
            "PENDING",
            8,
            0,
            BASELINE_SIM,
            baselineJson(
                List.of(
                    stationJson(stationA, "甲站" + TAG, 14, 22, 8),
                    stationJson(stationB, "乙站" + TAG, 30, 22, 0))));
    planOtherId =
        createPlan(
            runActive, "exec-other-" + TAG, 11, "MANUAL", "SUCCESS", 2, 2, BASELINE_SIM, "{}");
    planPendingId =
        createPlan(
            runActive,
            "exec-pending-" + TAG,
            12,
            "MANUAL",
            "PENDING",
            4,
            0,
            BASELINE_SIM,
            baselineJson(List.of()));

    String routeMain =
        json.writeValueAsString(
            Map.of(
                "scenarioVersion",
                SCENARIO_VERSION,
                "pickupNodeCode",
                codeB,
                "pickupStationName",
                "乙站" + TAG,
                "pickupNodeIndex",
                1,
                "distanceM",
                900,
                "departAt",
                BASELINE_SIM.toString(),
                "nodeIds",
                List.of(nodeA, nodeB, "J2", codeA),
                "edgeLengthsM",
                List.of(100, 300, 500),
                "stops",
                List.of(
                    Map.of(
                        "stopNo",
                        1,
                        "stationId",
                        stationA,
                        "stationName",
                        "甲站" + TAG,
                        "nodeId",
                        codeA,
                        "nodeIndex",
                        3,
                        "quantity",
                        8))));
    String routeActive =
        json.writeValueAsString(
            Map.of(
                "scenarioVersion",
                SCENARIO_VERSION,
                "pickupNodeIndex",
                0,
                "nodeIds",
                List.of(codeA, codeB),
                "edgeLengthsM",
                List.of(300),
                "stops",
                List.of(
                    Map.of(
                        "stopNo",
                        1,
                        "stationId",
                        stationA,
                        "stationName",
                        "甲站" + TAG,
                        "nodeId",
                        codeA,
                        "quantity",
                        4))));
    String routeOther =
        json.writeValueAsString(
            Map.of(
                "scenarioVersion",
                SCENARIO_VERSION,
                "nodeIds",
                List.of(codeA, codeB),
                "edgeLengthsM",
                List.of(500),
                "stops",
                List.of()));

    tripMainId =
        createTrip(
            planMainId,
            1,
            truckId,
            null,
            stationB,
            "COMPLETED",
            8,
            BASELINE_SIM,
            FINAL_SIM,
            FINAL_SIM,
            900,
            900,
            routeMain);
    tripActiveId =
        createTrip(
            planPendingId,
            1,
            truckId,
            truckId,
            stationA,
            "RESERVED",
            4,
            null,
            BASELINE_SIM.plusMinutes(10),
            null,
            300,
            0,
            routeActive);
    tripOtherId =
        createTrip(
            planOtherId,
            1,
            truckId,
            null,
            stationA,
            "COMPLETED",
            2,
            BASELINE_SIM,
            FINAL_SIM,
            FINAL_SIM,
            500,
            500,
            routeOther);

    long batchMainLoad =
        createBatch(
            tripMainId, "LOAD", 0, stationB, 8, BASELINE_SIM, "SUCCESS", 0, null, FINAL_SIM, 1);
    long batchMainUnload =
        createBatch(
            tripMainId, "UNLOAD", 1, stationA, 8, FINAL_SIM, "SUCCESS", 0, null, FINAL_SIM, 1);
    batchRetryId =
        createBatch(
            tripActiveId,
            "LOAD",
            0,
            stationA,
            4,
            BASELINE_SIM,
            "RETRY_WAIT",
            1,
            AUDIT_REAL_1,
            null,
            5);
    long batchOtherLoad =
        createBatch(
            tripOtherId, "LOAD", 0, stationA, 2, BASELINE_SIM, "SUCCESS", 0, null, FINAL_SIM, 1);
    long batchOtherUnload =
        createBatch(
            tripOtherId, "UNLOAD", 1, stationA, 2, FINAL_SIM, "SUCCESS", 0, null, FINAL_SIM, 1);

    createMovement(
        runActive,
        "load-main-" + TAG,
        "LOAD",
        batchMainLoad,
        stationB,
        null,
        truckId,
        8,
        BASELINE_SIM);
    createMovement(
        runActive,
        "unload-main-" + TAG,
        "UNLOAD",
        batchMainUnload,
        null,
        stationA,
        truckId,
        8,
        BASELINE_SIM.plusMinutes(5));
    createMovement(
        runActive,
        "ride-" + TAG,
        "RIDE",
        null,
        stationA,
        stationB,
        null,
        3,
        BASELINE_SIM.plusMinutes(2));
    createMovement(
        runActive,
        "load-other-" + TAG,
        "LOAD",
        batchOtherLoad,
        stationA,
        null,
        truckId,
        2,
        BASELINE_SIM.plusMinutes(1));
    createMovement(
        runActive,
        "unload-other-" + TAG,
        "UNLOAD",
        batchOtherUnload,
        null,
        stationA,
        truckId,
        2,
        BASELINE_SIM.plusMinutes(3));
    long throughMovementId =
        jdbc.queryForObject(
            "SELECT COALESCE(MAX(id), 0) FROM inventory_movement WHERE run_id = ?",
            Long.class,
            runActive);

    String settledSnapshot =
        json.writeValueAsString(
            Map.of(
                "baselineAt",
                simText(BASELINE_SIM),
                "afterMovementId",
                0,
                "modeEpoch",
                3,
                "configVersion",
                4,
                "stations",
                List.of(
                    stationBaseline(stationA, "甲站" + TAG, 14, 22, 8, 0),
                    stationBaseline(stationB, "乙站" + TAG, 30, 22, 0, 0)),
                "finalAt",
                simText(FINAL_SIM),
                "throughMovementId",
                throughMovementId,
                "finalStations",
                List.of(
                    Map.of(
                        "stationId", stationA,
                        "stationName", "甲站" + TAG,
                        "onHand", 19,
                        "effectiveTarget", 22,
                        "gap", 3),
                    Map.of(
                        "stationId", stationB,
                        "stationName", "乙站" + TAG,
                        "onHand", 25,
                        "effectiveTarget", 22,
                        "gap", 0))));
    jdbc.update(
        "UPDATE dispatch_plan SET state = 'SUCCESS', delivered = 8, finish_at = ?,"
            + " snapshot = ?, version = 3 WHERE id = ?",
        FINAL_SIM,
        settledSnapshot,
        planMainId);

    adminId = jdbc.queryForObject("SELECT id FROM admin_account ORDER BY id LIMIT 1", Long.class);
    requestAuditOne = "audit-" + TAG + "-1";
    requestAuditTwo = "audit-" + TAG + "-2";
    requestMissing = "missing-" + TAG;
    auditRowOneId =
        insertAudit(
            adminId,
            requestAuditOne,
            "PLAN_SETTLED",
            "SUCCEEDED",
            0,
            BASELINE_SIM,
            """
            {"planState":"SUCCESS","claimed":8,"delivered":8,
              "password":"super-secret-password","cookie":"JSESSIONID=abc123",
              "csrfToken":"csrf-secret","nested":{"token":"nested-token","note":"ok"}}
            """,
            AUDIT_REAL_1,
            runActive,
            null,
            stationA,
            planMainId,
            null);
    auditRowTwoId =
        insertAudit(
            adminId,
            requestAuditOne,
            "REVERSAL",
            "SUCCEEDED",
            0,
            FINAL_SIM,
            """
            {"reversal":"ok","before":19,"after":19,
              "authorization":"Bearer xyz-secret","note":"credential=do-not-leak"}
            """,
            AUDIT_REAL_2,
            runActive,
            null,
            null,
            planMainId,
            null);
    auditRowThreeId =
        insertAudit(
            adminId,
            requestAuditTwo,
            "TASK_CANCEL",
            "REJECTED",
            2003,
            BASELINE_SIM,
            """
            {"passwordHash":"hash-secret","raw":"password=abc; token=xyz"}
            """,
            AUDIT_REAL_3,
            runActive,
            taskDoneId,
            stationB,
            null,
            null);

    maxLogIdBeforeLogin =
        jdbc.queryForObject("SELECT COALESCE(MAX(id), 0) FROM operation_log", Long.class);
    var csrfResponse = send("GET", "/api/v1/auth/csrf", null, Map.of());
    String preLoginToken = json.readTree(csrfResponse.body()).path("data").path("token").asText();
    String credentials = json.writeValueAsString(Map.of("username", "admin", "password", password));
    var loginResponse =
        send("POST", "/api/v1/auth/login", credentials, Map.of("X-CSRF-TOKEN", preLoginToken));
    assertThat(loginResponse.statusCode()).isEqualTo(200);
    var csrfAfter = send("GET", "/api/v1/auth/csrf", null, Map.of());
    csrf = json.readTree(csrfAfter.body()).path("data").path("token").asText();
    assertThat(csrf).isNotBlank();
  }

  @AfterAll
  void cleanUp() {
    if (runActive == 0 && runArchived == 0) {
      return;
    }
    jdbc.update(
        "DELETE FROM operation_log WHERE request_id LIKE ? OR run_id IN (?, ?)",
        TAG + "%",
        runActive,
        runArchived);
    jdbc.update(
        "DELETE FROM operation_log WHERE id > ? AND action = 'AUTH_LOGIN'", maxLogIdBeforeLogin);
    jdbc.update(
        "DELETE FROM batch_failure WHERE batch_id IN ("
            + " SELECT b.id FROM execution_batch b"
            + " JOIN dispatch_trip t ON t.id = b.trip_id"
            + " JOIN dispatch_plan p ON p.id = t.plan_id"
            + " WHERE p.run_id IN (?, ?))",
        runActive,
        runArchived);
    jdbc.update("DELETE FROM inventory_movement WHERE run_id IN (?, ?)", runActive, runArchived);
    jdbc.update(
        "DELETE FROM execution_batch WHERE trip_id IN ("
            + " SELECT t.id FROM dispatch_trip t"
            + " JOIN dispatch_plan p ON p.id = t.plan_id"
            + " WHERE p.run_id IN (?, ?))",
        runActive,
        runArchived);
    jdbc.update(
        "DELETE FROM trip_allocation WHERE task_id IN ("
            + " SELECT id FROM dispatch_task WHERE run_id IN (?, ?))",
        runActive,
        runArchived);
    jdbc.update(
        "DELETE FROM dispatch_trip WHERE plan_id IN ("
            + " SELECT id FROM dispatch_plan WHERE run_id IN (?, ?))",
        runActive,
        runArchived);
    jdbc.update("DELETE FROM dispatch_plan WHERE run_id IN (?, ?)", runActive, runArchived);
    jdbc.update("DELETE FROM dispatch_task WHERE run_id IN (?, ?)", runActive, runArchived);
    jdbc.update("DELETE FROM station_inventory WHERE run_id IN (?, ?)", runActive, runArchived);
    jdbc.update("DELETE FROM dispatch_truck WHERE run_id IN (?, ?)", runActive, runArchived);
    jdbc.update("DELETE FROM simulation_run WHERE id IN (?, ?)", runActive, runArchived);
    jdbc.update("DELETE FROM station_policy WHERE station_id IN (?, ?)", stationA, stationB);
    jdbc.update("DELETE FROM station WHERE id IN (?, ?)", stationA, stationB);
    if (!createdCatalogStations.isEmpty()) {
      for (Long stationId : createdCatalogStations) {
        jdbc.update("DELETE FROM station_policy WHERE station_id = ?", stationId);
      }
      for (Long stationId : createdCatalogStations) {
        jdbc.update("DELETE FROM station WHERE id = ?", stationId);
      }
    }
    if (previousActiveRunId != null) {
      jdbc.update("UPDATE simulation_run SET active_slot = 1 WHERE id = ?", previousActiveRunId);
    }
  }

  private void ensureCatalogStations() {
    ScenarioCatalog catalog = ScenarioCatalog.loadStandard();
    for (ScenarioCatalog.Station station : catalog.stations()) {
      Integer exists =
          jdbc.queryForObject(
              "SELECT COUNT(*) FROM station WHERE code = ?", Integer.class, station.code());
      if (exists != null && exists > 0) {
        continue;
      }
      jdbc.update(
          "INSERT INTO station (code, name, area, node_code, capacity) VALUES (?, ?, ?, ?, ?)",
          station.code(),
          station.name(),
          station.area(),
          station.code(),
          station.capacity());
      createdCatalogStations.add(
          jdbc.queryForObject("SELECT id FROM station WHERE code = ?", Long.class, station.code()));
    }
  }

  @Test
  @Order(1)
  void dashboardAggregatesSingleSnapshotAndDeterministicTransportVersion() throws Exception {
    JsonNode first = call("GET", "/api/v1/dashboard", null, Map.of(), 200, 0);
    JsonNode data = first.path("data");
    assertThat(data.path("roundId").asText()).isEqualTo(Long.toString(runActive));
    assertThat(data.path("activeRound").asBoolean()).isTrue();
    assertThat(data.path("scenarioVersion").asText()).isEqualTo(SCENARIO_VERSION);
    assertThat(data.path("clock").asText()).isEqualTo("FAULTED");
    assertThat(data.path("mode").asText()).isEqualTo("AUTO");
    assertThat(data.path("modeEpoch").asLong()).isEqualTo(3L);
    assertThat(data.path("simAt").asText()).isEqualTo("2026-12-20T08:00:00Z");
    assertThat(data.path("speed").asDouble()).isEqualTo(2.0);
    assertThat(data.path("configVersion").asLong()).isEqualTo(4L);
    assertThat(data.path("transportVersion").asText()).matches("^[0-9a-f]{16}$");
    assertThat(data.path("atStation").asLong()).isEqualTo(44L);
    assertThat(data.path("inTransit").asLong()).isZero();
    assertThat(data.path("total").asLong()).isEqualTo(44L);
    assertThat(data.path("totalGap").asLong()).isEqualTo(8L);
    assertThat(data.path("shortageStations").asLong()).isEqualTo(1L);
    assertThat(data.path("transportSummary").path("activeTrips").asLong()).isEqualTo(1L);
    assertThat(data.path("transportSummary").path("blockedTrips").asLong()).isZero();
    assertThat(data.path("transportSummary").path("inTransitBikes").asLong()).isZero();
    assertThat(data.path("transportSummary").path("blockedBikes").asLong()).isZero();
    assertThat(data.path("transportSummary").path("activeReservations").asLong()).isEqualTo(4L);
    assertThat(data.path("stations")).hasSize(2);
    assertThat(data.path("trucks")).hasSize(1);
    JsonNode truck = data.path("trucks").get(0);
    assertThat(truck.path("id").asText()).isEqualTo(Long.toString(truckId));
    assertThat(truck.path("state").asText()).isEqualTo("TO_PICKUP");
    assertThat(truck.path("activeTripId").asText()).isEqualTo(Long.toString(tripActiveId));
    assertThat(truck.path("area").isNull()).isTrue();
    assertThat(data.path("activeTasks")).hasSize(1);
    JsonNode task = data.path("activeTasks").get(0);
    assertThat(task.path("id").asText()).isEqualTo(Long.toString(taskWaitingId));
    assertThat(task.path("claimable").asInt()).isEqualTo(8);
    assertThat(task.path("state").asText()).isEqualTo("CLAIMED");

    JsonNode second = call("GET", "/api/v1/dashboard", null, Map.of(), 200, 0);
    assertThat(second.path("data").path("transportVersion").asText())
        .isEqualTo(data.path("transportVersion").asText());

    jdbc.update("UPDATE dispatch_truck SET cargo = 3, version = version + 1 WHERE id = ?", truckId);
    JsonNode changed = call("GET", "/api/v1/dashboard", null, Map.of(), 200, 0);
    assertThat(changed.path("data").path("transportVersion").asText())
        .isNotEqualTo(data.path("transportVersion").asText());
    assertThat(changed.path("data").path("inTransit").asLong()).isEqualTo(3L);
    assertThat(changed.path("data").path("total").asLong()).isEqualTo(47L);
    assertThat(changed.path("data").path("transportSummary").path("inTransitBikes").asLong())
        .isEqualTo(3L);

    JsonNode archived =
        call("GET", "/api/v1/dashboard?roundId=" + runArchived, null, Map.of(), 200, 0);
    JsonNode archivedData = archived.path("data");
    assertThat(archivedData.path("roundId").asText()).isEqualTo(Long.toString(runArchived));
    assertThat(archivedData.path("activeRound").asBoolean()).isFalse();
    assertThat(archivedData.path("clock").asText()).isEqualTo("STOPPED");
    assertThat(archivedData.path("mode").asText()).isEqualTo("MANUAL");
    assertThat(archivedData.path("total").asLong()).isEqualTo(45L);
    assertThat(archivedData.path("totalGap").asLong()).isEqualTo(2L);
    assertThat(archivedData.path("shortageStations").asLong()).isEqualTo(1L);
    assertThat(archivedData.path("trucks")).isEmpty();
    assertThat(archivedData.path("activeTasks")).isEmpty();

    call("GET", "/api/v1/dashboard?roundId=999999999", null, Map.of(), 404, 1004);
    call("GET", "/api/v1/dashboard?roundId=abc", null, Map.of(), 400, 1001);
    call("GET", "/api/v1/dashboard?roundId=0", null, Map.of(), 400, 1001);
  }

  @Test
  @Order(2)
  void mapReturnsOfflineScenarioTopology() throws Exception {
    JsonNode map = call("GET", "/api/v1/map", null, Map.of(), 200, 0);
    JsonNode data = map.path("data");
    assertThat(data.path("roundId").asText()).isEqualTo(Long.toString(runActive));
    assertThat(data.path("scenarioVersion").asText()).isEqualTo(SCENARIO_VERSION);
    assertThat(data.path("widthM").asInt()).isEqualTo(2440);
    assertThat(data.path("heightM").asInt()).isEqualTo(760);
    assertThat(data.path("areas")).hasSize(3);
    assertThat(data.path("nodes")).hasSize(66);
    assertThat(data.path("edges")).hasSize(140);
    assertThat(data.path("stations")).hasSize(24);
    assertThat(data.path("buildings")).hasSize(24);

    Map<String, String> nodeTypes = new HashMap<>();
    for (JsonNode node : data.path("nodes")) {
      nodeTypes.put(node.path("id").asText(), node.path("type").asText());
      assertThat(node.path("x").isNumber()).isTrue();
      assertThat(node.path("y").isNumber()).isTrue();
    }
    assertThat(nodeTypes.values().stream().filter("STATION"::equals).count()).isEqualTo(24);
    assertThat(nodeTypes.values().stream().filter("BUILDING"::equals).count()).isEqualTo(24);
    assertThat(nodeTypes.values().stream().filter("JUNCTION"::equals).count()).isEqualTo(15);
    assertThat(nodeTypes.values().stream().filter("DEPOT"::equals).count()).isEqualTo(3);
    Set<String> edgeKeys = new HashSet<>();
    for (JsonNode edge : data.path("edges")) {
      String from = edge.path("from").asText();
      String to = edge.path("to").asText();
      assertThat(nodeTypes).containsKeys(from, to);
      assertThat(edge.path("lengthM").asInt()).isPositive();
      assertThat(edge.path("roadType").asText()).isIn("MAIN", "BRANCH");
      assertThat(edgeKeys.add(from + "->" + to)).isTrue();
    }
    Set<String> stationCodes = new HashSet<>();
    for (JsonNode station : data.path("stations")) {
      assertThat(station.path("stationId").asText()).matches("^[1-9][0-9]*$");
      assertThat(station.path("nodeId").asText()).isEqualTo(station.path("code").asText());
      assertThat(station.path("buildingId").asText()).startsWith("B");
      assertThat(stationCodes.add(station.path("code").asText())).isTrue();
    }
    assertThat(stationCodes).hasSize(24);

    JsonNode archived = call("GET", "/api/v1/map?roundId=" + runArchived, null, Map.of(), 200, 0);
    assertThat(archived.path("data").path("roundId").asText())
        .isEqualTo(Long.toString(runArchived));
    assertThat(archived.path("data").path("stations")).hasSize(24);
    call("GET", "/api/v1/map?roundId=999999999", null, Map.of(), 404, 1004);
    call("GET", "/api/v1/map?roundId=abc", null, Map.of(), 400, 1001);
  }

  @Test
  @Order(3)
  void tripRouteReturnsOriginalNodesEdgesAndStops() throws Exception {
    JsonNode route = call("GET", "/api/v1/trips/" + tripMainId + "/route", null, Map.of(), 200, 0);
    JsonNode data = route.path("data");
    assertThat(data.path("tripId").asText()).isEqualTo(Long.toString(tripMainId));
    assertThat(data.path("scenarioVersion").asText()).isEqualTo(SCENARIO_VERSION);
    assertThat(data.path("nodeIds")).hasSize(4);
    assertThat(data.path("edgeLengthsM")).hasSize(3);
    int edgeSum = 0;
    for (JsonNode edge : data.path("edgeLengthsM")) {
      edgeSum += edge.asInt();
    }
    assertThat(edgeSum).isEqualTo(900);
    assertThat(data.path("distanceM").asInt()).isEqualTo(900);
    assertThat(edgeSum).isEqualTo(data.path("distanceM").asInt());
    assertThat(data.path("traveledM").asInt()).isEqualTo(900);
    assertThat(data.path("pickupNodeIndex").asInt()).isEqualTo(1);
    assertThat(data.path("stops")).hasSize(1);
    JsonNode stop = data.path("stops").get(0);
    assertThat(stop.path("stopNo").asInt()).isEqualTo(1);
    assertThat(stop.path("stationId").asText()).isEqualTo(Long.toString(stationA));
    assertThat(stop.path("stationName").asText()).isEqualTo("甲站" + TAG);
    assertThat(stop.path("nodeId").asText()).isEqualTo("SA" + TAG);
    assertThat(stop.path("quantity").asInt()).isEqualTo(8);

    call("GET", "/api/v1/trips/999999999/route", null, Map.of(), 404, 1004);
    call("GET", "/api/v1/trips/abc/route", null, Map.of(), 400, 1001);
  }

  @Test
  @Order(4)
  void planEffectsAttributesBaselineFinalPlanOtherAndRide() throws Exception {
    JsonNode effects =
        call("GET", "/api/v1/plans/" + planMainId + "/effects", null, Map.of(), 200, 0);
    JsonNode data = effects.path("data");
    assertThat(data.path("planId").asText()).isEqualTo(Long.toString(planMainId));
    assertThat(data.path("baselineAt").asText()).isEqualTo("2026-12-20T08:00:00Z");
    assertThat(data.path("finalAt").asText()).isEqualTo("2026-12-20T08:10:00Z");
    assertThat(data.path("baselineShortageStations").asLong()).isEqualTo(1L);
    assertThat(data.path("finalShortageStations").asLong()).isEqualTo(1L);
    assertThat(data.path("attributableShortageStations").asLong()).isZero();
    assertThat(data.path("baselineTotalGap").asLong()).isEqualTo(8L);
    assertThat(data.path("finalTotalGap").asLong()).isEqualTo(3L);
    assertThat(data.path("attributableTotalGap").asLong()).isZero();
    assertThat(data.path("completionRate").asDouble()).isEqualTo(1.0);
    assertThat(data.path("traveledM").asLong()).isEqualTo(900L);
    assertThat(data.path("stations")).hasSize(2);

    JsonNode stationOne = data.path("stations").get(0);
    assertThat(stationOne.path("stationId").asText()).isEqualTo(Long.toString(stationA));
    assertThat(stationOne.path("stationName").asText()).isEqualTo("甲站" + TAG);
    assertThat(stationOne.path("baselineAt").asText()).isEqualTo("2026-12-20T08:00:00Z");
    assertThat(stationOne.path("finalAt").asText()).isEqualTo("2026-12-20T08:10:00Z");
    assertThat(stationOne.path("target").asInt()).isEqualTo(22);
    assertThat(stationOne.path("baselineOnHand").asInt()).isEqualTo(14);
    assertThat(stationOne.path("finalOnHand").asInt()).isEqualTo(19);
    assertThat(stationOne.path("baselineGap").asInt()).isEqualTo(8);
    assertThat(stationOne.path("finalGap").asInt()).isEqualTo(3);
    assertThat(stationOne.path("planLoadDelta").asLong()).isZero();
    assertThat(stationOne.path("planUnloadDelta").asLong()).isEqualTo(8L);
    assertThat(stationOne.path("planNetDelta").asLong()).isEqualTo(8L);
    assertThat(stationOne.path("attributableFinalOnHand").asLong()).isEqualTo(22L);
    assertThat(stationOne.path("attributableFinalGap").asLong()).isZero();
    assertThat(stationOne.path("otherPlansNetDelta").asLong()).isZero();
    assertThat(stationOne.path("rideNetDelta").asLong()).isEqualTo(-3L);

    JsonNode stationTwo = data.path("stations").get(1);
    assertThat(stationTwo.path("stationId").asText()).isEqualTo(Long.toString(stationB));
    assertThat(stationTwo.path("baselineOnHand").asInt()).isEqualTo(30);
    assertThat(stationTwo.path("finalOnHand").asInt()).isEqualTo(25);
    assertThat(stationTwo.path("baselineGap").asInt()).isZero();
    assertThat(stationTwo.path("finalGap").asInt()).isZero();
    assertThat(stationTwo.path("planLoadDelta").asLong()).isEqualTo(-8L);
    assertThat(stationTwo.path("planUnloadDelta").asLong()).isZero();
    assertThat(stationTwo.path("planNetDelta").asLong()).isEqualTo(-8L);
    assertThat(stationTwo.path("attributableFinalOnHand").asLong()).isEqualTo(22L);
    assertThat(stationTwo.path("attributableFinalGap").asLong()).isZero();
    assertThat(stationTwo.path("rideNetDelta").asLong()).isEqualTo(3L);

    call("GET", "/api/v1/plans/" + planPendingId + "/effects", null, Map.of(), 409, 2003);
    call("GET", "/api/v1/plans/999999999/effects", null, Map.of(), 404, 1004);
    call("GET", "/api/v1/plans/abc/effects", null, Map.of(), 400, 1001);
  }

  @Test
  @Order(5)
  void auditLogsAreRedactedFilterableAndWindowed() throws Exception {
    JsonNode byRequest =
        call("GET", "/api/v1/audit-logs?requestId=" + requestAuditOne, null, Map.of(), 200, 0);
    JsonNode page = byRequest.path("data");
    assertThat(page.path("page").asInt()).isEqualTo(1);
    assertThat(page.path("size").asInt()).isEqualTo(20);
    assertThat(page.path("total").asLong()).isEqualTo(2L);
    assertThat(page.path("items")).hasSize(2);
    JsonNode latest = page.path("items").get(0);
    JsonNode earlier = page.path("items").get(1);
    assertThat(latest.path("id").asText()).isEqualTo(Long.toString(auditRowTwoId));
    assertThat(earlier.path("id").asText()).isEqualTo(Long.toString(auditRowOneId));
    assertThat(latest.path("action").asText()).isEqualTo("REVERSAL");
    assertThat(latest.path("planId").asText()).isEqualTo(Long.toString(planMainId));
    assertThat(latest.path("roundId").asText()).isEqualTo(Long.toString(runActive));
    assertThat(latest.path("adminId").asText()).isEqualTo(Long.toString(adminId));
    assertThat(latest.path("state").asText()).isEqualTo("SUCCEEDED");
    assertThat(latest.path("createdAt").asText()).isEqualTo("2026-12-20T10:05:00Z");
    assertThat(latest.path("simAt").asText()).isEqualTo("2026-12-20T08:10:00Z");
    String latestJson = latest.toString();
    assertThat(latestJson)
        .doesNotContain("xyz-secret", "do-not-leak", "Bearer")
        .contains("[REDACTED]");
    String earlierJson = earlier.toString();
    assertThat(earlierJson)
        .doesNotContain("super-secret-password", "abc123", "csrf-secret", "nested-token")
        .contains("[REDACTED]")
        .contains("ok");

    JsonNode byPlan =
        call(
            "GET",
            "/api/v1/audit-logs?planId="
                + planMainId
                + "&roundId="
                + runActive
                + "&sort=createdAt,desc",
            null,
            Map.of(),
            200,
            0);
    assertThat(byPlan.path("data").path("total").asLong()).isEqualTo(2L);
    assertThat(byPlan.path("data").path("items")).hasSize(2);

    JsonNode byIdAsc =
        call(
            "GET",
            "/api/v1/audit-logs?planId=" + planMainId + "&roundId=" + runActive + "&sort=id,asc",
            null,
            Map.of(),
            200,
            0);
    assertThat(byIdAsc.path("data").path("items")).hasSize(2);
    assertThat(byIdAsc.path("data").path("items").get(0).path("id").asText())
        .isEqualTo(Long.toString(auditRowOneId));
    assertThat(byIdAsc.path("data").path("items").get(1).path("id").asText())
        .isEqualTo(Long.toString(auditRowTwoId));

    JsonNode windowed =
        call(
            "GET",
            "/api/v1/audit-logs?from=2026-12-20T10:00:00Z&to=2026-12-20T10:05:00Z&planId="
                + planMainId,
            null,
            Map.of(),
            200,
            0);
    List<String> windowIds = windowed.path("data").path("items").findValuesAsText("id");
    assertThat(windowIds).contains(Long.toString(auditRowOneId));
    assertThat(windowIds).doesNotContain(Long.toString(auditRowTwoId));

    JsonNode shifted =
        call(
            "GET",
            "/api/v1/audit-logs?from=2026-12-20T18:05:00%2B08:00&to=2026-12-20T18:10:00%2B08:00"
                + "&taskId="
                + taskDoneId,
            null,
            Map.of(),
            200,
            0);
    assertThat(shifted.path("data").path("total").asLong()).isEqualTo(1L);
    JsonNode third = shifted.path("data").path("items").get(0);
    assertThat(third.path("id").asText()).isEqualTo(Long.toString(auditRowThreeId));
    assertThat(third.path("taskId").asText()).isEqualTo(Long.toString(taskDoneId));
    assertThat(third.path("state").asText()).isEqualTo("REJECTED");
    assertThat(third.path("resultCode").asInt()).isEqualTo(2003);
    assertThat(third.toString())
        .doesNotContain("hash-secret", "password=abc", "token=xyz")
        .contains("[REDACTED]");

    JsonNode byAction =
        call(
            "GET",
            "/api/v1/audit-logs?action=TASK_CANCEL&requestId=" + requestAuditTwo + "&page=1&size=1",
            null,
            Map.of(),
            200,
            0);
    assertThat(byAction.path("data").path("size").asInt()).isEqualTo(1);
    assertThat(byAction.path("data").path("total").asLong()).isEqualTo(1L);

    call("GET", "/api/v1/audit-logs?page=0", null, Map.of(), 400, 1001);
    call("GET", "/api/v1/audit-logs?sort=nodeCode,asc", null, Map.of(), 400, 1001);
    call(
        "GET",
        "/api/v1/audit-logs?from=2026-12-20T10:10:00Z&to=2026-12-20T10:00:00Z",
        null,
        Map.of(),
        400,
        1001);
    call("GET", "/api/v1/audit-logs?from=2026-12-20T10:00:00", null, Map.of(), 400, 1001);
    call("GET", "/api/v1/audit-logs?requestId=" + "x".repeat(65), null, Map.of(), 400, 1001);
    call("GET", "/api/v1/audit-logs?planId=abc", null, Map.of(), 400, 1001);
  }

  @Test
  @Order(6)
  void operationResultTracksLatestRequestRowAndHidesSecrets() throws Exception {
    JsonNode result = call("GET", "/api/v1/operations/" + requestAuditOne, null, Map.of(), 200, 0);
    JsonNode data = result.path("data");
    assertThat(data.path("requestId").asText()).isEqualTo(requestAuditOne);
    assertThat(data.path("action").asText()).isEqualTo("REVERSAL");
    assertThat(data.path("state").asText()).isEqualTo("SUCCEEDED");
    assertThat(data.path("resultCode").asInt()).isZero();
    assertThat(data.path("planId").asText()).isEqualTo(Long.toString(planMainId));
    assertThat(data.path("roundId").asText()).isEqualTo(Long.toString(runActive));
    assertThat(data.path("createdAt").asText()).isEqualTo("2026-12-20T10:05:00Z");
    assertThat(data.toString()).doesNotContain("xyz-secret", "do-not-leak").contains("[REDACTED]");

    OperationLogEntity persisted = operationLogMapper.findLatestByRequestId(requestAuditOne);
    assertThat(persisted.action()).isEqualTo("REVERSAL");
    assertThat(operationLogMapper.findAllByRequestId(requestAuditOne)).hasSize(2);

    call("GET", "/api/v1/operations/" + requestMissing, null, Map.of(), 404, 1004);
    call("GET", "/api/v1/operations/" + UUID.randomUUID(), null, Map.of(), 404, 1004);
    call("GET", "/api/v1/operations/" + "x".repeat(65), null, Map.of(), 400, 1001);
  }

  @Test
  @Order(7)
  void reportingEndpointsRequireAdminSession() throws Exception {
    HttpClient anonymous = HttpClient.newBuilder().build();
    for (String path :
        List.of(
            "/api/v1/dashboard",
            "/api/v1/map",
            "/api/v1/trips/" + tripMainId + "/route",
            "/api/v1/plans/" + planMainId + "/effects",
            "/api/v1/audit-logs",
            "/api/v1/operations/" + requestAuditOne)) {
      HttpResponse<String> response =
          anonymous.send(
              HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).GET().build(),
              HttpResponse.BodyHandlers.ofString());
      assertThat(response.statusCode()).as(path).isEqualTo(401);
      JsonNode body = json.readTree(response.body());
      assertThat(body.path("code").asInt()).isEqualTo(1002);
      String requestId = response.headers().firstValue("X-Request-Id").orElseThrow();
      assertThat(body.path("requestId").asText()).isEqualTo(requestId);
      var report =
          contract.validateResponse(
              path,
              Request.Method.GET,
              SimpleResponse.Builder.status(401)
                  .withContentType(response.headers().firstValue("Content-Type").orElseThrow())
                  .withHeader("X-Request-Id", requestId)
                  .withBody(response.body())
                  .build());
      assertThat(report.hasErrors()).withFailMessage("401 契约校验失败: %s", report).isFalse();
    }
  }

  private JsonNode call(
      String method,
      String path,
      String payload,
      Map<String, String> headers,
      int expectedStatus,
      int expectedCode)
      throws Exception {
    HttpResponse<String> response = send(method, path, payload, headers);
    assertThat(response.statusCode())
        .as("%s %s 响应状态，正文=%s", method, path, response.body())
        .isEqualTo(expectedStatus);
    JsonNode body = json.readTree(response.body());
    String requestId = response.headers().firstValue("X-Request-Id").orElseThrow();
    assertThat(body.path("requestId").asText()).isEqualTo(requestId);
    assertThat(body.path("code").intValue()).isEqualTo(expectedCode);
    assertThat(body.path("message").asText()).isNotBlank();

    String pathOnly = URI.create(path).getPath();
    if (isReportingPath(pathOnly)) {
      var report =
          contract.validateResponse(
              pathOnly,
              Request.Method.valueOf(method),
              SimpleResponse.Builder.status(expectedStatus)
                  .withContentType(response.headers().firstValue("Content-Type").orElseThrow())
                  .withHeader("X-Request-Id", requestId)
                  .withBody(response.body())
                  .build());
      assertThat(report.hasErrors())
          .withFailMessage("%s %s 契约校验失败: %s", method, path, report)
          .isFalse();
    }
    return body;
  }

  private static boolean isReportingPath(String path) {
    return path.equals("/api/v1/dashboard")
        || path.equals("/api/v1/map")
        || path.equals("/api/v1/audit-logs")
        || path.startsWith("/api/v1/trips/")
        || path.startsWith("/api/v1/plans/")
        || path.startsWith("/api/v1/operations/");
  }

  private HttpResponse<String> send(
      String method, String path, String payload, Map<String, String> headers) throws Exception {
    Map<String, String> allHeaders = new HashMap<>(headers);
    if (!"GET".equals(method) && csrf != null && !allHeaders.containsKey("X-CSRF-TOKEN")) {
      allHeaders.put("X-CSRF-TOKEN", csrf);
    }
    HttpRequest.Builder builder =
        HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path));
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

  private long createRun(
      Integer activeSlot,
      String clock,
      String mode,
      long modeEpoch,
      LocalDateTime simAt,
      long configVersion,
      long cursorNo,
      long version) {
    jdbc.update(
        "INSERT INTO simulation_run"
            + " (active_slot, clock, mode, mode_epoch, sim_at, speed, tick_seconds, seed,"
            + " scene_version, start_at, scene_snapshot, cursor_no, phase, config_version,"
            + " last_code, version)"
            + " VALUES (?, ?, ?, ?, ?, 2.00, 60, 20261219, ?, ?, '{}', ?, 'CLOCK', ?, 0, ?)",
        activeSlot,
        clock,
        mode,
        modeEpoch,
        simAt,
        SCENARIO_VERSION,
        simAt,
        cursorNo,
        configVersion,
        version);
    return jdbc.queryForObject(
        "SELECT id FROM simulation_run WHERE active_slot <=> ? ORDER BY id DESC LIMIT 1",
        Long.class,
        activeSlot);
  }

  private long createTask(
      long runId,
      String demandKey,
      String source,
      String taskType,
      String reason,
      long stationId,
      Long pickupId,
      Long eventId,
      int priority,
      LocalDateTime deadline,
      String urgency,
      String state,
      int quantity,
      int claimedPending,
      int delivered,
      Long truckId,
      LocalDateTime simAt) {
    jdbc.update(
        "INSERT INTO dispatch_task"
            + " (run_id, demand_key, event_instance_id, demand_round, source, task_type, reason,"
            + " station_id, pickup_id, event_id, priority, deadline, urgency, state, quantity,"
            + " delivered, claimed_pending, truck_id, cancel_requested, sim_at, result_code,"
            + " snapshot, version)"
            + " VALUES (?, ?, NULL, 1, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 0, ?, 0, '{}', 0)",
        runId,
        demandKey,
        source,
        taskType,
        reason,
        stationId,
        pickupId,
        eventId,
        priority,
        deadline,
        urgency,
        state,
        quantity,
        delivered,
        claimedPending,
        truckId,
        simAt);
    return jdbc.queryForObject(
        "SELECT id FROM dispatch_task WHERE run_id = ? AND demand_key = ?",
        Long.class,
        runId,
        demandKey);
  }

  private long createPlan(
      long runId,
      String executionKey,
      long cycleNo,
      String source,
      String state,
      int claimed,
      int delivered,
      LocalDateTime simAt,
      String snapshot) {
    jdbc.update(
        "INSERT INTO dispatch_plan"
            + " (run_id, execution_key, cycle_no, mode_epoch, source, state, claimed, delivered,"
            + " sim_at, finish_at, cancel_requested, result_code, snapshot, version)"
            + " VALUES (?, ?, ?, 3, ?, ?, ?, ?, ?, NULL, 0, 0, ?, 0)",
        runId,
        executionKey,
        cycleNo,
        source,
        state,
        claimed,
        delivered,
        simAt,
        snapshot);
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

  private void createMovement(
      long runId,
      String movementKey,
      String kind,
      Long batchId,
      Long fromStationId,
      Long toStationId,
      Long truckId,
      int quantity,
      LocalDateTime simAt) {
    jdbc.update(
        "INSERT INTO inventory_movement"
            + " (run_id, movement_key, kind, cursor_no, batch_id, from_station_id,"
            + " to_station_id, truck_id, quantity, sim_at, balances)"
            + " VALUES (?, ?, ?, NULL, ?, ?, ?, ?, ?, ?, '{}')",
        runId,
        movementKey,
        kind,
        batchId,
        fromStationId,
        toStationId,
        truckId,
        quantity,
        simAt);
  }

  private long insertAudit(
      Long adminId,
      String requestId,
      String action,
      String state,
      int resultCode,
      LocalDateTime simAt,
      String detail,
      LocalDateTime createdAt,
      Long runId,
      Long taskId,
      Long stationId,
      Long planId,
      Long batchId) {
    jdbc.update(
        "INSERT INTO operation_log"
            + " (admin_id, request_id, action, state, result_code, sim_at, detail, created_at,"
            + " run_id, dedup_key, payload_hash, source, reason, station_id, task_id, plan_id,"
            + " batch_id)"
            + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, NULL, NULL, NULL, NULL, ?, ?, ?, ?)",
        adminId,
        requestId,
        action,
        state,
        resultCode,
        simAt,
        detail,
        createdAt,
        runId,
        stationId,
        taskId,
        planId,
        batchId);
    return jdbc.queryForObject(
        "SELECT id FROM operation_log WHERE request_id = ? AND action = ? AND created_at = ?",
        Long.class,
        requestId,
        action,
        createdAt);
  }

  private static Map<String, Object> stationJson(
      long stationId, String name, int onHand, int target, int gap) {
    return Map.of(
        "stationId",
        stationId,
        "stationName",
        name,
        "onHand",
        onHand,
        "effectiveTarget",
        target,
        "gap",
        gap);
  }

  private static Map<String, Object> stationBaseline(
      long stationId, String name, int onHand, int target, int gap, long afterMovementId) {
    Map<String, Object> value = new HashMap<>();
    value.put("stationId", stationId);
    value.put("stationName", name);
    value.put("baselineAt", simText(BASELINE_SIM));
    value.put("afterMovementId", afterMovementId);
    value.put("onHand", onHand);
    value.put("effectiveTarget", target);
    value.put("gap", gap);
    return value;
  }

  private static String simText(LocalDateTime value) {
    return DateTimeFormatter.ISO_OFFSET_DATE_TIME.format(value.atOffset(ZoneOffset.UTC));
  }

  private String baselineJson(List<Map<String, Object>> stations) throws Exception {
    Map<String, Object> root = new HashMap<>();
    root.put("baselineAt", simText(BASELINE_SIM));
    root.put("afterMovementId", 0);
    root.put("modeEpoch", 3);
    root.put("configVersion", 4);
    root.put("stations", stations);
    return json.writeValueAsString(root);
  }
}
