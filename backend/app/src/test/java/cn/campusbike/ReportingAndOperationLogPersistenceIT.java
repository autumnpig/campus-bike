package cn.campusbike;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

import cn.campusbike.http.ApiException;
import cn.campusbike.http.IdempotencyGuard;
import cn.campusbike.http.IdempotencyRecord;
import cn.campusbike.http.OperationLogEntity;
import cn.campusbike.http.OperationLogMapper;
import cn.campusbike.http.OperationLogMapper.OperationLogQuery;
import cn.campusbike.http.RequestIdFilter;
import cn.campusbike.reporting.persistence.PlanMovementSummary;
import cn.campusbike.reporting.persistence.ReportingQueryMapper;
import cn.campusbike.reporting.persistence.StationRideAggregate;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpMethod;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

/**
 * 报表只读查询、完整审计分页与真实数据库幂等的集成验证。
 *
 * <p>使用独立 MySQL 8 集成库，依赖 Flyway V1–V7 的真实表结构与约束。
 */
@SpringBootTest
@ActiveProfiles("integration")
class ReportingAndOperationLogPersistenceIT {

  private static final AtomicLong SEQUENCE =
      new AtomicLong(System.currentTimeMillis() % 1_000_000L);
  private static final LocalDateTime WINDOW_START = LocalDateTime.of(2026, 12, 19, 8, 0);

  @Autowired private JdbcTemplate jdbc;
  @Autowired private ReportingQueryMapper reporting;
  @Autowired private OperationLogMapper operationLogs;
  @Autowired private IdempotencyGuard guard;
  @Autowired private ObjectMapper json;

  private final List<Long> runIds = new ArrayList<>();

  @AfterEach
  void cleanUp() {
    jdbc.update(
        "DELETE FROM operation_log"
            + " WHERE dedup_key LIKE '%:it-t10%' OR request_id LIKE 'it-t10%'"
            + " OR request_id LIKE 'req-t10%'");
    for (long runId : runIds) {
      jdbc.update("DELETE FROM inventory_movement WHERE run_id = ?", runId);
      jdbc.update(
          "DELETE FROM execution_batch WHERE trip_id IN ("
              + " SELECT id FROM dispatch_trip WHERE plan_id IN ("
              + "  SELECT id FROM dispatch_plan WHERE run_id = ?))",
          runId);
      jdbc.update(
          "DELETE FROM trip_allocation WHERE trip_id IN ("
              + " SELECT id FROM dispatch_trip WHERE plan_id IN ("
              + "  SELECT id FROM dispatch_plan WHERE run_id = ?))",
          runId);
      jdbc.update(
          "DELETE FROM dispatch_trip WHERE plan_id IN ("
              + " SELECT id FROM dispatch_plan WHERE run_id = ?)",
          runId);
      jdbc.update("DELETE FROM dispatch_plan WHERE run_id = ?", runId);
      jdbc.update("DELETE FROM dispatch_task WHERE run_id = ?", runId);
      jdbc.update("DELETE FROM dispatch_truck WHERE run_id = ?", runId);
      jdbc.update("DELETE FROM simulation_run WHERE id = ?", runId);
    }
    jdbc.update("DELETE FROM station WHERE code LIKE 'T10%'");
    runIds.clear();
  }

  @Test
  void aggregatesOnlyRideMovementsWithinHalfOpenWindow() {
    long runId = newRun();
    long stationA = newStation();
    long stationB = newStation();
    long stationC = newStation();

    ride(runId, stationA, stationB, 3, WINDOW_START.plusMinutes(1));
    ride(runId, stationB, stationA, 2, WINDOW_START.plusMinutes(1));
    ride(runId, stationA, stationC, 5, WINDOW_START.plusMinutes(2));
    ride(runId, stationC, stationA, 1, WINDOW_START.plusMinutes(2));
    ride(runId, stationA, stationB, 7, WINDOW_START);
    ride(runId, stationA, stationB, 9, WINDOW_START.plusMinutes(10));
    movement(runId, "INIT", null, null, stationA, null, 4, WINDOW_START.plusMinutes(1));

    long loadPlan = newPlan(runId, "PENDING");
    long loadTrip = newTrip(loadPlan, newTruck(runId), stationA);
    long loadBatch = newBatch(loadTrip, "LOAD", 0, stationA, 6);
    movement(
        runId,
        "LOAD",
        loadBatch,
        stationA,
        null,
        truckOf(loadTrip),
        6,
        WINDOW_START.plusMinutes(1));

    long unloadPlan = newPlan(runId, "PENDING");
    long unloadTrip = newTrip(unloadPlan, newTruck(runId), stationB);
    long unloadBatch = newBatch(unloadTrip, "UNLOAD", 1, stationA, 6);
    movement(
        runId,
        "UNLOAD",
        unloadBatch,
        null,
        stationA,
        truckOf(unloadTrip),
        6,
        WINDOW_START.plusMinutes(3));

    List<StationRideAggregate> points =
        reporting.findStationRides(
            runId, stationA, WINDOW_START.plusMinutes(1), WINDOW_START.plusMinutes(10));

    assertThat(points)
        .containsExactly(
            new StationRideAggregate(WINDOW_START.plusMinutes(1), 3, 2),
            new StationRideAggregate(WINDOW_START.plusMinutes(2), 5, 1));
  }

  @Test
  void summarizesPlanOtherPlansAndRidesByStation() {
    long runId = newRun();
    long pickup = newStation();
    long destination = newStation();
    long other = newStation();

    // 基线之前同仿真时刻的骑行不应计入方案归因窗口
    ride(runId, pickup, other, 6, WINDOW_START);
    long afterMovementId = reporting.findMaxMovementIdByRunId(runId);

    long plan = newPlan(runId, "PENDING");
    long trip = newTrip(plan, newTruck(runId), pickup);
    long load = newBatch(trip, "LOAD", 0, pickup, 5);
    movement(runId, "LOAD", load, pickup, null, truckOf(trip), 5, WINDOW_START.plusMinutes(1));
    long unloadDestination = newBatch(trip, "UNLOAD", 1, destination, 3);
    movement(
        runId,
        "UNLOAD",
        unloadDestination,
        null,
        destination,
        truckOf(trip),
        3,
        WINDOW_START.plusMinutes(2));

    long otherPlan = newPlan(runId, "PENDING");
    long otherTrip = newTrip(otherPlan, newTruck(runId), pickup);
    long otherLoad = newBatch(otherTrip, "LOAD", 0, pickup, 4);
    movement(
        runId, "LOAD", otherLoad, pickup, null, truckOf(otherTrip), 4, WINDOW_START.plusMinutes(4));
    long otherUnload = newBatch(otherTrip, "UNLOAD", 1, destination, 4);
    movement(
        runId,
        "UNLOAD",
        otherUnload,
        null,
        destination,
        truckOf(otherTrip),
        4,
        WINDOW_START.plusMinutes(5));

    ride(runId, pickup, destination, 1, WINDOW_START.plusMinutes(6));
    ride(runId, destination, other, 2, WINDOW_START.plusMinutes(7));

    // 最后一次卸车与结算处于同一仿真时刻，必须包含在归因区间内
    LocalDateTime settlementSimAt = WINDOW_START.plusMinutes(10);
    long unloadOther = newBatch(trip, "UNLOAD", 2, other, 2);
    movement(runId, "UNLOAD", unloadOther, null, other, truckOf(trip), 2, settlementSimAt);
    long throughMovementId = reporting.findMaxMovementIdByRunId(runId);

    // 结算之后同仿真时刻的骑行不应混入方案归因窗口
    ride(runId, other, pickup, 9, settlementSimAt);

    long finishedPlan = newPlan(runId, "SUCCESS");
    long waitingTask = newTask(runId, destination, "WAITING");
    newTask(runId, pickup, "EXECUTING");
    newTask(runId, destination, "COMPLETED");

    List<PlanMovementSummary> summary =
        reporting.summarizePlanStationMovements(runId, plan, afterMovementId, throughMovementId);

    assertThat(summary)
        .containsExactly(
            new PlanMovementSummary(pickup, -5, 0, -5, -4, -1),
            new PlanMovementSummary(destination, 0, 3, 3, 4, -1),
            new PlanMovementSummary(other, 0, 2, 2, 0, 2));
    assertThat(reporting.listActivePlanIdsByRunId(runId))
        .containsExactly(plan, otherPlan)
        .doesNotContain(finishedPlan);
    assertThat(reporting.countActiveTasksByRunId(runId)).isEqualTo(2);
    assertThat(waitingTask).isPositive();
  }

  @Test
  void pagesAuditLogsWithHalfOpenRangeAndStableOrder() {
    long runId = newRun();
    long otherRunId = newRun();
    long stationId = newStation();
    long planId = newPlan(runId, "PENDING");
    long taskId = newTask(runId, stationId, "WAITING");
    long adminId = id("SELECT id FROM admin_account WHERE username = 'admin'");
    LocalDateTime from = LocalDateTime.of(2026, 12, 20, 10, 0);
    LocalDateTime to = LocalDateTime.of(2026, 12, 20, 10, 10);

    long olderId =
        appendLog(
            adminId,
            "req-t10-page-older",
            "TASK_CREATE",
            runId,
            stationId,
            taskId,
            planId,
            from.minusMinutes(5));
    long firstAtFrom =
        appendLog(adminId, "req-t10-page-1", "TASK_CREATE", runId, stationId, taskId, planId, from);
    long secondAtFrom =
        appendLog(adminId, "req-t10-page-2", "TASK_CANCEL", runId, stationId, taskId, planId, from);
    long atFive =
        appendLog(
            adminId,
            "req-t10-page-3",
            "TASK_CREATE",
            runId,
            stationId,
            taskId,
            planId,
            from.plusMinutes(5));
    long atTo =
        appendLog(adminId, "req-t10-page-4", "TASK_CREATE", runId, stationId, taskId, planId, to);
    long otherRound =
        appendLog(
            adminId,
            "req-t10-page-5",
            "TASK_CREATE",
            otherRunId,
            null,
            null,
            null,
            from.plusMinutes(1));

    OperationLogQuery scoped = new OperationLogQuery(runId, planId, taskId, null, null, from, to);
    assertThat(operationLogs.count(scoped)).isEqualTo(3);
    List<OperationLogEntity> firstPage = operationLogs.findPage(scoped, 0, 2);
    assertThat(firstPage).extracting(OperationLogEntity::id).containsExactly(atFive, secondAtFrom);
    assertThat(operationLogs.findPage(scoped, 2, 2))
        .extracting(OperationLogEntity::id)
        .containsExactly(firstAtFrom);
    assertThat(firstPage)
        .allSatisfy(
            entry -> {
              assertThat(entry.createdAt()).isBetween(from, to.minusNanos(1));
              assertThat(entry.detail()).isEqualToIgnoringWhitespace("{\"note\":\"audit\"}");
            });

    assertThat(
            operationLogs.findPage(
                new OperationLogQuery(null, null, null, null, null, from, to), 0, 10))
        .extracting(OperationLogEntity::id)
        .containsExactly(atFive, otherRound, secondAtFrom, firstAtFrom);
    assertThat(
            operationLogs.count(
                new OperationLogQuery(null, null, null, null, "TASK_CANCEL", from, to)))
        .isEqualTo(1);
    assertThat(operationLogs.count(new OperationLogQuery(null, null, null, null, null, from, to)))
        .isEqualTo(4);
    assertThat(
            operationLogs.findPage(
                new OperationLogQuery(null, null, null, "req-t10-page-1", null, from, to), 0, 10))
        .extracting(OperationLogEntity::id)
        .containsExactly(firstAtFrom);
    assertThat(operationLogs.findAllByRequestId("req-t10-page-1"))
        .extracting(OperationLogEntity::id)
        .containsExactly(firstAtFrom);
    assertThat(operationLogs.findLatestByRequestId("req-t10-page-1").id()).isEqualTo(firstAtFrom);
    assertThat(operationLogs.findPage(scoped, 0, 10))
        .extracting(OperationLogEntity::id)
        .doesNotContain(olderId, atTo, otherRound);
  }

  @Test
  void replaysPersistedIdempotencyClaimAndRejectsChangedPayload() throws Exception {
    long adminId = id("SELECT id FROM admin_account WHERE username = 'admin'");
    String key = "it-t10-idem-" + next();
    String dedupKey = adminId + ":" + key;
    JsonNode body = json.readTree("{\"stationId\":\"7\",\"quantity\":2}");
    JsonNode canonical = json.readTree("{ \"quantity\": 2, \"stationId\": \"7\" }");

    String httpRequestId = "req-t10-http-" + next();
    IdempotencyRecord first;
    try (MDC.MDCCloseable ignored = MDC.putCloseable(RequestIdFilter.REQUEST_ID, httpRequestId)) {
      first =
          guard.execute(
              adminId, key, HttpMethod.POST, "/api/v1/reports", 4L, body, () -> "resource-42");
    }
    assertThat(first.dedupKey()).isEqualTo(dedupKey);
    assertThat(first.payloadHash()).matches("[0-9a-f]{64}");
    assertThat(first.responseReference()).isEqualTo("resource-42");

    OperationLogEntity claim = operationLogs.findByDedupKey(dedupKey);
    assertThat(claim).isNotNull();
    assertThat(claim.requestId()).isEqualTo(httpRequestId);
    assertThat(claim.action()).isEqualTo("IDEMPOTENCY_CLAIM");
    assertThat(claim.state()).isEqualTo("ACCEPTED");
    assertThat(claim.resultCode()).isZero();
    assertThat(claim.payloadHash()).isEqualTo(first.payloadHash());
    assertThat(claim.detail()).containsPattern("\"responseReference\"\\s*:\\s*\"resource-42\"");
    assertThat(claim.adminId()).isEqualTo(adminId);
    assertThat(claim.runId()).isNull();

    IdempotencyRecord replay =
        guard.execute(
            adminId,
            key,
            HttpMethod.POST,
            "/api/v1/reports",
            4L,
            canonical,
            () -> {
              throw new AssertionError("同键同参不得再次受理");
            });
    assertThat(replay).isEqualTo(first);
    assertThat(
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM operation_log WHERE dedup_key = ?", Long.class, dedupKey))
        .isEqualTo(1L);

    assertThatExceptionOfType(ApiException.class)
        .isThrownBy(
            () ->
                guard.execute(
                    adminId,
                    key,
                    HttpMethod.POST,
                    "/api/v1/reports",
                    4L,
                    json.readTree("{\"stationId\":\"7\",\"quantity\":3}"),
                    () -> {
                      throw new AssertionError("同键异参不得再次受理");
                    }))
        .satisfies(
            failure -> {
              assertThat(failure.code()).isEqualTo(2002);
              assertThat(failure.httpStatus()).isEqualTo(409);
            });
    assertThat(operationLogs.findLatestByRequestId(httpRequestId).dedupKey()).isEqualTo(dedupKey);
  }

  @Test
  void claimsOneConcurrentWinnerAndReplaysItForTheLoser() throws Exception {
    long adminId = id("SELECT id FROM admin_account WHERE username = 'admin'");
    String key = "it-t10-concurrent-" + next();
    String dedupKey = adminId + ":" + key;
    JsonNode body = json.readTree("{\"quantity\":5}");
    AtomicInteger acceptances = new AtomicInteger();
    AtomicReference<String> acceptedReference = new AtomicReference<>();
    CountDownLatch ready = new CountDownLatch(2);
    CountDownLatch start = new CountDownLatch(1);
    ExecutorService pool = Executors.newFixedThreadPool(2);
    try {
      Future<IdempotencyRecord> first =
          pool.submit(
              () -> {
                ready.countDown();
                start.await();
                return guard.execute(
                    adminId,
                    key,
                    HttpMethod.POST,
                    "/api/v1/reports",
                    null,
                    body,
                    () -> {
                      acceptances.incrementAndGet();
                      acceptedReference.set("req-t10-concurrent");
                      sleepWhileHoldingClaim();
                      return "req-t10-concurrent";
                    });
              });
      Future<IdempotencyRecord> second =
          pool.submit(
              () -> {
                ready.countDown();
                start.await();
                return guard.execute(
                    adminId,
                    key,
                    HttpMethod.POST,
                    "/api/v1/reports",
                    null,
                    body,
                    () -> {
                      acceptances.incrementAndGet();
                      acceptedReference.set("req-t10-concurrent-loser");
                      return "req-t10-concurrent-loser";
                    });
              });
      assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
      start.countDown();

      IdempotencyRecord firstResult = first.get(30, TimeUnit.SECONDS);
      IdempotencyRecord secondResult = second.get(30, TimeUnit.SECONDS);
      assertThat(acceptances.get()).isEqualTo(1);
      assertThat(firstResult).isEqualTo(secondResult);
      assertThat(firstResult.responseReference()).isEqualTo(acceptedReference.get());
      assertThat(
              jdbc.queryForObject(
                  "SELECT COUNT(*) FROM operation_log WHERE dedup_key = ?", Long.class, dedupKey))
          .isEqualTo(1L);
    } finally {
      pool.shutdownNow();
    }
  }

  private static void sleepWhileHoldingClaim() {
    try {
      Thread.sleep(250);
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException("并发幂等测试被中断", interrupted);
    }
  }

  private long appendLog(
      long adminId,
      String requestId,
      String action,
      long runId,
      Long stationId,
      Long taskId,
      Long planId,
      LocalDateTime createdAt) {
    return operationLogs.insert(
        new OperationLogEntity(
            0L,
            adminId,
            requestId,
            action,
            "SUCCEEDED",
            0,
            WINDOW_START,
            "{\"note\":\"audit\"}",
            createdAt,
            runId,
            null,
            null,
            "MANUAL",
            "MANUAL_TASK",
            stationId,
            taskId,
            planId,
            null));
  }

  private long newRun() {
    long seed = next();
    jdbc.update(
        "INSERT INTO simulation_run (sim_at, seed, scene_version, start_at, scene_snapshot)"
            + " VALUES ('2026-12-19 08:00:00', ?, 'nuist-pukou-v1',"
            + " '2026-12-19 08:00:00', JSON_OBJECT())",
        seed);
    long runId = id("SELECT id FROM simulation_run WHERE seed = ?", seed);
    runIds.add(runId);
    return runId;
  }

  private long newStation() {
    long number = next();
    String code = "T10" + number;
    jdbc.update(
        "INSERT INTO station (code, name, area, node_code, capacity)"
            + " VALUES (?, ?, 'SOUTH', ?, 720)",
        code,
        "T10站点" + number,
        "N" + code);
    return id("SELECT id FROM station WHERE code = ?", code);
  }

  private long newTruck(long runId) {
    long number = next();
    String code = "T" + number;
    jdbc.update(
        "INSERT INTO dispatch_truck (run_id, code, node_code, available_at)"
            + " VALUES (?, ?, ?, '2026-12-19 08:00:00')",
        runId,
        code,
        "N" + code);
    return id("SELECT id FROM dispatch_truck WHERE run_id = ? AND code = ?", runId, code);
  }

  private long newPlan(long runId, String state) {
    long number = next();
    String executionKey = "EXEC-T10-" + number;
    jdbc.update(
        "INSERT INTO dispatch_plan"
            + " (run_id, execution_key, cycle_no, mode_epoch, source, state, claimed, sim_at,"
            + " snapshot)"
            + " VALUES (?, ?, ?, 0, 'MANUAL', ?, 1, '2026-12-19 08:00:00', JSON_OBJECT())",
        runId,
        executionKey,
        number,
        state);
    return id(
        "SELECT id FROM dispatch_plan WHERE run_id = ? AND execution_key = ?", runId, executionKey);
  }

  private long newTrip(long planId, long truckId, long pickupId) {
    jdbc.update(
        "INSERT INTO dispatch_trip"
            + " (plan_id, trip_no, truck_id, active_truck_id, pickup_id, quantity, eta,"
            + " distance_m, route)"
            + " VALUES (?, 1, ?, ?, ?, 10, '2026-12-19 09:00:00', 1000, JSON_OBJECT())",
        planId,
        truckId,
        truckId,
        pickupId);
    return id("SELECT id FROM dispatch_trip WHERE plan_id = ? AND trip_no = 1", planId);
  }

  private long newBatch(long tripId, String stage, int stopNo, long stationId, int quantity) {
    jdbc.update(
        "INSERT INTO execution_batch"
            + " (trip_id, stage, stop_no, station_id, quantity, due_at)"
            + " VALUES (?, ?, ?, ?, ?, '2026-12-19 08:00:00')",
        tripId,
        stage,
        stopNo,
        stationId,
        quantity);
    return id(
        "SELECT id FROM execution_batch WHERE trip_id = ? AND stage = ? AND stop_no = ?",
        tripId,
        stage,
        stopNo);
  }

  private long newTask(long runId, long stationId, String state) {
    long number = next();
    String demandKey = "DT-T10-" + number;
    jdbc.update(
        "INSERT INTO dispatch_task"
            + " (run_id, demand_key, source, task_type, reason, station_id, priority, urgency,"
            + " state, quantity, sim_at, snapshot)"
            + " VALUES (?, ?, 'MANUAL', 'REPLENISH', 'MANUAL_TASK', ?, 4, 'LOW', ?, 5,"
            + " '2026-12-19 08:00:00', JSON_OBJECT())",
        runId,
        demandKey,
        stationId,
        state);
    return id("SELECT id FROM dispatch_task WHERE run_id = ? AND demand_key = ?", runId, demandKey);
  }

  private long truckOf(long tripId) {
    return id("SELECT truck_id FROM dispatch_trip WHERE id = ?", tripId);
  }

  private void ride(long runId, long from, long to, int quantity, LocalDateTime simAt) {
    movement(runId, "RIDE", null, from, to, null, quantity, simAt);
  }

  private void movement(
      long runId,
      String kind,
      Long batchId,
      Long fromStationId,
      Long toStationId,
      Long truckId,
      int quantity,
      LocalDateTime simAt) {
    jdbc.update(
        "INSERT INTO inventory_movement"
            + " (run_id, movement_key, kind, batch_id, from_station_id, to_station_id, truck_id,"
            + " quantity, sim_at, balances)"
            + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, JSON_OBJECT())",
        runId,
        kind + "-T10-" + next(),
        kind,
        batchId,
        fromStationId,
        toStationId,
        truckId,
        quantity,
        simAt);
  }

  private long id(String sql, Object... args) {
    return jdbc.queryForObject(sql, Long.class, args);
  }

  private static long next() {
    return SEQUENCE.incrementAndGet();
  }
}
