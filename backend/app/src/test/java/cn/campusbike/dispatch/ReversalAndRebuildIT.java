package cn.campusbike.dispatch;

import static java.time.ZoneOffset.UTC;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cn.campusbike.campus.domain.ScenarioCatalog;
import cn.campusbike.campus.persistence.StationEntity;
import cn.campusbike.campus.persistence.StationMapper;
import cn.campusbike.campus.persistence.StationPolicyMapper;
import cn.campusbike.dispatch.application.BatchExecutionService;
import cn.campusbike.dispatch.application.DispatchSchedulingService;
import cn.campusbike.dispatch.application.ReversalService;
import cn.campusbike.dispatch.application.ReversalService.ReversalCommand;
import cn.campusbike.dispatch.persistence.DispatchPlanEntity;
import cn.campusbike.dispatch.persistence.DispatchPlanMapper;
import cn.campusbike.dispatch.persistence.DispatchTaskEntity;
import cn.campusbike.dispatch.persistence.DispatchTaskMapper;
import cn.campusbike.dispatch.persistence.DispatchTripEntity;
import cn.campusbike.dispatch.persistence.DispatchTripMapper;
import cn.campusbike.dispatch.persistence.ExecutionBatchEntity;
import cn.campusbike.dispatch.persistence.ExecutionBatchMapper;
import cn.campusbike.dispatch.persistence.ReversalEntity;
import cn.campusbike.dispatch.persistence.ReversalMapper;
import cn.campusbike.dispatch.persistence.TripAllocationEntity;
import cn.campusbike.dispatch.persistence.TripAllocationMapper;
import cn.campusbike.http.ApiException;
import cn.campusbike.http.ErrorCode;
import cn.campusbike.inventory.application.InventoryService;
import cn.campusbike.inventory.persistence.DispatchTruckEntity;
import cn.campusbike.inventory.persistence.DispatchTruckMapper;
import cn.campusbike.inventory.persistence.InventoryMovementEntity;
import cn.campusbike.inventory.persistence.InventoryMovementMapper;
import cn.campusbike.inventory.persistence.StationInventoryEntity;
import cn.campusbike.inventory.persistence.StationInventoryMapper;
import cn.campusbike.reporting.application.PlanEffectsService;
import cn.campusbike.simulation.application.RoundRebuildService;
import cn.campusbike.simulation.application.RoundRebuildService.RebuildCommand;
import cn.campusbike.simulation.application.ScenarioBootstrapService;
import cn.campusbike.simulation.application.SimulationClockCoordinator;
import cn.campusbike.simulation.application.TransportVersionCalculator;
import cn.campusbike.simulation.domain.SimulationState;
import cn.campusbike.simulation.domain.SimulationState.Mode;
import cn.campusbike.simulation.persistence.SimulationRunEntity;
import cn.campusbike.simulation.persistence.SimulationRunMapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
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
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

/**
 * 任务/方案撤销、并发反向补偿、合趟单任务撤销、模式切换旧授权失效与场景重建的真实 MySQL 8 集成测试。
 *
 * <p>覆盖 SAFE-02、SAFE-04、SAFE-05、SAFE-07、SAFE-08、SIM-08。
 */
@SpringBootTest
@ActiveProfiles("integration")
class ReversalAndRebuildIT {
  private static final Instant REAL_NOW = Instant.parse("2026-12-21T06:00:00Z");

  @Autowired private ScenarioCatalog catalog;
  @Autowired private ScenarioBootstrapService bootstrap;
  @Autowired private SimulationClockCoordinator coordinator;
  @Autowired private RoundRebuildService rebuildService;
  @Autowired private TransportVersionCalculator transportVersions;
  @Autowired private ReversalService reversalService;
  @Autowired private DispatchSchedulingService scheduling;
  @Autowired private BatchExecutionService execution;
  @Autowired private InventoryService inventory;
  @Autowired private PlanEffectsService planEffects;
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
  @Autowired private ReversalMapper reversals;
  @Autowired private InventoryMovementMapper movements;
  @Autowired private JdbcTemplate jdbc;
  @Autowired private ObjectMapper json;

  private final List<Long> createdRunIds = new ArrayList<>();
  private final Map<String, Long> stationIds = new HashMap<>();
  private boolean seededCampus;
  private Long previousActiveRunId;
  private long runId;
  private long adminId;
  private LocalDateTime baseSimAt;

  @BeforeEach
  void setUp() {
    adminId =
        jdbc.queryForObject(
            "SELECT id FROM admin_account WHERE username = 'admin' LIMIT 1", Long.class);
    var active = runs.findActive();
    if (active != null) {
      previousActiveRunId = active.id();
      jdbc.update("UPDATE simulation_run SET active_slot = NULL WHERE id = ?", previousActiveRunId);
    }
    if (stations.findByCode("S01") == null) {
      seededCampus = true;
      long seededRunId = bootstrap.bootstrapIfEmpty();
      createdRunIds.add(seededRunId);
      runId = seededRunId;
    } else {
      seededCampus = false;
      Instant startAt = OffsetDateTime.parse(catalog.defaultStartAt()).toInstant();
      var snapshot = bootstrap.prepareStandardRound(startAt);
      runId = bootstrap.initializeStandardRound(snapshot);
      createdRunIds.add(runId);
    }
    for (ScenarioCatalog.Station spec : catalog.stations()) {
      StationEntity entity = stations.findByCode(spec.code());
      stationIds.put(spec.code(), entity.id());
    }
    jdbc.update("UPDATE simulation_run SET clock = 'RUNNING' WHERE id = ?", runId);
    baseSimAt = runs.findById(runId).simAt();
  }

  @AfterEach
  void tearDown() {
    // 清理测试中创建的所有轮次及关联数据（按外键反向顺序），避免污染其他集成测试。
    for (Long id : createdRunIds) {
      deleteRunCascade(id);
    }
    // 同步清理任何重建产生但未显式登记的非历史轮次。
    List<Long> extraRuns =
        jdbc.queryForList(
            previousActiveRunId == null
                ? "SELECT id FROM simulation_run"
                : "SELECT id FROM simulation_run WHERE id <> " + previousActiveRunId,
            Long.class);
    for (Long extraId : extraRuns) {
      deleteRunCascade(extraId);
    }
    if (seededCampus) {
      jdbc.update("DELETE FROM event_target");
      jdbc.update("DELETE FROM campus_event");
      jdbc.update("DELETE FROM station_policy");
      jdbc.update("DELETE FROM station");
    }
    if (previousActiveRunId != null) {
      jdbc.update("UPDATE simulation_run SET active_slot = 1 WHERE id = ?", previousActiveRunId);
    }
  }

  /** SAFE-04：同方案两趟（一趟已出发、一趟未出发），撤销后未发车释放预留，在途完成并停止余量，原流水完整保留。 */
  @Test
  void revokePlanSplitsDepartedAndReservedTrips() {
    long pickupId = stationIds.get("S01");
    long dest1Id = stationIds.get("S02");
    long dest2Id = stationIds.get("S03");
    List<DispatchTruckEntity> roundTrucks = listTrucks(runId);
    long truck1Id = roundTrucks.get(0).id();
    long truck2Id = roundTrucks.get(1).id();

    // 任务 1 需 12 辆，本趟仅认领 6 辆且已发车；任务 2 需 6 辆，尚未发车。
    long task1Id =
        insertTask(runId, dest1Id, null, "REPLENISH", "PATROL", 12, "EXECUTING", 6, truck1Id);
    long task2Id =
        insertTask(runId, dest2Id, null, "REPLENISH", "PATROL", 6, "CLAIMED", 6, truck2Id);

    long planId = insertPlan(runId, 1001L, 0L, "PATROL", "EXECUTING", 12, baseSimAt);
    long trip1Id =
        insertTrip(planId, 1, truck1Id, pickupId, "RESERVED", 6, dest1Id, "S01", "S02", baseSimAt);
    long trip2Id =
        insertTrip(planId, 2, truck2Id, pickupId, "RESERVED", 6, dest2Id, "S01", "S03", baseSimAt);
    insertAllocation(trip1Id, task1Id, dest1Id, 1, 6, baseSimAt.plusMinutes(5));
    insertAllocation(trip2Id, task2Id, dest2Id, 1, 6, baseSimAt.plusMinutes(5));
    long load1Id = insertBatch(trip1Id, "LOAD", 0, pickupId, 6, baseSimAt);
    insertBatch(trip1Id, "UNLOAD", 1, dest1Id, 6, baseSimAt.plusMinutes(5));
    insertBatch(trip2Id, "LOAD", 0, pickupId, 6, baseSimAt.plusMinutes(2));
    insertBatch(trip2Id, "UNLOAD", 1, dest2Id, 6, baseSimAt.plusMinutes(6));

    inventory.reservePickupAndDropoff(runId, pickupId, 6, Map.of(dest1Id, 6), baseSimAt);
    inventory.reservePickupAndDropoff(runId, pickupId, 6, Map.of(dest2Id, 6), baseSimAt);
    jdbc.update(
        "UPDATE dispatch_truck SET state = 'TO_PICKUP' WHERE id IN (?, ?)", truck1Id, truck2Id);

    // 推进趟次 1 完成装车（进入 DEPARTED）。
    execution.executeDueBatches(runId, baseSimAt, REAL_NOW);
    assertThat(batches.findById(load1Id).state()).isEqualTo("SUCCESS");
    assertThat(trips.findById(trip1Id).state()).isEqualTo("DEPARTED");
    assertThat(trips.findById(trip2Id).state()).isEqualTo("RESERVED");

    // 撤销方案（不申请补偿）。
    String key = "revoke-safe04-" + UUID.randomUUID();
    var summary =
        reversalService.revokePlan(
            planId, new ReversalCommand("停止多余派车", false, adminId, "req-safe04-1", key));
    assertThat(summary.state()).isEqualTo("CANCELLED");
    assertThat(summary.lineCount()).isEqualTo(1);

    // 同键同参重放返回一致结果；异参返回 409/2002。
    var replay =
        reversalService.revokePlan(
            planId, new ReversalCommand("停止多余派车", false, adminId, "req-safe04-2", key));
    assertThat(replay).isEqualTo(summary);
    assertThatThrownBy(
            () ->
                reversalService.revokePlan(
                    planId, new ReversalCommand("改为补偿", true, adminId, "req-safe04-3", key)))
        .isInstanceOf(ApiException.class)
        .extracting(ex -> ((ApiException) ex).code())
        .isEqualTo(ErrorCode.IDEMPOTENCY_CONFLICT.code());

    // 未发车趟次 2 已取消、预留释放、车 2 空闲、任务 2 取消。
    assertThat(trips.findById(trip2Id).state()).isEqualTo("CANCELLED");
    assertThat(trips.findById(trip2Id).activeTruckId()).isNull();
    assertThat(trucks.findById(truck2Id).state()).isEqualTo("IDLE");
    assertThat(tasks.findById(task2Id).state()).isEqualTo("CANCELLED");
    assertThat(stocks.findByRunIdAndStationId(runId, dest2Id).reservedIn()).isZero();
    assertThat(stocks.findByRunIdAndStationId(runId, pickupId).reservedOut()).isZero();

    // 已发车趟次 1 保持 DEPARTED，任务 1 置 cancel_requested=true。
    assertThat(trips.findById(trip1Id).state()).isEqualTo("DEPARTED");
    assertThat(tasks.findById(task1Id).cancelRequested()).isTrue();

    // 推进趟次 1 到达卸车：送达 6 辆后任务 1 直接进入 CANCELLED（停止剩余 6 辆，不回 WAITING），方案结算 PARTIAL_SUCCESS。
    execution.executeDueBatches(runId, baseSimAt.plusMinutes(5), REAL_NOW.plusSeconds(300));
    DispatchTaskEntity finishedTask1 = tasks.findById(task1Id);
    assertThat(finishedTask1.delivered()).isEqualTo(6);
    assertThat(finishedTask1.state()).isEqualTo("CANCELLED");
    assertThat(plans.findById(planId).state()).isEqualTo("PARTIAL_SUCCESS");
    assertThat(plans.findById(planId).delivered()).isEqualTo(6);
    assertThat(movements.findByBatchId(load1Id)).isNotNull();
    assertConservation720(runId);
  }

  /** SAFE-05：原分配送达 8 辆，并发两次全额补偿仅成功一次、另一次 409/4002；反向任务端到端执行并推进 reversal 至 COMPENSATED。 */
  @Test
  void concurrentFullCompensationAllowsOnlyOneAndExecutesReverse() throws Exception {
    long sourceId = stationIds.get("S01");
    long destId = stationIds.get("S02");
    List<DispatchTruckEntity> roundTrucks = listTrucks(runId);
    long truckId = roundTrucks.get(0).id();

    // 将仿真时刻推进至 09:00（非作息事件窗口）以避免 E1 活动事件叠加目标，并用真实骑行把 S02 对齐至基础目标。
    LocalDateTime quietSimAt = LocalDateTime.of(2026, 12, 21, 1, 0);
    jdbc.update("UPDATE simulation_run SET sim_at = ? WHERE id = ?", quietSimAt, runId);
    alignStationOnHandToTarget(destId, stationIds.get("S03"), quietSimAt);
    int sourceBeforeOrig = stocks.findByRunIdAndStationId(runId, sourceId).onHand();
    if (sourceBeforeOrig < 8) {
      applyRealRide(stationIds.get("S03"), sourceId, 8 - sourceBeforeOrig, quietSimAt);
    }

    long origTaskId =
        insertTask(runId, destId, null, "REPLENISH", "PATROL", 8, "CLAIMED", 8, truckId);
    long origPlanId = insertPlan(runId, 2001L, 0L, "PATROL", "PENDING", 8, quietSimAt);
    long origTripId =
        insertTrip(
            origPlanId, 1, truckId, sourceId, "RESERVED", 8, destId, "S01", "S02", quietSimAt);
    long origAllocId =
        insertAllocation(origTripId, origTaskId, destId, 1, 8, quietSimAt.plusMinutes(5));
    long origLoadId = insertBatch(origTripId, "LOAD", 0, sourceId, 8, quietSimAt);
    long origUnloadId = insertBatch(origTripId, "UNLOAD", 1, destId, 8, quietSimAt.plusMinutes(5));

    inventory.reservePickupAndDropoff(runId, sourceId, 8, Map.of(destId, 8), quietSimAt);
    jdbc.update("UPDATE dispatch_truck SET state = 'TO_PICKUP' WHERE id = ?", truckId);

    // 完成原送达 8 辆。
    execution.executeDueBatches(runId, quietSimAt, REAL_NOW);
    execution.executeDueBatches(runId, quietSimAt.plusMinutes(5), REAL_NOW.plusSeconds(300));
    assertThat(allocations.findById(origAllocId).delivered()).isEqualTo(8);
    assertThat(tasks.findById(origTaskId).state()).isEqualTo("COMPLETED");
    int sourceBeforeComp = stocks.findByRunIdAndStationId(runId, sourceId).onHand();
    int destBeforeComp = stocks.findByRunIdAndStationId(runId, destId).onHand();
    InventoryMovementEntity origLoadMove = movements.findByBatchId(origLoadId);
    InventoryMovementEntity origUnloadMove = movements.findByBatchId(origUnloadId);

    // 并发提交两次全额补偿（不同幂等键）。
    CountDownLatch ready = new CountDownLatch(2);
    CountDownLatch go = new CountDownLatch(1);
    AtomicInteger succeeded = new AtomicInteger();
    AtomicInteger exceeded = new AtomicInteger();
    List<String> winningKeys = java.util.Collections.synchronizedList(new ArrayList<>());

    ExecutorService pool = Executors.newFixedThreadPool(2);
    try {
      List<Future<?>> futures = new ArrayList<>();
      for (int i = 0; i < 2; i++) {
        String key = "comp-safe05-" + i + "-" + UUID.randomUUID();
        String reqId = "req-safe05-" + i;
        futures.add(
            pool.submit(
                () -> {
                  ready.countDown();
                  go.await(5, TimeUnit.SECONDS);
                  try {
                    var res =
                        reversalService.cancelTask(
                            origTaskId, new ReversalCommand("误调返还", true, adminId, reqId, key));
                    assertThat(res.state()).isEqualTo("COMPENSATING");
                    succeeded.incrementAndGet();
                    winningKeys.add(res.requestKey());
                  } catch (ApiException api) {
                    if (api.code() == ErrorCode.COMPENSATION_EXCEEDS_LIMIT.code()) {
                      exceeded.incrementAndGet();
                    } else {
                      throw api;
                    }
                  }
                  return null;
                }));
      }
      assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
      go.countDown();
      for (Future<?> f : futures) {
        f.get(15, TimeUnit.SECONDS);
      }
    } finally {
      pool.shutdownNow();
    }

    assertThat(succeeded.get()).isEqualTo(1);
    assertThat(exceeded.get()).isEqualTo(1);
    String winKey = winningKeys.getFirst();

    var detail = reversalService.getReversal(winKey);
    assertThat(detail.lines()).hasSize(1);
    var line = detail.lines().getFirst();
    assertThat(line.allocationId()).isEqualTo(origAllocId);
    assertThat(line.quantity()).isEqualTo(8);
    assertThat(line.compensated()).isZero();
    assertThat(line.state()).isEqualTo("COMPENSATING");
    long compTaskId = line.compensationTaskId();
    DispatchTaskEntity compTask = tasks.findById(compTaskId);
    assertThat(compTask.taskType()).isEqualTo("COMPENSATE");
    assertThat(compTask.source()).isEqualTo("COMPENSATION");
    assertThat(compTask.pickupId()).isEqualTo(destId);
    assertThat(compTask.stationId()).isEqualTo(sourceId);

    // 通过正常排程与批次执行推进反向补偿任务至完成。
    LocalDateTime cycleAt = quietSimAt.plusMinutes(6);
    jdbc.update("UPDATE simulation_run SET sim_at = ? WHERE id = ?", cycleAt, runId);
    long cycleNo = Math.floorDiv(cycleAt.toEpochSecond(UTC), 60);
    var scheduled = scheduling.scheduleCycle(runId, cycleNo, cycleAt, 0L);
    assertThat(scheduled.planId()).isNotNull();
    assertThat(scheduled.claimed()).isEqualTo(8);
    assertThat(plans.findById(scheduled.planId()).source()).isEqualTo("COMPENSATION");

    // 推进装车与卸车完成。
    execution.executeDueBatches(runId, cycleAt.plusMinutes(20), REAL_NOW.plusSeconds(1200));
    execution.executeDueBatches(runId, cycleAt.plusMinutes(40), REAL_NOW.plusSeconds(2400));

    var afterDetail = reversalService.getReversal(winKey);
    assertThat(afterDetail.lines().getFirst().compensated()).isEqualTo(8);
    assertThat(afterDetail.lines().getFirst().state()).isEqualTo("COMPENSATED");
    assertThat(stocks.findByRunIdAndStationId(runId, sourceId).onHand())
        .isEqualTo(sourceBeforeComp + 8);
    assertThat(stocks.findByRunIdAndStationId(runId, destId).onHand())
        .isEqualTo(destBeforeComp - 8);
    // 历史原流水未被覆写。
    assertThat(movements.findByBatchId(origLoadId)).isEqualTo(origLoadMove);
    assertThat(movements.findByBatchId(origUnloadId)).isEqualTo(origUnloadMove);
    assertConservation720(runId);
  }

  /** SAFE-07：两项任务同车合趟，发车前取消其中一项，仅释放对应份额、缩减装载并复核剩余路线，另一项完整执行。 */
  @Test
  void cancelOneTaskOnMergedReservedTripShrinksAndRevalidatesRoute() throws Exception {
    long pickupId = stationIds.get("S01");
    long stop1Id = stationIds.get("S02");
    long stop2Id = stationIds.get("S03");
    long truckId = listTrucks(runId).get(0).id();

    long task1Id =
        insertTask(runId, stop1Id, null, "REPLENISH", "PATROL", 6, "CLAIMED", 6, truckId);
    long task2Id =
        insertTask(runId, stop2Id, null, "REPLENISH", "PATROL", 4, "CLAIMED", 4, truckId);
    long planId = insertPlan(runId, 3001L, 0L, "PATROL", "PENDING", 10, baseSimAt);

    String mergedRoute =
        """
        {
          "scenarioVersion": "nuist-pukou-v1",
          "modeEpoch": 0,
          "manualAuthorized": false,
          "pickupNodeCode": "S01",
          "pickupStationName": "西苑宿舍北",
          "pickupNodeIndex": 0,
          "distanceM": 600,
          "departAt": "%s",
          "pickupArriveAt": "%s",
          "loadFinishAt": "%s",
          "nodeIds": ["S01", "J01", "S02", "S03"],
          "edgeLengthsM": [150, 200, 250],
          "stops": [
            {"stopNo": 1, "stationId": %d, "stationName": "S02", "nodeId": "S02", "nodeIndex": 2, "quantity": 6, "arriveAt": "%s", "unloadFinishAt": "%s"},
            {"stopNo": 2, "stationId": %d, "stationName": "S03", "nodeId": "S03", "nodeIndex": 3, "quantity": 4, "arriveAt": "%s", "unloadFinishAt": "%s"}
          ]
        }
        """
            .formatted(
                baseSimAt.toInstant(UTC),
                baseSimAt.toInstant(UTC),
                baseSimAt.plusSeconds(150).toInstant(UTC),
                stop1Id,
                baseSimAt.plusMinutes(4).toInstant(UTC),
                baseSimAt.plusMinutes(5).toInstant(UTC),
                stop2Id,
                baseSimAt.plusMinutes(7).toInstant(UTC),
                baseSimAt.plusMinutes(8).toInstant(UTC));

    long tripId =
        trips.insert(
            new DispatchTripEntity(
                0L,
                planId,
                1,
                truckId,
                truckId,
                pickupId,
                "RESERVED",
                10,
                null,
                baseSimAt.plusMinutes(8),
                null,
                600,
                0,
                mergedRoute,
                null,
                null,
                0L));
    insertAllocation(tripId, task1Id, stop1Id, 1, 6, baseSimAt.plusMinutes(5));
    long alloc2Id = insertAllocation(tripId, task2Id, stop2Id, 2, 4, baseSimAt.plusMinutes(8));
    long loadBatchId = insertBatch(tripId, "LOAD", 0, pickupId, 10, baseSimAt.plusSeconds(150));
    long unload1Id = insertBatch(tripId, "UNLOAD", 1, stop1Id, 6, baseSimAt.plusMinutes(5));
    long unload2Id = insertBatch(tripId, "UNLOAD", 2, stop2Id, 4, baseSimAt.plusMinutes(8));

    inventory.reservePickupAndDropoff(
        runId, pickupId, 10, Map.of(stop1Id, 6, stop2Id, 4), baseSimAt);
    jdbc.update("UPDATE dispatch_truck SET state = 'TO_PICKUP' WHERE id = ?", truckId);

    // 取消合趟中的任务 1。
    var res =
        reversalService.cancelTask(
            task1Id,
            new ReversalCommand(
                "合趟单站撤单", false, adminId, "req-safe07", "key-safe07-" + UUID.randomUUID()));
    assertThat(res.state()).isEqualTo("CANCELLED");

    assertThat(tasks.findById(task1Id).state()).isEqualTo("CANCELLED");
    assertThat(tasks.findById(task2Id).state()).isEqualTo("CLAIMED");
    assertThat(stocks.findByRunIdAndStationId(runId, pickupId).reservedOut()).isEqualTo(4);
    assertThat(stocks.findByRunIdAndStationId(runId, stop1Id).reservedIn()).isZero();
    assertThat(stocks.findByRunIdAndStationId(runId, stop2Id).reservedIn()).isEqualTo(4);

    assertThat(batches.findById(loadBatchId).quantity()).isEqualTo(4);
    assertThat(batches.findById(unload1Id).state()).isEqualTo("CANCELLED");
    assertThat(batches.findById(unload2Id).state()).isEqualTo("PENDING");
    assertThat(batches.findById(unload2Id).quantity()).isEqualTo(4);
    assertThat(allocations.findById(alloc2Id).eta()).isEqualTo(batches.findById(unload2Id).dueAt());

    DispatchTripEntity shrunkTrip = trips.findById(tripId);
    assertThat(shrunkTrip.quantity()).isEqualTo(4);
    JsonNode routeNode = json.readTree(shrunkTrip.route());
    assertThat(routeNode.path("stops")).hasSize(1);
    assertThat(routeNode.path("stops").get(0).path("stationId").asLong()).isEqualTo(stop2Id);
    assertThat(routeNode.path("stops").get(0).path("quantity").asInt()).isEqualTo(4);

    // 推进装车与第 2 站卸车完成，第 2 项任务完整送达 4 辆。
    execution.executeDueBatches(runId, baseSimAt.plusMinutes(20), REAL_NOW.plusSeconds(1200));
    execution.executeDueBatches(runId, baseSimAt.plusMinutes(40), REAL_NOW.plusSeconds(2400));
    assertThat(tasks.findById(task2Id).state()).isEqualTo("COMPLETED");
    assertThat(tasks.findById(task2Id).delivered()).isEqualTo(4);
    assertThat(tasks.findById(task1Id).delivered()).isZero();
    assertThat(trips.findById(tripId).state()).isEqualTo("COMPLETED");
    assertConservation720(runId);
  }

  /** SAFE-08：已送达 8 辆，反向仅可搬 3 辆，记录已补 3/未补 5 并阻断在办重复申请；停止余量后再申请仅补剩余 5 辆。 */
  @Test
  void partialCompensationTracksRemainingQuotaAndPreventsDouble() {
    long sourceId = stationIds.get("S01");
    long destId = stationIds.get("S02");
    long bufferId = stationIds.get("S03");
    long truckId = listTrucks(runId).get(0).id();

    LocalDateTime quietSimAt = LocalDateTime.of(2026, 12, 21, 1, 0);
    jdbc.update("UPDATE simulation_run SET sim_at = ? WHERE id = ?", quietSimAt, runId);
    alignStationOnHandToTarget(destId, bufferId, quietSimAt);
    int destTarget = policies.findByStationId(destId).baseTarget();

    long origTaskId =
        insertTask(runId, destId, null, "REPLENISH", "PATROL", 8, "CLAIMED", 8, truckId);
    long origPlanId = insertPlan(runId, 4001L, 0L, "PATROL", "PENDING", 8, quietSimAt);
    long origTripId =
        insertTrip(
            origPlanId, 1, truckId, sourceId, "RESERVED", 8, destId, "S01", "S02", quietSimAt);
    insertAllocation(origTripId, origTaskId, destId, 1, 8, quietSimAt.plusMinutes(5));
    insertBatch(origTripId, "LOAD", 0, sourceId, 8, quietSimAt);
    insertBatch(origTripId, "UNLOAD", 1, destId, 8, quietSimAt.plusMinutes(5));

    inventory.reservePickupAndDropoff(runId, sourceId, 8, Map.of(destId, 8), quietSimAt);
    jdbc.update("UPDATE dispatch_truck SET state = 'TO_PICKUP' WHERE id = ?", truckId);
    execution.executeDueBatches(runId, quietSimAt, REAL_NOW);
    execution.executeDueBatches(runId, quietSimAt.plusMinutes(5), REAL_NOW.plusSeconds(300));

    // 通过真实骑行转移 5 辆，使目的站仅比有效目标多 3 辆可供反向调出（保护目标，守恒 720）。
    applyRealRide(destId, bufferId, 5, quietSimAt.plusMinutes(5));
    assertThat(stocks.findByRunIdAndStationId(runId, destId).onHand()).isEqualTo(destTarget + 3);

    String firstKey = "comp-safe08-1-" + UUID.randomUUID();
    reversalService.cancelTask(
        origTaskId, new ReversalCommand("第一次全额补偿", true, adminId, "req-safe08-1", firstKey));
    long compTask1Id =
        reversalService.getReversal(firstKey).lines().getFirst().compensationTaskId();

    // 排程第一轮反向补偿：仅可认领 3 辆（不突破来源站有效目标）。
    LocalDateTime cycle1 = quietSimAt.plusMinutes(6);
    jdbc.update("UPDATE simulation_run SET sim_at = ? WHERE id = ?", cycle1, runId);
    var sch1 =
        scheduling.scheduleCycle(runId, Math.floorDiv(cycle1.toEpochSecond(UTC), 60), cycle1, 0L);
    assertThat(sch1.claimed()).isEqualTo(3);

    // 装车发车后在途取消补偿任务余量 -> 卸车完成后任务进入 CANCELLED，reversal 自动收口为 PARTIAL 并释放剩余 5 辆额度。
    DispatchTripEntity compTrip = trips.findByPlanId(sch1.planId()).getFirst();
    ExecutionBatchEntity compLoad =
        batches.findByTripId(compTrip.id()).stream()
            .filter(b -> "LOAD".equals(b.stage()))
            .findFirst()
            .orElseThrow();
    execution.executeDueBatches(runId, compLoad.dueAt(), REAL_NOW.plusSeconds(600));
    assertThat(trips.findById(compTrip.id()).state()).isEqualTo("DEPARTED");

    // 尚有在办承诺时，重复申请补偿必须被 409/4002 拒绝。
    assertThatThrownBy(
            () ->
                reversalService.cancelTask(
                    origTaskId,
                    new ReversalCommand(
                        "在办期间重复申请",
                        true,
                        adminId,
                        "req-safe08-dup",
                        "key-safe08-dup-" + UUID.randomUUID())))
        .isInstanceOf(ApiException.class)
        .extracting(ex -> ((ApiException) ex).code())
        .isEqualTo(ErrorCode.COMPENSATION_EXCEEDS_LIMIT.code());

    // 在途取消该补偿任务的剩余 5 辆。
    reversalService.cancelTask(
        compTask1Id,
        new ReversalCommand(
            "在途停止剩余补偿", false, adminId, "req-safe08-stop", "key-safe08-stop-" + UUID.randomUUID()));

    // 推进在途 3 辆到达卸车：任务终态 CANCELLED，reversal 自动转为 PARTIAL（compensated=3），释放 5 辆额度。
    execution.executeDueBatches(runId, cycle1.plusMinutes(40), REAL_NOW.plusSeconds(2400));
    ReversalEntity partialRow = reversals.findByCompensationTaskId(compTask1Id);
    assertThat(partialRow.state()).isEqualTo("PARTIAL");
    assertThat(partialRow.compensated()).isEqualTo(3);

    // 目的站通过真实骑行补充 5 辆后再次申请补偿：只应获得剩余 5 辆额度，不重复补前 3 辆。
    applyRealRide(bufferId, destId, 5, cycle1.plusMinutes(45));
    String secondKey = "comp-safe08-2-" + UUID.randomUUID();
    reversalService.cancelTask(
        origTaskId, new ReversalCommand("补齐剩余 5 辆", true, adminId, "req-safe08-2", secondKey));
    var secondLine = reversalService.getReversal(secondKey).lines().getFirst();
    assertThat(secondLine.quantity()).isEqualTo(5);
    assertThat(secondLine.state()).isEqualTo("COMPENSATING");

    LocalDateTime cycle2 = quietSimAt.plusMinutes(50);
    jdbc.update("UPDATE simulation_run SET sim_at = ? WHERE id = ?", cycle2, runId);
    var sch2 =
        scheduling.scheduleCycle(runId, Math.floorDiv(cycle2.toEpochSecond(UTC), 60), cycle2, 0L);
    assertThat(sch2.claimed()).isEqualTo(5);
    execution.executeDueBatches(runId, cycle2.plusMinutes(20), REAL_NOW.plusSeconds(4000));
    execution.executeDueBatches(runId, cycle2.plusMinutes(40), REAL_NOW.plusSeconds(5000));
    assertThat(reversalService.getReversal(secondKey).lines().getFirst().state())
        .isEqualTo("COMPENSATED");

    // 累计已补 3 + 5 = 8，再次申请必须被 409/4002 拒绝。
    assertThatThrownBy(
            () ->
                reversalService.cancelTask(
                    origTaskId,
                    new ReversalCommand(
                        "超额申请",
                        true,
                        adminId,
                        "req-safe08-over",
                        "key-safe08-over-" + UUID.randomUUID())))
        .isInstanceOf(ApiException.class)
        .extracting(ex -> ((ApiException) ex).code())
        .isEqualTo(ErrorCode.COMPENSATION_EXCEEDS_LIMIT.code());
    assertConservation720(runId);
  }

  /** 回归测试：RETRY_WAIT 装车批次撤销清理、非整分钟重建起点拒绝、方案撤销不误伤已释放分配、效果归因锁定基线目标。 */
  @Test
  void reviewRegressionEdgeCasesHoldUnderRealDatabase() {
    long pickupId = stationIds.get("S01");
    long dest1Id = stationIds.get("S02");
    long dest2Id = stationIds.get("S03");
    List<DispatchTruckEntity> roundTrucks = listTrucks(runId);
    long truck1Id = roundTrucks.get(0).id();
    long truck2Id = roundTrucks.get(1).id();

    // 1) RETRY_WAIT 装车批次在未发车撤销时必须一并置 CANCELLED，不再遗留可重试项。
    long taskRetry =
        insertTask(runId, dest1Id, null, "REPLENISH", "PATROL", 4, "CLAIMED", 4, truck1Id);
    long planRetry = insertPlan(runId, 7001L, 0L, "PATROL", "PENDING", 4, baseSimAt);
    long tripRetry =
        insertTrip(
            planRetry, 1, truck1Id, pickupId, "RESERVED", 4, dest1Id, "S01", "S02", baseSimAt);
    insertAllocation(tripRetry, taskRetry, dest1Id, 1, 4, baseSimAt.plusMinutes(5));
    long loadRetryId = insertBatch(tripRetry, "LOAD", 0, pickupId, 4, baseSimAt);
    insertBatch(tripRetry, "UNLOAD", 1, dest1Id, 4, baseSimAt.plusMinutes(5));
    inventory.reservePickupAndDropoff(runId, pickupId, 4, Map.of(dest1Id, 4), baseSimAt);
    jdbc.update("UPDATE dispatch_truck SET state = 'TO_PICKUP' WHERE id = ?", truck1Id);
    jdbc.update(
        "UPDATE execution_batch SET state = 'RETRY_WAIT', retry_at = ?, version = version + 1"
            + " WHERE id = ?",
        baseSimAt.plusSeconds(5),
        loadRetryId);

    reversalService.cancelTask(
        taskRetry,
        new ReversalCommand(
            "撤销重试中未发车任务", false, adminId, "req-reg-1", "key-reg-1-" + UUID.randomUUID()));
    assertThat(batches.findById(loadRetryId).state()).isEqualTo("CANCELLED");
    assertThat(trips.findById(tripRetry).state()).isEqualTo("CANCELLED");
    assertThat(trucks.findById(truck1Id).state()).isEqualTo("IDLE");

    // 2) 非整分钟 startAt 在场景重建时必须返回 400/1001。
    SimulationRunEntity current = runs.findById(runId);
    var transport = transportVersions.snapshot(runId);
    assertThatThrownBy(
            () ->
                rebuildService.rebuild(
                    current.configVersion(),
                    new RebuildCommand(
                        runId,
                        transport.transportVersion(),
                        ScenarioCatalog.STANDARD_SCENARIO_VERSION,
                        Instant.parse("2026-12-20T23:29:15Z"),
                        true,
                        adminId,
                        "req-reg-sec",
                        "key-reg-sec-" + UUID.randomUUID())))
        .isInstanceOf(ApiException.class)
        .extracting(ex -> ((ApiException) ex).code())
        .isEqualTo(ErrorCode.INVALID_ARGUMENT.code());

    // 3) 撤销已发车旧方案时，不得误将已释放并被新方案认领的任务置 cancel_requested。
    long taskA =
        insertTask(runId, dest1Id, null, "REPLENISH", "PATROL", 10, "CLAIMED", 4, truck2Id);
    long taskB =
        insertTask(runId, dest2Id, null, "REPLENISH", "PATROL", 4, "EXECUTING", 4, truck1Id);
    long oldPlan = insertPlan(runId, 7002L, 0L, "PATROL", "EXECUTING", 8, baseSimAt);
    long oldTrip =
        insertTrip(oldPlan, 1, truck1Id, pickupId, "DEPARTED", 8, dest2Id, "S01", "S03", baseSimAt);
    // 任务 A 在旧趟次已卸完 4 辆且释放了 active_task_id，任务 B 仍在旧趟次在途。
    long allocA = insertAllocation(oldTrip, taskA, dest1Id, 1, 4, baseSimAt.plusMinutes(3));
    jdbc.update(
        "UPDATE trip_allocation SET delivered = 4, active_task_id = NULL, version = version + 1"
            + " WHERE id = ?",
        allocA);
    insertAllocation(oldTrip, taskB, dest2Id, 2, 4, baseSimAt.plusMinutes(6));
    reversalService.revokePlan(
        oldPlan,
        new ReversalCommand(
            "撤销旧方案不影响新认领", false, adminId, "req-reg-3", "key-reg-3-" + UUID.randomUUID()));
    assertThat(tasks.findById(taskA).cancelRequested()).isFalse();
    assertThat(tasks.findById(taskB).cancelRequested()).isTrue();

    // 4) 真实执行方案 + 途中修改目标：效果接口保持基线 target 与 finalGap 口径一致（MET-01）。
    long effectTask =
        insertTask(runId, dest1Id, null, "REPLENISH", "PATROL", 4, "CLAIMED", 4, truck2Id);
    long effectPlan = insertPlan(runId, 7003L, 0L, "PATROL", "PENDING", 4, baseSimAt);
    int baselineDestOnHand = stocks.findByRunIdAndStationId(runId, dest1Id).onHand();
    int lockedTarget = baselineDestOnHand + 4;
    long afterMovementId =
        jdbc.queryForObject(
            "SELECT COALESCE(MAX(id), 0) FROM inventory_movement WHERE run_id = ?",
            Long.class,
            runId);
    String baselineJson =
        """
        {
          "baselineAt": "%s",
          "afterMovementId": %d,
          "stations": [
            {"stationId": %d, "stationName": "S02", "baselineAt": "%s", "afterMovementId": %d, "onHand": %d, "effectiveTarget": %d, "gap": 4}
          ]
        }
        """
            .formatted(
                baseSimAt.toInstant(UTC),
                afterMovementId,
                dest1Id,
                baseSimAt.toInstant(UTC),
                afterMovementId,
                baselineDestOnHand,
                lockedTarget);
    jdbc.update("UPDATE dispatch_plan SET snapshot = ? WHERE id = ?", baselineJson, effectPlan);
    long effectTrip =
        insertTrip(
            effectPlan, 1, truck2Id, pickupId, "RESERVED", 4, dest1Id, "S01", "S02", baseSimAt);
    insertAllocation(effectTrip, effectTask, dest1Id, 1, 4, baseSimAt.plusMinutes(5));
    insertBatch(effectTrip, "LOAD", 0, pickupId, 4, baseSimAt);
    insertBatch(effectTrip, "UNLOAD", 1, dest1Id, 4, baseSimAt.plusMinutes(5));
    inventory.reservePickupAndDropoff(runId, pickupId, 4, Map.of(dest1Id, 4), baseSimAt);
    jdbc.update("UPDATE dispatch_truck SET state = 'TO_PICKUP' WHERE id = ?", truck2Id);

    execution.executeDueBatches(runId, baseSimAt, REAL_NOW);
    // 途中调高站点基础目标 +4，验证结算后效果接口仍按锁定基线目标计算 finalGap。
    jdbc.update(
        "UPDATE station_policy SET base_target = ?, version = version + 1 WHERE station_id = ?",
        lockedTarget + 4,
        dest1Id);
    execution.executeDueBatches(runId, baseSimAt.plusMinutes(5), REAL_NOW.plusSeconds(300));

    var effects = planEffects.effects(effectPlan);
    assertThat(effects.stations()).hasSize(1);
    var st = effects.stations().getFirst();
    assertThat(st.target()).isEqualTo(lockedTarget);
    assertThat(st.finalOnHand()).isEqualTo(lockedTarget);
    assertThat(st.finalGap()).isZero();
    assertThat(effects.finalTotalGap()).isZero();
    assertConservation720(runId);
  }

  /** SAFE-02：AUTO 切至 MANUAL 时递增 modeEpoch，自动失效未发车趟次并释放预留，在途趟次继续完成。 */
  @Test
  void modeChangeInvalidatesUnDepartedAndPreservesDeparted() {
    long pickupId = stationIds.get("S01");
    long dest1Id = stationIds.get("S02");
    long dest2Id = stationIds.get("S03");
    List<DispatchTruckEntity> roundTrucks = listTrucks(runId);
    long truck1Id = roundTrucks.get(0).id();
    long truck2Id = roundTrucks.get(1).id();

    long task1Id =
        insertTask(runId, dest1Id, null, "REPLENISH", "PATROL", 5, "EXECUTING", 5, truck1Id);
    long task2Id =
        insertTask(runId, dest2Id, null, "REPLENISH", "PATROL", 5, "CLAIMED", 5, truck2Id);
    long planId = insertPlan(runId, 5001L, 0L, "PATROL", "EXECUTING", 10, baseSimAt);
    long trip1Id =
        insertTrip(planId, 1, truck1Id, pickupId, "RESERVED", 5, dest1Id, "S01", "S02", baseSimAt);
    long trip2Id =
        insertTrip(planId, 2, truck2Id, pickupId, "RESERVED", 5, dest2Id, "S01", "S03", baseSimAt);
    insertAllocation(trip1Id, task1Id, dest1Id, 1, 5, baseSimAt.plusMinutes(5));
    insertAllocation(trip2Id, task2Id, dest2Id, 1, 5, baseSimAt.plusMinutes(5));
    insertBatch(trip1Id, "LOAD", 0, pickupId, 5, baseSimAt);
    insertBatch(trip1Id, "UNLOAD", 1, dest1Id, 5, baseSimAt.plusMinutes(5));
    insertBatch(trip2Id, "LOAD", 0, pickupId, 5, baseSimAt.plusMinutes(3));
    insertBatch(trip2Id, "UNLOAD", 1, dest2Id, 5, baseSimAt.plusMinutes(8));
    inventory.reservePickupAndDropoff(runId, pickupId, 5, Map.of(dest1Id, 5), baseSimAt);
    inventory.reservePickupAndDropoff(runId, pickupId, 5, Map.of(dest2Id, 5), baseSimAt);
    jdbc.update(
        "UPDATE dispatch_truck SET state = 'TO_PICKUP' WHERE id IN (?, ?)", truck1Id, truck2Id);

    // 趟次 1 发车，趟次 2 仍在 RESERVED。
    execution.executeDueBatches(runId, baseSimAt, REAL_NOW);
    assertThat(trips.findById(trip1Id).state()).isEqualTo("DEPARTED");
    assertThat(trips.findById(trip2Id).state()).isEqualTo("RESERVED");

    long configVersion = runs.findById(runId).configVersion();
    SimulationState switched =
        coordinator.changeMode(
            Mode.MANUAL,
            configVersion,
            new SimulationClockCoordinator.Operator(adminId, "req-mode-1"));
    assertThat(switched.mode()).isEqualTo(Mode.MANUAL);
    assertThat(switched.modeEpoch()).isEqualTo(1L);

    // 未发车趟次 2 失效、预留释放、车 2 空闲、任务 2 退回 WAITING；在途趟次 1 照常保留。
    assertThat(trips.findById(trip2Id).state()).isEqualTo("CANCELLED");
    assertThat(trucks.findById(truck2Id).state()).isEqualTo("IDLE");
    assertThat(tasks.findById(task2Id).state()).isEqualTo("WAITING");
    assertThat(stocks.findByRunIdAndStationId(runId, dest2Id).reservedIn()).isZero();
    assertThat(trips.findById(trip1Id).state()).isEqualTo("DEPARTED");
    assertConservation720(runId);
  }

  /** SIM-08：重建校验确认标记、configVersion、transportVersion 与同键重放，归档旧轮只读并完整保留故障，新轮 720 守恒且同起点初值一致。 */
  @Test
  void rebuildValidatesConfirmAndTransportVersionAndReplaysIdempotently() {
    long pickupId = stationIds.get("S01");
    long destId = stationIds.get("S02");
    long truckId = listTrucks(runId).get(0).id();

    // 构造一条 BLOCKED 趟次/车辆，同时修改站点容量验证重建归档冻结与标准配置恢复。
    long taskId =
        insertTask(runId, destId, null, "REPLENISH", "PATROL", 4, "EXECUTING", 4, truckId);
    long planId = insertPlan(runId, 6001L, 0L, "PATROL", "PARTIAL_SUCCESS", 4, baseSimAt);
    long blockedTripId =
        insertTrip(planId, 1, truckId, pickupId, "BLOCKED", 4, destId, "S01", "S02", baseSimAt);
    jdbc.update("UPDATE dispatch_truck SET state = 'BLOCKED' WHERE id = ?", truckId);
    jdbc.update("UPDATE station SET capacity = 65 WHERE id = ?", pickupId);

    SimulationRunEntity round1 = runs.findById(runId);
    var transportBefore = transportVersions.snapshot(runId);
    assertThat(transportBefore.blockedTrips()).isEqualTo(1);
    Instant customStart = OffsetDateTime.parse("2026-12-21T07:29:00+08:00").toInstant();

    // 1) 未确认拒绝 400/1001。
    assertThatThrownBy(
            () ->
                rebuildService.rebuild(
                    round1.configVersion(),
                    new RebuildCommand(
                        runId,
                        transportBefore.transportVersion(),
                        ScenarioCatalog.STANDARD_SCENARIO_VERSION,
                        customStart,
                        false,
                        adminId,
                        "req-rb-unconf",
                        "key-rb-unconf-" + UUID.randomUUID())))
        .isInstanceOf(ApiException.class)
        .extracting(ex -> ((ApiException) ex).code())
        .isEqualTo(ErrorCode.INVALID_ARGUMENT.code());

    // 2) 过期 configVersion 返回 409/2001 并携带 currentVersion。
    assertThatThrownBy(
            () ->
                rebuildService.rebuild(
                    round1.configVersion() + 99,
                    new RebuildCommand(
                        runId,
                        transportBefore.transportVersion(),
                        ScenarioCatalog.STANDARD_SCENARIO_VERSION,
                        customStart,
                        true,
                        adminId,
                        "req-rb-ver",
                        "key-rb-ver-" + UUID.randomUUID())))
        .isInstanceOf(ApiException.class)
        .satisfies(
            ex -> {
              ApiException api = (ApiException) ex;
              assertThat(api.code()).isEqualTo(ErrorCode.VERSION_CONFLICT.code());
              assertThat(api.data()).isEqualTo(Map.of("currentVersion", round1.configVersion()));
            });

    // 3) 错误 transportVersion 返回 409/2004。
    assertThatThrownBy(
            () ->
                rebuildService.rebuild(
                    round1.configVersion(),
                    new RebuildCommand(
                        runId,
                        "0000000000000000",
                        ScenarioCatalog.STANDARD_SCENARIO_VERSION,
                        customStart,
                        true,
                        adminId,
                        "req-rb-tv",
                        "key-rb-tv-" + UUID.randomUUID())))
        .isInstanceOf(ApiException.class)
        .extracting(ex -> ((ApiException) ex).code())
        .isEqualTo(ErrorCode.RESOURCE_CONFLICT.code());

    // 4) 合法重建 -> 旧轮归档（冻结容量 65 与 BLOCKED 记录），新轮 PAUSED、标准容量 60、守恒 720。
    String rebuildKey1 = "key-rb-ok-1-" + UUID.randomUUID();
    SimulationState round2State =
        rebuildService.rebuild(
            round1.configVersion(),
            new RebuildCommand(
                runId,
                transportBefore.transportVersion(),
                ScenarioCatalog.STANDARD_SCENARIO_VERSION,
                customStart,
                true,
                adminId,
                "req-rb-ok-1",
                rebuildKey1));
    long round2Id = round2State.roundId();
    createdRunIds.add(round2Id);

    assertThat(round2Id).isNotEqualTo(runId);
    assertThat(round2State.clock()).isEqualTo(SimulationState.Clock.PAUSED);
    assertThat(runs.findById(runId).activeSlot()).isNull();
    assertThat(runs.findById(round2Id).activeSlot()).isEqualTo(1);
    assertThat(trips.findById(blockedTripId).state()).isEqualTo("BLOCKED");
    assertThat(stations.findById(pickupId).capacity()).isEqualTo(60);
    assertConservation720(round2Id);

    // 5) 同键同参重放返回同一 round2Id；异参返回 409/2002。
    SimulationState replayed =
        rebuildService.rebuild(
            round1.configVersion(),
            new RebuildCommand(
                runId,
                transportBefore.transportVersion(),
                ScenarioCatalog.STANDARD_SCENARIO_VERSION,
                customStart,
                true,
                adminId,
                "req-rb-replay",
                rebuildKey1));
    assertThat(replayed.roundId()).isEqualTo(round2Id);

    assertThatThrownBy(
            () ->
                rebuildService.rebuild(
                    round1.configVersion(),
                    new RebuildCommand(
                        runId,
                        transportBefore.transportVersion(),
                        ScenarioCatalog.STANDARD_SCENARIO_VERSION,
                        customStart.plusSeconds(3600),
                        true,
                        adminId,
                        "req-rb-diff",
                        rebuildKey1)))
        .isInstanceOf(ApiException.class)
        .extracting(ex -> ((ApiException) ex).code())
        .isEqualTo(ErrorCode.IDEMPOTENCY_CONFLICT.code());

    // 6) 旧轮只读：对已归档轮次的任务发起撤销被 409/2003 拒绝。
    assertThatThrownBy(
            () ->
                reversalService.cancelTask(
                    taskId,
                    new ReversalCommand(
                        "操作旧轮", false, adminId, "req-old-ro", "key-old-ro-" + UUID.randomUUID())))
        .isInstanceOf(ApiException.class)
        .extracting(ex -> ((ApiException) ex).code())
        .isEqualTo(ErrorCode.STATE_CONFLICT.code());

    // 7) 独立重建第 3 轮（同种同起点），逐站初值与第 2 轮完全一致且各为 720。
    var transport2 = transportVersions.snapshot(round2Id);
    SimulationState round3State =
        rebuildService.rebuild(
            round2State.configVersion(),
            new RebuildCommand(
                round2Id,
                transport2.transportVersion(),
                ScenarioCatalog.STANDARD_SCENARIO_VERSION,
                customStart,
                true,
                adminId,
                "req-rb-ok-2",
                "key-rb-ok-2-" + UUID.randomUUID()));
    createdRunIds.add(round3State.roundId());
    assertThat(round3State.roundId()).isNotEqualTo(round2Id);
    assertConservation720(round3State.roundId());

    Map<Long, Integer> stock2 =
        stocks.findByRunId(round2Id).stream()
            .collect(
                java.util.stream.Collectors.toMap(
                    StationInventoryEntity::stationId, StationInventoryEntity::onHand));
    Map<Long, Integer> stock3 =
        stocks.findByRunId(round3State.roundId()).stream()
            .collect(
                java.util.stream.Collectors.toMap(
                    StationInventoryEntity::stationId, StationInventoryEntity::onHand));
    assertThat(stock3).isEqualTo(stock2);
  }

  private void assertConservation720(long targetRunId) {
    long atStation = stocks.sumOnHandByRunId(targetRunId);
    long inTransit = trucks.sumCargoByRunId(targetRunId);
    assertThat(atStation + inTransit).isEqualTo(720L);
  }

  private void alignStationOnHandToTarget(long stationId, long peerStationId, LocalDateTime simAt) {
    int target = policies.findByStationId(stationId).baseTarget();
    int onHand = stocks.findByRunIdAndStationId(runId, stationId).onHand();
    if (onHand > target) {
      applyRealRide(stationId, peerStationId, onHand - target, simAt);
    } else if (onHand < target) {
      applyRealRide(peerStationId, stationId, target - onHand, simAt);
    }
  }

  private void applyRealRide(long fromStationId, long toStationId, int qty, LocalDateTime simAt) {
    if (qty <= 0) {
      return;
    }
    inventory.applyRide(
        runId, "RIDE:IT:" + UUID.randomUUID(), 1L, fromStationId, toStationId, qty, simAt);
  }

  private List<DispatchTruckEntity> listTrucks(long targetRunId) {
    return trucks.findIdleAvailable(targetRunId);
  }

  private long insertTask(
      long targetRunId,
      long stationId,
      Long pickupId,
      String taskType,
      String source,
      int quantity,
      String state,
      int claimedPending,
      Long truckId) {
    return tasks.insert(
        new DispatchTaskEntity(
            0L,
            targetRunId,
            "IT:" + UUID.randomUUID(),
            null,
            1,
            source,
            taskType,
            "THRESHOLD",
            stationId,
            pickupId,
            null,
            4,
            null,
            "LOW",
            state,
            quantity,
            0,
            claimedPending,
            truckId,
            false,
            baseSimAt,
            0,
            "{\"simAt\":\"" + baseSimAt + "\",\"onHand\":10,\"target\":30}",
            null,
            null,
            0L));
  }

  private long insertPlan(
      long targetRunId,
      long cycleNo,
      long modeEpoch,
      String source,
      String state,
      int claimed,
      LocalDateTime simAt) {
    return plans.insert(
        new DispatchPlanEntity(
            0L,
            targetRunId,
            "plan-" + cycleNo + "-" + UUID.randomUUID().toString().substring(0, 6),
            cycleNo,
            modeEpoch,
            source,
            state,
            claimed,
            0,
            simAt,
            null,
            false,
            0,
            "{\"stations\":[]}",
            null,
            null,
            0L));
  }

  private long insertTrip(
      long planId,
      int tripNo,
      long truckId,
      long pickupId,
      String state,
      int quantity,
      long destId,
      String pickupCode,
      String destCode,
      LocalDateTime simAt) {
    String route =
        """
        {
          "scenarioVersion": "nuist-pukou-v1",
          "pickupNodeCode": "%s",
          "pickupNodeIndex": 0,
          "distanceM": 300,
          "departAt": "%s",
          "pickupArriveAt": "%s",
          "loadFinishAt": "%s",
          "nodeIds": ["%s", "%s"],
          "edgeLengthsM": [300],
          "stops": [
            {"stopNo": 1, "stationId": %d, "stationName": "%s", "nodeId": "%s", "nodeIndex": 1, "quantity": %d, "arriveAt": "%s", "unloadFinishAt": "%s"}
          ]
        }
        """
            .formatted(
                pickupCode,
                simAt.toInstant(UTC),
                simAt.toInstant(UTC),
                simAt.plusSeconds(90).toInstant(UTC),
                pickupCode,
                destCode,
                destId,
                destCode,
                destCode,
                quantity,
                simAt.plusMinutes(4).toInstant(UTC),
                simAt.plusMinutes(5).toInstant(UTC));
    return trips.insert(
        new DispatchTripEntity(
            0L,
            planId,
            tripNo,
            truckId,
            "COMPLETED".equals(state) || "CANCELLED".equals(state) ? null : truckId,
            pickupId,
            state,
            quantity,
            "DEPARTED".equals(state) ? simAt : null,
            simAt.plusMinutes(5),
            null,
            300,
            0,
            route,
            null,
            null,
            0L));
  }

  private long insertAllocation(
      long tripId, long taskId, long stationId, int stopNo, int quantity, LocalDateTime eta) {
    return allocations.insert(
        new TripAllocationEntity(
            0L, tripId, taskId, taskId, stationId, stopNo, quantity, 0, eta, null, null, 0L));
  }

  private long insertBatch(
      long tripId, String stage, int stopNo, long stationId, int quantity, LocalDateTime dueAt) {
    return batches.insert(
        new ExecutionBatchEntity(
            0L, tripId, stage, stopNo, stationId, quantity, dueAt, "PENDING", 0, null, 0, null,
            null, null, 0L));
  }

  private void deleteRunCascade(long id) {
    jdbc.update("DELETE FROM operation_log WHERE run_id = ?", id);
    jdbc.update("DELETE FROM reversal WHERE run_id = ?", id);
    jdbc.update("DELETE FROM inventory_movement WHERE run_id = ?", id);
    jdbc.update(
        "DELETE bf FROM batch_failure bf"
            + " JOIN execution_batch eb ON eb.id = bf.batch_id"
            + " JOIN dispatch_trip dt ON dt.id = eb.trip_id"
            + " JOIN dispatch_plan dp ON dp.id = dt.plan_id WHERE dp.run_id = ?",
        id);
    jdbc.update(
        "DELETE eb FROM execution_batch eb"
            + " JOIN dispatch_trip dt ON dt.id = eb.trip_id"
            + " JOIN dispatch_plan dp ON dp.id = dt.plan_id WHERE dp.run_id = ?",
        id);
    jdbc.update(
        "DELETE ta FROM trip_allocation ta"
            + " JOIN dispatch_trip dt ON dt.id = ta.trip_id"
            + " JOIN dispatch_plan dp ON dp.id = dt.plan_id WHERE dp.run_id = ?",
        id);
    jdbc.update(
        "DELETE dt FROM dispatch_trip dt"
            + " JOIN dispatch_plan dp ON dp.id = dt.plan_id WHERE dp.run_id = ?",
        id);
    jdbc.update("DELETE FROM dispatch_plan WHERE run_id = ?", id);
    jdbc.update("DELETE FROM dispatch_task WHERE run_id = ?", id);
    jdbc.update("DELETE FROM dispatch_truck WHERE run_id = ?", id);
    jdbc.update("DELETE FROM station_inventory WHERE run_id = ?", id);
    jdbc.update("DELETE FROM simulation_run WHERE id = ?", id);
  }
}
