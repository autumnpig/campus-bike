package cn.campusbike;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cn.campusbike.campus.persistence.StationEntity;
import cn.campusbike.campus.persistence.StationMapper;
import cn.campusbike.dispatch.persistence.BatchFailureEntity;
import cn.campusbike.dispatch.persistence.BatchFailureMapper;
import cn.campusbike.dispatch.persistence.DispatchPlanEntity;
import cn.campusbike.dispatch.persistence.DispatchPlanMapper;
import cn.campusbike.dispatch.persistence.DispatchPlanQuery;
import cn.campusbike.dispatch.persistence.DispatchPlanSortColumn;
import cn.campusbike.dispatch.persistence.DispatchTaskEntity;
import cn.campusbike.dispatch.persistence.DispatchTaskMapper;
import cn.campusbike.dispatch.persistence.DispatchTaskQuery;
import cn.campusbike.dispatch.persistence.DispatchTaskSortColumn;
import cn.campusbike.dispatch.persistence.DispatchTripEntity;
import cn.campusbike.dispatch.persistence.DispatchTripMapper;
import cn.campusbike.dispatch.persistence.ExecutionBatchEntity;
import cn.campusbike.dispatch.persistence.ExecutionBatchMapper;
import cn.campusbike.dispatch.persistence.ReversalEntity;
import cn.campusbike.dispatch.persistence.ReversalMapper;
import cn.campusbike.dispatch.persistence.TripAllocationEntity;
import cn.campusbike.dispatch.persistence.TripAllocationMapper;
import cn.campusbike.inventory.persistence.DispatchTruckEntity;
import cn.campusbike.inventory.persistence.DispatchTruckMapper;
import cn.campusbike.simulation.persistence.SimulationRunEntity;
import cn.campusbike.simulation.persistence.SimulationRunMapper;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

@SpringBootTest
@ActiveProfiles("integration")
class DispatchPersistenceIT {

  private static final LocalDateTime SIM_AT = LocalDateTime.of(2026, 12, 19, 8, 0);
  private static final LocalDateTime REAL_AT = LocalDateTime.of(2026, 12, 19, 8, 0);
  private static final String TAG = Long.toString(System.nanoTime(), 36);

  @Autowired private SimulationRunMapper simulationRunMapper;
  @Autowired private StationMapper stationMapper;
  @Autowired private DispatchTruckMapper dispatchTruckMapper;
  @Autowired private DispatchTaskMapper dispatchTaskMapper;
  @Autowired private DispatchPlanMapper dispatchPlanMapper;
  @Autowired private DispatchTripMapper dispatchTripMapper;
  @Autowired private TripAllocationMapper tripAllocationMapper;
  @Autowired private ExecutionBatchMapper executionBatchMapper;
  @Autowired private BatchFailureMapper batchFailureMapper;
  @Autowired private ReversalMapper reversalMapper;
  @Autowired private JdbcTemplate jdbc;

  @Test
  @Transactional
  void tasksSupportCrudOrderingFiltersAndConditionalClaim() {
    long runId = createRun();
    long stationA = createStation("TA" + TAG, "任务池甲", "AR" + TAG, "NTA" + TAG);
    long stationB = createStation("TB" + TAG, "任务池乙", "AR" + TAG, "NTB" + TAG);
    long pickupId = createStation("TP" + TAG, "任务取车站", "AR" + TAG, "NTP" + TAG);
    long truckId = createTruck(runId, "T1" + TAG, "AR" + TAG);

    long low =
        dispatchTaskMapper.insert(
            replenishTask(runId, stationA, "demand-" + TAG + "-low", 4, 5, 0, 0, "WAITING"));
    long preLater =
        dispatchTaskMapper.insert(
            preDispatchTask(
                runId,
                stationA,
                "demand-" + TAG + "-pre-1",
                "inst-" + TAG,
                1,
                LocalDateTime.of(2026, 12, 19, 10, 0),
                5,
                "WAITING",
                null));
    long normal =
        dispatchTaskMapper.insert(
            replenishTask(runId, stationA, "demand-" + TAG + "-normal", 3, 5, 0, 0, "WAITING"));
    long preSmallGap =
        dispatchTaskMapper.insert(
            preDispatchTask(
                runId,
                stationA,
                "demand-" + TAG + "-pre-3",
                "inst-" + TAG,
                3,
                LocalDateTime.of(2026, 12, 19, 9, 0),
                3,
                "WAITING",
                null));
    long highFull =
        dispatchTaskMapper.insert(
            replenishTask(runId, stationA, "demand-" + TAG + "-high", 2, 5, 0, 0, "WAITING"));
    long preEarly =
        dispatchTaskMapper.insert(
            preDispatchTask(
                runId,
                stationA,
                "demand-" + TAG + "-pre-2",
                "inst-" + TAG,
                2,
                LocalDateTime.of(2026, 12, 19, 9, 0),
                5,
                "WAITING",
                null));
    long highPartial =
        dispatchTaskMapper.insert(
            replenishTask(runId, stationB, "demand-" + TAG + "-high-part", 2, 10, 4, 2, "WAITING"));
    long claimed =
        dispatchTaskMapper.insert(
            preDispatchTask(
                runId,
                stationA,
                "demand-" + TAG + "-claimed",
                "inst-" + TAG,
                4,
                LocalDateTime.of(2026, 12, 19, 8, 30),
                9,
                "CLAIMED",
                truckId));

    assertThat(low).isPositive();
    DispatchTaskEntity stored = dispatchTaskMapper.findById(preLater);
    assertThat(stored.runId()).isEqualTo(runId);
    assertThat(stored.demandKey()).isEqualTo("demand-" + TAG + "-pre-1");
    assertThat(stored.eventInstanceId()).isEqualTo("inst-" + TAG);
    assertThat(stored.demandRound()).isEqualTo(1);
    assertThat(stored.source()).isEqualTo("EVENT");
    assertThat(stored.taskType()).isEqualTo("PRE_DISPATCH");
    assertThat(stored.reason()).isEqualTo("EVENT_WINDOW");
    assertThat(stored.stationId()).isEqualTo(stationA);
    assertThat(stored.priority()).isEqualTo(1);
    assertThat(stored.deadline()).isEqualTo(LocalDateTime.of(2026, 12, 19, 10, 0));
    assertThat(stored.urgency()).isEqualTo("NORMAL");
    assertThat(stored.state()).isEqualTo("WAITING");
    assertThat(stored.quantity()).isEqualTo(5);
    assertThat(stored.claimedPending()).isZero();
    assertThat(stored.delivered()).isZero();
    assertThat(stored.truckId()).isNull();
    assertThat(stored.cancelRequested()).isFalse();
    assertThat(stored.simAt()).isEqualTo(SIM_AT);
    assertThat(stored.resultCode()).isZero();
    assertThat(stored.snapshot()).isEqualTo("{}");
    assertThat(stored.version()).isZero();
    assertThat(dispatchTaskMapper.findByIdForUpdate(preLater).id()).isEqualTo(preLater);
    assertThat(
            dispatchTaskMapper.findByRunIdAndDemandKey(runId, "demand-" + TAG + "-high-part").id())
        .isEqualTo(highPartial);

    assertThat(dispatchTaskMapper.findMaxDemandRound(runId, stationA, "inst-" + TAG)).isEqualTo(4);
    assertThat(dispatchTaskMapper.findMaxDemandRound(runId, stationA, null)).isEqualTo(1);
    assertThat(dispatchTaskMapper.findMaxDemandRound(runId, stationA, "missing-" + TAG)).isNull();

    assertThat(dispatchTaskMapper.findClaimCandidates(runId))
        .extracting(DispatchTaskEntity::id)
        .containsExactly(preEarly, preSmallGap, preLater, highFull, highPartial, normal, low);

    DispatchTaskQuery waitingHigh =
        new DispatchTaskQuery(
            runId,
            "WAITING",
            null,
            null,
            2,
            null,
            null,
            DispatchTaskSortColumn.PRIORITY,
            true,
            0,
            20);
    assertThat(dispatchTaskMapper.count(waitingHigh)).isEqualTo(2);
    assertThat(dispatchTaskMapper.findPage(waitingHigh))
        .extracting(DispatchTaskEntity::id)
        .containsExactly(highFull, highPartial);

    DispatchTaskQuery deadlinePage =
        new DispatchTaskQuery(
            runId,
            "WAITING",
            "EVENT",
            "PRE_DISPATCH",
            1,
            stationA,
            null,
            DispatchTaskSortColumn.DEADLINE,
            true,
            0,
            20);
    assertThat(dispatchTaskMapper.count(deadlinePage)).isEqualTo(3);
    assertThat(dispatchTaskMapper.findPage(deadlinePage))
        .extracting(DispatchTaskEntity::id)
        .containsExactly(preSmallGap, preEarly, preLater);

    DispatchTaskQuery truckPage =
        new DispatchTaskQuery(runId, null, null, null, null, null, truckId, null, true, 0, 20);
    assertThat(dispatchTaskMapper.findPage(truckPage))
        .extracting(DispatchTaskEntity::id)
        .containsExactly(claimed);

    assertThatThrownBy(
            () ->
                dispatchTaskMapper.insert(
                    replenishTask(
                        runId, stationB, "demand-" + TAG + "-low", 3, 5, 0, 0, "WAITING")))
        .isInstanceOf(DataAccessException.class);
    assertThatThrownBy(
            () ->
                dispatchTaskMapper.insert(
                    preDispatchTask(
                        runId,
                        stationA,
                        "demand-" + TAG + "-dup-round",
                        "inst-" + TAG,
                        1,
                        LocalDateTime.of(2026, 12, 19, 10, 0),
                        5,
                        "WAITING",
                        null)))
        .isInstanceOf(DataAccessException.class);

    assertThat(dispatchTaskMapper.claim(low, truckId, 0)).isEqualTo(1);
    DispatchTaskEntity claimedTask = dispatchTaskMapper.findById(low);
    assertThat(claimedTask.state()).isEqualTo("CLAIMED");
    assertThat(claimedTask.truckId()).isEqualTo(truckId);
    assertThat(claimedTask.version()).isEqualTo(1);
    assertThat(dispatchTaskMapper.claim(low, truckId, 0)).isZero();
    assertThat(dispatchTaskMapper.claim(low, truckId, 1)).isZero();
    assertThat(dispatchTaskMapper.claim(claimed, truckId, 0)).isZero();

    assertThat(dispatchTaskMapper.updateClaimedPending(low, 3, 1)).isEqualTo(1);
    assertThat(dispatchTaskMapper.updateClaimedPending(low, 3, 1)).isZero();
    assertThat(dispatchTaskMapper.updateDelivered(low, 2, 2)).isEqualTo(1);
    assertThat(dispatchTaskMapper.updateCancelRequested(low, true, 3)).isEqualTo(1);
    assertThat(dispatchTaskMapper.updateState(low, "EXECUTING", 0, 4)).isEqualTo(1);
    assertThat(dispatchTaskMapper.updateState(low, "COMPLETED", 0, 4)).isZero();
    DispatchTaskEntity progressed = dispatchTaskMapper.findById(low);
    assertThat(progressed.claimedPending()).isEqualTo(3);
    assertThat(progressed.delivered()).isEqualTo(2);
    assertThat(progressed.cancelRequested()).isTrue();
    assertThat(progressed.state()).isEqualTo("EXECUTING");
    assertThat(progressed.version()).isEqualTo(5);
    assertThat(dispatchTaskMapper.releaseClaim(low, "WAITING", 5)).isEqualTo(1);
    DispatchTaskEntity released = dispatchTaskMapper.findById(low);
    assertThat(released.state()).isEqualTo("WAITING");
    assertThat(released.truckId()).isNull();
    assertThat(released.version()).isEqualTo(6);

    assertThat(
            dispatchTaskMapper.insert(
                compensateTask(runId, stationA, pickupId, "demand-" + TAG + "-comp", 1)))
        .isPositive();
  }

  @Test
  @Transactional
  void plansSupportCrudFiltersAndOptimisticUpdates() {
    long runId = createRun();
    long first =
        dispatchPlanMapper.insert(
            plan(
                runId,
                "exec-" + TAG + "-1",
                7200,
                "EVENT",
                "PENDING",
                5,
                0,
                SIM_AT,
                null,
                false,
                0));
    long second =
        dispatchPlanMapper.insert(
            plan(
                runId,
                "exec-" + TAG + "-2",
                7201,
                "MANUAL",
                "SUCCESS",
                3,
                3,
                SIM_AT.plusMinutes(5),
                SIM_AT.plusMinutes(10),
                false,
                0));

    DispatchPlanEntity stored = dispatchPlanMapper.findById(first);
    assertThat(stored.runId()).isEqualTo(runId);
    assertThat(stored.executionKey()).isEqualTo("exec-" + TAG + "-1");
    assertThat(stored.cycleNo()).isEqualTo(7200);
    assertThat(stored.modeEpoch()).isZero();
    assertThat(stored.source()).isEqualTo("EVENT");
    assertThat(stored.state()).isEqualTo("PENDING");
    assertThat(stored.claimed()).isEqualTo(5);
    assertThat(stored.delivered()).isZero();
    assertThat(stored.simAt()).isEqualTo(SIM_AT);
    assertThat(stored.finishAt()).isNull();
    assertThat(stored.cancelRequested()).isFalse();
    assertThat(stored.resultCode()).isZero();
    assertThat(stored.snapshot()).isEqualTo("{}");
    assertThat(stored.version()).isZero();
    assertThat(dispatchPlanMapper.findByIdForUpdate(first).id()).isEqualTo(first);
    assertThat(dispatchPlanMapper.findByRunIdAndExecutionKey(runId, "exec-" + TAG + "-2").id())
        .isEqualTo(second);
    assertThat(dispatchPlanMapper.findByRunIdAndCycleNo(runId, 7200).id()).isEqualTo(first);

    assertThat(
            dispatchPlanMapper.count(
                new DispatchPlanQuery(runId, null, null, null, null, null, false, 0, 20)))
        .isEqualTo(2);
    assertThat(
            dispatchPlanMapper.findPage(
                new DispatchPlanQuery(
                    runId,
                    "PENDING",
                    "EVENT",
                    null,
                    null,
                    DispatchPlanSortColumn.CREATED_AT,
                    false,
                    0,
                    20)))
        .extracting(DispatchPlanEntity::id)
        .containsExactly(first);
    assertThat(
            dispatchPlanMapper.findPage(
                new DispatchPlanQuery(
                    runId, null, "MANUAL", null, null, DispatchPlanSortColumn.ID, true, 0, 20)))
        .extracting(DispatchPlanEntity::id)
        .containsExactly(second);

    LocalDateTime nowUtc = LocalDateTime.now(ZoneOffset.UTC);
    assertThat(
            dispatchPlanMapper.count(
                new DispatchPlanQuery(
                    runId,
                    null,
                    null,
                    nowUtc.minusMinutes(10),
                    nowUtc.plusMinutes(10),
                    null,
                    false,
                    0,
                    20)))
        .isEqualTo(2);
    assertThat(
            dispatchPlanMapper.count(
                new DispatchPlanQuery(
                    runId, null, null, nowUtc.plusMinutes(10), null, null, false, 0, 20)))
        .isZero();
    assertThat(
            dispatchPlanMapper.count(
                new DispatchPlanQuery(
                    runId, null, null, null, nowUtc.minusMinutes(10), null, false, 0, 20)))
        .isZero();

    assertThatThrownBy(
            () ->
                dispatchPlanMapper.insert(
                    plan(
                        runId,
                        "exec-" + TAG + "-1",
                        7202,
                        "EVENT",
                        "PENDING",
                        1,
                        0,
                        SIM_AT,
                        null,
                        false,
                        0)))
        .isInstanceOf(DataAccessException.class);
    assertThatThrownBy(
            () ->
                dispatchPlanMapper.insert(
                    plan(
                        runId,
                        "exec-" + TAG + "-dup-cycle",
                        7200,
                        "EVENT",
                        "PENDING",
                        1,
                        0,
                        SIM_AT,
                        null,
                        false,
                        0)))
        .isInstanceOf(DataAccessException.class);

    assertThat(dispatchPlanMapper.updateCancelRequested(first, true, 0)).isEqualTo(1);
    assertThat(dispatchPlanMapper.updateCancelRequested(first, false, 0)).isZero();
    assertThat(
            dispatchPlanMapper.updateProgress(first, "EXECUTING", 2, SIM_AT.plusMinutes(3), 0, 1))
        .isEqualTo(1);
    assertThat(
            dispatchPlanMapper.updateProgress(first, "EXECUTING", 4, SIM_AT.plusMinutes(4), 0, 1))
        .isZero();
    DispatchPlanEntity executing = dispatchPlanMapper.findById(first);
    assertThat(executing.state()).isEqualTo("EXECUTING");
    assertThat(executing.delivered()).isEqualTo(2);
    assertThat(executing.finishAt()).isEqualTo(SIM_AT.plusMinutes(3));
    assertThat(executing.cancelRequested()).isTrue();
    assertThat(executing.version()).isEqualTo(2);
    assertThat(dispatchPlanMapper.updateState(first, "PARTIAL_SUCCESS", 3005, 2)).isEqualTo(1);
    assertThat(dispatchPlanMapper.updateState(first, "SUCCESS", 0, 2)).isZero();
    DispatchPlanEntity finished = dispatchPlanMapper.findById(first);
    assertThat(finished.state()).isEqualTo("PARTIAL_SUCCESS");
    assertThat(finished.resultCode()).isEqualTo(3005);
    assertThat(finished.version()).isEqualTo(3);
  }

  @Test
  @Transactional
  void tripsAndAllocationsEnforceActiveSlotsAndOptimisticUpdates() {
    long runId = createRun();
    long stationA = createStation("XA" + TAG, "趟次站甲", "XR" + TAG, "NXA" + TAG);
    long pickupId = createStation("XP" + TAG, "趟次取车站", "XR" + TAG, "NXP" + TAG);
    long truck1 = createTruck(runId, "TX1" + TAG, "XR" + TAG);
    long truck2 = createTruck(runId, "TX2" + TAG, "XR" + TAG);
    long planId =
        dispatchPlanMapper.insert(
            plan(
                runId,
                "exec-" + TAG + "-trip",
                7300,
                "EVENT",
                "PENDING",
                8,
                0,
                SIM_AT,
                null,
                false,
                0));
    long task1 =
        dispatchTaskMapper.insert(
            replenishTask(runId, stationA, "demand-" + TAG + "-trip-1", 2, 5, 0, 0, "WAITING"));
    long task2 =
        dispatchTaskMapper.insert(
            replenishTask(runId, stationA, "demand-" + TAG + "-trip-2", 2, 3, 0, 0, "WAITING"));

    long trip1 =
        dispatchTripMapper.insert(
            trip(planId, 1, truck1, truck1, pickupId, "RESERVED", 5, SIM_AT.plusMinutes(10)));
    long trip2 =
        dispatchTripMapper.insert(
            trip(planId, 2, truck2, truck2, pickupId, "RESERVED", 3, SIM_AT.plusMinutes(12)));

    DispatchTripEntity stored = dispatchTripMapper.findById(trip1);
    assertThat(stored.planId()).isEqualTo(planId);
    assertThat(stored.tripNo()).isEqualTo(1);
    assertThat(stored.truckId()).isEqualTo(truck1);
    assertThat(stored.activeTruckId()).isEqualTo(truck1);
    assertThat(stored.pickupId()).isEqualTo(pickupId);
    assertThat(stored.state()).isEqualTo("RESERVED");
    assertThat(stored.quantity()).isEqualTo(5);
    assertThat(stored.departAt()).isNull();
    assertThat(stored.eta()).isEqualTo(SIM_AT.plusMinutes(10));
    assertThat(stored.finishAt()).isNull();
    assertThat(stored.distanceM()).isEqualTo(1000);
    assertThat(stored.traveledM()).isZero();
    assertThat(stored.route()).isEqualTo("{}");
    assertThat(stored.version()).isZero();
    assertThat(dispatchTripMapper.findByIdForUpdate(trip1).id()).isEqualTo(trip1);
    assertThat(dispatchTripMapper.findByPlanId(planId))
        .extracting(DispatchTripEntity::id)
        .containsExactly(trip1, trip2);
    assertThat(dispatchTripMapper.findByActiveTruckId(truck1).id()).isEqualTo(trip1);
    assertThat(dispatchTripMapper.findActiveByRunId(runId))
        .extracting(DispatchTripEntity::id)
        .contains(trip1, trip2);

    assertThatThrownBy(
            () ->
                dispatchTripMapper.insert(
                    trip(
                        planId,
                        3,
                        truck1,
                        truck1,
                        pickupId,
                        "RESERVED",
                        4,
                        SIM_AT.plusMinutes(11))))
        .isInstanceOf(DataAccessException.class);
    assertThatThrownBy(
            () ->
                dispatchTripMapper.insert(
                    trip(
                        planId,
                        2,
                        truck1,
                        truck1,
                        pickupId,
                        "RESERVED",
                        4,
                        SIM_AT.plusMinutes(11))))
        .isInstanceOf(DataAccessException.class);

    long allocation1 =
        tripAllocationMapper.insert(
            allocation(trip1, task1, task1, stationA, 1, 5, SIM_AT.plusMinutes(10)));
    long allocation2 =
        tripAllocationMapper.insert(
            allocation(trip2, task2, task2, stationA, 1, 3, SIM_AT.plusMinutes(12)));

    TripAllocationEntity storedAllocation = tripAllocationMapper.findById(allocation1);
    assertThat(storedAllocation.tripId()).isEqualTo(trip1);
    assertThat(storedAllocation.taskId()).isEqualTo(task1);
    assertThat(storedAllocation.activeTaskId()).isEqualTo(task1);
    assertThat(storedAllocation.stationId()).isEqualTo(stationA);
    assertThat(storedAllocation.stopNo()).isEqualTo(1);
    assertThat(storedAllocation.quantity()).isEqualTo(5);
    assertThat(storedAllocation.delivered()).isZero();
    assertThat(storedAllocation.eta()).isEqualTo(SIM_AT.plusMinutes(10));
    assertThat(storedAllocation.version()).isZero();
    assertThat(tripAllocationMapper.findByIdForUpdate(allocation1).id()).isEqualTo(allocation1);
    assertThat(tripAllocationMapper.findByTripId(trip1))
        .extracting(TripAllocationEntity::id)
        .containsExactly(allocation1);
    assertThat(tripAllocationMapper.findByTaskId(task1))
        .extracting(TripAllocationEntity::id)
        .containsExactly(allocation1);
    assertThat(tripAllocationMapper.findByTaskId(task2))
        .extracting(TripAllocationEntity::id)
        .containsExactly(allocation2);

    long thirdTrip =
        dispatchTripMapper.insert(
            trip(planId, 3, truck2, null, pickupId, "COMPLETED", 3, SIM_AT.plusMinutes(13)));
    assertThat(dispatchTripMapper.findById(thirdTrip).activeTruckId()).isNull();
    assertThatThrownBy(
            () ->
                tripAllocationMapper.insert(
                    allocation(thirdTrip, task1, task1, stationA, 1, 1, SIM_AT.plusMinutes(13))))
        .isInstanceOf(DataAccessException.class);
    assertThatThrownBy(
            () ->
                tripAllocationMapper.insert(
                    allocation(trip1, task1, null, stationA, 2, 1, SIM_AT.plusMinutes(11))))
        .isInstanceOf(DataAccessException.class);

    assertThat(dispatchTripMapper.markDeparted(trip1, SIM_AT.plusMinutes(1), 0)).isEqualTo(1);
    assertThat(dispatchTripMapper.markDeparted(trip1, SIM_AT.plusMinutes(1), 0)).isZero();
    assertThat(dispatchTripMapper.updateTraveled(trip1, 400, 1)).isEqualTo(1);
    assertThat(dispatchTripMapper.updateTraveled(trip1, 1200, 1)).isZero();
    assertThat(dispatchTripMapper.updateFinish(trip1, "BLOCKED", SIM_AT.plusMinutes(6), 2))
        .isEqualTo(1);
    assertThat(dispatchTripMapper.findById(trip1).activeTruckId()).isEqualTo(truck1);
    assertThat(dispatchTripMapper.releaseActiveTruck(trip1, "COMPLETED", SIM_AT.plusMinutes(7), 3))
        .isEqualTo(1);
    assertThat(dispatchTripMapper.releaseActiveTruck(trip1, "CANCELLED", null, 3)).isZero();
    DispatchTripEntity finishedTrip = dispatchTripMapper.findById(trip1);
    assertThat(finishedTrip.state()).isEqualTo("COMPLETED");
    assertThat(finishedTrip.departAt()).isEqualTo(SIM_AT.plusMinutes(1));
    assertThat(finishedTrip.traveledM()).isEqualTo(400);
    assertThat(finishedTrip.finishAt()).isEqualTo(SIM_AT.plusMinutes(7));
    assertThat(finishedTrip.activeTruckId()).isNull();
    assertThat(finishedTrip.version()).isEqualTo(4);
    assertThat(dispatchTripMapper.findActiveByRunId(runId))
        .extracting(DispatchTripEntity::id)
        .containsExactly(trip2);

    assertThat(tripAllocationMapper.updateDelivered(allocation1, 3, 0)).isEqualTo(1);
    assertThat(tripAllocationMapper.updateDelivered(allocation1, 4, 0)).isZero();
    assertThat(tripAllocationMapper.releaseActiveTask(allocation1, 1)).isEqualTo(1);
    assertThat(tripAllocationMapper.releaseActiveTask(allocation1, 1)).isZero();
    TripAllocationEntity deliveredAllocation = tripAllocationMapper.findById(allocation1);
    assertThat(deliveredAllocation.delivered()).isEqualTo(3);
    assertThat(deliveredAllocation.activeTaskId()).isNull();
    assertThat(deliveredAllocation.version()).isEqualTo(2);
  }

  @Test
  @Transactional
  void executionBatchesSupportDueQueriesMutexClaimRetryCapAndFailures() {
    long runId = createRun();
    long stationA = createStation("BA" + TAG, "批次站甲", "BR" + TAG, "NBA" + TAG);
    long stationB = createStation("BB" + TAG, "批次站乙", "BR" + TAG, "NBB" + TAG);
    long pickupId = createStation("BP" + TAG, "批次取车站", "BR" + TAG, "NBP" + TAG);
    long truckId = createTruck(runId, "TB" + TAG, "BR" + TAG);
    long planId =
        dispatchPlanMapper.insert(
            plan(
                runId,
                "exec-" + TAG + "-batch",
                7400,
                "EVENT",
                "PENDING",
                5,
                0,
                SIM_AT,
                null,
                false,
                0));
    long tripId =
        dispatchTripMapper.insert(
            trip(planId, 1, truckId, truckId, pickupId, "RESERVED", 5, SIM_AT.plusMinutes(10)));

    long load =
        executionBatchMapper.insert(
            batch(tripId, "LOAD", 0, pickupId, 5, SIM_AT, "PENDING", 0, null));
    long unloadFirst =
        executionBatchMapper.insert(
            batch(tripId, "UNLOAD", 1, stationA, 3, SIM_AT.plusMinutes(5), "PENDING", 0, null));
    long unloadSecond =
        executionBatchMapper.insert(
            batch(tripId, "UNLOAD", 2, stationB, 2, SIM_AT.plusMinutes(10), "PENDING", 0, null));

    ExecutionBatchEntity stored = executionBatchMapper.findById(load);
    assertThat(stored.tripId()).isEqualTo(tripId);
    assertThat(stored.stage()).isEqualTo("LOAD");
    assertThat(stored.stopNo()).isZero();
    assertThat(stored.stationId()).isEqualTo(pickupId);
    assertThat(stored.quantity()).isEqualTo(5);
    assertThat(stored.dueAt()).isEqualTo(SIM_AT);
    assertThat(stored.state()).isEqualTo("PENDING");
    assertThat(stored.retryCount()).isZero();
    assertThat(stored.retryAt()).isNull();
    assertThat(stored.resultCode()).isZero();
    assertThat(stored.finishAt()).isNull();
    assertThat(stored.version()).isZero();
    assertThat(executionBatchMapper.findByIdForUpdate(load).id()).isEqualTo(load);
    assertThat(executionBatchMapper.findByTripId(tripId))
        .extracting(ExecutionBatchEntity::id)
        .containsExactly(load, unloadFirst, unloadSecond);

    assertThatThrownBy(
            () ->
                executionBatchMapper.insert(
                    batch(tripId, "LOAD", 0, pickupId, 4, SIM_AT, "PENDING", 0, null)))
        .isInstanceOf(DataAccessException.class);
    assertThatThrownBy(
            () ->
                executionBatchMapper.insert(
                    batch(
                        tripId,
                        "UNLOAD",
                        1,
                        stationA,
                        2,
                        SIM_AT.plusMinutes(6),
                        "PENDING",
                        0,
                        null)))
        .isInstanceOf(DataAccessException.class);

    assertThat(executionBatchMapper.findDue(SIM_AT))
        .extracting(ExecutionBatchEntity::id)
        .containsExactly(load);
    assertThat(executionBatchMapper.findDue(SIM_AT.plusMinutes(5)))
        .extracting(ExecutionBatchEntity::id)
        .containsExactly(load, unloadFirst);
    assertThat(executionBatchMapper.findDueRetries(REAL_AT)).isEmpty();

    assertThat(executionBatchMapper.claim(load, 0)).isEqualTo(1);
    assertThat(executionBatchMapper.claim(load, 0)).isZero();
    assertThat(executionBatchMapper.claim(load, 1)).isZero();
    ExecutionBatchEntity processing = executionBatchMapper.findById(load);
    assertThat(processing.state()).isEqualTo("PROCESSING");
    assertThat(processing.version()).isEqualTo(1);
    assertThat(executionBatchMapper.findProcessingByRunId(runId))
        .extracting(ExecutionBatchEntity::id)
        .containsExactly(load);
    assertThat(executionBatchMapper.findDue(SIM_AT))
        .extracting(ExecutionBatchEntity::id)
        .doesNotContain(load);
    assertThat(executionBatchMapper.updateState(load, "SUCCESS", 0, SIM_AT.plusMinutes(1), 1))
        .isEqualTo(1);
    assertThat(executionBatchMapper.updateState(load, "SUCCESS", 0, SIM_AT.plusMinutes(1), 1))
        .isZero();
    ExecutionBatchEntity succeeded = executionBatchMapper.findById(load);
    assertThat(succeeded.state()).isEqualTo("SUCCESS");
    assertThat(succeeded.finishAt()).isEqualTo(SIM_AT.plusMinutes(1));
    assertThat(succeeded.version()).isEqualTo(2);
    assertThat(executionBatchMapper.findProcessingByRunId(runId)).isEmpty();

    assertThat(executionBatchMapper.claim(unloadFirst, 0)).isEqualTo(1);
    assertThat(executionBatchMapper.updateRetryWait(unloadFirst, 5003, REAL_AT.plusSeconds(30), 1))
        .isEqualTo(1);
    assertThat(executionBatchMapper.findDueRetries(REAL_AT)).isEmpty();
    assertThat(executionBatchMapper.findDueRetries(REAL_AT.plusSeconds(60)))
        .extracting(ExecutionBatchEntity::id)
        .containsExactly(unloadFirst);

    assertThat(executionBatchMapper.claimRetry(unloadFirst, 2)).isEqualTo(1);
    assertThat(executionBatchMapper.claimRetry(unloadFirst, 2)).isZero();
    ExecutionBatchEntity firstRetry = executionBatchMapper.findById(unloadFirst);
    assertThat(firstRetry.state()).isEqualTo("PROCESSING");
    assertThat(firstRetry.retryCount()).isEqualTo(1);
    assertThat(firstRetry.version()).isEqualTo(3);

    assertThat(executionBatchMapper.updateRetryWait(unloadFirst, 5003, REAL_AT, 3)).isEqualTo(1);
    assertThat(executionBatchMapper.claimRetry(unloadFirst, 4)).isEqualTo(1);
    assertThat(executionBatchMapper.updateRetryWait(unloadFirst, 5003, REAL_AT, 5)).isEqualTo(1);
    assertThat(executionBatchMapper.claimRetry(unloadFirst, 6)).isEqualTo(1);
    assertThat(executionBatchMapper.updateRetryWait(unloadFirst, 5003, REAL_AT, 7)).isEqualTo(1);
    assertThat(executionBatchMapper.claimRetry(unloadFirst, 8)).isZero();
    assertThat(executionBatchMapper.claim(unloadFirst, 8)).isZero();
    ExecutionBatchEntity exhausted = executionBatchMapper.findById(unloadFirst);
    assertThat(exhausted.state()).isEqualTo("RETRY_WAIT");
    assertThat(exhausted.retryCount()).isEqualTo(3);
    assertThat(exhausted.version()).isEqualTo(8);
    assertThat(
            executionBatchMapper.updateState(
                unloadFirst, "FAILED", 5003, SIM_AT.plusMinutes(20), 8))
        .isEqualTo(1);
    ExecutionBatchEntity failed = executionBatchMapper.findById(unloadFirst);
    assertThat(failed.state()).isEqualTo("FAILED");
    assertThat(failed.resultCode()).isEqualTo(5003);

    assertThat(executionBatchMapper.claimRetry(unloadSecond, 0)).isZero();
    assertThat(executionBatchMapper.claim(unloadSecond, 0)).isEqualTo(1);
    assertThat(executionBatchMapper.updateState(unloadSecond, "CANCELLED", 0, null, 1))
        .isEqualTo(1);
    assertThat(executionBatchMapper.findById(unloadSecond).state()).isEqualTo("CANCELLED");

    long failureId =
        batchFailureMapper.insert(
            failure(unloadFirst, 0, 5003, true, "模拟暂时故障", "req-" + TAG + "-0"));
    assertThat(failureId).isPositive();
    batchFailureMapper.insert(failure(unloadFirst, 1, 5003, false, "重试仍失败", "req-" + TAG + "-1"));
    assertThat(batchFailureMapper.findByBatchId(unloadFirst))
        .extracting(BatchFailureEntity::attemptNo)
        .containsExactly(0, 1);
    BatchFailureEntity failure = batchFailureMapper.findByBatchId(unloadFirst).get(0);
    assertThat(failure.id()).isEqualTo(failureId);
    assertThat(failure.batchId()).isEqualTo(unloadFirst);
    assertThat(failure.errorCode()).isEqualTo(5003);
    assertThat(failure.retryable()).isTrue();
    assertThat(failure.detail()).isEqualTo("模拟暂时故障");
    assertThat(failure.requestId()).isEqualTo("req-" + TAG + "-0");
    assertThatThrownBy(
            () ->
                batchFailureMapper.insert(
                    failure(unloadFirst, 0, 5003, true, "重复尝试", "req-" + TAG + "-dup")))
        .isInstanceOf(DataAccessException.class);
  }

  @Test
  @Transactional
  void reversalsTrackLinesAndAggregateCommittedCompensation() {
    long runId = createRun();
    long stationA = createStation("RA" + TAG, "撤销站甲", "RR" + TAG, "NRA" + TAG);
    long pickupId = createStation("RP" + TAG, "撤销取车站", "RR" + TAG, "NRP" + TAG);
    long truckId = createTruck(runId, "TR" + TAG, "RR" + TAG);
    long adminId =
        jdbc.queryForObject("SELECT id FROM admin_account WHERE username = 'admin'", Long.class);
    long planId =
        dispatchPlanMapper.insert(
            plan(
                runId,
                "exec-" + TAG + "-rev",
                7500,
                "MANUAL",
                "EXECUTING",
                5,
                5,
                SIM_AT,
                null,
                false,
                0));
    long taskId =
        dispatchTaskMapper.insert(
            replenishTask(runId, stationA, "demand-" + TAG + "-rev", 2, 5, 0, 0, "COMPLETED"));
    long compensationTask =
        dispatchTaskMapper.insert(
            compensateTask(runId, stationA, pickupId, "demand-" + TAG + "-rev-comp", 1));
    long secondCompensationTask =
        dispatchTaskMapper.insert(
            compensateTask(runId, stationA, pickupId, "demand-" + TAG + "-rev-comp-2", 1));
    long tripId =
        dispatchTripMapper.insert(
            trip(planId, 1, truckId, null, pickupId, "COMPLETED", 5, SIM_AT.plusMinutes(10)));
    long allocationId =
        tripAllocationMapper.insert(
            allocation(tripId, taskId, null, stationA, 1, 5, SIM_AT.plusMinutes(10)));

    long first =
        reversalMapper.insert(
            reversal(
                runId,
                "rev-" + TAG,
                1,
                adminId,
                planId,
                null,
                allocationId,
                compensationTask,
                5,
                0,
                "COMPENSATING",
                "撤销方案并反向补偿"));
    long second =
        reversalMapper.insert(
            reversal(
                runId,
                "rev-" + TAG,
                2,
                adminId,
                planId,
                null,
                allocationId,
                null,
                3,
                0,
                "REQUESTED",
                "等待反向任务"));

    ReversalEntity stored = reversalMapper.findById(first);
    assertThat(stored.runId()).isEqualTo(runId);
    assertThat(stored.requestKey()).isEqualTo("rev-" + TAG);
    assertThat(stored.lineNo()).isEqualTo(1);
    assertThat(stored.adminId()).isEqualTo(adminId);
    assertThat(stored.planId()).isEqualTo(planId);
    assertThat(stored.taskId()).isNull();
    assertThat(stored.allocationId()).isEqualTo(allocationId);
    assertThat(stored.compensationTaskId()).isEqualTo(compensationTask);
    assertThat(stored.quantity()).isEqualTo(5);
    assertThat(stored.compensated()).isZero();
    assertThat(stored.state()).isEqualTo("COMPENSATING");
    assertThat(stored.reasonText()).isEqualTo("撤销方案并反向补偿");
    assertThat(stored.resultCode()).isZero();
    assertThat(stored.version()).isZero();
    assertThat(reversalMapper.findByIdForUpdate(first).id()).isEqualTo(first);
    assertThat(reversalMapper.findByCompensationTaskId(compensationTask).id()).isEqualTo(first);

    assertThat(reversalMapper.findByRunIdAndRequestKey(runId, "rev-" + TAG))
        .extracting(ReversalEntity::id)
        .containsExactly(first, second);

    assertThatThrownBy(
            () ->
                reversalMapper.insert(
                    reversal(
                        runId,
                        "rev-" + TAG,
                        1,
                        adminId,
                        planId,
                        null,
                        null,
                        null,
                        1,
                        0,
                        "REQUESTED",
                        "重复行号")))
        .isInstanceOf(DataAccessException.class);
    assertThatThrownBy(
            () ->
                reversalMapper.insert(
                    reversal(
                        runId,
                        "rev-" + TAG,
                        3,
                        adminId,
                        planId,
                        null,
                        allocationId,
                        compensationTask,
                        1,
                        0,
                        "REQUESTED",
                        "重复补偿任务")))
        .isInstanceOf(DataAccessException.class);
    assertThatThrownBy(
            () ->
                reversalMapper.insert(
                    reversal(
                        runId,
                        "rev-" + TAG,
                        4,
                        adminId,
                        planId,
                        taskId,
                        null,
                        null,
                        1,
                        0,
                        "REQUESTED",
                        "主体冲突")))
        .isInstanceOf(DataAccessException.class);

    assertThat(reversalMapper.sumCommittedByAllocationId(allocationId)).isEqualTo(8);
    long failedLine =
        reversalMapper.insert(
            reversal(
                runId,
                "rev-" + TAG,
                3,
                adminId,
                planId,
                null,
                allocationId,
                null,
                4,
                0,
                "FAILED",
                "补偿失败"));
    reversalMapper.insert(
        reversal(
            runId,
            "rev-" + TAG,
            4,
            adminId,
            planId,
            null,
            allocationId,
            null,
            2,
            0,
            "CANCELLED",
            "已取消补偿"));
    assertThat(failedLine).isPositive();
    assertThat(reversalMapper.sumCommittedByAllocationId(allocationId)).isEqualTo(8);

    assertThat(reversalMapper.updateCompensated(first, 5, "COMPENSATED", 0, 0)).isEqualTo(1);
    assertThat(reversalMapper.updateCompensated(first, 5, "COMPENSATED", 0, 0)).isZero();
    ReversalEntity completed = reversalMapper.findById(first);
    assertThat(completed.compensated()).isEqualTo(5);
    assertThat(completed.state()).isEqualTo("COMPENSATED");
    assertThat(completed.version()).isEqualTo(1);
    assertThat(reversalMapper.sumCommittedByAllocationId(allocationId)).isEqualTo(3);

    long taskLevel =
        reversalMapper.insert(
            reversal(
                runId,
                "rev-" + TAG,
                5,
                adminId,
                null,
                taskId,
                null,
                secondCompensationTask,
                0,
                0,
                "REQUESTED",
                "仅停止任务余量"));
    assertThat(taskLevel).isPositive();
    assertThat(reversalMapper.findByRunIdAndRequestKey(runId, "rev-" + TAG))
        .extracting(ReversalEntity::lineNo)
        .containsExactly(1, 2, 3, 4, 5);
  }

  private long createRun() {
    return simulationRunMapper.insert(
        new SimulationRunEntity(
            0,
            null,
            "PAUSED",
            "AUTO",
            0,
            SIM_AT,
            new BigDecimal("1.00"),
            60,
            20261219L,
            "nuist-pukou-v1",
            SIM_AT,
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
  }

  private long createStation(String code, String name, String area, String nodeCode) {
    return stationMapper.insert(
        new StationEntity(0, code, name, area, nodeCode, 100, null, null, 0));
  }

  private long createTruck(long runId, String code, String area) {
    return dispatchTruckMapper.insert(
        new DispatchTruckEntity(
            0, runId, code, area, 20, true, "IDLE", "NODE-" + code, 0, SIM_AT, null, null, 0));
  }

  private DispatchTaskEntity replenishTask(
      long runId,
      long stationId,
      String demandKey,
      int priority,
      int quantity,
      int delivered,
      int claimedPending,
      String state) {
    return new DispatchTaskEntity(
        0,
        runId,
        demandKey,
        null,
        1,
        "REPORT",
        "REPLENISH",
        "SHORTAGE_REPORT",
        stationId,
        null,
        null,
        priority,
        null,
        "HIGH",
        state,
        quantity,
        delivered,
        claimedPending,
        null,
        false,
        SIM_AT,
        0,
        "{}",
        null,
        null,
        0);
  }

  private DispatchTaskEntity preDispatchTask(
      long runId,
      long stationId,
      String demandKey,
      String eventInstanceId,
      int demandRound,
      LocalDateTime deadline,
      int quantity,
      String state,
      Long truckId) {
    return new DispatchTaskEntity(
        0,
        runId,
        demandKey,
        eventInstanceId,
        demandRound,
        "EVENT",
        "PRE_DISPATCH",
        "EVENT_WINDOW",
        stationId,
        null,
        null,
        1,
        deadline,
        "NORMAL",
        state,
        quantity,
        0,
        0,
        truckId,
        false,
        SIM_AT,
        0,
        "{}",
        null,
        null,
        0);
  }

  private DispatchTaskEntity compensateTask(
      long runId, long stationId, long pickupId, String demandKey, int quantity) {
    return new DispatchTaskEntity(
        0,
        runId,
        demandKey,
        null,
        1,
        "COMPENSATION",
        "COMPENSATE",
        "REVERSAL",
        stationId,
        pickupId,
        null,
        2,
        null,
        "HIGH",
        "WAITING",
        quantity,
        0,
        0,
        null,
        false,
        SIM_AT,
        0,
        "{}",
        null,
        null,
        0);
  }

  private DispatchPlanEntity plan(
      long runId,
      String executionKey,
      long cycleNo,
      String source,
      String state,
      int claimed,
      int delivered,
      LocalDateTime simAt,
      LocalDateTime finishAt,
      boolean cancelRequested,
      int resultCode) {
    return new DispatchPlanEntity(
        0,
        runId,
        executionKey,
        cycleNo,
        0,
        source,
        state,
        claimed,
        delivered,
        simAt,
        finishAt,
        cancelRequested,
        resultCode,
        "{}",
        null,
        null,
        0);
  }

  private DispatchTripEntity trip(
      long planId,
      int tripNo,
      long truckId,
      Long activeTruckId,
      long pickupId,
      String state,
      int quantity,
      LocalDateTime eta) {
    return new DispatchTripEntity(
        0,
        planId,
        tripNo,
        truckId,
        activeTruckId,
        pickupId,
        state,
        quantity,
        null,
        eta,
        null,
        1000,
        0,
        "{}",
        null,
        null,
        0);
  }

  private TripAllocationEntity allocation(
      long tripId,
      long taskId,
      Long activeTaskId,
      long stationId,
      int stopNo,
      int quantity,
      LocalDateTime eta) {
    return new TripAllocationEntity(
        0, tripId, taskId, activeTaskId, stationId, stopNo, quantity, 0, eta, null, null, 0);
  }

  private ExecutionBatchEntity batch(
      long tripId,
      String stage,
      int stopNo,
      long stationId,
      int quantity,
      LocalDateTime dueAt,
      String state,
      int retryCount,
      LocalDateTime retryAt) {
    return new ExecutionBatchEntity(
        0,
        tripId,
        stage,
        stopNo,
        stationId,
        quantity,
        dueAt,
        state,
        retryCount,
        retryAt,
        0,
        null,
        null,
        null,
        0);
  }

  private BatchFailureEntity failure(
      long batchId,
      int attemptNo,
      int errorCode,
      boolean retryable,
      String detail,
      String requestId) {
    return new BatchFailureEntity(
        0, batchId, attemptNo, errorCode, retryable, detail, requestId, null);
  }

  private ReversalEntity reversal(
      long runId,
      String requestKey,
      int lineNo,
      long adminId,
      Long planId,
      Long taskId,
      Long allocationId,
      Long compensationTaskId,
      int quantity,
      int compensated,
      String state,
      String reasonText) {
    return new ReversalEntity(
        0,
        runId,
        requestKey,
        lineNo,
        adminId,
        planId,
        taskId,
        allocationId,
        compensationTaskId,
        quantity,
        compensated,
        state,
        reasonText,
        0,
        null,
        null,
        0);
  }
}
