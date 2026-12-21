package cn.campusbike.campus;

import static org.assertj.core.api.Assertions.assertThat;

import cn.campusbike.campus.domain.ScenarioCatalog;
import cn.campusbike.campus.persistence.StationEntity;
import cn.campusbike.campus.persistence.StationMapper;
import cn.campusbike.campus.persistence.StationPolicyEntity;
import cn.campusbike.campus.persistence.StationPolicyMapper;
import cn.campusbike.http.OperationLogEntity;
import cn.campusbike.http.OperationLogMapper;
import cn.campusbike.inventory.persistence.DispatchTruckEntity;
import cn.campusbike.inventory.persistence.DispatchTruckMapper;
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
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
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
class CampusEventAndTruckEndpointIT {
  private static final LocalDateTime SIM_AT = LocalDateTime.of(2026, 12, 19, 8, 0);
  private static final String TAG = Long.toString(System.nanoTime(), 36);

  @LocalServerPort private int port;

  @Value("${CAMPUS_TEST_ADMIN_PASSWORD}")
  private String password;

  @Autowired private ObjectMapper json;
  @Autowired private JdbcTemplate jdbc;
  @Autowired private ScenarioCatalog catalog;
  @Autowired private StationMapper stationMapper;
  @Autowired private StationPolicyMapper policyMapper;
  @Autowired private SimulationRunMapper simulationRunMapper;
  @Autowired private DispatchTruckMapper truckMapper;
  @Autowired private OperationLogMapper operationLogMapper;

  private final CookieManager cookies = new CookieManager();
  private final HttpClient http = HttpClient.newBuilder().cookieHandler(cookies).build();
  private final OpenApiInteractionValidator contract =
      OpenApiInteractionValidator.createForSpecificationUrl(
              Path.of("../../docs/openapi.yaml").toUri().toString())
          .build();
  private final List<Long> createdEvents = new ArrayList<>();
  private final List<Long> createdRuns = new ArrayList<>();

  private String csrf;
  private long stationA;
  private long stationB;
  private long runId;
  private Long previousActiveRunId;
  private String nodeCode;
  private long eventId;
  private String eventName;
  private long firstTruckId;
  private long secondTruckId;
  private String firstTruckCode;
  private String secondTruckCode;
  private long thirdTruckId;
  private long fourthTruckId;

  @BeforeAll
  void setUp() throws Exception {
    stationA = createStation("EA", "东苑A站", 40, 20);
    stationB = createStation("EB", "东苑B站", 60, 30);

    SimulationRunEntity previous = simulationRunMapper.findActive();
    if (previous != null) {
      previousActiveRunId = previous.id();
      jdbc.update("UPDATE simulation_run SET active_slot = NULL WHERE id = ?", previous.id());
    }
    runId = createRun(1);
    createdRuns.add(runId);

    nodeCode = catalog.junctions().getFirst().code();

    var csrfResponse = send("GET", "/api/v1/auth/csrf", null, Map.of());
    String preLoginToken = json.readTree(csrfResponse.body()).path("data").path("token").asText();
    String credentials = json.writeValueAsString(Map.of("username", "admin", "password", password));
    var loginResponse =
        send("POST", "/api/v1/auth/login", credentials, Map.of("X-CSRF-TOKEN", preLoginToken));
    assertThat(loginResponse.statusCode()).isEqualTo(200);
    assertThat(json.readTree(loginResponse.body()).path("code").intValue()).isZero();
    var csrfAfter = send("GET", "/api/v1/auth/csrf", null, Map.of());
    csrf = json.readTree(csrfAfter.body()).path("data").path("token").asText();
    assertThat(csrf).isNotBlank();
  }

  @AfterAll
  void cleanUp() {
    for (Long id : createdEvents) {
      jdbc.update("DELETE FROM event_target WHERE event_id = ?", id);
      jdbc.update("DELETE FROM campus_event WHERE id = ?", id);
    }
    for (Long run : createdRuns) {
      jdbc.update("DELETE FROM operation_log WHERE run_id = ?", run);
      jdbc.update("DELETE FROM dispatch_truck WHERE run_id = ?", run);
    }
    for (Long run : createdRuns) {
      jdbc.update("DELETE FROM simulation_run WHERE id = ?", run);
    }
    if (previousActiveRunId != null) {
      jdbc.update("UPDATE simulation_run SET active_slot = 1 WHERE id = ?", previousActiveRunId);
    }
  }

  @Test
  @Order(1)
  void eventsSupportCrudPaginationIdempotencyAndVersionChecks() throws Exception {
    eventName = "早课事件" + TAG;
    String createBody =
        """
        {"name":"%s","kind":"CLASS_START","localTime":"08:00:00",
         "weekdays":[1,2,3,4,5],"enabled":true,
         "targets":[{"stationId":"%d","targetMode":"ABSOLUTE","targetValue":24,
           "direction":"SUPPLY","rationale":"早课集中取车"}]}
        """
            .formatted(eventName, stationA);
    String idempotencyKey = UUID.randomUUID().toString();

    JsonNode created =
        call(
            "POST",
            "/api/v1/events",
            createBody,
            Map.of("Idempotency-Key", idempotencyKey),
            201,
            0);
    JsonNode event = created.path("data");
    eventId = Long.parseLong(event.path("id").asText());
    createdEvents.add(eventId);
    assertThat(event.path("name").asText()).isEqualTo(eventName);
    assertThat(event.path("kind").asText()).isEqualTo("CLASS_START");
    assertThat(event.path("localTime").asText()).isEqualTo("08:00:00");
    assertThat(event.path("weekdays").toString()).isEqualTo("[1,2,3,4,5]");
    assertThat(event.path("enabled").asBoolean()).isTrue();
    assertThat(event.path("version").asLong()).isZero();
    assertThat(event.path("targets")).hasSize(1);
    assertThat(event.path("targets").get(0).path("stationId").asText())
        .isEqualTo(Long.toString(stationA));

    JsonNode replay =
        call(
            "POST",
            "/api/v1/events",
            createBody,
            Map.of("Idempotency-Key", idempotencyKey),
            201,
            0);
    assertThat(replay.path("data").path("id").asText()).isEqualTo(Long.toString(eventId));
    assertThat(
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM campus_event WHERE name = ?", Long.class, eventName))
        .isEqualTo(1L);

    String otherBody = createBody.replace(eventName, "改名事件" + TAG);
    call("POST", "/api/v1/events", otherBody, Map.of("Idempotency-Key", idempotencyKey), 409, 2002);
    call("POST", "/api/v1/events", createBody, Map.of(), 400, 1001);

    JsonNode detail = call("GET", "/api/v1/events/" + eventId, null, Map.of(), 200, 0);
    assertThat(detail.path("data").path("targets")).hasSize(1);

    JsonNode page =
        call(
            "GET",
            "/api/v1/events?kind=CLASS_START&enabled=true&stationId="
                + stationA
                + "&page=1&size=20&sort=localTime,desc",
            null,
            Map.of(),
            200,
            0);
    assertThat(page.path("data").path("total").asLong()).isGreaterThanOrEqualTo(1L);
    assertThat(page.path("data").path("items").findValuesAsText("id"))
        .contains(Long.toString(eventId));

    JsonNode renamed =
        call(
            "PATCH",
            "/api/v1/events/" + eventId,
            "{\"name\":\"课间修改\"}",
            Map.of("If-Match", "\"0\""),
            200,
            0);
    assertThat(renamed.path("data").path("name").asText()).isEqualTo("课间修改");
    assertThat(renamed.path("data").path("version").asLong()).isEqualTo(1L);

    call(
        "PATCH",
        "/api/v1/events/" + eventId,
        "{\"name\":\"过期版本\"}",
        Map.of("If-Match", "\"0\""),
        409,
        2001);
    call("PATCH", "/api/v1/events/" + eventId, "{\"name\":\"缺少版本\"}", Map.of(), 400, 1001);
    call(
        "PATCH",
        "/api/v1/events/" + eventId,
        "{\"name\":\"未知字段\",\"bogus\":1}",
        Map.of("If-Match", "\"1\""),
        400,
        1001);

    String replaceTargets =
        """
        {"targets":[
          {"stationId":"%d","targetMode":"ABSOLUTE","targetValue":10,
           "direction":"SUPPLY","rationale":"下调目标"},
          {"stationId":"%d","targetMode":"DELTA","targetValue":5,
           "direction":"DEMAND","rationale":"上调目标"}]}
        """
            .formatted(stationA, stationB);
    JsonNode replaced =
        call(
            "PATCH",
            "/api/v1/events/" + eventId,
            replaceTargets,
            Map.of("If-Match", "\"1\""),
            200,
            0);
    assertThat(replaced.path("data").path("targets")).hasSize(2);
    assertThat(replaced.path("data").path("version").asLong()).isEqualTo(2L);

    String overCapacity =
        """
        {"targets":[{"stationId":"%d","targetMode":"ABSOLUTE","targetValue":41,
          "direction":"SUPPLY","rationale":"超过容量"}]}
        """
            .formatted(stationA);
    call(
        "PATCH", "/api/v1/events/" + eventId, overCapacity, Map.of("If-Match", "\"2\""), 400, 1001);
    JsonNode unchanged = call("GET", "/api/v1/events/" + eventId, null, Map.of(), 200, 0);
    assertThat(unchanged.path("data").path("targets")).hasSize(2);
    assertThat(unchanged.path("data").path("version").asLong()).isEqualTo(2L);

    JsonNode disabled =
        call(
            "PATCH",
            "/api/v1/events/" + eventId,
            "{\"enabled\":false}",
            Map.of("If-Match", "\"2\""),
            200,
            0);
    assertThat(disabled.path("data").path("enabled").asBoolean()).isFalse();
    assertThat(disabled.path("data").path("version").asLong()).isEqualTo(3L);

    call("GET", "/api/v1/events/999999999", null, Map.of(), 404, 1004);
    call("GET", "/api/v1/events/abc", null, Map.of(), 400, 1001);
    call("GET", "/api/v1/events?kind=UNKNOWN", null, Map.of(), 400, 1001);
    call("GET", "/api/v1/events?stationId=abc", null, Map.of(), 400, 1001);
    call("GET", "/api/v1/events?sort=name,asc", null, Map.of(), 400, 1001);
  }

  @Test
  @Order(2)
  void eventsEnforceSameSlotConflictAndCapacityRules() throws Exception {
    String base =
        """
        {"name":"%s","kind":"CLASS_END","localTime":"09:00:00",
         "weekdays":%s,"enabled":%s,
         "targets":[{"stationId":"%d","targetMode":"%s","targetValue":%d,
           "direction":"SUPPLY","rationale":"作息调整"}]}
        """;
    String base250 =
        """
        {"name":"%s","kind":"CLASS_END","localTime":"09:00:00",
         "weekdays":%s,"enabled":%s,
         "targets":[{"stationId":"%d","targetMode":"%s","targetValue":%d,
           "direction":"SUPPLY","rationale":"作息调整"},
          {"stationId":"%d","targetMode":"ABSOLUTE","targetValue":5,
           "direction":"DEMAND","rationale":"重复站点"}]}
        """;

    JsonNode first =
        call(
            "POST",
            "/api/v1/events",
            base.formatted("上午下课" + TAG, "[1]", "true", stationA, "ABSOLUTE", 20),
            Map.of("Idempotency-Key", UUID.randomUUID().toString()),
            201,
            0);
    long conflictSource = Long.parseLong(first.path("data").path("id").asText());
    createdEvents.add(conflictSource);

    String conflicting = base.formatted("冲突事件" + TAG, "[1,2]", "true", stationA, "ABSOLUTE", 20);
    call(
        "POST",
        "/api/v1/events",
        conflicting,
        Map.of("Idempotency-Key", UUID.randomUUID().toString()),
        409,
        2004);

    JsonNode nonOverlapping =
        call(
            "POST",
            "/api/v1/events",
            base.formatted("错开星期" + TAG, "[2]", "true", stationA, "ABSOLUTE", 20),
            Map.of("Idempotency-Key", UUID.randomUUID().toString()),
            201,
            0);
    long nonOverlapId = Long.parseLong(nonOverlapping.path("data").path("id").asText());
    createdEvents.add(nonOverlapId);

    JsonNode otherStation =
        call(
            "POST",
            "/api/v1/events",
            base.formatted("异站同日" + TAG, "[1]", "true", stationB, "ABSOLUTE", 20),
            Map.of("Idempotency-Key", UUID.randomUUID().toString()),
            201,
            0);
    createdEvents.add(Long.parseLong(otherStation.path("data").path("id").asText()));

    JsonNode disabledConflict =
        call(
            "POST",
            "/api/v1/events",
            base.formatted("停用冲突" + TAG, "[1]", "false", stationA, "ABSOLUTE", 20),
            Map.of("Idempotency-Key", UUID.randomUUID().toString()),
            201,
            0);
    createdEvents.add(Long.parseLong(disabledConflict.path("data").path("id").asText()));

    call(
        "POST",
        "/api/v1/events",
        base.formatted("超容绝对" + TAG, "[3]", "true", stationA, "ABSOLUTE", 41),
        Map.of("Idempotency-Key", UUID.randomUUID().toString()),
        400,
        1001);
    call(
        "POST",
        "/api/v1/events",
        base.formatted("超容相对" + TAG, "[3]", "true", stationA, "DELTA", 21),
        Map.of("Idempotency-Key", UUID.randomUUID().toString()),
        400,
        1001);
    call(
        "POST",
        "/api/v1/events",
        base.formatted("负值绝对" + TAG, "[3]", "true", stationA, "ABSOLUTE", -1),
        Map.of("Idempotency-Key", UUID.randomUUID().toString()),
        400,
        1001);
    call(
        "POST",
        "/api/v1/events",
        base.formatted("负值相对" + TAG, "[3]", "true", stationA, "DELTA", -21),
        Map.of("Idempotency-Key", UUID.randomUUID().toString()),
        400,
        1001);
    call(
        "POST",
        "/api/v1/events",
        base250.formatted("重复站点" + TAG, "[3]", "true", stationA, "ABSOLUTE", 10, stationA),
        Map.of("Idempotency-Key", UUID.randomUUID().toString()),
        400,
        1001);
    call(
        "POST",
        "/api/v1/events",
        base.formatted("重复星期" + TAG, "[1,1]", "true", stationA, "ABSOLUTE", 20),
        Map.of("Idempotency-Key", UUID.randomUUID().toString()),
        400,
        1001);
    call(
        "POST",
        "/api/v1/events",
        base.formatted("非法时间" + TAG, "[3]", "true", stationA, "ABSOLUTE", 20)
            .replace("09:00:00", "9:00:00"),
        Map.of("Idempotency-Key", UUID.randomUUID().toString()),
        400,
        1001);
    call(
        "POST",
        "/api/v1/events",
        base.formatted("未知字段" + TAG, "[3]", "true", stationA, "ABSOLUTE", 20)
            .replaceFirst("\\{", "{\"extra\":true,"),
        Map.of("Idempotency-Key", UUID.randomUUID().toString()),
        400,
        1001);

    call(
        "PATCH",
        "/api/v1/events/" + nonOverlapId,
        "{\"weekdays\":[1]}",
        Map.of("If-Match", "\"0\""),
        409,
        2004);
    call(
        "PATCH",
        "/api/v1/events/" + nonOverlapId,
        "{\"targets\":[{\"stationId\":\""
            + stationA
            + "\",\"targetMode\":\"ABSOLUTE\",\"targetValue\":41,"
            + "\"direction\":\"SUPPLY\",\"rationale\":\"超过容量\"}]}",
        Map.of("If-Match", "\"0\""),
        400,
        1001);
    JsonNode disabled =
        call(
            "PATCH",
            "/api/v1/events/" + nonOverlapId,
            "{\"enabled\":false}",
            Map.of("If-Match", "\"0\""),
            200,
            0);
    assertThat(disabled.path("data").path("version").asLong()).isEqualTo(1L);
    call(
        "PATCH",
        "/api/v1/events/" + nonOverlapId,
        "{\"weekdays\":[1]}",
        Map.of("If-Match", "\"1\""),
        200,
        0);
  }

  @Test
  @Order(3)
  void trucksSupportCreateListAndCapacityRules() throws Exception {
    firstTruckCode = "T" + TAG + "1";
    String createBody =
        """
        {"code":"%s","nodeCode":"%s","area":"WEST","capacity":20}
        """
            .formatted(firstTruckCode, nodeCode);
    String idempotencyKey = UUID.randomUUID().toString();
    JsonNode created =
        call(
            "POST",
            "/api/v1/trucks",
            createBody,
            Map.of("Idempotency-Key", idempotencyKey),
            201,
            0);
    JsonNode truck = created.path("data");
    firstTruckId = Long.parseLong(truck.path("id").asText());
    assertThat(truck.path("roundId").asText()).isEqualTo(Long.toString(runId));
    assertThat(truck.path("code").asText()).isEqualTo(firstTruckCode);
    assertThat(truck.path("area").asText()).isEqualTo("WEST");
    assertThat(truck.path("capacity").asInt()).isEqualTo(20);
    assertThat(truck.path("enabled").asBoolean()).isTrue();
    assertThat(truck.path("state").asText()).isEqualTo("IDLE");
    assertThat(truck.path("nodeCode").asText()).isEqualTo(nodeCode);
    assertThat(truck.path("cargo").asInt()).isZero();
    assertThat(truck.path("availableAt").asText()).endsWith("Z");
    assertThat(truck.path("version").asLong()).isZero();

    JsonNode replay =
        call(
            "POST",
            "/api/v1/trucks",
            createBody,
            Map.of("Idempotency-Key", idempotencyKey),
            201,
            0);
    assertThat(replay.path("data").path("id").asText()).isEqualTo(Long.toString(firstTruckId));
    assertThat(
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM dispatch_truck WHERE run_id = ? AND code = ?",
                Long.class,
                runId,
                firstTruckCode))
        .isEqualTo(1L);

    String otherBody = createBody.replace("\"capacity\":20", "\"capacity\":18");
    call("POST", "/api/v1/trucks", otherBody, Map.of("Idempotency-Key", idempotencyKey), 409, 2002);
    call(
        "POST",
        "/api/v1/trucks",
        createBody,
        Map.of("Idempotency-Key", UUID.randomUUID().toString()),
        409,
        2004);

    secondTruckCode = "T" + TAG + "2";
    String secondBody =
        """
        {"code":"%s","nodeCode":"%s"}
        """
            .formatted(secondTruckCode, nodeCode);
    JsonNode second =
        call(
            "POST",
            "/api/v1/trucks",
            secondBody,
            Map.of("Idempotency-Key", UUID.randomUUID().toString()),
            201,
            0);
    secondTruckId = Long.parseLong(second.path("data").path("id").asText());
    assertThat(second.path("data").path("capacity").asInt()).isEqualTo(20);
    assertThat(second.path("data").path("area").isNull()).isTrue();

    call(
        "POST",
        "/api/v1/trucks",
        """
        {"code":"C%s","nodeCode":"%s","capacity":31}
        """
            .formatted(TAG, nodeCode),
        Map.of("Idempotency-Key", UUID.randomUUID().toString()),
        400,
        1001);
    call(
        "POST",
        "/api/v1/trucks",
        """
        {"code":"Z%s","nodeCode":"%s","capacity":0}
        """
            .formatted(TAG, nodeCode),
        Map.of("Idempotency-Key", UUID.randomUUID().toString()),
        400,
        1001);
    call(
        "POST",
        "/api/v1/trucks",
        """
        {"code":"N%s","nodeCode":"UNKNOWN_NODE","capacity":20}
        """
            .formatted(TAG),
        Map.of("Idempotency-Key", UUID.randomUUID().toString()),
        400,
        1001);
    call(
        "POST",
        "/api/v1/trucks",
        """
        {"code":"U%s","nodeCode":"%s","capacity":20,"bogus":true}
        """
            .formatted(TAG, nodeCode),
        Map.of("Idempotency-Key", UUID.randomUUID().toString()),
        400,
        1001);
    call("POST", "/api/v1/trucks", createBody, Map.of(), 400, 1001);

    JsonNode page =
        call(
            "GET",
            "/api/v1/trucks?roundId="
                + runId
                + "&area=WEST&enabled=true&state=IDLE&sort=code,asc&page=1&size=20",
            null,
            Map.of(),
            200,
            0);
    assertThat(page.path("data").path("total").asLong()).isGreaterThanOrEqualTo(1L);
    assertThat(page.path("data").path("items").findValuesAsText("id"))
        .contains(Long.toString(firstTruckId));

    JsonNode defaultRound = call("GET", "/api/v1/trucks", null, Map.of(), 200, 0);
    assertThat(defaultRound.path("data").path("items").findValuesAsText("id"))
        .contains(Long.toString(firstTruckId));

    call("GET", "/api/v1/trucks?state=BAD", null, Map.of(), 400, 1001);
    call("GET", "/api/v1/trucks?sort=nodeCode,asc", null, Map.of(), 400, 1001);
    JsonNode missingRound = call("GET", "/api/v1/trucks?roundId=999999999", null, Map.of(), 200, 0);
    assertThat(missingRound.path("data").path("items")).isEmpty();
  }

  @Test
  @Order(4)
  void trucksAllowConfigChangesOnlyForIdleEmptyAndKeepOneEnabled() throws Exception {
    JsonNode updated =
        call(
            "PATCH",
            "/api/v1/trucks/" + firstTruckId,
            "{\"capacity\":18,\"area\":null,\"enabled\":true}",
            Map.of("If-Match", "\"0\""),
            200,
            0);
    assertThat(updated.path("data").path("capacity").asInt()).isEqualTo(18);
    assertThat(updated.path("data").path("area").isNull()).isTrue();
    assertThat(updated.path("data").path("enabled").asBoolean()).isTrue();
    assertThat(updated.path("data").path("version").asLong()).isEqualTo(1L);

    call(
        "PATCH",
        "/api/v1/trucks/" + firstTruckId,
        "{\"capacity\":19}",
        Map.of("If-Match", "\"0\""),
        409,
        2001);
    call(
        "PATCH",
        "/api/v1/trucks/" + firstTruckId,
        "{\"capacity\":31}",
        Map.of("If-Match", "\"1\""),
        400,
        1001);
    call(
        "PATCH",
        "/api/v1/trucks/" + firstTruckId,
        "{\"capacity\":19,\"bogus\":1}",
        Map.of("If-Match", "\"1\""),
        400,
        1001);
    call("PATCH", "/api/v1/trucks/" + firstTruckId, "{}", Map.of("If-Match", "\"1\""), 400, 1001);
    call(
        "PATCH",
        "/api/v1/trucks/" + firstTruckId,
        "{\"capacity\":\"20\"}",
        Map.of("If-Match", "\"1\""),
        400,
        1001);
    call("PATCH", "/api/v1/trucks/" + firstTruckId, "{\"capacity\":19}", Map.of(), 400, 1001);
    call(
        "PATCH",
        "/api/v1/trucks/999999999",
        "{\"capacity\":19}",
        Map.of("If-Match", "\"0\""),
        404,
        1004);

    JsonNode third =
        call(
            "POST",
            "/api/v1/trucks",
            """
            {"code":"T%s3","nodeCode":"%s"}
            """
                .formatted(TAG, nodeCode),
            Map.of("Idempotency-Key", UUID.randomUUID().toString()),
            201,
            0);
    thirdTruckId = Long.parseLong(third.path("data").path("id").asText());
    jdbc.update("UPDATE dispatch_truck SET state = 'TO_PICKUP' WHERE id = ?", thirdTruckId);
    call(
        "PATCH",
        "/api/v1/trucks/" + thirdTruckId,
        "{\"capacity\":19}",
        Map.of("If-Match", "\"0\""),
        409,
        2003);
    jdbc.update("UPDATE dispatch_truck SET state = 'IDLE' WHERE id = ?", thirdTruckId);

    JsonNode fourth =
        call(
            "POST",
            "/api/v1/trucks",
            """
            {"code":"T%s4","nodeCode":"%s"}
            """
                .formatted(TAG, nodeCode),
            Map.of("Idempotency-Key", UUID.randomUUID().toString()),
            201,
            0);
    fourthTruckId = Long.parseLong(fourth.path("data").path("id").asText());
    jdbc.update("UPDATE dispatch_truck SET cargo = 1 WHERE id = ?", fourthTruckId);
    call(
        "PATCH",
        "/api/v1/trucks/" + fourthTruckId,
        "{\"enabled\":false}",
        Map.of("If-Match", "\"0\""),
        409,
        2003);
    jdbc.update("UPDATE dispatch_truck SET cargo = 0 WHERE id = ?", fourthTruckId);

    call(
        "PATCH",
        "/api/v1/trucks/" + secondTruckId,
        "{\"enabled\":false}",
        Map.of("If-Match", "\"0\""),
        200,
        0);
    call(
        "PATCH",
        "/api/v1/trucks/" + thirdTruckId,
        "{\"enabled\":false}",
        Map.of("If-Match", "\"0\""),
        200,
        0);
    call(
        "PATCH",
        "/api/v1/trucks/" + fourthTruckId,
        "{\"enabled\":false}",
        Map.of("If-Match", "\"0\""),
        200,
        0);
    call(
        "PATCH",
        "/api/v1/trucks/" + firstTruckId,
        "{\"enabled\":false}",
        Map.of("If-Match", "\"1\""),
        409,
        2003);
    assertThat(
            jdbc.queryForObject(
                "SELECT enabled FROM dispatch_truck WHERE id = ?", Integer.class, firstTruckId))
        .isEqualTo(1);

    long archivedRunId = createRun(null);
    createdRuns.add(archivedRunId);
    long archivedTruckId =
        truckMapper.insert(
            new DispatchTruckEntity(
                0L,
                archivedRunId,
                "T" + TAG + "9",
                null,
                20,
                true,
                "IDLE",
                nodeCode,
                0,
                SIM_AT,
                null,
                null,
                0L));
    call(
        "PATCH",
        "/api/v1/trucks/" + archivedTruckId,
        "{\"capacity\":19}",
        Map.of("If-Match", "\"0\""),
        409,
        2003);
  }

  @Test
  @Order(5)
  void enforcesNullTargetNonAsciiAreaAuditTrailAndConcurrencySafety() throws Exception {
    // 1. targets 含 null 元素应返回 400/1001，而非 500
    call(
        "POST",
        "/api/v1/events",
        """
        {"name":"空目标%s","kind":"CLASS_START","localTime":"10:00:00",
         "weekdays":[1],"enabled":true,"targets":[null]}
        """
            .formatted(TAG),
        Map.of("Idempotency-Key", UUID.randomUUID().toString()),
        400,
        1001);

    // 2. 车辆 area 含非 ASCII 字符应返回 400/1001
    call(
        "POST",
        "/api/v1/trucks",
        """
        {"code":"A%s","nodeCode":"%s","area":"西苑","capacity":20}
        """
            .formatted(TAG, nodeCode),
        Map.of("Idempotency-Key", UUID.randomUUID().toString()),
        400,
        1001);
    call(
        "PATCH",
        "/api/v1/trucks/" + firstTruckId,
        "{\"area\":\"西苑\"}",
        Map.of("If-Match", "\"1\""),
        400,
        1001);

    // 3. POST/PATCH 配置审计可通过 HTTP requestId 追溯且带 adminId
    JsonNode auditedEvent =
        call(
            "POST",
            "/api/v1/events",
            """
            {"name":"审计事件%s","kind":"MEAL","localTime":"12:00:00",
             "weekdays":[6],"enabled":true,
             "targets":[{"stationId":"%d","targetMode":"ABSOLUTE","targetValue":15,
               "direction":"SUPPLY","rationale":"午饭备车"}]}
            """
                .formatted(TAG, stationA),
            Map.of("Idempotency-Key", UUID.randomUUID().toString()),
            201,
            0);
    long auditedEventId = Long.parseLong(auditedEvent.path("data").path("id").asText());
    createdEvents.add(auditedEventId);
    String createEventReqId = auditedEvent.path("requestId").asText();
    List<OperationLogEntity> createEventLogs =
        operationLogMapper.findAllByRequestId(createEventReqId);
    assertThat(createEventLogs)
        .extracting(OperationLogEntity::action)
        .contains("IDEMPOTENCY_CLAIM", "EVENT_CREATE");
    assertThat(createEventLogs).allSatisfy(entry -> assertThat(entry.adminId()).isNotNull());

    JsonNode updatedEvent =
        call(
            "PATCH",
            "/api/v1/events/" + auditedEventId,
            "{\"name\":\"审计事件已改\"}",
            Map.of("If-Match", "\"0\""),
            200,
            0);
    String updateEventReqId = updatedEvent.path("requestId").asText();
    assertThat(operationLogMapper.findLatestByRequestId(updateEventReqId))
        .satisfies(
            entry -> {
              assertThat(entry.action()).isEqualTo("EVENT_UPDATE");
              assertThat(entry.adminId()).isNotNull();
            });

    JsonNode patchedTruck =
        call(
            "PATCH",
            "/api/v1/trucks/" + firstTruckId,
            "{\"capacity\":17}",
            Map.of("If-Match", "\"1\""),
            200,
            0);
    assertThat(operationLogMapper.findLatestByRequestId(patchedTruck.path("requestId").asText()))
        .satisfies(
            entry -> {
              assertThat(entry.action()).isEqualTo("TRUCK_UPDATE");
              assertThat(entry.adminId()).isNotNull();
              assertThat(entry.runId()).isEqualTo(runId);
            });

    // 4. 并发同幂等键创建事件：两侧均返回 201 且为同一编号，不得出现 404/1004
    String sameKey = UUID.randomUUID().toString();
    String sameKeyBody =
        """
        {"name":"并发同键%s","kind":"MEAL","localTime":"13:00:00",
         "weekdays":[6],"enabled":true,
         "targets":[{"stationId":"%d","targetMode":"ABSOLUTE","targetValue":15,
           "direction":"SUPPLY","rationale":"同键并发测试"}]}
        """
            .formatted(TAG, stationA);
    List<HttpResponse<String>> sameKeyResponses =
        runConcurrently(
            () -> send("POST", "/api/v1/events", sameKeyBody, Map.of("Idempotency-Key", sameKey)),
            () -> send("POST", "/api/v1/events", sameKeyBody, Map.of("Idempotency-Key", sameKey)));
    assertThat(sameKeyResponses)
        .extracting(HttpResponse::statusCode)
        .containsExactlyInAnyOrder(201, 201);
    String firstSameId =
        json.readTree(sameKeyResponses.get(0).body()).path("data").path("id").asText();
    String secondSameId =
        json.readTree(sameKeyResponses.get(1).body()).path("data").path("id").asText();
    assertThat(firstSameId).isEqualTo(secondSameId);
    createdEvents.add(Long.parseLong(firstSameId));

    // 5. 并发创建同站同星期同截止冲突事件：仅一个成功，另一个返回 409/2004
    String conflictBodyA =
        """
        {"name":"并发冲突A%s","kind":"LIBRARY_OPEN","localTime":"14:00:00",
         "weekdays":[7],"enabled":true,
         "targets":[{"stationId":"%d","targetMode":"ABSOLUTE","targetValue":12,
           "direction":"DEMAND","rationale":"并发冲突甲"}]}
        """
            .formatted(TAG, stationA);
    String conflictBodyB =
        """
        {"name":"并发冲突B%s","kind":"LIBRARY_OPEN","localTime":"14:00:00",
         "weekdays":[7],"enabled":true,
         "targets":[{"stationId":"%d","targetMode":"ABSOLUTE","targetValue":14,
           "direction":"DEMAND","rationale":"并发冲突乙"}]}
        """
            .formatted(TAG, stationA);
    List<HttpResponse<String>> conflictResponses =
        runConcurrently(
            () ->
                send(
                    "POST",
                    "/api/v1/events",
                    conflictBodyA,
                    Map.of("Idempotency-Key", UUID.randomUUID().toString())),
            () ->
                send(
                    "POST",
                    "/api/v1/events",
                    conflictBodyB,
                    Map.of("Idempotency-Key", UUID.randomUUID().toString())));
    assertThat(conflictResponses)
        .extracting(HttpResponse::statusCode)
        .containsExactlyInAnyOrder(201, 409);
    for (HttpResponse<String> response : conflictResponses) {
      JsonNode body = json.readTree(response.body());
      if (response.statusCode() == 201) {
        createdEvents.add(Long.parseLong(body.path("data").path("id").asText()));
      } else {
        assertThat(body.path("code").intValue()).isEqualTo(2004);
      }
    }

    // 6. 并发停用最后两辆已启用调度车：仅一辆停用成功，另一辆返回 409/2003，轮次仍剩 1 辆启用车
    JsonNode reenabledSecond =
        call(
            "PATCH",
            "/api/v1/trucks/" + secondTruckId,
            "{\"enabled\":true}",
            Map.of("If-Match", "\"1\""),
            200,
            0);
    long secondVersion = reenabledSecond.path("data").path("version").asLong();
    long firstVersion = patchedTruck.path("data").path("version").asLong();
    List<HttpResponse<String>> disableResponses =
        runConcurrently(
            () ->
                send(
                    "PATCH",
                    "/api/v1/trucks/" + firstTruckId,
                    "{\"enabled\":false}",
                    Map.of("If-Match", "\"" + firstVersion + "\"")),
            () ->
                send(
                    "PATCH",
                    "/api/v1/trucks/" + secondTruckId,
                    "{\"enabled\":false}",
                    Map.of("If-Match", "\"" + secondVersion + "\"")));
    assertThat(disableResponses)
        .extracting(HttpResponse::statusCode)
        .containsExactlyInAnyOrder(200, 409);
    for (HttpResponse<String> response : disableResponses) {
      if (response.statusCode() == 409) {
        assertThat(json.readTree(response.body()).path("code").intValue()).isEqualTo(2003);
      }
    }
    assertThat(truckMapper.countEnabledByRunId(runId)).isEqualTo(1L);
  }

  private List<HttpResponse<String>> runConcurrently(
      java.util.concurrent.Callable<HttpResponse<String>> first,
      java.util.concurrent.Callable<HttpResponse<String>> second)
      throws Exception {
    CountDownLatch ready = new CountDownLatch(2);
    CountDownLatch start = new CountDownLatch(1);
    ExecutorService pool = Executors.newFixedThreadPool(2);
    try {
      Future<HttpResponse<String>> left =
          pool.submit(
              () -> {
                ready.countDown();
                start.await();
                return first.call();
              });
      Future<HttpResponse<String>> right =
          pool.submit(
              () -> {
                ready.countDown();
                start.await();
                return second.call();
              });
      assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
      start.countDown();
      return List.of(left.get(30, TimeUnit.SECONDS), right.get(30, TimeUnit.SECONDS));
    } finally {
      pool.shutdownNow();
    }
  }

  private long createStation(String prefix, String name, int capacity, int baseTarget) {
    long id =
        stationMapper.insert(
            new StationEntity(
                0L,
                prefix + TAG,
                name + TAG,
                "WEST",
                "N" + prefix + TAG,
                capacity,
                null,
                null,
                0L));
    policyMapper.insert(
        new StationPolicyEntity(0L, id, baseTarget, 10, 20, 40, 10, null, null, 0L));
    return id;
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
    if (pathOnly.startsWith("/api/v1/events") || pathOnly.startsWith("/api/v1/trucks")) {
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
