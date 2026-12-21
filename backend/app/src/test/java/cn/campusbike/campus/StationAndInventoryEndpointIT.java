package cn.campusbike.campus;

import static org.assertj.core.api.Assertions.assertThat;

import cn.campusbike.campus.persistence.CampusEventEntity;
import cn.campusbike.campus.persistence.CampusEventMapper;
import cn.campusbike.campus.persistence.EventTargetEntity;
import cn.campusbike.campus.persistence.EventTargetMapper;
import cn.campusbike.campus.persistence.StationEntity;
import cn.campusbike.campus.persistence.StationMapper;
import cn.campusbike.campus.persistence.StationPolicyEntity;
import cn.campusbike.campus.persistence.StationPolicyMapper;
import cn.campusbike.http.OperationLogEntity;
import cn.campusbike.http.OperationLogMapper;
import cn.campusbike.inventory.persistence.DispatchTruckEntity;
import cn.campusbike.inventory.persistence.DispatchTruckMapper;
import cn.campusbike.inventory.persistence.StationInventoryEntity;
import cn.campusbike.inventory.persistence.StationInventoryMapper;
import cn.campusbike.simulation.persistence.SimulationRunEntity;
import cn.campusbike.simulation.persistence.SimulationRunMapper;
import com.atlassian.oai.validator.OpenApiInteractionValidator;
import com.atlassian.oai.validator.model.Request;
import com.atlassian.oai.validator.model.SimpleResponse;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.net.CookieManager;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.HashMap;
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

/**
 * 站点、阈值策略、库存快照与骑行曲线接口集成验证。
 *
 * <p>使用真实 MySQL 8、管理员 Session/CSRF 和 {@link OpenApiInteractionValidator}，覆盖 CFG-01、INV-05 与 SIM-05。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("integration")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class StationAndInventoryEndpointIT {
  private static final LocalDateTime SIM_AT = LocalDateTime.of(2026, 12, 19, 8, 0);
  private static final String TAG = Long.toString(System.nanoTime(), 36);

  @LocalServerPort private int port;

  @Value("${CAMPUS_TEST_ADMIN_PASSWORD}")
  private String password;

  @Autowired private ObjectMapper json;
  @Autowired private JdbcTemplate jdbc;
  @Autowired private StationMapper stationMapper;
  @Autowired private StationPolicyMapper policyMapper;
  @Autowired private StationInventoryMapper inventoryMapper;
  @Autowired private DispatchTruckMapper truckMapper;
  @Autowired private SimulationRunMapper simulationRunMapper;
  @Autowired private CampusEventMapper eventMapper;
  @Autowired private EventTargetMapper eventTargetMapper;
  @Autowired private OperationLogMapper operationLogMapper;

  private final CookieManager cookies = new CookieManager();
  private final HttpClient http = HttpClient.newBuilder().cookieHandler(cookies).build();
  private final OpenApiInteractionValidator contract =
      OpenApiInteractionValidator.createForSpecificationUrl(
              Path.of("../../docs/openapi.yaml").toUri().toString())
          .build();

  private final List<Long> createdRuns = new ArrayList<>();
  private final List<Long> createdEvents = new ArrayList<>();

  private String csrf;
  private long stationA;
  private long stationB;
  private long runId;
  private long scopedRunId;
  private Long previousActiveRunId;
  private long eventAtA;
  private long eventAtB;

  @BeforeAll
  void setUp() throws Exception {
    stationA = createStation("SA" + TAG, "站点甲" + TAG, 60, 30);
    stationB = createStation("SB" + TAG, "站点乙" + TAG, 60, 30);

    SimulationRunEntity previous = simulationRunMapper.findActive();
    if (previous != null) {
      previousActiveRunId = previous.id();
      jdbc.update("UPDATE simulation_run SET active_slot = NULL WHERE id = ?", previous.id());
    }
    runId = createRun(1);
    createdRuns.add(runId);
    scopedRunId = createRun(null);
    createdRuns.add(scopedRunId);

    inventoryMapper.insertBatch(
        List.of(
            new StationInventoryEntity(
                0L, runId, stationA, 40, 2, 5, false, 0L, null, SIM_AT, null, null, 0L),
            new StationInventoryEntity(
                0L, runId, stationB, 30, 0, 0, false, 0L, null, SIM_AT, null, null, 0L)));
    truckMapper.insert(
        new DispatchTruckEntity(
            0L, runId, "T" + TAG, null, 20, true, "IDLE", "J" + TAG, 7, SIM_AT, null, null, 0L));

    eventAtA = createEvent("甲站 ABS", stationA, "ABSOLUTE", 50);
    eventAtB = createEvent("乙站 DELTA", stationB, "DELTA", 5);
    createdEvents.add(eventAtA);
    createdEvents.add(eventAtB);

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
    jdbc.update(
        "DELETE FROM operation_log WHERE run_id IN (?, ?) OR station_id IN (?, ?)",
        runId,
        scopedRunId,
        stationA,
        stationB);
    jdbc.update("DELETE FROM inventory_movement WHERE run_id IN (?, ?)", runId, scopedRunId);
    jdbc.update("DELETE FROM station_inventory WHERE run_id IN (?, ?)", runId, scopedRunId);
    jdbc.update("DELETE FROM dispatch_truck WHERE run_id IN (?, ?)", runId, scopedRunId);
    for (Long eventId : createdEvents) {
      jdbc.update("DELETE FROM event_target WHERE event_id = ?", eventId);
      jdbc.update("DELETE FROM campus_event WHERE id = ?", eventId);
    }
    jdbc.update("DELETE FROM simulation_run WHERE id IN (?, ?)", runId, scopedRunId);
    jdbc.update("DELETE FROM station_policy WHERE station_id IN (?, ?)", stationA, stationB);
    jdbc.update("DELETE FROM station WHERE id IN (?, ?)", stationA, stationB);
    if (previousActiveRunId != null) {
      jdbc.update("UPDATE simulation_run SET active_slot = 1 WHERE id = ?", previousActiveRunId);
    }
  }

  @Test
  @Order(1)
  void stationsSupportFilteringPaginationSortingAndDetail() throws Exception {
    JsonNode page =
        call(
            "GET",
            "/api/v1/stations?keyword=" + TAG + "&page=1&size=10&sort=capacity,desc",
            null,
            Map.of(),
            200,
            0);
    assertThat(page.path("data").path("page").asInt()).isEqualTo(1);
    assertThat(page.path("data").path("size").asInt()).isEqualTo(10);
    assertThat(page.path("data").path("total").asLong()).isGreaterThanOrEqualTo(2L);
    JsonNode items = page.path("data").path("items");
    assertThat(items.findValuesAsText("id"))
        .contains(Long.toString(stationA), Long.toString(stationB));
    JsonNode first = items.get(0);
    assertThat(first.path("code").asText()).isNotBlank();
    assertThat(first.path("name").asText()).isNotBlank();
    assertThat(first.path("area").asText()).isEqualTo("WEST");
    assertThat(first.path("nodeCode").asText()).isNotBlank();
    assertThat(first.path("capacity").asInt()).isEqualTo(60);
    assertThat(first.path("version").asLong()).isGreaterThanOrEqualTo(0L);
    assertThat(first.path("updatedAt").asText()).endsWith("Z");

    JsonNode byArea =
        call(
            "GET",
            "/api/v1/stations?keyword=" + TAG + "&area=WEST&sort=code,asc",
            null,
            Map.of(),
            200,
            0);
    assertThat(byArea.path("data").path("items")).hasSize(2);
    assertThat(byArea.path("data").path("items").get(0).path("code").asText())
        .isEqualTo("SA" + TAG);

    JsonNode otherArea =
        call("GET", "/api/v1/stations?keyword=" + TAG + "&area=EAST", null, Map.of(), 200, 0);
    assertThat(otherArea.path("data").path("items")).isEmpty();

    JsonNode detail = call("GET", "/api/v1/stations/" + stationA, null, Map.of(), 200, 0);
    assertThat(detail.path("data").path("id").asText()).isEqualTo(Long.toString(stationA));
    assertThat(detail.path("data").path("capacity").asInt()).isEqualTo(60);

    call("GET", "/api/v1/stations/999999999", null, Map.of(), 404, 1004);
    call("GET", "/api/v1/stations/abc", null, Map.of(), 400, 1001);
    call("GET", "/api/v1/stations?page=0", null, Map.of(), 400, 1001);
    call("GET", "/api/v1/stations?sort=nodeCode,asc", null, Map.of(), 400, 1001);
    call("GET", "/api/v1/stations?keyword=" + "x".repeat(65), null, Map.of(), 400, 1001);
    call("GET", "/api/v1/stations?area=" + "x".repeat(33), null, Map.of(), 400, 1001);
  }

  @Test
  @Order(2)
  void stationUpdateRejectsInventoryFieldsAndEnforcesCapacityLinking() throws Exception {
    call(
        "PATCH",
        "/api/v1/stations/" + stationA,
        "{\"onHand\":5}",
        Map.of("If-Match", "\"0\""),
        400,
        1001);
    call(
        "PATCH",
        "/api/v1/stations/" + stationA,
        "{\"reservedOut\":0}",
        Map.of("If-Match", "\"0\""),
        400,
        1001);
    call(
        "PATCH",
        "/api/v1/stations/" + stationA,
        "{\"reservedIn\":0}",
        Map.of("If-Match", "\"0\""),
        400,
        1001);
    call(
        "PATCH",
        "/api/v1/stations/" + stationA,
        "{\"cargo\":0}",
        Map.of("If-Match", "\"0\""),
        400,
        1001);
    call("PATCH", "/api/v1/stations/" + stationA, "{\"name\":\"缺少版本\"}", Map.of(), 400, 1001);
    call("PATCH", "/api/v1/stations/" + stationA, "{}", Map.of("If-Match", "\"0\""), 400, 1001);
    call(
        "PATCH",
        "/api/v1/stations/" + stationA,
        "{\"capacity\":\"60\"}",
        Map.of("If-Match", "\"0\""),
        400,
        1001);
    assertThat(
            jdbc.queryForObject(
                "SELECT on_hand FROM station_inventory WHERE run_id = ? AND station_id = ?",
                Integer.class,
                runId,
                stationA))
        .isEqualTo(40);

    JsonNode renamed =
        call(
            "PATCH",
            "/api/v1/stations/" + stationA,
            "{\"name\":\"甲站改名" + TAG + "\"}",
            Map.of("If-Match", "\"0\""),
            200,
            0);
    assertThat(renamed.path("data").path("name").asText()).isEqualTo("甲站改名" + TAG);
    assertThat(renamed.path("data").path("version").asLong()).isEqualTo(1L);
    assertThat(renamed.path("data").path("updatedAt").asText()).endsWith("Z");
    OperationLogEntity updateLog =
        operationLogMapper.findLatestByRequestId(renamed.path("requestId").asText());
    assertThat(updateLog.action()).isEqualTo("STATION_UPDATE");
    assertThat(updateLog.adminId()).isNotNull();
    assertThat(updateLog.runId()).isEqualTo(runId);
    assertThat(updateLog.stationId()).isEqualTo(stationA);

    JsonNode stale =
        call(
            "PATCH",
            "/api/v1/stations/" + stationA,
            "{\"name\":\"过期版本\"}",
            Map.of("If-Match", "\"0\""),
            409,
            2001);
    assertThat(stale.path("data").path("currentVersion").asLong()).isEqualTo(1L);

    call(
        "PATCH",
        "/api/v1/stations/" + stationA,
        "{\"capacity\":44}",
        Map.of("If-Match", "\"1\""),
        400,
        1001);
    call(
        "PATCH",
        "/api/v1/stations/" + stationA,
        "{\"capacity\":29}",
        Map.of("If-Match", "\"1\""),
        400,
        1001);
    call(
        "PATCH",
        "/api/v1/stations/" + stationA,
        "{\"capacity\":49}",
        Map.of("If-Match", "\"1\""),
        400,
        1001);
    assertThat(stationMapper.findById(stationA).capacity()).isEqualTo(60);

    JsonNode shrunk =
        call(
            "PATCH",
            "/api/v1/stations/" + stationA,
            "{\"capacity\":50}",
            Map.of("If-Match", "\"1\""),
            200,
            0);
    assertThat(shrunk.path("data").path("capacity").asInt()).isEqualTo(50);
    assertThat(shrunk.path("data").path("version").asLong()).isEqualTo(2L);

    JsonNode restored =
        call(
            "PATCH",
            "/api/v1/stations/" + stationA,
            "{\"capacity\":60}",
            Map.of("If-Match", "\"2\""),
            200,
            0);
    assertThat(restored.path("data").path("capacity").asInt()).isEqualTo(60);
    assertThat(restored.path("data").path("version").asLong()).isEqualTo(3L);
  }

  @Test
  @Order(3)
  void policyUpdatesEnforceCeilThresholdsEventTargetsAndVersions() throws Exception {
    JsonNode detailPolicy =
        call("GET", "/api/v1/stations/" + stationA + "/policy", null, Map.of(), 200, 0);
    assertThat(detailPolicy.path("data").path("stationId").asText())
        .isEqualTo(Long.toString(stationA));
    assertThat(detailPolicy.path("data").path("baseTarget").asInt()).isEqualTo(30);
    assertThat(detailPolicy.path("data").path("urgentPct").asInt()).isEqualTo(10);
    assertThat(detailPolicy.path("data").path("triggerPct").asInt()).isEqualTo(20);
    assertThat(detailPolicy.path("data").path("clearPct").asInt()).isEqualTo(40);
    assertThat(detailPolicy.path("data").path("cooldownMinutes").asInt()).isEqualTo(10);
    assertThat(detailPolicy.path("data").path("version").asLong()).isZero();

    call("GET", "/api/v1/stations/999999999/policy", null, Map.of(), 404, 1004);
    call("GET", "/api/v1/stations/abc/policy", null, Map.of(), 400, 1001);

    call(
        "PATCH",
        "/api/v1/stations/" + stationA + "/policy",
        "{\"onHand\":1}",
        Map.of("If-Match", "\"0\""),
        400,
        1001);
    // CFG-01：容量 60、解除 40% 时解除量为 24，基础目标 23 必须拒绝。
    call(
        "PATCH",
        "/api/v1/stations/" + stationA + "/policy",
        "{\"baseTarget\":23}",
        Map.of("If-Match", "\"0\""),
        400,
        1001);
    JsonNode accepted =
        call(
            "PATCH",
            "/api/v1/stations/" + stationA + "/policy",
            "{\"baseTarget\":24}",
            Map.of("If-Match", "\"0\""),
            200,
            0);
    assertThat(accepted.path("data").path("baseTarget").asInt()).isEqualTo(24);
    assertThat(accepted.path("data").path("version").asLong()).isEqualTo(1L);
    OperationLogEntity policyLog =
        operationLogMapper.findLatestByRequestId(accepted.path("requestId").asText());
    assertThat(policyLog.action()).isEqualTo("STATION_POLICY_UPDATE");
    assertThat(policyLog.adminId()).isNotNull();
    assertThat(policyLog.runId()).isEqualTo(runId);
    assertThat(policyLog.stationId()).isEqualTo(stationA);

    JsonNode policyRestored =
        call(
            "PATCH",
            "/api/v1/stations/" + stationA + "/policy",
            "{\"baseTarget\":30}",
            Map.of("If-Match", "\"1\""),
            200,
            0);
    assertThat(policyRestored.path("data").path("baseTarget").asInt()).isEqualTo(30);
    assertThat(policyRestored.path("data").path("version").asLong()).isEqualTo(2L);

    JsonNode stale =
        call(
            "PATCH",
            "/api/v1/stations/" + stationA + "/policy",
            "{\"baseTarget\":30}",
            Map.of("If-Match", "\"0\""),
            409,
            2001);
    assertThat(stale.path("data").path("currentVersion").asLong()).isEqualTo(2L);

    call(
        "PATCH",
        "/api/v1/stations/" + stationA + "/policy",
        "{\"triggerPct\":45,\"clearPct\":40}",
        Map.of("If-Match", "\"2\""),
        400,
        1001);
    call(
        "PATCH",
        "/api/v1/stations/" + stationA + "/policy",
        "{\"urgentPct\":21}",
        Map.of("If-Match", "\"2\""),
        400,
        1001);
    call(
        "PATCH",
        "/api/v1/stations/" + stationA + "/policy",
        "{\"clearPct\":61}",
        Map.of("If-Match", "\"2\""),
        400,
        1001);
    call(
        "PATCH",
        "/api/v1/stations/" + stationA + "/policy",
        "{\"triggerPct\":1}",
        Map.of("If-Match", "\"2\""),
        400,
        1001);
    call(
        "PATCH",
        "/api/v1/stations/" + stationA + "/policy",
        "{\"cooldownMinutes\":0}",
        Map.of("If-Match", "\"2\""),
        400,
        1001);
    call(
        "PATCH",
        "/api/v1/stations/" + stationA + "/policy",
        "{\"baseTarget\":0}",
        Map.of("If-Match", "\"2\""),
        400,
        1001);
    call(
        "PATCH",
        "/api/v1/stations/" + stationA + "/policy",
        "{\"baseTarget\":25,\"bogus\":1}",
        Map.of("If-Match", "\"2\""),
        400,
        1001);

    // 乙站有 DELTA +5 事件目标：基础目标 58 求值为 63，超过容量 60；55 求值为 60 恰好合法。
    call(
        "PATCH",
        "/api/v1/stations/" + stationB + "/policy",
        "{\"baseTarget\":58}",
        Map.of("If-Match", "\"0\""),
        400,
        1001);
    JsonNode boundary =
        call(
            "PATCH",
            "/api/v1/stations/" + stationB + "/policy",
            "{\"baseTarget\":55}",
            Map.of("If-Match", "\"0\""),
            200,
            0);
    assertThat(boundary.path("data").path("baseTarget").asInt()).isEqualTo(55);
    call(
        "PATCH",
        "/api/v1/stations/" + stationB + "/policy",
        "{\"baseTarget\":30}",
        Map.of("If-Match", "\"1\""),
        200,
        0);
  }

  @Test
  @Order(4)
  void inventorySnapshotIsConsistentRoundScopedAndFilterable() throws Exception {
    JsonNode snapshot = call("GET", "/api/v1/inventory", null, Map.of(), 200, 0);
    JsonNode data = snapshot.path("data");
    assertThat(data.path("roundId").asText()).isEqualTo(Long.toString(runId));
    assertThat(data.path("simAt").asText()).isEqualTo("2026-12-19T08:00:00Z");
    assertThat(data.path("atStation").asLong()).isEqualTo(70L);
    assertThat(data.path("inTransit").asLong()).isEqualTo(7L);
    assertThat(data.path("total").asLong()).isEqualTo(77L);
    assertThat(data.path("items")).hasSize(2);

    JsonNode stationAItem = itemOf(data.path("items"), stationA);
    assertThat(stationAItem.path("code").asText()).isEqualTo("SA" + TAG);
    assertThat(stationAItem.path("name").asText()).isEqualTo("甲站改名" + TAG);
    assertThat(stationAItem.path("area").asText()).isEqualTo("WEST");
    assertThat(stationAItem.path("capacity").asInt()).isEqualTo(60);
    assertThat(stationAItem.path("onHand").asInt()).isEqualTo(40);
    assertThat(stationAItem.path("reservedOut").asInt()).isEqualTo(2);
    assertThat(stationAItem.path("reservedIn").asInt()).isEqualTo(5);
    assertThat(stationAItem.path("target").asInt()).isEqualTo(30);
    assertThat(stationAItem.path("targetSource").asText()).isEqualTo("BASE");
    assertThat(stationAItem.path("gap").asInt()).isZero();
    assertThat(stationAItem.path("availableSurplus").asInt()).isEqualTo(8);
    assertThat(stationAItem.path("alertOpen").asBoolean()).isFalse();
    assertThat(stationAItem.path("alertCycle").asInt()).isZero();
    assertThat(stationAItem.path("simAt").asText()).isEqualTo("2026-12-19T08:00:00Z");

    JsonNode filtered =
        call("GET", "/api/v1/inventory?stationId=" + stationA, null, Map.of(), 200, 0);
    assertThat(filtered.path("data").path("items")).hasSize(1);
    assertThat(filtered.path("data").path("items").get(0).path("stationId").asText())
        .isEqualTo(Long.toString(stationA));
    assertThat(filtered.path("data").path("atStation").asLong()).isEqualTo(70L);
    assertThat(filtered.path("data").path("total").asLong()).isEqualTo(77L);

    JsonNode byRound = call("GET", "/api/v1/inventory?roundId=" + runId, null, Map.of(), 200, 0);
    assertThat(byRound.path("data").path("roundId").asText()).isEqualTo(Long.toString(runId));
    assertThat(byRound.path("data").path("items")).hasSize(2);

    JsonNode scoped =
        call("GET", "/api/v1/inventory?roundId=" + scopedRunId, null, Map.of(), 200, 0);
    assertThat(scoped.path("data").path("roundId").asText()).isEqualTo(Long.toString(scopedRunId));
    assertThat(scoped.path("data").path("atStation").asLong()).isZero();
    assertThat(scoped.path("data").path("inTransit").asLong()).isZero();
    assertThat(scoped.path("data").path("total").asLong()).isZero();
    assertThat(scoped.path("data").path("items")).isEmpty();

    call("GET", "/api/v1/inventory?roundId=999999999", null, Map.of(), 404, 1004);
    call("GET", "/api/v1/inventory?roundId=abc", null, Map.of(), 400, 1001);
    call("GET", "/api/v1/inventory?stationId=abc", null, Map.of(), 400, 1001);
  }

  @Test
  @Order(5)
  void ridesCountOnlyRideMovementsWithinHalfOpenWindow() throws Exception {
    movement("RIDE", stationA, stationB, 7, SIM_AT);
    movement("RIDE", stationA, stationB, 3, SIM_AT.plusMinutes(1));
    movement("RIDE", stationB, stationA, 2, SIM_AT.plusMinutes(1));
    movement("RIDE", stationA, stationB, 5, SIM_AT.plusMinutes(2));
    movement("RIDE", stationA, stationB, 9, SIM_AT.plusMinutes(10));
    movement("INIT", null, stationA, 4, SIM_AT.plusMinutes(1));

    String window = "simFrom=2026-12-19T08:00:00Z&simTo=2026-12-19T08:10:00Z&roundId=" + runId;
    JsonNode ridesA =
        call("GET", "/api/v1/stations/" + stationA + "/rides?" + window, null, Map.of(), 200, 0);
    assertThat(ridesA.path("data").path("roundId").asText()).isEqualTo(Long.toString(runId));
    assertThat(ridesA.path("data").path("stationId").asText()).isEqualTo(Long.toString(stationA));
    JsonNode pointsA = ridesA.path("data").path("items");
    assertThat(pointsA).hasSize(3);
    assertThat(pointsA.get(0).path("simAt").asText()).isEqualTo("2026-12-19T08:00:00Z");
    assertThat(pointsA.get(0).path("out").asLong()).isEqualTo(7L);
    assertThat(pointsA.get(0).path("in").asLong()).isZero();
    assertThat(pointsA.get(1).path("simAt").asText()).isEqualTo("2026-12-19T08:01:00Z");
    assertThat(pointsA.get(1).path("out").asLong()).isEqualTo(3L);
    assertThat(pointsA.get(1).path("in").asLong()).isEqualTo(2L);
    assertThat(pointsA.get(2).path("simAt").asText()).isEqualTo("2026-12-19T08:02:00Z");
    assertThat(pointsA.get(2).path("out").asLong()).isEqualTo(5L);

    JsonNode ridesB =
        call("GET", "/api/v1/stations/" + stationB + "/rides?" + window, null, Map.of(), 200, 0);
    JsonNode pointsB = ridesB.path("data").path("items");
    assertThat(pointsB).hasSize(3);
    assertThat(pointsB.get(0).path("simAt").asText()).isEqualTo("2026-12-19T08:00:00Z");
    assertThat(pointsB.get(0).path("out").asLong()).isZero();
    assertThat(pointsB.get(0).path("in").asLong()).isEqualTo(7L);
    assertThat(pointsB.get(1).path("simAt").asText()).isEqualTo("2026-12-19T08:01:00Z");
    assertThat(pointsB.get(1).path("out").asLong()).isEqualTo(2L);
    assertThat(pointsB.get(1).path("in").asLong()).isEqualTo(3L);
    assertThat(pointsB.get(2).path("simAt").asText()).isEqualTo("2026-12-19T08:02:00Z");
    assertThat(pointsB.get(2).path("out").asLong()).isZero();
    assertThat(pointsB.get(2).path("in").asLong()).isEqualTo(5L);
    assertThat(pointsA.get(1).path("out").asLong() + pointsB.get(1).path("out").asLong())
        .isEqualTo(pointsA.get(1).path("in").asLong() + pointsB.get(1).path("in").asLong());

    JsonNode defaultRound =
        call(
            "GET",
            "/api/v1/stations/"
                + stationA
                + "/rides?simFrom=2026-12-19T08:00:00Z&simTo=2026-12-19T08:10:00Z",
            null,
            Map.of(),
            200,
            0);
    assertThat(defaultRound.path("data").path("roundId").asText()).isEqualTo(Long.toString(runId));

    JsonNode offsetWindow =
        call(
            "GET",
            "/api/v1/stations/"
                + stationA
                + "/rides?simFrom=2026-12-19T16:00:00%2B08:00&simTo=2026-12-19T16:10:00%2B08:00",
            null,
            Map.of(),
            200,
            0);
    assertThat(offsetWindow.path("data").path("items")).hasSize(3);

    // 相同起止时刻与不同偏移表示同一时刻应返回 200 空列表；倒序时间窗应返回 400/1001
    JsonNode sameInstant =
        call(
            "GET",
            "/api/v1/stations/"
                + stationA
                + "/rides?simFrom=2026-12-19T08:00:00Z&simTo=2026-12-19T08:00:00Z&roundId="
                + runId,
            null,
            Map.of(),
            200,
            0);
    assertThat(sameInstant.path("data").path("items")).isEmpty();
    JsonNode sameInstantCrossOffset =
        call(
            "GET",
            "/api/v1/stations/"
                + stationA
                + "/rides?simFrom=2026-12-19T08:00:00Z&simTo=2026-12-19T16:00:00%2B08:00&roundId="
                + runId,
            null,
            Map.of(),
            200,
            0);
    assertThat(sameInstantCrossOffset.path("data").path("items")).isEmpty();
    call(
        "GET",
        "/api/v1/stations/"
            + stationA
            + "/rides?simFrom=2026-12-19T08:10:00Z&simTo=2026-12-19T08:00:00Z&roundId="
            + runId,
        null,
        Map.of(),
        400,
        1001);

    // 归档轮次应从冻结的 scene_snapshot 解析目标，不受后续线上策略变更影响
    String frozenSnapshot =
        """
        {
          "stations": [{"id": %d, "code": "SA%s", "name": "冻结站名", "area": "WEST", "capacity": 60}],
          "policies": [{"stationId": %d, "baseTarget": 24}],
          "events": []
        }
        """
            .formatted(stationA, TAG, stationA);
    jdbc.update(
        "UPDATE simulation_run SET scene_snapshot = ? WHERE id = ?", frozenSnapshot, scopedRunId);
    jdbc.update(
        "INSERT INTO station_inventory (run_id, station_id, on_hand, reserved_out, reserved_in,"
            + " alert_open, alert_cycle, sim_at) VALUES (?, ?, 20, 0, 0, 0, 0, ?)",
        scopedRunId,
        stationA,
        SIM_AT);
    JsonNode archivedInventory =
        call(
            "GET",
            "/api/v1/inventory?roundId=" + scopedRunId + "&stationId=" + stationA,
            null,
            Map.of(),
            200,
            0);
    JsonNode archivedItem = archivedInventory.path("data").path("items").get(0);
    assertThat(archivedItem.path("name").asText()).isEqualTo("冻结站名");
    assertThat(archivedItem.path("target").asInt()).isEqualTo(24);
    assertThat(archivedItem.path("gap").asInt()).isEqualTo(4);
    assertThat(archivedItem.path("targetSource").asText()).isEqualTo("BASE");

    call(
        "GET",
        "/api/v1/stations/" + stationA + "/rides?simTo=2026-12-19T08:10:00Z",
        null,
        Map.of(),
        400,
        1001);
    call(
        "GET",
        "/api/v1/stations/" + stationA + "/rides?simFrom=bad&simTo=2026-12-19T08:10:00Z",
        null,
        Map.of(),
        400,
        1001);
    call(
        "GET",
        "/api/v1/stations/" + stationA + "/rides?simFrom=2026-12-19T08:00:00Z&simTo=bad",
        null,
        Map.of(),
        400,
        1001);
    call("GET", "/api/v1/stations/999999999/rides?" + window, null, Map.of(), 404, 1004);
    call("GET", "/api/v1/stations/abc/rides?" + window, null, Map.of(), 400, 1001);
    call(
        "GET",
        "/api/v1/stations/"
            + stationA
            + "/rides?simFrom=2026-12-19T08:00:00Z&simTo=2026-12-19T08:10:00Z&roundId=999999999",
        null,
        Map.of(),
        404,
        1004);
    call(
        "GET",
        "/api/v1/stations/"
            + stationA
            + "/rides?simFrom=2026-12-19T08:00:00Z&simTo=2026-12-19T08:10:00Z&roundId=abc",
        null,
        Map.of(),
        400,
        1001);
  }

  private void movement(
      String kind, Long fromStation, Long toStation, int quantity, LocalDateTime simAt) {
    jdbc.update(
        """
        INSERT INTO inventory_movement
          (run_id, movement_key, kind, from_station_id, to_station_id, quantity, sim_at, balances)
        VALUES (?, ?, ?, ?, ?, ?, ?, '{}')
        """,
        runId,
        "T20:" + TAG + ":" + UUID.randomUUID(),
        kind,
        fromStation,
        toStation,
        quantity,
        simAt);
  }

  private static JsonNode itemOf(JsonNode items, long stationId) {
    for (JsonNode item : items) {
      if (item.path("stationId").asText().equals(Long.toString(stationId))) {
        return item;
      }
    }
    throw new AssertionError("库存明细缺少站点 " + stationId);
  }

  private long createStation(String code, String name, int capacity, int baseTarget) {
    long id =
        stationMapper.insert(
            new StationEntity(0L, code, name, "WEST", "N" + code, capacity, null, null, 0L));
    policyMapper.insert(
        new StationPolicyEntity(0L, id, baseTarget, 10, 20, 40, 10, null, null, 0L));
    return id;
  }

  private long createEvent(String name, long stationId, String mode, int value) {
    long eventId =
        eventMapper.insert(
            new CampusEventEntity(
                0L,
                name + TAG,
                "CLASS_START",
                LocalTime.of(9, 0),
                0b0000001,
                true,
                null,
                null,
                0L));
    eventTargetMapper.insert(
        new EventTargetEntity(0L, eventId, stationId, mode, value, "SUPPLY", "容量与阈值联动测试", null));
    return eventId;
  }

  private long createRun(Integer activeSlot) {
    return simulationRunMapper.insert(
        new SimulationRunEntity(
            0L,
            activeSlot,
            "PAUSED",
            "AUTO",
            0L,
            SIM_AT,
            new BigDecimal("1.00"),
            60,
            20261219L,
            "nuist-pukou-v1",
            SIM_AT,
            "{}",
            0L,
            "READY",
            0L,
            null,
            null,
            0,
            null,
            null,
            0L));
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
    if (pathOnly.startsWith("/api/v1/stations") || pathOnly.equals("/api/v1/inventory")) {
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
}
