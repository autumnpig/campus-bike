package cn.campusbike.acceptance;

import static org.assertj.core.api.Assertions.assertThat;

import cn.campusbike.campus.domain.ScenarioCatalog;
import cn.campusbike.campus.persistence.StationEntity;
import cn.campusbike.campus.persistence.StationMapper;
import cn.campusbike.dispatch.application.BatchExecutionService;
import cn.campusbike.simulation.application.ScenarioBootstrapService;
import cn.campusbike.simulation.persistence.SimulationRunEntity;
import cn.campusbike.simulation.persistence.SimulationRunMapper;
import com.atlassian.oai.validator.OpenApiInteractionValidator;
import com.atlassian.oai.validator.model.Request;
import com.atlassian.oai.validator.model.SimpleRequest;
import com.atlassian.oai.validator.model.SimpleResponse;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.CookieManager;
import java.net.URI;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Time;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import javax.sql.DataSource;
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
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 后端全量端到端验收集成测试。
 *
 * <p>通过真实 HTTP（管理员同源 Session + CSRF）、真实 MySQL 8 与原始 {@code docs/openapi.yaml} 的 {@link
 * OpenApiInteractionValidator}（零白名单、零放宽）串联 AUTH、SCH/RT/EXE/RPT/UI 主链路、模式切换、撤销/补偿、
 * 幂等与异常回归以及场景重建与归档只读。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("integration")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class FullAcceptanceIT {
  private static final String SCENARIO_VERSION = ScenarioCatalog.STANDARD_SCENARIO_VERSION;
  private static final String TAG = "t34-accept-" + UUID.randomUUID().toString().substring(0, 8);

  @LocalServerPort private int port;

  @Value("${CAMPUS_TEST_ADMIN_PASSWORD}")
  private String password;

  @Autowired private ObjectMapper json;
  @Autowired private JdbcTemplate jdbc;
  @Autowired private DataSource dataSource;
  @Autowired private PlatformTransactionManager txManager;
  @Autowired private ScenarioCatalog catalog;
  @Autowired private ScenarioBootstrapService bootstrap;
  @Autowired private BatchExecutionService batchExecution;
  @Autowired private SimulationRunMapper runs;
  @Autowired private StationMapper stations;

  private final CookieManager cookies = new CookieManager();
  private final HttpClient http = HttpClient.newBuilder().cookieHandler(cookies).build();
  private final HttpClient anonymous = HttpClient.newHttpClient();
  private final OpenApiInteractionValidator contract =
      OpenApiInteractionValidator.createFor("../../docs/openapi.yaml").build();
  private final List<Long> createdRuns = new ArrayList<>();
  private final Set<String> validatedOperations = new HashSet<>();
  private final Map<Long, String> stationCodeById = new HashMap<>();
  private String csrf;
  private Set<Long> preExistingRunIds;
  private Long previousActiveRunId;
  private Timestamp previousActiveRunUpdatedAt;
  private Long maxOperationLogIdBefore;
  private boolean seededCampus;
  private CampusSnapshot campusSnapshot;
  private long adminId;
  private long currentRoundId;

  @BeforeAll
  void setUp() throws Exception {
    assertThat(jdbc.queryForObject("SELECT VERSION()", String.class)).startsWith("8.");
    preExistingRunIds = Set.copyOf(jdbc.queryForList("SELECT id FROM simulation_run", Long.class));
    maxOperationLogIdBefore =
        jdbc.queryForObject("SELECT COALESCE(MAX(id), 0) FROM operation_log", Long.class);
    adminId =
        jdbc.queryForObject(
            "SELECT id FROM admin_account WHERE username = 'admin' LIMIT 1", Long.class);
    SimulationRunEntity active = runs.findActive();
    if (active != null) {
      Timestamp activeUpdatedAt =
          jdbc.queryForObject(
              "SELECT updated_at FROM simulation_run WHERE id = ?", Timestamp.class, active.id());
      jdbc.update("UPDATE simulation_run SET active_slot = NULL WHERE id = ?", active.id());
      previousActiveRunUpdatedAt = activeUpdatedAt;
      previousActiveRunId = active.id();
    }
    if (stations.findByCode("S01") == null) {
      seededCampus = true;
      long seeded = bootstrap.bootstrapIfEmpty();
      createdRuns.add(seeded);
      jdbc.update("UPDATE simulation_run SET active_slot = NULL WHERE id = ?", seeded);
    } else {
      seededCampus = false;
      campusSnapshot = captureCampusSnapshot();
    }
    long initial =
        bootstrap.initializeStandardRound(
            bootstrap.prepareStandardRound(Instant.parse("2026-12-20T23:29:00Z")));
    createdRuns.add(initial);
    currentRoundId = initial;
    for (ScenarioCatalog.Station spec : catalog.stations()) {
      StationEntity entity = stations.findByCode(spec.code());
      assertThat(entity).as("标准站点 %s", spec.code()).isNotNull();
      stationCodeById.put(entity.id(), spec.code());
    }
  }

  @AfterAll
  void tearDown() {
    batchExecution.setSessionLockWaitTimeoutSeconds(0);
    if (preExistingRunIds == null) {
      return;
    }
    new TransactionTemplate(txManager)
        .executeWithoutResult(
            status -> {
              // 仅在成功获取初始化前轮次快照后，删除本次测试期间新建的轮次，绝不误删已有活动或归档轮次。
              List<Long> allRuns = jdbc.queryForList("SELECT id FROM simulation_run", Long.class);
              for (Long runId : allRuns) {
                if (!preExistingRunIds.contains(runId)) {
                  deleteRunCascade(runId);
                }
              }
              if (maxOperationLogIdBefore != null) {
                jdbc.update("DELETE FROM operation_log WHERE id > ?", maxOperationLogIdBefore);
              }
              if (seededCampus) {
                jdbc.update("DELETE FROM event_target");
                jdbc.update("DELETE FROM campus_event");
                jdbc.update("DELETE FROM station_policy");
                jdbc.update("DELETE FROM station");
              } else if (campusSnapshot != null) {
                restoreCampusSnapshot(campusSnapshot);
              }
              if (previousActiveRunId != null && previousActiveRunUpdatedAt != null) {
                SimulationRunEntity previous = runs.findById(previousActiveRunId);
                if (previous != null) {
                  jdbc.update(
                      "UPDATE simulation_run SET active_slot = 1, updated_at = ? WHERE id = ?",
                      previousActiveRunUpdatedAt,
                      previousActiveRunId);
                }
              }
            });
    if (!seededCampus && campusSnapshot != null) {
      assertThat(captureCampusSnapshot())
          .as("清理后校园配置（含时间戳与 event_target）必须逐行与测试前完全一致")
          .isEqualTo(campusSnapshot);
    }
    Set<Long> remainingRuns =
        Set.copyOf(jdbc.queryForList("SELECT id FROM simulation_run", Long.class));
    assertThat(remainingRuns).as("测试前已有的活动与归档轮次必须完整保留").isEqualTo(preExistingRunIds);
  }

  @Test
  @Order(1)
  void authSessionCsrfAndAnonymousProtection() throws Exception {
    JsonNode health = data(call(anonymous, "GET", "/api/v1/health", null, Map.of(), 200, 0, false));
    assertThat(health.path("ready").asBoolean()).isTrue();

    JsonNode anonymousDashboard =
        call(anonymous, "GET", "/api/v1/dashboard", null, Map.of(), 401, 1002, false);
    assertThat(anonymousDashboard.path("code").asInt()).isEqualTo(1002);
    call(anonymous, "GET", "/api/v1/tasks", null, Map.of(), 401, 1002, false);

    String preLogin =
        data(call(http, "GET", "/api/v1/auth/csrf", null, Map.of(), 200, 0, false))
            .path("token")
            .asText();
    assertThat(preLogin).isNotBlank();

    String credentials = json.writeValueAsString(Map.of("username", "admin", "password", password));
    call(
        http,
        "POST",
        "/api/v1/auth/login",
        credentials,
        Map.of("X-CSRF-TOKEN", preLogin),
        200,
        0,
        false);
    JsonNode me = data(call(http, "GET", "/api/v1/auth/me", null, Map.of(), 200, 0, false));
    assertThat(me.path("username").asText()).isEqualTo("admin");
    assertThat(me.path("role").asText()).isEqualTo("ADMIN");

    csrf =
        data(call(http, "GET", "/api/v1/auth/csrf", null, Map.of(), 200, 0, false))
            .path("token")
            .asText();
    assertThat(csrf).isNotBlank().isNotEqualTo(preLogin);

    // 已登录但写操作缺少 CSRF 凭据 -> 403/1003，且不产生任务。
    long stationId = stationId("S02");
    long tasksBefore =
        jdbc.queryForObject(
            "SELECT COUNT(*) FROM dispatch_task WHERE run_id = ?", Long.class, currentRoundId);
    call(
        http,
        "POST",
        "/api/v1/reports",
        "{\"stationId\":\"" + stationId + "\",\"reason\":\"SHORTAGE_REPORT\"}",
        Map.of(),
        403,
        1003,
        false);
    assertThat(
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM dispatch_task WHERE run_id = ?", Long.class, currentRoundId))
        .isEqualTo(tasksBefore);
  }

  @Test
  @Order(2)
  void rebuildStandardRoundAndConsistentInitialSnapshot() throws Exception {
    JsonNode before = data(call(http, "GET", "/api/v1/dashboard", null, Map.of(), 200, 0, true));
    JsonNode rebuilt =
        data(
            call(
                http,
                "POST",
                "/api/v1/simulation/rounds",
                rebuildBody(
                    before.path("roundId").asText(),
                    before.path("transportVersion").asText(),
                    SCENARIO_VERSION,
                    true,
                    "2026-12-21T07:29:00+08:00"),
                Map.of(
                    "If-Match",
                    "\"" + before.path("configVersion").asText() + "\"",
                    "Idempotency-Key",
                    UUID.randomUUID().toString()),
                201,
                0,
                true));
    assertThat(rebuilt.path("roundId").asText()).isNotEqualTo(before.path("roundId").asText());
    assertThat(rebuilt.path("clock").asText()).isEqualTo("PAUSED");
    assertThat(rebuilt.path("mode").asText()).isEqualTo("AUTO");
    assertThat(rebuilt.path("configVersion").asLong()).isZero();
    currentRoundId = Long.parseLong(rebuilt.path("roundId").asText());

    JsonNode dashboard = data(call(http, "GET", "/api/v1/dashboard", null, Map.of(), 200, 0, true));
    assertThat(dashboard.path("roundId").asLong()).isEqualTo(currentRoundId);
    assertThat(dashboard.path("activeRound").asBoolean()).isTrue();
    assertThat(dashboard.path("total").asInt()).isEqualTo(720);
    assertThat(dashboard.path("atStation").asInt()).isEqualTo(720);
    assertThat(dashboard.path("inTransit").asInt()).isZero();
    assertThat(dashboard.path("stations")).hasSize(24);
    assertThat(dashboard.path("trucks")).hasSize(3);
    assertThat(dashboard.path("transportSummary").path("activeTrips").asInt()).isZero();
    long sumStations = 0;
    for (JsonNode station : dashboard.path("stations")) {
      assertThat(station.path("onHand").asInt()).isBetween(0, station.path("capacity").asInt());
      sumStations += station.path("onHand").asLong();
    }
    assertThat(sumStations).isEqualTo(720);

    JsonNode inventory = data(call(http, "GET", "/api/v1/inventory", null, Map.of(), 200, 0, true));
    assertThat(inventory.path("roundId").asLong()).isEqualTo(currentRoundId);
    assertThat(inventory.path("total").asInt()).isEqualTo(720);
    assertThat(inventory.path("atStation").asInt()).isEqualTo(720);
    assertThat(inventory.path("inTransit").asInt()).isZero();
    assertThat(inventory.path("items")).hasSize(24);

    JsonNode map = data(call(http, "GET", "/api/v1/map", null, Map.of(), 200, 0, true));
    assertThat(map.path("roundId").asLong()).isEqualTo(currentRoundId);
    assertThat(map.path("scenarioVersion").asText()).isEqualTo(SCENARIO_VERSION);
    assertThat(map.path("stations")).hasSize(24);
    assertThat(map.path("buildings")).hasSize(24);
    assertThat(map.path("nodes")).hasSizeGreaterThanOrEqualTo(48);
    assertThat(map.path("edges")).isNotEmpty();
    assertThat(map.path("widthM").asDouble()).isEqualTo(2440.0d);
    assertThat(map.path("heightM").asDouble()).isEqualTo(760.0d);
  }

  @Test
  @Order(3)
  void autoPreDispatchEndToEndChainAndAttribution() throws Exception {
    JsonNode state = stepUntil("2026-12-21T08:10:00+08:00");
    assertThat(state.path("simAt").asText()).isEqualTo("2026-12-21T00:10:00Z");

    JsonNode tasksPage =
        data(call(http, "GET", "/api/v1/tasks?size=100", null, Map.of(), 200, 0, true));
    assertThat(tasksPage.path("items")).isNotEmpty();
    long eventTaskCount = 0;
    Set<String> eventStations = new java.util.HashSet<>();
    for (JsonNode task : tasksPage.path("items")) {
      assertThat(task.path("roundId").asLong()).isEqualTo(currentRoundId);
      if ("EVENT".equals(task.path("source").asText())) {
        eventTaskCount++;
        assertThat(task.path("taskType").asText()).isEqualTo("PRE_DISPATCH");
        assertThat(task.path("reason").asText()).isEqualTo("EVENT_WINDOW");
        assertThat(task.path("eventInstanceId").asText()).isNotBlank();
        eventStations.add(stationCode(task.path("stationId").asLong()));
      }
    }
    assertThat(eventTaskCount).isGreaterThanOrEqualTo(3);
    assertThat(eventStations).contains("S02", "S10", "S18");

    JsonNode plansPage =
        data(call(http, "GET", "/api/v1/plans?size=100", null, Map.of(), 200, 0, true));
    assertThat(plansPage.path("items")).isNotEmpty();
    long selectedPlanId = -1;
    for (JsonNode plan : plansPage.path("items")) {
      if ("EVENT".equals(plan.path("source").asText())
          && "SUCCESS".equals(plan.path("state").asText())
          && plan.path("id").asLong() > selectedPlanId) {
        selectedPlanId = plan.path("id").asLong();
      }
    }
    assertThat(selectedPlanId).as("存在已结算的 EVENT 方案").isPositive();

    JsonNode plan =
        data(call(http, "GET", "/api/v1/plans/" + selectedPlanId, null, Map.of(), 200, 0, true));
    assertThat(plan.path("state").asText()).isEqualTo("SUCCESS");
    assertThat(plan.path("claimed").asInt()).isEqualTo(plan.path("delivered").asInt());
    assertThat(plan.path("claimed").asInt()).isBetween(1, 120);
    assertThat(plan.path("trips")).isNotEmpty();
    long tripId = plan.path("trips").get(0).path("id").asLong();
    assertThat(plan.path("trips").get(0).path("allocations")).isNotEmpty();

    JsonNode progress =
        data(
            call(
                http,
                "GET",
                "/api/v1/plans/" + selectedPlanId + "/progress",
                null,
                Map.of(),
                200,
                0,
                true));
    assertThat(progress.path("state").asText()).isEqualTo("SUCCESS");
    assertThat(progress.path("delivered").asInt()).isEqualTo(progress.path("claimed").asInt());
    assertThat(progress.path("inTransit").asInt()).isZero();
    assertThat(progress.path("remaining").asInt()).isZero();
    assertThat(progress.path("trips")).isNotEmpty();
    for (JsonNode trip : progress.path("trips")) {
      assertThat(trip.path("batches")).isNotEmpty();
    }

    JsonNode route =
        data(call(http, "GET", "/api/v1/trips/" + tripId + "/route", null, Map.of(), 200, 0, true));
    long edgeSum = 0;
    for (JsonNode length : route.path("edgeLengthsM")) {
      edgeSum += length.asLong();
    }
    assertThat(edgeSum).as("节点边长之和等于路线总长").isEqualTo(route.path("distanceM").asLong());
    assertThat(route.path("nodeIds")).hasSize(route.path("edgeLengthsM").size() + 1);
    assertThat(route.path("traveledM").asLong()).isBetween(0L, route.path("distanceM").asLong());
    assertThat(route.path("stops")).isNotEmpty();

    JsonNode effects =
        data(
            call(
                http,
                "GET",
                "/api/v1/plans/" + selectedPlanId + "/effects",
                null,
                Map.of(),
                200,
                0,
                true));
    assertThat(effects.path("planId").asLong()).isEqualTo(selectedPlanId);
    assertThat(effects.path("completionRate").asDouble()).isEqualTo(1.0d);
    assertThat(effects.path("attributableTotalGap").asInt()).isZero();
    assertThat(effects.path("attributableShortageStations").asInt()).isZero();
    assertThat(effects.path("traveledM").asLong()).isPositive();
    assertThat(effects.path("stations")).isNotEmpty();
    Set<String> effectStations = new java.util.HashSet<>();
    for (JsonNode stationEffect : effects.path("stations")) {
      effectStations.add(stationCode(stationEffect.path("stationId").asLong()));
    }
    assertThat(effectStations).isSubsetOf(stationCodeById.values());
    assertThat(effectStations.stream().anyMatch(code -> Set.of("S02", "S10", "S18").contains(code)))
        .as("方案归因覆盖 E1 目标站")
        .isTrue();

    JsonNode audits =
        data(
            call(
                http,
                "GET",
                "/api/v1/audit-logs?planId=" + selectedPlanId + "&size=100",
                null,
                Map.of(),
                200,
                0,
                true));
    assertThat(audits.path("items")).isNotEmpty();
    for (JsonNode log : audits.path("items")) {
      assertThat(log.path("action").asText()).isNotBlank();
      assertThat(log.path("state").asText()).isNotBlank();
      assertThat(log.toString()).doesNotContain(password, "JSESSIONID");
    }

    JsonNode inventory = data(call(http, "GET", "/api/v1/inventory", null, Map.of(), 200, 0, true));
    assertThat(inventory.path("total").asInt()).isEqualTo(720);
    assertThat(inventory.path("atStation").asInt() + inventory.path("inTransit").asInt())
        .isEqualTo(720);
  }

  @Test
  @Order(4)
  void reportsManualTasksInspectionAndModeSafety() throws Exception {
    // 08:10–08:39 为无骑行窗口且 E1 已全部结算无在途批次；切 1x 后启动 RUNNING 验证上报不直接写任何实物流水。
    JsonNode simBeforeStart =
        data(call(http, "GET", "/api/v1/simulation", null, Map.of(), 200, 0, true));
    assertThat(simBeforeStart.path("simAt").asText()).isEqualTo("2026-12-21T00:10:00Z");
    data(
        call(
            http,
            "PATCH",
            "/api/v1/simulation/config",
            "{\"speed\":1}",
            Map.of("If-Match", "\"" + simBeforeStart.path("configVersion").asText() + "\""),
            200,
            0,
            true));
    startClock();
    long stationS02 = stationId("S02");
    long stationS03 = stationId("S03");
    long stationS10 = stationId("S10");
    long stationS18 = stationId("S18");

    long movementCountBefore =
        jdbc.queryForObject(
            "SELECT COUNT(*) FROM inventory_movement WHERE run_id = ?", Long.class, currentRoundId);

    JsonNode shortageReport =
        data(
            call(
                http,
                "POST",
                "/api/v1/reports",
                "{\"stationId\":\""
                    + stationS02
                    + "\",\"reason\":\"SHORTAGE_REPORT\",\"note\":\"缺车上报\"}",
                Map.of(),
                200,
                0,
                true));
    assertThat(shortageReport.path("disposition").asText())
        .isIn("CREATED_TASK", "MERGED_TASK", "LINKED_EVENT");
    assertThat(shortageReport.path("taskId").asText()).matches("[1-9][0-9]*");
    String reportRequestId = respondRequestId;
    assertThat(
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM inventory_movement WHERE run_id = ?",
                Long.class,
                currentRoundId))
        .as("08:10 无骑行窗口 RUNNING 状态下上报不得写入任何实物流水")
        .isEqualTo(movementCountBefore);
    assertThat(
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM operation_log WHERE request_id = ?",
                Long.class,
                reportRequestId))
        .isGreaterThanOrEqualTo(1);

    // 积压上报仅登记候选来源，不创建独立任务。
    long s03TasksBefore =
        jdbc.queryForObject(
            "SELECT COUNT(*) FROM dispatch_task WHERE run_id = ? AND station_id = ?",
            Long.class,
            currentRoundId,
            stationS03);
    JsonNode surplusReport =
        data(
            call(
                http,
                "POST",
                "/api/v1/reports",
                "{\"stationId\":\""
                    + stationS03
                    + "\",\"reason\":\"SURPLUS_REPORT\",\"note\":\"积压候选\"}",
                Map.of(),
                200,
                0,
                true));
    assertThat(surplusReport.path("disposition").asText()).isEqualTo("RECORDED_ONLY");
    assertThat(surplusReport.path("taskId").isNull()).isTrue();
    assertThat(
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM dispatch_task WHERE run_id = ? AND station_id = ?",
                Long.class,
                currentRoundId,
                stationS03))
        .isEqualTo(s03TasksBefore);

    // 人工主动发起补车 + 幂等重放 + 同键异参冲突。
    String manualKey = TAG + "-manual-" + UUID.randomUUID();
    String manualBody = "{\"stationId\":\"" + stationS18 + "\",\"note\":\"人工补车\"}";
    JsonNode manual =
        data(
            call(
                http,
                "POST",
                "/api/v1/tasks",
                manualBody,
                Map.of("Idempotency-Key", manualKey),
                201,
                0,
                true));
    assertThat(manual.path("source").asText()).isEqualTo("MANUAL");
    assertThat(manual.path("taskType").asText()).isEqualTo("REPLENISH");
    assertThat(manual.path("stationId").asLong()).isEqualTo(stationS18);
    String manualTaskId = manual.path("id").asText();
    String manualRequestId = respondRequestId;
    JsonNode replay =
        data(
            call(
                http,
                "POST",
                "/api/v1/tasks",
                manualBody,
                Map.of("Idempotency-Key", manualKey),
                201,
                0,
                true));
    assertThat(replay.path("id").asText()).isEqualTo(manualTaskId);
    call(
        http,
        "POST",
        "/api/v1/tasks",
        "{\"stationId\":\"" + stationS10 + "\",\"note\":\"异参\"}",
        Map.of("Idempotency-Key", manualKey),
        409,
        2002,
        true);
    JsonNode operation =
        data(
            call(
                http,
                "GET",
                "/api/v1/operations/" + manualRequestId,
                null,
                Map.of(),
                200,
                0,
                true));
    assertThat(operation.path("requestId").asText()).isEqualTo(manualRequestId);
    assertThat(operation.path("action").asText()).isNotBlank();
    assertThat(operation.path("state").asText()).isNotBlank();

    JsonNode inspection =
        data(call(http, "POST", "/api/v1/inspections", null, Map.of(), 200, 0, true));
    assertThat(inspection.path("checked").asInt()).isEqualTo(24);
    assertThat(inspection.path("shortages").asInt()).isPositive();
    assertThat(inspection.path("mode").asText()).isEqualTo("AUTO");

    // 切换 MANUAL：巡检和上报只登记，不再自动生成任务。
    long modeVersion =
        data(call(http, "GET", "/api/v1/simulation", null, Map.of(), 200, 0, true))
            .path("configVersion")
            .asLong();
    JsonNode manualMode =
        data(
            call(
                http,
                "PATCH",
                "/api/v1/dispatch-mode",
                "{\"mode\":\"MANUAL\"}",
                Map.of("If-Match", "\"" + modeVersion + "\""),
                200,
                0,
                true));
    assertThat(manualMode.path("mode").asText()).isEqualTo("MANUAL");
    assertThat(manualMode.path("modeEpoch").asLong()).isEqualTo(1L);

    JsonNode recorded =
        data(
            call(
                http,
                "POST",
                "/api/v1/reports",
                "{\"stationId\":\"" + stationS10 + "\",\"reason\":\"SHORTAGE_REPORT\"}",
                Map.of(),
                200,
                0,
                true));
    assertThat(recorded.path("disposition").asText()).isEqualTo("RECORDED_ONLY");
    assertThat(recorded.path("taskId").isNull()).isTrue();
    JsonNode manualInspection =
        data(
            call(
                http,
                "POST",
                "/api/v1/inspections",
                "{\"stationId\":\"" + stationS10 + "\"}",
                Map.of(),
                200,
                0,
                true));
    assertThat(manualInspection.path("mode").asText()).isEqualTo("MANUAL");
    assertThat(manualInspection.path("shortages").asInt()).isPositive();
    assertThat(manualInspection.path("taskIds")).isEmpty();

    JsonNode auto =
        data(
            call(
                http,
                "PATCH",
                "/api/v1/dispatch-mode",
                "{\"mode\":\"AUTO\"}",
                Map.of("If-Match", "\"" + (modeVersion + 1) + "\""),
                200,
                0,
                true));
    assertThat(auto.path("mode").asText()).isEqualTo("AUTO");
    assertThat(auto.path("modeEpoch").asLong()).isEqualTo(2L);
    JsonNode resumed =
        data(
            call(
                http,
                "POST",
                "/api/v1/reports",
                "{\"stationId\":\"" + stationS10 + "\",\"reason\":\"SHORTAGE_REPORT\"}",
                Map.of(),
                200,
                0,
                true));
    assertThat(resumed.path("disposition").asText()).isNotEqualTo("RECORDED_ONLY");
    assertThat(resumed.path("taskId").asText()).matches("[1-9][0-9]*");

    pauseClock();
    JsonNode inventory = data(call(http, "GET", "/api/v1/inventory", null, Map.of(), 200, 0, true));
    assertThat(inventory.path("total").asInt()).isEqualTo(720);
    assertThat(inventory.path("atStation").asInt() + inventory.path("inTransit").asInt())
        .isEqualTo(720);
  }

  @Test
  @Order(5)
  void modeSwitchRevocationAndErrorIdempotencyRegression() throws Exception {
    long stationS02 = stationId("S02");

    // 版本过期、非法状态迁移、transportVersion 失配、参数校验。
    long version =
        data(call(http, "GET", "/api/v1/simulation", null, Map.of(), 200, 0, true))
            .path("configVersion")
            .asLong();
    call(
        http,
        "PATCH",
        "/api/v1/dispatch-mode",
        "{\"mode\":\"MANUAL\"}",
        Map.of("If-Match", "\"" + (version + 17) + "\""),
        409,
        2001,
        true);
    call(
        http,
        "POST",
        "/api/v1/simulation/pause",
        null,
        Map.of("If-Match", "\"" + version + "\"", "Idempotency-Key", UUID.randomUUID().toString()),
        409,
        2003,
        true);
    JsonNode dashboard = data(call(http, "GET", "/api/v1/dashboard", null, Map.of(), 200, 0, true));
    call(
        http,
        "POST",
        "/api/v1/simulation/rounds",
        rebuildBody(
            dashboard.path("roundId").asText(),
            "stale-transport-version",
            SCENARIO_VERSION,
            true,
            null),
        Map.of(
            "If-Match",
            "\"" + dashboard.path("configVersion").asText() + "\"",
            "Idempotency-Key",
            UUID.randomUUID().toString()),
        409,
        2004,
        true);
    call(http, "GET", "/api/v1/tasks?page=0", null, Map.of(), 400, 1001, true);
    call(
        http,
        "POST",
        "/api/v1/reports",
        "{\"stationId\":\"" + stationS02 + "\",\"reason\":\"SHORTAGE_REPORT\",\"unknown\":true}",
        Map.of(),
        400,
        1001,
        true);
    call(http, "GET", "/api/v1/tasks?page=0", null, Map.of(), 400, 1001, true);

    // 人工创建任务后推进一分钟后切换 MANUAL，在途趟次继续，不产生负库存或超容量。
    startClock();
    String key = TAG + "-cancel-" + UUID.randomUUID();
    JsonNode manualTask =
        data(
            call(
                http,
                "POST",
                "/api/v1/tasks",
                "{\"stationId\":\"" + stationS02 + "\",\"note\":\"撤销测试\"}",
                Map.of("Idempotency-Key", key),
                201,
                0,
                true));
    pauseClock();

    JsonNode state = stepUntil("2026-12-21T08:11:00+08:00");
    long modeVersion = state.path("configVersion").asLong();
    JsonNode manualMode =
        data(
            call(
                http,
                "PATCH",
                "/api/v1/dispatch-mode",
                "{\"mode\":\"MANUAL\"}",
                Map.of("If-Match", "\"" + modeVersion + "\""),
                200,
                0,
                true));
    assertThat(manualMode.path("mode").asText()).isEqualTo("MANUAL");

    JsonNode beforeProgress = null;
    List<JsonNode> plans =
        toList(
            data(call(http, "GET", "/api/v1/plans?size=100", null, Map.of(), 200, 0, true))
                .path("items"));
    assertThat(plans).isNotEmpty();
    long newestPlanId =
        plans.stream().mapToLong(plan -> plan.path("id").asLong()).max().orElseThrow();
    beforeProgress =
        data(
            call(
                http,
                "GET",
                "/api/v1/plans/" + newestPlanId + "/progress",
                null,
                Map.of(),
                200,
                0,
                true));
    state = stepUntil("2026-12-21T08:13:00+08:00");
    JsonNode afterProgress =
        data(
            call(
                http,
                "GET",
                "/api/v1/plans/" + newestPlanId + "/progress",
                null,
                Map.of(),
                200,
                0,
                true));
    assertThat(afterProgress.path("claimed").asInt())
        .isEqualTo(beforeProgress.path("claimed").asInt());
    assertThat(afterProgress.path("delivered").asInt())
        .isGreaterThanOrEqualTo(beforeProgress.path("delivered").asInt());
    assertThat(afterProgress.path("delivered").asInt())
        .isLessThanOrEqualTo(afterProgress.path("claimed").asInt());

    // 任务撤销（不申请补偿）：新任务尚未发车时撤销，返回 requestKey 并可查询撤销明细。
    startClock();
    long stationS18 = stationId("S18");
    JsonNode cancelTask =
        data(
            call(
                http,
                "POST",
                "/api/v1/tasks",
                "{\"stationId\":\"" + stationS18 + "\",\"note\":\"待撤销任务\"}",
                Map.of("Idempotency-Key", TAG + "-cancel-fresh-" + UUID.randomUUID()),
                201,
                0,
                true));
    JsonNode cancelled =
        data(
            call(
                http,
                "POST",
                "/api/v1/tasks/" + cancelTask.path("id").asLong() + "/cancel",
                "{\"reasonText\":\"停止剩余补车\",\"compensate\":false}",
                Map.of("Idempotency-Key", UUID.randomUUID().toString()),
                200,
                0,
                true));
    String cancelKey = cancelled.path("requestKey").asText();
    assertThat(cancelKey).isNotBlank();
    String encodedCancel = URLEncoder.encode(cancelKey, StandardCharsets.UTF_8);
    JsonNode reversal =
        data(call(http, "GET", "/api/v1/reversals/" + encodedCancel, null, Map.of(), 200, 0, true));
    assertThat(reversal.path("requestKey").asText()).isEqualTo(cancelKey);
    assertThat(reversal.path("lines")).isNotEmpty();

    // 方案撤销（不申请补偿）并在之后推进，确认无负库存/超容量且总量守恒。
    data(
        call(
            http,
            "POST",
            "/api/v1/tasks",
            "{\"stationId\":\"" + stationId("S10") + "\",\"note\":\"待撤销方案\"}",
            Map.of("Idempotency-Key", TAG + "-revoke-" + UUID.randomUUID()),
            201,
            0,
            true));
    pauseClock();
    stepUntil("2026-12-21T08:14:00+08:00");
    plans =
        toList(
            data(call(http, "GET", "/api/v1/plans?size=100", null, Map.of(), 200, 0, true))
                .path("items"));
    long revocablePlanId = -1;
    for (JsonNode plan : plans) {
      if ("PENDING".equals(plan.path("state").asText())
          || "EXECUTING".equals(plan.path("state").asText())) {
        revocablePlanId = Math.max(revocablePlanId, plan.path("id").asLong());
      }
    }
    assertThat(revocablePlanId).as("存在可撤销的 PENDING/EXECUTING 方案").isPositive();
    JsonNode revoked =
        data(
            call(
                http,
                "POST",
                "/api/v1/plans/" + revocablePlanId + "/revoke",
                "{\"reasonText\":\"撤销方案\",\"compensate\":false}",
                Map.of("Idempotency-Key", UUID.randomUUID().toString()),
                200,
                0,
                true));
    String revokeKey = revoked.path("requestKey").asText();
    assertThat(revokeKey).isNotBlank();
    JsonNode revokeDetail =
        data(
            call(
                http,
                "GET",
                "/api/v1/reversals/" + URLEncoder.encode(revokeKey, StandardCharsets.UTF_8),
                null,
                Map.of(),
                200,
                0,
                true));
    assertThat(revokeDetail.path("requestKey").asText()).isEqualTo(revokeKey);
    assertThat(revokeDetail.path("lines")).isNotEmpty();

    stepUntil("2026-12-21T08:17:00+08:00");
    JsonNode inventory = data(call(http, "GET", "/api/v1/inventory", null, Map.of(), 200, 0, true));
    assertThat(inventory.path("total").asInt()).isEqualTo(720);
    assertThat(inventory.path("atStation").asInt() + inventory.path("inTransit").asInt())
        .isEqualTo(720);
    for (JsonNode station : inventory.path("items")) {
      int onHand = station.path("onHand").asInt();
      int capacity = station.path("capacity").asInt();
      assertThat(onHand).isBetween(0, capacity);
      assertThat(station.path("reservedOut").asInt()).isLessThanOrEqualTo(onHand);
      assertThat(onHand + station.path("reservedIn").asInt()).isLessThanOrEqualTo(capacity);
    }

    // 恢复 AUTO 供后续重建归档验证。
    long restoreVersion =
        data(call(http, "GET", "/api/v1/simulation", null, Map.of(), 200, 0, true))
            .path("configVersion")
            .asLong();
    JsonNode autoMode =
        data(
            call(
                http,
                "PATCH",
                "/api/v1/dispatch-mode",
                "{\"mode\":\"AUTO\"}",
                Map.of("If-Match", "\"" + restoreVersion + "\""),
                200,
                0,
                true));
    assertThat(autoMode.path("mode").asText()).isEqualTo("AUTO");
  }

  @Test
  @Order(6)
  void rebuildArchivesOldRoundAndKeepsItReadOnly() throws Exception {
    JsonNode oldDashboard =
        data(call(http, "GET", "/api/v1/dashboard", null, Map.of(), 200, 0, true));
    long oldRoundId = oldDashboard.path("roundId").asLong();
    JsonNode rebuilt =
        data(
            call(
                http,
                "POST",
                "/api/v1/simulation/rounds",
                rebuildBody(
                    Long.toString(oldRoundId),
                    oldDashboard.path("transportVersion").asText(),
                    SCENARIO_VERSION,
                    true,
                    "2026-12-21T11:29:00+08:00"),
                Map.of(
                    "If-Match",
                    "\"" + oldDashboard.path("configVersion").asText() + "\"",
                    "Idempotency-Key",
                    UUID.randomUUID().toString()),
                201,
                0,
                true));
    long newRoundId = rebuilt.path("roundId").asLong();
    assertThat(newRoundId).isNotEqualTo(oldRoundId);
    assertThat(rebuilt.path("simAt").asText()).isEqualTo("2026-12-21T03:29:00Z");
    currentRoundId = newRoundId;

    JsonNode rounds =
        data(call(http, "GET", "/api/v1/simulation/rounds?size=100", null, Map.of(), 200, 0, true));
    boolean sawOld = false;
    boolean sawNew = false;
    long activeCount = 0;
    for (JsonNode item : rounds.path("items")) {
      if (item.path("roundId").asLong() == oldRoundId) {
        sawOld = true;
        assertThat(item.path("active").asBoolean()).isFalse();
      }
      if (item.path("roundId").asLong() == newRoundId) {
        sawNew = true;
        assertThat(item.path("active").asBoolean()).isTrue();
      }
      if (item.path("active").asBoolean()) {
        activeCount++;
      }
    }
    assertThat(sawOld).isTrue();
    assertThat(sawNew).isTrue();
    assertThat(activeCount).isEqualTo(1);

    JsonNode oldInventory =
        data(
            call(
                http,
                "GET",
                "/api/v1/inventory?roundId=" + oldRoundId,
                null,
                Map.of(),
                200,
                0,
                true));
    assertThat(oldInventory.path("roundId").asLong()).isEqualTo(oldRoundId);
    assertThat(oldInventory.path("items")).hasSize(24);
    assertThat(oldInventory.path("total").asInt()).isEqualTo(720);
    assertThat(oldInventory.path("atStation").asInt() + oldInventory.path("inTransit").asInt())
        .isEqualTo(720);

    JsonNode oldMap =
        data(call(http, "GET", "/api/v1/map?roundId=" + oldRoundId, null, Map.of(), 200, 0, true));
    assertThat(oldMap.path("roundId").asLong()).isEqualTo(oldRoundId);
    assertThat(oldMap.path("stations")).hasSize(24);

    JsonNode oldPlans =
        data(
            call(
                http,
                "GET",
                "/api/v1/plans?roundId=" + oldRoundId + "&size=100",
                null,
                Map.of(),
                200,
                0,
                true));
    assertThat(oldPlans.path("page").asInt()).isEqualTo(1);
    for (JsonNode plan : oldPlans.path("items")) {
      assertThat(plan.path("roundId").asLong()).isEqualTo(oldRoundId);
    }
    JsonNode oldTasks =
        data(
            call(
                http,
                "GET",
                "/api/v1/tasks?roundId=" + oldRoundId + "&size=100",
                null,
                Map.of(),
                200,
                0,
                true));
    for (JsonNode task : oldTasks.path("items")) {
      assertThat(task.path("roundId").asLong()).isEqualTo(oldRoundId);
    }
    JsonNode oldDashboardRead =
        data(
            call(
                http,
                "GET",
                "/api/v1/dashboard?roundId=" + oldRoundId,
                null,
                Map.of(),
                200,
                0,
                true));
    assertThat(oldDashboardRead.path("roundId").asLong()).isEqualTo(oldRoundId);
    assertThat(oldDashboardRead.path("activeRound").asBoolean()).isFalse();

    // 对归档轮次写操作被拒绝：以归档 roundId 重建触发状态冲突，不改变活动轮次。
    JsonNode current = data(call(http, "GET", "/api/v1/dashboard", null, Map.of(), 200, 0, true));
    call(
        http,
        "POST",
        "/api/v1/simulation/rounds",
        rebuildBody(
            Long.toString(oldRoundId),
            current.path("transportVersion").asText(),
            SCENARIO_VERSION,
            true,
            null),
        Map.of(
            "If-Match",
            "\"" + current.path("configVersion").asText() + "\"",
            "Idempotency-Key",
            UUID.randomUUID().toString()),
        409,
        2003,
        true);
    JsonNode stillActive =
        data(call(http, "GET", "/api/v1/dashboard", null, Map.of(), 200, 0, true));
    assertThat(stillActive.path("roundId").asLong()).isEqualTo(newRoundId);
  }

  @Test
  @Order(7)
  void batchFailureManualRetryAndSimulationStopContract() throws Exception {
    // 重建到 07:29，产生 PENDING 装车批次，通过真实 InnoDB 行锁等待超时触发 RETRY_WAIT，
    // 随后覆盖 GET /batches/{id}、POST /batches/{id}/retry（202 异步受理与同键重放）以及 POST /simulation/stop。
    JsonNode dash = data(call(http, "GET", "/api/v1/dashboard", null, Map.of(), 200, 0, true));
    JsonNode rebuilt =
        data(
            call(
                http,
                "POST",
                "/api/v1/simulation/rounds",
                rebuildBody(
                    dash.path("roundId").asText(),
                    dash.path("transportVersion").asText(),
                    SCENARIO_VERSION,
                    true,
                    "2026-12-21T07:29:00+08:00"),
                Map.of(
                    "If-Match",
                    "\"" + dash.path("configVersion").asText() + "\"",
                    "Idempotency-Key",
                    UUID.randomUUID().toString()),
                201,
                0,
                true));
    currentRoundId = rebuilt.path("roundId").asLong();
    stepUntil("2026-12-21T07:30:00+08:00");

    JsonNode plans =
        data(call(http, "GET", "/api/v1/plans?size=20", null, Map.of(), 200, 0, true))
            .path("items");
    long pendingPlanId = -1;
    for (JsonNode item : plans) {
      if ("PENDING".equals(item.path("state").asText())) {
        pendingPlanId = item.path("id").asLong();
        break;
      }
    }
    assertThat(pendingPlanId).isPositive();
    JsonNode planProgress =
        data(
            call(
                http,
                "GET",
                "/api/v1/plans/" + pendingPlanId + "/progress",
                null,
                Map.of(),
                200,
                0,
                true));
    JsonNode loadBatch = null;
    for (JsonNode trip : planProgress.path("trips")) {
      for (JsonNode batch : trip.path("batches")) {
        if ("LOAD".equals(batch.path("stage").asText())
            && "PENDING".equals(batch.path("state").asText())) {
          loadBatch = batch;
          break;
        }
      }
      if (loadBatch != null) {
        break;
      }
    }
    assertThat(loadBatch).isNotNull();
    long batchId = loadBatch.path("id").asLong();
    long pickupStationId = loadBatch.path("stationId").asLong();
    Instant dueAt = Instant.parse(loadBatch.path("dueAt").asText());

    JsonNode sim = data(call(http, "GET", "/api/v1/simulation", null, Map.of(), 200, 0, true));
    while (Instant.parse(sim.path("simAt").asText()).plusSeconds(60).isBefore(dueAt)) {
      sim =
          data(
              call(
                  http,
                  "POST",
                  "/api/v1/simulation/step",
                  null,
                  Map.of(
                      "If-Match",
                      "\"" + sim.path("configVersion").asText() + "\"",
                      "Idempotency-Key",
                      UUID.randomUUID().toString()),
                  200,
                  0,
                  true));
    }

    batchExecution.setSessionLockWaitTimeoutSeconds(1);
    CountDownLatch locked = new CountDownLatch(1);
    CountDownLatch release = new CountDownLatch(1);
    ExecutorService lockPool = Executors.newSingleThreadExecutor();
    Future<?> locker =
        lockPool.submit(
            () -> {
              try (Connection conn = dataSource.getConnection();
                  Connection observer = dataSource.getConnection()) {
                conn.setAutoCommit(false);
                try (PreparedStatement ps =
                    conn.prepareStatement(
                        "SELECT id FROM station_inventory WHERE run_id = ? AND station_id = ?"
                            + " FOR UPDATE")) {
                  ps.setLong(1, currentRoundId);
                  ps.setLong(2, pickupStationId);
                  try (ResultSet rs = ps.executeQuery()) {
                    assertThat(rs.next()).isTrue();
                  }
                }
                locked.countDown();
                // 一旦批次锁超时并落盘 batch_failure 立即回滚释放锁，避免阻塞整分钟末的 EVENT 阶段。
                Instant waitDeadline = Instant.now().plusSeconds(6);
                while (Instant.now().isBefore(waitDeadline) && release.getCount() > 0) {
                  try (PreparedStatement check =
                      observer.prepareStatement(
                          "SELECT COUNT(*) FROM batch_failure WHERE batch_id = ?")) {
                    check.setLong(1, batchId);
                    try (ResultSet rs = check.executeQuery()) {
                      if (rs.next() && rs.getLong(1) > 0) {
                        break;
                      }
                    }
                  }
                  Thread.sleep(100);
                }
                conn.rollback();
              } catch (Exception ex) {
                throw new RuntimeException(ex);
              }
            });
    try {
      assertThat(locked.await(5, TimeUnit.SECONDS)).isTrue();
      call(
          http,
          "POST",
          "/api/v1/simulation/step",
          null,
          Map.of(
              "If-Match",
              "\"" + sim.path("configVersion").asText() + "\"",
              "Idempotency-Key",
              UUID.randomUUID().toString()),
          200,
          0,
          true);
    } finally {
      release.countDown();
      locker.get(10, TimeUnit.SECONDS);
      lockPool.shutdownNow();
      batchExecution.setSessionLockWaitTimeoutSeconds(0);
    }

    JsonNode failedBatch =
        data(call(http, "GET", "/api/v1/batches/" + batchId, null, Map.of(), 200, 0, true));
    assertThat(failedBatch.path("state").asText()).isEqualTo("RETRY_WAIT");
    assertThat(failedBatch.path("retryCount").asInt()).isZero();
    assertThat(failedBatch.path("failures")).isNotEmpty();
    Instant retryAt = Instant.parse(failedBatch.path("retryAt").asText());

    // 先确保 speed=1（后台调度间隔 1000ms）并预先获取 configVersion（避免睡醒后再多发一次 GET），
    // 在退避到期前 ~600ms 一步提交 POST /simulation/start（onResume 跳过未到期重试，下次 1000ms tick 位于 retryAt+400ms），
    // 到期后 ~20ms 立即发起人工重试，稳妥落入安全窗口。
    JsonNode simBeforeRetry =
        data(call(http, "GET", "/api/v1/simulation", null, Map.of(), 200, 0, true));
    JsonNode speedSet =
        data(
            call(
                http,
                "PATCH",
                "/api/v1/simulation/config",
                "{\"speed\":1}",
                Map.of("If-Match", "\"" + simBeforeRetry.path("configVersion").asText() + "\""),
                200,
                0,
                true));
    long startConfigVersion = speedSet.path("configVersion").asLong();
    long preStartMs = retryAt.toEpochMilli() - Instant.now().toEpochMilli() - 600L;
    if (preStartMs > 0) {
      Thread.sleep(preStartMs);
    }
    data(
        call(
            http,
            "POST",
            "/api/v1/simulation/start",
            null,
            Map.of(
                "If-Match",
                "\"" + startConfigVersion + "\"",
                "Idempotency-Key",
                UUID.randomUUID().toString()),
            200,
            0,
            true));
    long untilRetryMs = retryAt.toEpochMilli() - Instant.now().toEpochMilli() + 20L;
    if (untilRetryMs > 0) {
      Thread.sleep(untilRetryMs);
    }
    String retryKey = TAG + "-retry-" + UUID.randomUUID();
    JsonNode accepted =
        data(
            call(
                http,
                "POST",
                "/api/v1/batches/" + batchId + "/retry",
                null,
                Map.of("Idempotency-Key", retryKey),
                202,
                0,
                true));
    assertThat(accepted.path("state").asText()).isEqualTo("PROCESSING");
    assertThat(accepted.path("retryCount").asInt()).isEqualTo(1);

    Instant deadline = Instant.now().plusSeconds(10);
    JsonNode afterRetry = failedBatch;
    while (Instant.now().isBefore(deadline)) {
      afterRetry =
          data(call(http, "GET", "/api/v1/batches/" + batchId, null, Map.of(), 200, 0, true));
      if ("SUCCESS".equals(afterRetry.path("state").asText())) {
        break;
      }
      Thread.sleep(100);
    }
    assertThat(afterRetry.path("state").asText()).isEqualTo("SUCCESS");
    assertThat(afterRetry.path("retryCount").asInt()).isEqualTo(1);

    // 同键重放仍返回原受理快照（PROCESSING），不会因批次已成功而漂移。
    JsonNode replay =
        data(
            call(
                http,
                "POST",
                "/api/v1/batches/" + batchId + "/retry",
                null,
                Map.of("Idempotency-Key", retryKey),
                202,
                0,
                true));
    assertThat(replay).isEqualTo(accepted);

    // 在 RUNNING 且仍处于 E1 窗口（07:30–08:00）时验证预调度补跑 POST /api/v1/plans/pre-dispatch。
    JsonNode eventsPage =
        data(call(http, "GET", "/api/v1/events?size=20", null, Map.of(), 200, 0, true));
    assertThat(eventsPage.path("items")).isNotEmpty();
    String e1Id = null;
    for (JsonNode ev : eventsPage.path("items")) {
      if ("上课".equals(ev.path("name").asText())) {
        e1Id = ev.path("id").asText();
        break;
      }
    }
    assertThat(e1Id).isNotBlank();
    data(
        call(
            http,
            "POST",
            "/api/v1/plans/pre-dispatch",
            "{\"eventId\":\"" + e1Id + "\",\"localDate\":\"2026-12-21\"}",
            Map.of("Idempotency-Key", TAG + "-pre-dispatch-" + UUID.randomUUID()),
            200,
            0,
            true));

    // 覆盖剩余 OpenAPI 契约操作：站点/策略/借还曲线、事件/车队、任务详情与派车模式查询，
    // 实现 docs/openapi.yaml 全部 49 个操作的真实请求+响应全量契约校验。
    pauseClock();
    JsonNode dispatchMode =
        data(call(http, "GET", "/api/v1/dispatch-mode", null, Map.of(), 200, 0, true));
    assertThat(dispatchMode.path("mode").asText()).isIn("AUTO", "MANUAL");

    JsonNode tasksList =
        data(call(http, "GET", "/api/v1/tasks?size=10", null, Map.of(), 200, 0, true));
    assertThat(tasksList.path("items")).isNotEmpty();
    String firstTaskId = tasksList.path("items").get(0).path("id").asText();
    JsonNode taskDetail =
        data(call(http, "GET", "/api/v1/tasks/" + firstTaskId, null, Map.of(), 200, 0, true));
    assertThat(taskDetail.path("id").asText()).isEqualTo(firstTaskId);

    JsonNode stationsPage =
        data(call(http, "GET", "/api/v1/stations?size=24", null, Map.of(), 200, 0, true));
    assertThat(stationsPage.path("items")).hasSize(24);
    long s01Id = stationId("S01");
    JsonNode s01 =
        data(call(http, "GET", "/api/v1/stations/" + s01Id, null, Map.of(), 200, 0, true));
    JsonNode s01Updated =
        data(
            call(
                http,
                "PATCH",
                "/api/v1/stations/" + s01Id,
                "{\"name\":\""
                    + s01.path("name").asText()
                    + "\",\"capacity\":"
                    + s01.path("capacity").asInt()
                    + "}",
                Map.of("If-Match", "\"" + s01.path("version").asText() + "\""),
                200,
                0,
                true));
    assertThat(s01Updated.path("id").asLong()).isEqualTo(s01Id);

    JsonNode s01Policy =
        data(
            call(
                http,
                "GET",
                "/api/v1/stations/" + s01Id + "/policy",
                null,
                Map.of(),
                200,
                0,
                true));
    data(
        call(
            http,
            "PATCH",
            "/api/v1/stations/" + s01Id + "/policy",
            "{\"baseTarget\":"
                + s01Policy.path("baseTarget").asInt()
                + ",\"urgentPct\":"
                + s01Policy.path("urgentPct").asInt()
                + ",\"triggerPct\":"
                + s01Policy.path("triggerPct").asInt()
                + ",\"clearPct\":"
                + s01Policy.path("clearPct").asInt()
                + ",\"cooldownMinutes\":"
                + s01Policy.path("cooldownMinutes").asInt()
                + "}",
            Map.of("If-Match", "\"" + s01Policy.path("version").asText() + "\""),
            200,
            0,
            true));
    data(
        call(
            http,
            "GET",
            "/api/v1/stations/"
                + s01Id
                + "/rides?simFrom=2026-12-21T00:00:00%2B08:00&simTo=2026-12-22T00:00:00%2B08:00",
            null,
            Map.of(),
            200,
            0,
            true));

    data(call(http, "GET", "/api/v1/events/" + e1Id, null, Map.of(), 200, 0, true));
    JsonNode createdEvent =
        data(
            call(
                http,
                "POST",
                "/api/v1/events",
                "{\"name\":\"契约全量验收临时事件\",\"kind\":\"MEAL\",\"localTime\":\"15:30:00\","
                    + "\"weekdays\":[6],\"enabled\":false,\"targets\":[{\"stationId\":\""
                    + s01Id
                    + "\",\"direction\":\"DEMAND\",\"targetMode\":\"ABSOLUTE\","
                    + "\"targetValue\":26,\"rationale\":\"全量契约验收\"}]}",
                Map.of("Idempotency-Key", TAG + "-event-" + UUID.randomUUID()),
                201,
                0,
                true));
    data(
        call(
            http,
            "PATCH",
            "/api/v1/events/" + createdEvent.path("id").asText(),
            "{\"enabled\":false}",
            Map.of("If-Match", "\"" + createdEvent.path("version").asText() + "\""),
            200,
            0,
            true));

    JsonNode trucksPage =
        data(call(http, "GET", "/api/v1/trucks?size=20", null, Map.of(), 200, 0, true));
    assertThat(trucksPage.path("items")).hasSize(3);
    JsonNode createdTruck =
        data(
            call(
                http,
                "POST",
                "/api/v1/trucks",
                "{\"code\":\"T99\",\"area\":\"WEST\",\"capacity\":20,\"nodeCode\":\"D01\"}",
                Map.of("Idempotency-Key", TAG + "-truck-" + UUID.randomUUID()),
                201,
                0,
                true));
    data(
        call(
            http,
            "PATCH",
            "/api/v1/trucks/" + createdTruck.path("id").asText(),
            "{\"capacity\":18,\"enabled\":false}",
            Map.of("If-Match", "\"" + createdTruck.path("version").asText() + "\""),
            200,
            0,
            true));

    // 停止仿真时钟：POST /api/v1/simulation/stop -> STOPPED，随后单步被 409/2003 拒绝。
    JsonNode beforeStop =
        data(call(http, "GET", "/api/v1/simulation", null, Map.of(), 200, 0, true));
    JsonNode stopped =
        data(
            call(
                http,
                "POST",
                "/api/v1/simulation/stop",
                null,
                Map.of(
                    "If-Match",
                    "\"" + beforeStop.path("configVersion").asText() + "\"",
                    "Idempotency-Key",
                    UUID.randomUUID().toString()),
                200,
                0,
                true));
    assertThat(stopped.path("clock").asText()).isEqualTo("STOPPED");
    call(
        http,
        "POST",
        "/api/v1/simulation/step",
        null,
        Map.of(
            "If-Match",
            "\"" + stopped.path("configVersion").asText() + "\"",
            "Idempotency-Key",
            UUID.randomUUID().toString()),
        409,
        2003,
        true);
  }

  @Test
  @Order(8)
  void logoutRevokesSessionAndContractCoverageIsComplete() throws Exception {
    JsonNode logout = data(call(http, "POST", "/api/v1/auth/logout", null, Map.of(), 200, 0, true));
    assertThat(logout.path("loggedOut").asBoolean()).isTrue();
    call(http, "GET", "/api/v1/dashboard", null, Map.of(), 401, 1002, true);
    call(http, "GET", "/api/v1/tasks", null, Map.of(), 401, 1002, true);

    assertThat(validatedOperations)
        .as("端到端契约验收必须对 docs/openapi.yaml 全部 49 个操作执行完整请求+响应校验")
        .containsExactlyInAnyOrder(
            "GET /api/v1/health",
            "GET /api/v1/auth/csrf",
            "POST /api/v1/auth/login",
            "GET /api/v1/auth/me",
            "POST /api/v1/auth/logout",
            "GET /api/v1/stations",
            "GET /api/v1/stations/{id}",
            "PATCH /api/v1/stations/{id}",
            "GET /api/v1/stations/{id}/policy",
            "PATCH /api/v1/stations/{id}/policy",
            "GET /api/v1/stations/{id}/rides",
            "GET /api/v1/events",
            "POST /api/v1/events",
            "GET /api/v1/events/{id}",
            "PATCH /api/v1/events/{id}",
            "GET /api/v1/trucks",
            "POST /api/v1/trucks",
            "PATCH /api/v1/trucks/{id}",
            "GET /api/v1/dashboard",
            "GET /api/v1/map",
            "GET /api/v1/inventory",
            "GET /api/v1/simulation",
            "PATCH /api/v1/simulation/config",
            "POST /api/v1/simulation/start",
            "POST /api/v1/simulation/pause",
            "POST /api/v1/simulation/stop",
            "POST /api/v1/simulation/step",
            "GET /api/v1/simulation/rounds",
            "POST /api/v1/simulation/rounds",
            "GET /api/v1/dispatch-mode",
            "PATCH /api/v1/dispatch-mode",
            "POST /api/v1/reports",
            "POST /api/v1/inspections",
            "GET /api/v1/tasks",
            "POST /api/v1/tasks",
            "GET /api/v1/tasks/{id}",
            "POST /api/v1/tasks/{id}/cancel",
            "GET /api/v1/plans",
            "POST /api/v1/plans/pre-dispatch",
            "GET /api/v1/plans/{id}",
            "GET /api/v1/plans/{id}/progress",
            "GET /api/v1/plans/{id}/effects",
            "POST /api/v1/plans/{id}/revoke",
            "GET /api/v1/trips/{id}/route",
            "GET /api/v1/batches/{id}",
            "POST /api/v1/batches/{id}/retry",
            "GET /api/v1/reversals/{key}",
            "GET /api/v1/operations/{id}",
            "GET /api/v1/audit-logs");
  }

  private String respondRequestId;

  private JsonNode startClock() throws Exception {
    JsonNode state = data(call(http, "GET", "/api/v1/simulation", null, Map.of(), 200, 0, true));
    return data(
        call(
            http,
            "POST",
            "/api/v1/simulation/start",
            null,
            Map.of(
                "If-Match",
                "\"" + state.path("configVersion").asText() + "\"",
                "Idempotency-Key",
                UUID.randomUUID().toString()),
            200,
            0,
            true));
  }

  private JsonNode pauseClock() throws Exception {
    JsonNode state = data(call(http, "GET", "/api/v1/simulation", null, Map.of(), 200, 0, true));
    if ("PAUSED".equals(state.path("clock").asText())) {
      return state;
    }
    return data(
        call(
            http,
            "POST",
            "/api/v1/simulation/pause",
            null,
            Map.of(
                "If-Match",
                "\"" + state.path("configVersion").asText() + "\"",
                "Idempotency-Key",
                UUID.randomUUID().toString()),
            200,
            0,
            true));
  }

  private JsonNode stepUntil(String endLocalWithOffset) throws Exception {
    Instant end = java.time.OffsetDateTime.parse(endLocalWithOffset).toInstant();
    JsonNode state = data(call(http, "GET", "/api/v1/simulation", null, Map.of(), 200, 0, true));
    while (Instant.parse(state.path("simAt").asText()).isBefore(end)) {
      state =
          data(
              call(
                  http,
                  "POST",
                  "/api/v1/simulation/step",
                  null,
                  Map.of(
                      "If-Match",
                      "\"" + state.path("configVersion").asText() + "\"",
                      "Idempotency-Key",
                      UUID.randomUUID().toString()),
                  200,
                  0,
                  true));
    }
    return state;
  }

  private long stationId(String code) {
    return stationCodeById.entrySet().stream()
        .filter(entry -> code.equals(entry.getValue()))
        .map(Map.Entry::getKey)
        .findFirst()
        .orElseThrow();
  }

  private String stationCode(long stationId) {
    return stationCodeById.get(stationId);
  }

  private JsonNode data(JsonNode envelope) {
    return envelope.path("data");
  }

  private static List<JsonNode> toList(JsonNode array) {
    List<JsonNode> list = new ArrayList<>();
    array.forEach(list::add);
    return list;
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

  private JsonNode call(
      HttpClient client,
      String method,
      String path,
      String payload,
      Map<String, String> headers,
      int expectedStatus,
      int expectedCode,
      boolean withCsrf)
      throws Exception {
    Map<String, String> sentHeaders = new LinkedHashMap<>(headers);
    if (withCsrf && csrf != null && !"GET".equals(method)) {
      sentHeaders.putIfAbsent("X-CSRF-TOKEN", csrf);
    }
    if (payload != null) {
      sentHeaders.putIfAbsent("Content-Type", "application/json");
    }
    // 在发送请求前捕获当时实际发出的 Cookie，避免登录响应轮换会话后用新 Cookie 校验旧请求。
    String requestCookieHeader =
        client == http
            ? cookies.getCookieStore().getCookies().stream()
                .map(cookie -> cookie.getName() + "=" + cookie.getValue())
                .collect(Collectors.joining("; "))
            : "";
    HttpResponse<String> response = send(client, method, path, payload, sentHeaders);
    assertThat(response.statusCode())
        .as("%s %s 响应状态，正文=%s", method, path, response.body())
        .isEqualTo(expectedStatus);
    String requestId = response.headers().firstValue("X-Request-Id").orElseThrow();
    JsonNode body = json.readTree(response.body());
    assertThat(body.path("code").intValue()).isEqualTo(expectedCode);
    assertThat(body.path("requestId").asText()).isEqualTo(requestId);
    assertThat(body.path("message").asText()).isNotBlank();
    respondRequestId = requestId;
    validateContract(
        method,
        path,
        payload,
        sentHeaders,
        requestCookieHeader,
        response,
        expectedStatus,
        requestId);
    return body;
  }

  private void validateContract(
      String method,
      String path,
      String payload,
      Map<String, String> requestHeaders,
      String requestCookieHeader,
      HttpResponse<String> response,
      int status,
      String requestId) {
    URI uri = URI.create(path);
    String pathOnly = uri.getPath();
    assertThat(pathOnly).as("所有受测路径必须位于 /api/v1/ 下").startsWith("/api/v1/");
    String contentType =
        response
            .headers()
            .firstValue("Content-Type")
            .orElseThrow(() -> new AssertionError(method + " " + path + " 缺少 Content-Type 响应头"));
    var simpleResponse =
        SimpleResponse.Builder.status(status)
            .withContentType(contentType)
            .withHeader("X-Request-Id", requestId)
            .withBody(response.body())
            .build();
    boolean negativeRequest = status == 400 || status == 401 || status == 403;
    var report =
        negativeRequest
            ? contract.validateResponse(pathOnly, Request.Method.valueOf(method), simpleResponse)
            : contract.validate(
                buildSimpleRequest(method, uri, payload, requestHeaders, requestCookieHeader),
                simpleResponse);
    if (report.hasErrors()) {
      throw new AssertionError(
          "%s %s OpenAPI 契约校验失败（status=%d）: %s".formatted(method, path, status, report));
    }
    // 仅将通过完整请求+响应校验的操作计入覆盖集合。
    if (!negativeRequest) {
      validatedOperations.add(method + " " + normalizeOperationPath(pathOnly));
    }
  }

  private static SimpleRequest buildSimpleRequest(
      String method,
      URI uri,
      String payload,
      Map<String, String> headers,
      String requestCookieHeader) {
    SimpleRequest.Builder builder = new SimpleRequest.Builder(method, uri.getPath());
    String rawQuery = uri.getRawQuery();
    if (rawQuery != null && !rawQuery.isBlank()) {
      for (String pair : rawQuery.split("&")) {
        int eq = pair.indexOf('=');
        String key =
            URLDecoder.decode(eq >= 0 ? pair.substring(0, eq) : pair, StandardCharsets.UTF_8);
        String val =
            eq >= 0 ? URLDecoder.decode(pair.substring(eq + 1), StandardCharsets.UTF_8) : "";
        builder.withQueryParam(key, val);
      }
    }
    headers.forEach(builder::withHeader);
    if (requestCookieHeader != null && !requestCookieHeader.isBlank()) {
      builder.withHeader("Cookie", requestCookieHeader);
    }
    if (payload != null) {
      builder.withBody(payload);
    }
    return builder.build();
  }

  private static String normalizeOperationPath(String pathOnly) {
    return pathOnly
        .replaceAll("/reversals/[^/]+$", "/reversals/{key}")
        .replaceAll("/operations/[^/]+$", "/operations/{id}")
        .replaceAll("/[0-9]+(?=/|$)", "/{id}");
  }

  private HttpResponse<String> send(
      HttpClient client, String method, String path, String payload, Map<String, String> allHeaders)
      throws Exception {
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

  private void deleteRunCascade(long runId) {
    jdbc.update("DELETE FROM operation_log WHERE run_id = ?", runId);
    jdbc.update("DELETE FROM reversal WHERE run_id = ?", runId);
    jdbc.update(
        "DELETE FROM batch_failure WHERE batch_id IN ("
            + "SELECT eb.id FROM execution_batch eb"
            + " JOIN dispatch_trip tr ON tr.id = eb.trip_id"
            + " JOIN dispatch_plan p ON p.id = tr.plan_id WHERE p.run_id = ?)",
        runId);
    jdbc.update("DELETE FROM inventory_movement WHERE run_id = ?", runId);
    jdbc.update(
        "DELETE FROM execution_batch WHERE trip_id IN ("
            + "SELECT tr.id FROM dispatch_trip tr"
            + " JOIN dispatch_plan p ON p.id = tr.plan_id WHERE p.run_id = ?)",
        runId);
    jdbc.update(
        "DELETE FROM trip_allocation WHERE trip_id IN ("
            + "SELECT tr.id FROM dispatch_trip tr"
            + " JOIN dispatch_plan p ON p.id = tr.plan_id WHERE p.run_id = ?)",
        runId);
    jdbc.update(
        "DELETE FROM dispatch_trip WHERE plan_id IN"
            + " (SELECT id FROM dispatch_plan WHERE run_id = ?)",
        runId);
    jdbc.update("DELETE FROM dispatch_plan WHERE run_id = ?", runId);
    jdbc.update("DELETE FROM dispatch_task WHERE run_id = ?", runId);
    jdbc.update("DELETE FROM dispatch_truck WHERE run_id = ?", runId);
    jdbc.update("DELETE FROM station_inventory WHERE run_id = ?", runId);
    jdbc.update("DELETE FROM simulation_run WHERE id = ?", runId);
  }

  private CampusSnapshot captureCampusSnapshot() {
    List<StationSnap> st =
        jdbc.query(
            "SELECT id, code, name, area, node_code, capacity, created_at, updated_at, version"
                + " FROM station ORDER BY id",
            (rs, row) ->
                new StationSnap(
                    rs.getLong("id"),
                    rs.getString("code"),
                    rs.getString("name"),
                    rs.getString("area"),
                    rs.getString("node_code"),
                    rs.getInt("capacity"),
                    rs.getTimestamp("created_at"),
                    rs.getTimestamp("updated_at"),
                    rs.getLong("version")));
    List<PolicySnap> pol =
        jdbc.query(
            "SELECT id, station_id, base_target, urgent_pct, trigger_pct, clear_pct,"
                + " cooldown_minutes, created_at, updated_at, version FROM station_policy ORDER BY id",
            (rs, row) ->
                new PolicySnap(
                    rs.getLong("id"),
                    rs.getLong("station_id"),
                    rs.getInt("base_target"),
                    rs.getInt("urgent_pct"),
                    rs.getInt("trigger_pct"),
                    rs.getInt("clear_pct"),
                    rs.getInt("cooldown_minutes"),
                    rs.getTimestamp("created_at"),
                    rs.getTimestamp("updated_at"),
                    rs.getLong("version")));
    List<EventSnap> ev =
        jdbc.query(
            "SELECT id, name, kind, local_time, weekdays, enabled, created_at, updated_at, version"
                + " FROM campus_event ORDER BY id",
            (rs, row) ->
                new EventSnap(
                    rs.getLong("id"),
                    rs.getString("name"),
                    rs.getString("kind"),
                    rs.getTime("local_time"),
                    rs.getInt("weekdays"),
                    rs.getInt("enabled"),
                    rs.getTimestamp("created_at"),
                    rs.getTimestamp("updated_at"),
                    rs.getLong("version")));
    List<TargetSnap> tgt =
        jdbc.query(
            "SELECT id, event_id, station_id, target_mode, target_value, direction, rationale,"
                + " created_at FROM event_target ORDER BY id",
            (rs, row) ->
                new TargetSnap(
                    rs.getLong("id"),
                    rs.getLong("event_id"),
                    rs.getLong("station_id"),
                    rs.getString("target_mode"),
                    rs.getInt("target_value"),
                    rs.getString("direction"),
                    rs.getString("rationale"),
                    rs.getTimestamp("created_at")));
    return new CampusSnapshot(st, pol, ev, tgt);
  }

  private void restoreCampusSnapshot(CampusSnapshot snapshot) {
    jdbc.update("DELETE FROM event_target");
    Set<Long> origEventIds =
        snapshot.events().stream().map(EventSnap::id).collect(Collectors.toSet());
    for (Long id : jdbc.queryForList("SELECT id FROM campus_event", Long.class)) {
      if (!origEventIds.contains(id)) {
        jdbc.update("DELETE FROM campus_event WHERE id = ?", id);
      }
    }
    for (StationSnap s : snapshot.stations()) {
      jdbc.update(
          "UPDATE station SET code=?, name=?, area=?, node_code=?, capacity=?, created_at=?,"
              + " updated_at=?, version=? WHERE id=?",
          s.code(),
          s.name(),
          s.area(),
          s.nodeCode(),
          s.capacity(),
          s.createdAt(),
          s.updatedAt(),
          s.version(),
          s.id());
    }
    for (PolicySnap p : snapshot.policies()) {
      jdbc.update(
          "UPDATE station_policy SET base_target=?, urgent_pct=?, trigger_pct=?, clear_pct=?,"
              + " cooldown_minutes=?, created_at=?, updated_at=?, version=? WHERE id=?",
          p.baseTarget(),
          p.urgentPct(),
          p.triggerPct(),
          p.clearPct(),
          p.cooldownMinutes(),
          p.createdAt(),
          p.updatedAt(),
          p.version(),
          p.id());
    }
    for (EventSnap e : snapshot.events()) {
      int updated =
          jdbc.update(
              "UPDATE campus_event SET name=?, kind=?, local_time=?, weekdays=?, enabled=?,"
                  + " created_at=?, updated_at=?, version=? WHERE id=?",
              e.name(),
              e.kind(),
              e.localTime(),
              e.weekdays(),
              e.enabled(),
              e.createdAt(),
              e.updatedAt(),
              e.version(),
              e.id());
      if (updated == 0) {
        jdbc.update(
            "INSERT INTO campus_event (id, name, kind, local_time, weekdays, enabled, created_at,"
                + " updated_at, version) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)",
            e.id(),
            e.name(),
            e.kind(),
            e.localTime(),
            e.weekdays(),
            e.enabled(),
            e.createdAt(),
            e.updatedAt(),
            e.version());
      }
    }
    for (TargetSnap t : snapshot.eventTargets()) {
      jdbc.update(
          "INSERT INTO event_target (id, event_id, station_id, target_mode, target_value,"
              + " direction, rationale, created_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
          t.id(),
          t.eventId(),
          t.stationId(),
          t.targetMode(),
          t.targetValue(),
          t.direction(),
          t.rationale(),
          t.createdAt());
    }
  }

  private record StationSnap(
      long id,
      String code,
      String name,
      String area,
      String nodeCode,
      int capacity,
      Timestamp createdAt,
      Timestamp updatedAt,
      long version) {}

  private record PolicySnap(
      long id,
      long stationId,
      int baseTarget,
      int urgentPct,
      int triggerPct,
      int clearPct,
      int cooldownMinutes,
      Timestamp createdAt,
      Timestamp updatedAt,
      long version) {}

  private record EventSnap(
      long id,
      String name,
      String kind,
      Time localTime,
      int weekdays,
      int enabled,
      Timestamp createdAt,
      Timestamp updatedAt,
      long version) {}

  private record TargetSnap(
      long id,
      long eventId,
      long stationId,
      String targetMode,
      int targetValue,
      String direction,
      String rationale,
      Timestamp createdAt) {}

  private record CampusSnapshot(
      List<StationSnap> stations,
      List<PolicySnap> policies,
      List<EventSnap> events,
      List<TargetSnap> eventTargets) {}
}
