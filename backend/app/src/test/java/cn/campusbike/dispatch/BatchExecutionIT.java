package cn.campusbike.dispatch;

import static java.time.ZoneOffset.UTC;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cn.campusbike.campus.domain.ScenarioCatalog;
import cn.campusbike.campus.persistence.StationEntity;
import cn.campusbike.campus.persistence.StationMapper;
import cn.campusbike.campus.persistence.StationPolicyEntity;
import cn.campusbike.campus.persistence.StationPolicyMapper;
import cn.campusbike.dispatch.application.BatchExecutionService;
import cn.campusbike.dispatch.application.BatchRetryService;
import cn.campusbike.dispatch.application.DispatchSchedulingService;
import cn.campusbike.dispatch.persistence.BatchFailureEntity;
import cn.campusbike.dispatch.persistence.BatchFailureMapper;
import cn.campusbike.dispatch.persistence.DispatchPlanEntity;
import cn.campusbike.dispatch.persistence.DispatchPlanMapper;
import cn.campusbike.dispatch.persistence.DispatchTaskEntity;
import cn.campusbike.dispatch.persistence.DispatchTaskMapper;
import cn.campusbike.dispatch.persistence.DispatchTripEntity;
import cn.campusbike.dispatch.persistence.DispatchTripMapper;
import cn.campusbike.dispatch.persistence.ExecutionBatchEntity;
import cn.campusbike.dispatch.persistence.ExecutionBatchMapper;
import cn.campusbike.dispatch.persistence.TripAllocationMapper;
import cn.campusbike.http.ApiException;
import cn.campusbike.inventory.application.InventoryService;
import cn.campusbike.inventory.persistence.DispatchTruckEntity;
import cn.campusbike.inventory.persistence.DispatchTruckMapper;
import cn.campusbike.inventory.persistence.InventoryMovementMapper;
import cn.campusbike.inventory.persistence.StationInventoryEntity;
import cn.campusbike.inventory.persistence.StationInventoryMapper;
import cn.campusbike.simulation.persistence.SimulationRunEntity;
import cn.campusbike.simulation.persistence.SimulationRunMapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.sql.Connection;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 批次分阶段执行、锁超时退避重试、额度耗尽冻结与崩溃恢复的真实 MySQL 8 集成测试。
 *
 * <p>覆盖 EXE-01、EXE-02、EXE-03、EXE-04、EXE-05、EXE-07。
 */
@SpringBootTest
@ActiveProfiles("integration")
class BatchExecutionIT {
  private static final LocalDateTime START = LocalDateTime.of(2026, 12, 20, 23, 29);
  private static final Instant REAL_NOW = Instant.parse("2026-12-21T06:00:00Z");

  @Autowired private ScenarioCatalog catalog;
  @Autowired private StationMapper stations;
  @Autowired private StationPolicyMapper policies;
  @Autowired private SimulationRunMapper runs;
  @Autowired private StationInventoryMapper stocks;
  @Autowired private DispatchTruckMapper trucks;
  @Autowired private DispatchTaskMapper tasks;
  @Autowired private DispatchPlanMapper plans;
  @Autowired private DispatchTripMapper trips;
  @Autowired private TripAllocationMapper allocations;
  @Autowired private ExecutionBatchMapper batches;
  @Autowired private BatchFailureMapper failures;
  @Autowired private InventoryMovementMapper movements;
  @Autowired private InventoryService inventory;
  @Autowired private DispatchSchedulingService scheduling;
  @Autowired private BatchExecutionService execution;
  @Autowired private BatchRetryService retry;
  @Autowired private DataSource dataSource;
  @Autowired private JdbcTemplate jdbc;
  @Autowired private ObjectMapper json;
  @Autowired private PlatformTransactionManager transactions;

  private final List<Long> createdStations = new ArrayList<>();
  private final Map<String, Long> stationIds = new HashMap<>();
  private Long previousActiveRunId;
  private long runId;
  private long adminId;

  @BeforeEach
  void setUp() {
    adminId =
        jdbc.queryForObject("SELECT id FROM admin_account WHERE username = 'admin'", Long.class);
    execution.setSessionLockWaitTimeoutSeconds(1);

    String tag = UUID.randomUUID().toString().substring(0, 6);
    new TransactionTemplate(transactions)
        .executeWithoutResult(
            status -> {
              SimulationRunEntity previous = runs.findActiveForUpdate();
              if (previous != null) {
                previousActiveRunId = previous.id();
                jdbc.update(
                    "UPDATE simulation_run SET active_slot = NULL WHERE id = ?", previous.id());
              }
              runId =
                  runs.insert(
                      new SimulationRunEntity(
                          0,
                          1,
                          "RUNNING",
                          "AUTO",
                          0,
                          START,
                          BigDecimal.ONE,
                          60,
                          catalog.seed(),
                          catalog.scenarioVersion(),
                          START,
                          "{}",
                          0,
                          "READY",
                          0,
                          null,
                          null,
                          0,
                          null,
                          null,
                          0));
              Map<Long, Integer> initial = new LinkedHashMap<>();
              for (ScenarioCatalog.Station spec : catalog.stations()) {
                StationEntity existing = stations.findByCode(spec.code());
                long stationId;
                if (existing != null) {
                  stationId = existing.id();
                } else {
                  stationId =
                      stations.insert(
                          new StationEntity(
                              0,
                              spec.code(),
                              spec.name() + "-" + tag,
                              spec.area(),
                              spec.code(),
                              spec.capacity(),
                              null,
                              null,
                              0));
                  policies.insert(
                      new StationPolicyEntity(
                          0, stationId, spec.baseTarget(), 10, 20, 40, 10, null, null, 0));
                  createdStations.add(stationId);
                }
                stationIds.put(spec.code(), stationId);
                initial.put(stationId, spec.initialBikes());
              }
              inventory.initializeRoundInventory(runId, initial, START);
            });
  }

  @AfterEach
  void tearDown() {
    execution.setSessionLockWaitTimeoutSeconds(0);
    if (runId > 0) {
      jdbc.update("DELETE FROM operation_log WHERE run_id = ?", runId);
      jdbc.update("DELETE FROM operation_log WHERE request_id LIKE 't18-%'");
      jdbc.update("DELETE FROM operation_log WHERE dedup_key LIKE '%:t18-%'");
      jdbc.update("DELETE FROM inventory_movement WHERE run_id = ?", runId);
      jdbc.update(
          "DELETE FROM batch_failure WHERE batch_id IN ("
              + "SELECT eb.id FROM execution_batch eb"
              + " JOIN dispatch_trip tr ON tr.id = eb.trip_id"
              + " JOIN dispatch_plan p ON p.id = tr.plan_id WHERE p.run_id = ?)",
          runId);
      jdbc.update(
          "DELETE FROM execution_batch WHERE trip_id IN ("
              + "SELECT tr.id FROM dispatch_trip tr"
              + " JOIN dispatch_plan p ON p.id = tr.plan_id WHERE p.run_id = ?)",
          runId);
      jdbc.update("DELETE FROM reversal WHERE run_id = ?", runId);
      jdbc.update(
          "DELETE FROM trip_allocation WHERE trip_id IN ("
              + "SELECT tr.id FROM dispatch_trip tr"
              + " JOIN dispatch_plan p ON p.id = tr.plan_id WHERE p.run_id = ?)",
          runId);
      jdbc.update(
          "DELETE FROM dispatch_trip WHERE plan_id IN ("
              + "SELECT id FROM dispatch_plan WHERE run_id = ?)",
          runId);
      jdbc.update("DELETE FROM dispatch_plan WHERE run_id = ?", runId);
      jdbc.update("DELETE FROM dispatch_task WHERE run_id = ?", runId);
      jdbc.update("DELETE FROM station_inventory WHERE run_id = ?", runId);
      jdbc.update("DELETE FROM dispatch_truck WHERE run_id = ?", runId);
      jdbc.update("DELETE FROM simulation_run WHERE id = ?", runId);
    }
    for (long id : createdStations) {
      jdbc.update("DELETE FROM station_policy WHERE station_id = ?", id);
      jdbc.update("DELETE FROM station WHERE id = ?", id);
    }
    createdStations.clear();
    stationIds.clear();
    if (previousActiveRunId != null) {
      jdbc.update("UPDATE simulation_run SET active_slot = 1 WHERE id = ?", previousActiveRunId);
      previousActiveRunId = null;
    }
  }

  @Test
  void executesLoadAndMultiStopUnloadInSeparateTransactionsAndSettlesPlan() throws Exception {
    // EXE-01 + EXE-02: 单车合趟 10 辆（首站 6 辆 + 次站 4 辆），装车与两站卸车分别独立提交，最终方案 SUCCESS。
    Fixture f = prepareTwoStopMergedTrip();

    DispatchPlanEntity pendingPlan = plans.findById(f.planId);
    assertThat(pendingPlan.state()).isEqualTo("PENDING");
    assertThat(pendingPlan.claimed()).isEqualTo(10);
    assertThat(pendingPlan.delivered()).isZero();

    // 1. 仅到达装车时刻：LOAD 提交，方案进入 EXECUTING，趟次 DEPARTED，车辆载货 10 辆，卸车尚未发生
    execution.executeDueBatches(runId, f.loadBatch.dueAt(), REAL_NOW);
    assertThat(batches.findById(f.loadBatch.id()).state()).isEqualTo("SUCCESS");
    assertThat(batches.findById(f.unload1.id()).state()).isEqualTo("PENDING");
    assertThat(batches.findById(f.unload2.id()).state()).isEqualTo("PENDING");
    assertThat(plans.findById(f.planId).state()).isEqualTo("EXECUTING");
    assertThat(trips.findById(f.tripId).state()).isEqualTo("DEPARTED");
    assertThat(trucks.findById(f.truckId).cargo()).isEqualTo(10);
    assertConservation();

    // 2. 到达第一站卸车时刻：仅第一站提交 6 辆，第二站仍 PENDING
    execution.executeDueBatches(runId, f.unload1.dueAt(), REAL_NOW.plusSeconds(10));
    assertThat(batches.findById(f.unload1.id()).state()).isEqualTo("SUCCESS");
    assertThat(batches.findById(f.unload2.id()).state()).isEqualTo("PENDING");
    assertThat(plans.findById(f.planId).delivered()).isEqualTo(6);
    assertThat(plans.findById(f.planId).state()).isEqualTo("EXECUTING");
    assertThat(trucks.findById(f.truckId).cargo()).isEqualTo(4);
    assertThat(tasks.findById(f.task1Id).state()).isEqualTo("COMPLETED");
    assertThat(json.readTree(tasks.findById(f.task1Id).snapshot()).path("closedSimAt").asText())
        .isEqualTo(f.unload1.dueAt().toString());
    assertThat(tasks.findById(f.task2Id).state()).isEqualTo("EXECUTING");
    assertConservation();

    // 3. 到达第二站卸车时刻：第二站提交 4 辆，趟次 COMPLETED，车辆回 IDLE，方案结算 SUCCESS 并写终态快照
    execution.executeDueBatches(runId, f.unload2.dueAt(), REAL_NOW.plusSeconds(20));
    assertThat(batches.findById(f.unload2.id()).state()).isEqualTo("SUCCESS");
    DispatchTripEntity completedTrip = trips.findById(f.tripId);
    assertThat(completedTrip.state()).isEqualTo("COMPLETED");
    assertThat(completedTrip.activeTruckId()).isNull();
    assertThat(completedTrip.traveledM()).isEqualTo(completedTrip.distanceM());
    assertThat(trucks.findById(f.truckId).state()).isEqualTo("IDLE");
    assertThat(trucks.findById(f.truckId).cargo()).isZero();
    assertThat(tasks.findById(f.task2Id).state()).isEqualTo("COMPLETED");

    DispatchPlanEntity settled = plans.findById(f.planId);
    assertThat(settled.state()).isEqualTo("SUCCESS");
    assertThat(settled.delivered()).isEqualTo(10);
    assertThat(settled.finishAt()).isEqualTo(f.unload2.dueAt());
    var snapshot = json.readTree(settled.snapshot());
    assertThat(snapshot.path("throughMovementId").asLong()).isPositive();
    assertThat(snapshot.path("finalStations").isArray()).isTrue();
    assertThat(snapshot.path("finalStations")).isNotEmpty();
    assertConservation();
  }

  @Test
  void retriesOnlySecondUnloadAfterRealMySqlLockWaitTimeoutWithoutReplayingFirstStopOrLoad()
      throws Exception {
    // EXE-03: 真实 MySQL 锁等待超时仅影响第二站卸车，释放锁后重试成功，首站与来源站不重复变动，最终送达 10 辆。
    Fixture f = prepareTwoStopMergedTrip();

    execution.executeDueBatches(runId, f.loadBatch.dueAt(), REAL_NOW);
    execution.executeDueBatches(runId, f.unload1.dueAt(), REAL_NOW.plusSeconds(5));
    int pickupOnHandAfterLoad = stocks.findByRunIdAndStationId(runId, f.pickupStationId).onHand();
    int stop1OnHandAfterUnload = stocks.findByRunIdAndStationId(runId, f.stop1StationId).onHand();

    // 用第二条真实 JDBC 连接锁定第二站 station_inventory 行，制造真实 MySQL 1205 锁等待超时
    try (Connection blocker = dataSource.getConnection()) {
      blocker.setAutoCommit(false);
      try (var ps =
          blocker.prepareStatement(
              "SELECT on_hand FROM station_inventory WHERE run_id = ? AND station_id = ? FOR UPDATE")) {
        ps.setLong(1, runId);
        ps.setLong(2, f.stop2StationId);
        ps.executeQuery().close();
      }
      execution.executeDueBatches(runId, f.unload2.dueAt(), REAL_NOW.plusSeconds(10));
      blocker.rollback();
    }

    ExecutionBatchEntity waitingRetry = batches.findById(f.unload2.id());
    assertThat(waitingRetry.state()).isEqualTo("RETRY_WAIT");
    assertThat(waitingRetry.retryCount()).isZero();
    assertThat(waitingRetry.retryAt()).isNotNull();
    assertThat(failures.findByBatchId(f.unload2.id()))
        .extracting(BatchFailureEntity::attemptNo)
        .containsExactly(0);
    assertThat(failures.findByBatchId(f.unload2.id()).getFirst().retryable()).isTrue();
    assertThat(stocks.findByRunIdAndStationId(runId, f.pickupStationId).onHand())
        .isEqualTo(pickupOnHandAfterLoad);
    assertThat(stocks.findByRunIdAndStationId(runId, f.stop1StationId).onHand())
        .isEqualTo(stop1OnHandAfterUnload);
    assertThat(trucks.findById(f.truckId).cargo()).isEqualTo(4);
    assertConservation();

    // 释放锁后，到达退避时刻自动重试，仅重试第二站并成功结算
    int retried =
        retry.processDueRetries(runId, f.unload2.dueAt().plusSeconds(10), REAL_NOW.plusSeconds(20));
    assertThat(retried).isEqualTo(1);
    assertThat(batches.findById(f.unload2.id()).state()).isEqualTo("SUCCESS");
    assertThat(batches.findById(f.unload2.id()).retryCount()).isEqualTo(1);
    assertThat(stocks.findByRunIdAndStationId(runId, f.pickupStationId).onHand())
        .isEqualTo(pickupOnHandAfterLoad);
    assertThat(stocks.findByRunIdAndStationId(runId, f.stop1StationId).onHand())
        .isEqualTo(stop1OnHandAfterUnload);
    assertThat(plans.findById(f.planId).state()).isEqualTo("SUCCESS");
    assertThat(plans.findById(f.planId).delivered()).isEqualTo(10);
    assertThat(movements.findByBatchId(f.loadBatch.id())).isNotNull();
    assertThat(movements.findByBatchId(f.unload1.id())).isNotNull();
    assertThat(movements.findByBatchId(f.unload2.id())).isNotNull();
    assertConservation();
  }

  @Test
  void exhaustsAutoAndManualRetriesAfterFourAttemptsAndFreezesBlockedTruckWithCargoAndReservation()
      throws Exception {
    // EXE-04: 第二站持续真实锁超时，首次(0) + 交替自动(1) + 人工(2) + 自动(3) 后耗尽，再试返回 409/4001；
    // 方案 PARTIAL_SUCCESS，车辆与趟次 BLOCKED，4 辆载货及目的站 4 辆预留完整保留且通过恢复核对。
    Fixture f = prepareTwoStopMergedTrip();
    execution.executeDueBatches(runId, f.loadBatch.dueAt(), REAL_NOW);
    execution.executeDueBatches(runId, f.unload1.dueAt(), REAL_NOW.plusSeconds(5));

    try (Connection blocker = dataSource.getConnection()) {
      blocker.setAutoCommit(false);
      try (var ps =
          blocker.prepareStatement(
              "SELECT on_hand FROM station_inventory WHERE run_id = ? AND station_id = ? FOR UPDATE")) {
        ps.setLong(1, runId);
        ps.setLong(2, f.stop2StationId);
        ps.executeQuery().close();
      }
      // attempt 0 (initial)
      execution.executeDueBatches(runId, f.unload2.dueAt(), REAL_NOW.plusSeconds(10));
      // attempt 1 (auto retry at REAL_NOW + 20s -> sets retryAt = REAL_NOW + 35s)
      assertThat(
              retry.processDueRetries(
                  runId, f.unload2.dueAt().plusSeconds(5), REAL_NOW.plusSeconds(20)))
          .isEqualTo(1);
      // 未到达退避时刻（REAL_NOW + 30s < REAL_NOW + 35s）人工重试必须拒绝 409/2003
      assertThatThrownBy(
              () ->
                  retry.retryManually(
                      f.unload2.id(),
                      adminId,
                      "t18-manual-too-early",
                      "t18-manual-key-early",
                      REAL_NOW.plusSeconds(30)))
          .isInstanceOfSatisfying(
              ApiException.class,
              error -> {
                assertThat(error.httpStatus()).isEqualTo(409);
                assertThat(error.code()).isEqualTo(2003);
              });
      // attempt 2 (manual retry after retryAt = REAL_NOW + 35s)
      var manualOutcome =
          retry.retryManually(
              f.unload2.id(),
              adminId,
              "t18-manual-2",
              "t18-manual-key-2",
              REAL_NOW.plusSeconds(40));
      assertThat(manualOutcome.batchState()).isEqualTo("RETRY_WAIT");
      assertThat(manualOutcome.retryCount()).isEqualTo(2);
      // 同一幂等键重放不得增加 retryCount
      var replayedManual =
          retry.retryManually(
              f.unload2.id(),
              adminId,
              "t18-manual-2-replay",
              "t18-manual-key-2",
              REAL_NOW.plusSeconds(45));
      assertThat(replayedManual.retryCount()).isEqualTo(2);
      // attempt 3 (final auto retry -> exhausts)
      assertThat(
              retry.processDueRetries(
                  runId, f.unload2.dueAt().plusSeconds(10), REAL_NOW.plusSeconds(100)))
          .isEqualTo(1);
      blocker.rollback();
    }

    ExecutionBatchEntity failed = batches.findById(f.unload2.id());
    assertThat(failed.state()).isEqualTo("FAILED");
    assertThat(failed.retryCount()).isEqualTo(3);
    assertThat(failures.findByBatchId(f.unload2.id()))
        .extracting(BatchFailureEntity::attemptNo)
        .containsExactly(0, 1, 2, 3);

    // 耗尽后人工再试必须返回 409/4001
    assertThatThrownBy(
            () ->
                retry.retryManually(
                    f.unload2.id(),
                    adminId,
                    "t18-manual-exhausted",
                    "t18-manual-key-exhausted",
                    REAL_NOW.plusSeconds(120)))
        .isInstanceOfSatisfying(
            ApiException.class,
            error -> {
              assertThat(error.httpStatus()).isEqualTo(409);
              assertThat(error.code()).isEqualTo(4001);
            });

    // 方案 PARTIAL_SUCCESS，趟次与车辆 BLOCKED，4 辆待处置载货与 4 辆目的站预留完整保留
    assertThat(plans.findById(f.planId).state()).isEqualTo("PARTIAL_SUCCESS");
    assertThat(plans.findById(f.planId).delivered()).isEqualTo(6);
    assertThat(trips.findById(f.tripId).state()).isEqualTo("BLOCKED");
    assertThat(trips.findById(f.tripId).activeTruckId()).isEqualTo(f.truckId);
    assertThat(trucks.findById(f.truckId).state()).isEqualTo("BLOCKED");
    assertThat(trucks.findById(f.truckId).cargo()).isEqualTo(4);
    assertThat(stocks.findByRunIdAndStationId(runId, f.stop2StationId).reservedIn()).isEqualTo(4);
    // 完整通过库存守恒与恢复一致性核对（720 守恒 + 故障车载货与未提交批次预留对齐）
    inventory.verifyRecoveryConsistency(runId);
  }

  @Test
  void allowsOnlyOneWinnerBetweenConcurrentAutoAndManualRetryAndRejectsSucceededBatch()
      throws Exception {
    // EXE-05: 同一到期 RETRY_WAIT 批次并发触发自动与人工重试，仅一方成功领取且 retryCount 只加 1；成功批次拒绝重试。
    Fixture f = prepareTwoStopMergedTrip();
    execution.executeDueBatches(runId, f.loadBatch.dueAt(), REAL_NOW);
    execution.executeDueBatches(runId, f.unload1.dueAt(), REAL_NOW.plusSeconds(5));

    try (Connection blocker = dataSource.getConnection()) {
      blocker.setAutoCommit(false);
      try (var ps =
          blocker.prepareStatement(
              "SELECT on_hand FROM station_inventory WHERE run_id = ? AND station_id = ? FOR UPDATE")) {
        ps.setLong(1, runId);
        ps.setLong(2, f.stop2StationId);
        ps.executeQuery().close();
      }
      execution.executeDueBatches(runId, f.unload2.dueAt(), REAL_NOW.plusSeconds(10));
      blocker.rollback();
    }

    CountDownLatch ready = new CountDownLatch(2);
    CountDownLatch start = new CountDownLatch(1);
    AtomicInteger winners = new AtomicInteger();
    ExecutorService pool = Executors.newFixedThreadPool(2);
    try {
      Future<Integer> autoFuture =
          pool.submit(
              () -> {
                ready.countDown();
                start.await();
                int count =
                    retry.processDueRetries(
                        runId, f.unload2.dueAt().plusSeconds(10), REAL_NOW.plusSeconds(30));
                winners.addAndGet(count);
                return count;
              });
      Future<Boolean> manualFuture =
          pool.submit(
              () -> {
                ready.countDown();
                start.await();
                try {
                  retry.retryManually(
                      f.unload2.id(),
                      adminId,
                      "t18-race-manual",
                      "t18-race-key",
                      REAL_NOW.plusSeconds(30));
                  winners.incrementAndGet();
                  return true;
                } catch (ApiException conflict) {
                  assertThat(conflict.httpStatus()).isEqualTo(409);
                  assertThat(conflict.code()).isEqualTo(2003);
                  return false;
                }
              });
      assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
      start.countDown();
      autoFuture.get(30, TimeUnit.SECONDS);
      manualFuture.get(30, TimeUnit.SECONDS);
    } finally {
      pool.shutdownNow();
    }

    assertThat(winners.get()).isEqualTo(1);
    ExecutionBatchEntity done = batches.findById(f.unload2.id());
    assertThat(done.state()).isEqualTo("SUCCESS");
    assertThat(done.retryCount()).isEqualTo(1);
    assertConservation();

    // 成功批次拒绝再次重试
    assertThatThrownBy(
            () ->
                retry.retryManually(
                    f.unload2.id(),
                    adminId,
                    "t18-retry-succeeded",
                    "t18-retry-succeeded-key",
                    REAL_NOW.plusSeconds(40)))
        .isInstanceOfSatisfying(
            ApiException.class,
            error -> {
              assertThat(error.httpStatus()).isEqualTo(409);
              assertThat(error.code()).isEqualTo(2003);
            });
  }

  @Test
  void reconcilesCommittedBatchAfterSimulatedCrashWithoutDuplicateMovement() throws Exception {
    // EXE-07: 卸车流水已提交但批次仍停留在 PROCESSING（模拟进程崩溃），恢复后补齐状态且同批次仅有一笔流水。
    Fixture f = prepareTwoStopMergedTrip();
    execution.executeDueBatches(runId, f.loadBatch.dueAt(), REAL_NOW);
    execution.executeDueBatches(runId, f.unload1.dueAt(), REAL_NOW.plusSeconds(5));

    // 手动将第二站置为 PROCESSING 并先写入实物流水，模拟提交后进程中断尚未推进批次/趟次/方案状态
    assertThat(batches.claim(f.unload2.id(), batches.findById(f.unload2.id()).version()))
        .isEqualTo(1);
    inventory.commitUnload(
        runId,
        f.unload2.id(),
        f.stop2StationId,
        f.truckId,
        f.unload2.quantity(),
        f.unload2.dueAt());
    assertThat(batches.findById(f.unload2.id()).state()).isEqualTo("PROCESSING");

    // 恢复核对：发现流水已提交，直接补齐批次、任务、趟次与方案终态，绝不产生重复流水
    execution.recoverProcessingBatches(
        runId, f.unload2.dueAt().plusSeconds(1), REAL_NOW.plusSeconds(15));
    assertThat(batches.findById(f.unload2.id()).state()).isEqualTo("SUCCESS");
    assertThat(trips.findById(f.tripId).state()).isEqualTo("COMPLETED");
    assertThat(plans.findById(f.planId).state()).isEqualTo("SUCCESS");
    assertThat(plans.findById(f.planId).delivered()).isEqualTo(10);
    assertThat(
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM inventory_movement WHERE batch_id = ?",
                Long.class,
                f.unload2.id()))
        .isEqualTo(1L);
    inventory.verifyRecoveryConsistency(runId);
  }

  @Test
  void recoversUncommittedProcessingBatchIntoRetryWaitWithFailureRecord() {
    Fixture f = prepareTwoStopMergedTrip();
    execution.executeDueBatches(runId, f.loadBatch.dueAt(), REAL_NOW);
    assertThat(batches.claim(f.unload1.id(), batches.findById(f.unload1.id()).version()))
        .isEqualTo(1);
    assertThat(batches.findById(f.unload1.id()).state()).isEqualTo("PROCESSING");

    // 无对应实物流水的 PROCESSING 批次恢复后退回 RETRY_WAIT，并登记 attemptNo=0 的失败记录
    execution.recoverProcessingBatches(runId, f.unload1.dueAt(), REAL_NOW.plusSeconds(5));
    ExecutionBatchEntity recovered = batches.findById(f.unload1.id());
    assertThat(recovered.state()).isEqualTo("RETRY_WAIT");
    assertThat(recovered.retryCount()).isZero();
    assertThat(failures.findByBatchId(f.unload1.id()))
        .extracting(BatchFailureEntity::attemptNo)
        .containsExactly(0);
    inventory.verifyRecoveryConsistency(runId);
  }

  @Test
  void schedulesAndExecutesRealTripEndToEndThroughSchedulingAndBatchServices() throws Exception {
    long s01 = stationIds.get("S01");
    long s02 = stationIds.get("S02");
    StationPolicyEntity p2 = policies.findByStationId(s02);
    StationInventoryEntity st1 = stocks.findByRunIdAndStationId(runId, s01);
    StationInventoryEntity st2 = stocks.findByRunIdAndStationId(runId, s02);
    int delta = st2.onHand() - (p2.baseTarget() - 6);
    jdbc.update(
        "UPDATE station_inventory SET on_hand = ? WHERE run_id = ? AND station_id = ?",
        p2.baseTarget() - 6,
        runId,
        s02);
    jdbc.update(
        "UPDATE station_inventory SET on_hand = ? WHERE run_id = ? AND station_id = ?",
        st1.onHand() + delta,
        runId,
        s01);
    trucks.insert(
        new DispatchTruckEntity(
            0, runId, "T1", "WEST", 20, true, "IDLE", "S01", 0, START, null, null, 0));
    long taskId = insertRealtimeTask(s02, 6, "HIGH");

    long cycleNo = Math.floorDiv(START.toEpochSecond(UTC), 60);
    var scheduled = scheduling.scheduleCycle(runId, cycleNo, START, 0);
    assertThat(scheduled.planId()).isNotNull();
    assertThat(scheduled.claimed()).isEqualTo(6);

    DispatchTripEntity trip = trips.findByPlanId(scheduled.planId()).getFirst();
    List<ExecutionBatchEntity> tripBatches = batches.findByTripId(trip.id());
    assertThat(tripBatches).hasSize(2);
    execution.executeDueBatches(runId, tripBatches.get(0).dueAt(), REAL_NOW);
    execution.executeDueBatches(runId, tripBatches.get(1).dueAt(), REAL_NOW.plusSeconds(10));

    assertThat(plans.findById(scheduled.planId()).state()).isEqualTo("SUCCESS");
    assertThat(plans.findById(scheduled.planId()).delivered()).isEqualTo(6);
    assertThat(tasks.findById(taskId).state()).isEqualTo("COMPLETED");
    inventory.verifyRecoveryConsistency(runId);
  }

  private Fixture prepareTwoStopMergedTrip() {
    // 构造 1 趟 10 辆两站合趟：S01 装车 10 辆 -> S02 卸车 6 辆 -> S03 卸车 4 辆，完全满足 EXE-02/03/04/05/07。
    long s01 = stationIds.get("S01");
    long s02 = stationIds.get("S02");
    long s03 = stationIds.get("S03");
    adjustStockForTwoStopMerge(s01, s02, s03);

    long truckId =
        trucks.insert(
            new DispatchTruckEntity(
                0, runId, "T1", "WEST", 20, true, "IDLE", "S01", 0, START, null, null, 0));

    long task1 = insertRealtimeTask(s02, 6, "HIGH");
    long task2 = insertRealtimeTask(s03, 4, "HIGH");

    LocalDateTime loadDue = START.plusSeconds(150);
    LocalDateTime unload1Due = START.plusSeconds(330);
    LocalDateTime unload2Due = START.plusSeconds(480);

    long planId =
        new TransactionTemplate(transactions)
            .execute(
                status -> {
                  inventory.reservePickupAndDropoff(runId, s01, 10, Map.of(s02, 6, s03, 4), START);
                  var baselineNode =
                      json.createObjectNode()
                          .put("baselineAt", START.toInstant(UTC).toString())
                          .put("afterMovementId", 0);
                  baselineNode
                      .putArray("stations")
                      .add(
                          json.createObjectNode()
                              .put("stationId", s01)
                              .put("stationName", "S01")
                              .put("onHand", stocks.findByRunIdAndStationId(runId, s01).onHand())
                              .put("effectiveTarget", policies.findByStationId(s01).baseTarget())
                              .put("gap", 0))
                      .add(
                          json.createObjectNode()
                              .put("stationId", s02)
                              .put("stationName", "S02")
                              .put("onHand", stocks.findByRunIdAndStationId(runId, s02).onHand())
                              .put("effectiveTarget", policies.findByStationId(s02).baseTarget())
                              .put("gap", 6))
                      .add(
                          json.createObjectNode()
                              .put("stationId", s03)
                              .put("stationName", "S03")
                              .put("onHand", stocks.findByRunIdAndStationId(runId, s03).onHand())
                              .put("effectiveTarget", policies.findByStationId(s03).baseTarget())
                              .put("gap", 4));
                  String baselineSnapshot = baselineNode.toString();
                  long pId =
                      plans.insert(
                          new DispatchPlanEntity(
                              0,
                              runId,
                              "t18-plan-" + UUID.randomUUID(),
                              Math.floorDiv(START.toEpochSecond(UTC), 60),
                              0,
                              "PATROL",
                              "PENDING",
                              10,
                              0,
                              START,
                              null,
                              false,
                              0,
                              baselineSnapshot,
                              null,
                              null,
                              0));
                  var routeNode =
                      json.createObjectNode()
                          .put("scenarioVersion", catalog.scenarioVersion())
                          .put("pickupNodeCode", "S01")
                          .put("pickupNodeIndex", 0)
                          .put("distanceM", 900)
                          .put("departAt", START.toInstant(UTC).toString())
                          .put("pickupArriveAt", START.toInstant(UTC).toString())
                          .put("loadFinishAt", loadDue.toInstant(UTC).toString());
                  routeNode.putArray("nodeIds").add("S01").add("J01").add("S02").add("S03");
                  routeNode.putArray("edgeLengthsM").add(200).add(300).add(400);
                  routeNode
                      .putArray("stops")
                      .add(
                          json.createObjectNode()
                              .put("stopNo", 1)
                              .put("stationId", s02)
                              .put("nodeId", "S02")
                              .put("nodeIndex", 2)
                              .put("quantity", 6)
                              .put("arriveAt", START.plusSeconds(240).toInstant(UTC).toString())
                              .put("unloadFinishAt", unload1Due.toInstant(UTC).toString()))
                      .add(
                          json.createObjectNode()
                              .put("stopNo", 2)
                              .put("stationId", s03)
                              .put("nodeId", "S03")
                              .put("nodeIndex", 3)
                              .put("quantity", 4)
                              .put("arriveAt", START.plusSeconds(420).toInstant(UTC).toString())
                              .put("unloadFinishAt", unload2Due.toInstant(UTC).toString()));
                  String routeJson = routeNode.toString();
                  long tripId =
                      trips.insert(
                          new DispatchTripEntity(
                              0,
                              pId,
                              1,
                              truckId,
                              truckId,
                              s01,
                              "RESERVED",
                              10,
                              null,
                              unload2Due,
                              null,
                              900,
                              0,
                              routeJson,
                              null,
                              null,
                              0));
                  allocations.insert(
                      new cn.campusbike.dispatch.persistence.TripAllocationEntity(
                          0, tripId, task1, task1, s02, 1, 6, 0, unload1Due, null, null, 0));
                  allocations.insert(
                      new cn.campusbike.dispatch.persistence.TripAllocationEntity(
                          0, tripId, task2, task2, s03, 2, 4, 0, unload2Due, null, null, 0));
                  batches.insert(
                      new ExecutionBatchEntity(
                          0, tripId, "LOAD", 0, s01, 10, loadDue, "PENDING", 0, null, 0, null, null,
                          null, 0));
                  batches.insert(
                      new ExecutionBatchEntity(
                          0,
                          tripId,
                          "UNLOAD",
                          1,
                          s02,
                          6,
                          unload1Due,
                          "PENDING",
                          0,
                          null,
                          0,
                          null,
                          null,
                          null,
                          0));
                  batches.insert(
                      new ExecutionBatchEntity(
                          0,
                          tripId,
                          "UNLOAD",
                          2,
                          s03,
                          4,
                          unload2Due,
                          "PENDING",
                          0,
                          null,
                          0,
                          null,
                          null,
                          null,
                          0));
                  tasks.claim(task1, truckId, 0);
                  tasks.updateClaimedPending(task1, 6, 1);
                  tasks.claim(task2, truckId, 0);
                  tasks.updateClaimedPending(task2, 4, 1);
                  trucks.updateRuntime(truckId, "TO_PICKUP", "S01", 0, unload2Due, 0);
                  return pId;
                });

    DispatchTripEntity trip = trips.findByPlanId(planId).getFirst();
    List<ExecutionBatchEntity> tripBatches = batches.findByTripId(trip.id());
    return new Fixture(
        planId,
        trip.id(),
        truckId,
        s01,
        s02,
        s03,
        task1,
        task2,
        tripBatches.get(0),
        tripBatches.get(1),
        tripBatches.get(2));
  }

  private void adjustStockForTwoStopMerge(long pickupId, long stop1Id, long stop2Id) {
    // 将 S02 降至 baseTarget-6、S03 降至 baseTarget-4，并将差额 10 辆转移至 S01，保持全校 720 守恒。
    // 同时确保其他站点没有多余余量干扰来源选择。
    StationPolicyEntity p1 = policies.findByStationId(stop1Id);
    StationPolicyEntity p2 = policies.findByStationId(stop2Id);
    StationInventoryEntity st0 = stocks.findByRunIdAndStationId(runId, pickupId);
    StationInventoryEntity st1 = stocks.findByRunIdAndStationId(runId, stop1Id);
    StationInventoryEntity st2 = stocks.findByRunIdAndStationId(runId, stop2Id);
    int target1 = p1.baseTarget() - 6;
    int target2 = p2.baseTarget() - 4;
    int delta1 = st1.onHand() - target1;
    int delta2 = st2.onHand() - target2;
    jdbc.update(
        "UPDATE station_inventory SET on_hand = ? WHERE run_id = ? AND station_id = ?",
        target1,
        runId,
        stop1Id);
    jdbc.update(
        "UPDATE station_inventory SET on_hand = ? WHERE run_id = ? AND station_id = ?",
        target2,
        runId,
        stop2Id);
    jdbc.update(
        "UPDATE station_inventory SET on_hand = ? WHERE run_id = ? AND station_id = ?",
        st0.onHand() + delta1 + delta2,
        runId,
        pickupId);
    assertConservation();
  }

  private long insertRealtimeTask(long stationId, int qty, String urgency) {
    StationInventoryEntity stock = stocks.findByRunIdAndStationId(runId, stationId);
    StationPolicyEntity policy = policies.findByStationId(stationId);
    int priority = "HIGH".equals(urgency) ? 2 : 4;
    String snapshot =
        json.createObjectNode()
            .put("simAt", START.toString())
            .put("onHand", stock.onHand())
            .put("target", policy.baseTarget())
            .put("movementId", 0)
            .toString();
    return tasks.insert(
        new DispatchTaskEntity(
            0,
            runId,
            "RT:" + stationId + ":" + UUID.randomUUID(),
            null,
            1,
            "PATROL",
            "REPLENISH",
            "THRESHOLD",
            stationId,
            null,
            null,
            priority,
            null,
            urgency,
            "WAITING",
            qty,
            0,
            0,
            null,
            false,
            START,
            0,
            snapshot,
            null,
            null,
            0));
  }

  private void assertConservation() {
    long total = stocks.sumOnHandByRunId(runId) + trucks.sumCargoByRunId(runId);
    assertThat(total).isEqualTo(720L);
  }

  private record Fixture(
      long planId,
      long tripId,
      long truckId,
      long pickupStationId,
      long stop1StationId,
      long stop2StationId,
      long task1Id,
      long task2Id,
      ExecutionBatchEntity loadBatch,
      ExecutionBatchEntity unload1,
      ExecutionBatchEntity unload2) {}
}
