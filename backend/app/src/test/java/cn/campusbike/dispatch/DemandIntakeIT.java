package cn.campusbike.dispatch;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cn.campusbike.campus.persistence.CampusEventEntity;
import cn.campusbike.campus.persistence.CampusEventMapper;
import cn.campusbike.campus.persistence.EventTargetEntity;
import cn.campusbike.campus.persistence.EventTargetMapper;
import cn.campusbike.campus.persistence.StationEntity;
import cn.campusbike.campus.persistence.StationMapper;
import cn.campusbike.campus.persistence.StationPolicyEntity;
import cn.campusbike.campus.persistence.StationPolicyMapper;
import cn.campusbike.dispatch.application.DemandIntakeService;
import cn.campusbike.dispatch.application.DemandIntakeService.ReportReason;
import cn.campusbike.dispatch.persistence.DispatchPlanEntity;
import cn.campusbike.dispatch.persistence.DispatchPlanMapper;
import cn.campusbike.dispatch.persistence.DispatchTaskEntity;
import cn.campusbike.dispatch.persistence.DispatchTaskMapper;
import cn.campusbike.dispatch.persistence.DispatchTaskQuery;
import cn.campusbike.dispatch.persistence.DispatchTaskSortColumn;
import cn.campusbike.dispatch.persistence.DispatchTripEntity;
import cn.campusbike.dispatch.persistence.DispatchTripMapper;
import cn.campusbike.dispatch.persistence.ExecutionBatchEntity;
import cn.campusbike.dispatch.persistence.ExecutionBatchMapper;
import cn.campusbike.dispatch.persistence.TripAllocationEntity;
import cn.campusbike.dispatch.persistence.TripAllocationMapper;
import cn.campusbike.http.ApiException;
import cn.campusbike.http.OperationLogMapper;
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
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

@SpringBootTest
@ActiveProfiles("integration")
class DemandIntakeIT {
  private static final LocalDate MONDAY = LocalDate.of(2026, 12, 21);
  private static final LocalDateTime START_UTC = MONDAY.atStartOfDay().minusMinutes(31);

  @Autowired private DemandIntakeService intake;
  @Autowired private InventoryService inventory;
  @Autowired private InventoryMovementMapper movements;
  @Autowired private SimulationRunMapper runs;
  @Autowired private StationMapper stations;
  @Autowired private StationPolicyMapper policies;
  @Autowired private StationInventoryMapper stocks;
  @Autowired private CampusEventMapper events;
  @Autowired private EventTargetMapper targets;
  @Autowired private DispatchTaskMapper tasks;
  @Autowired private DispatchPlanMapper plans;
  @Autowired private DispatchTripMapper trips;
  @Autowired private TripAllocationMapper allocations;
  @Autowired private ExecutionBatchMapper batches;
  @Autowired private DispatchTruckMapper trucks;
  @Autowired private OperationLogMapper logs;
  @Autowired private PlatformTransactionManager transactions;
  @Autowired private JdbcTemplate jdbc;
  @Autowired private ObjectMapper json;

  private long runId;
  private long adminId;
  private long first;
  private long second;
  private long third;
  private long pickup;
  private long truck;
  private long rideNumber;
  private Long previousRun;
  private LocalDateTime simAt;
  private String tag;
  private List<Long> stationIds;

  @Test
  @Transactional
  void eventActivatesAtThirtyMinutesUpgradesAndCreatesOnlyOneNewRound() throws Exception {
    open(18, 24, 24);
    long eventId = event(first, LocalTime.of(8, 0), "DELTA", 2, "DEMAND");
    cycle(START_UTC);
    assertThat(pool()).isEmpty();
    cycle(START_UTC.plusMinutes(1));
    var firstRound = pool().getFirst();
    assertThat(firstRound.source()).isEqualTo("EVENT");
    assertThat(firstRound.quantity()).isEqualTo(8);
    assertThat(firstRound.priority()).isEqualTo(3);
    var baseline = json.readTree(firstRound.snapshot());
    assertThat(baseline.path("target").asInt()).isEqualTo(26);
    assertThat(baseline.path("onHand").asInt()).isEqualTo(18);
    assertThat(baseline.path("movementId").asLong())
        .isEqualTo(movements.findByRunId(runId).getLast().id());
    var trip = reserve(firstRound, 8);
    takeOff(trip);
    cycle(START_UTC.plusMinutes(21));
    assertThat(tasks.findById(firstRound.id()).priority()).isEqualTo(1);
    assertThat(tasks.findById(firstRound.id()).quantity()).isEqualTo(8);
    var rerun = intake.rerunEvent(eventId, MONDAY, adminId, request(), "event-first");
    assertThat(rerun.items())
        .singleElement()
        .satisfies(item -> assertThat(item.taskId()).isEqualTo(firstRound.id()));
    assertThat(pool()).hasSize(1);
    deliver(trip);
    var completed = tasks.findById(firstRound.id());
    ride(first, pickup, 3);
    cycle(START_UTC.plusMinutes(22));
    cycle(START_UTC.plusMinutes(23));
    var secondRound = pool().getLast();
    assertThat(pool()).hasSize(2);
    assertThat(secondRound.eventInstanceId()).isEqualTo(firstRound.eventInstanceId());
    assertThat(secondRound.demandRound()).isEqualTo(2);
    assertThat(secondRound.quantity()).isEqualTo(3);
    assertThat(tasks.findById(firstRound.id())).isEqualTo(completed);
    assertThat(tasks.updateState(secondRound.id(), "CANCELLED", 0, secondRound.version()))
        .isEqualTo(1);
    cycle(START_UTC.plusMinutes(24));
    assertThat(pool()).hasSize(2);
    ride(pickup, first, 3);
    cycle(START_UTC.plusMinutes(25));
    assertThat(pool()).hasSize(2);
    ride(first, pickup, 3);
    cycle(START_UTC.plusMinutes(26));
    assertThat(pool()).hasSize(3);
    assertThat(pool().getLast().demandRound()).isEqualTo(3);
  }

  @Test
  @Transactional
  void crossMidnightKeepsTheMondayInstanceAndExpiresAfterFinalDeliveryPhase() {
    open(18, 24, 24);
    long eventId = event(first, LocalTime.of(0, 15, 30), "ABSOLUTE", 22, "DEMAND");
    event(first, LocalTime.of(0, 25), "ABSOLUTE", 23, "SUPPLY");
    var beforeMidnight = MONDAY.minusDays(1).atTime(15, 46);
    cycle(beforeMidnight);
    var firstRound = pool().getFirst();
    assertThat(firstRound.eventInstanceId()).startsWith(MONDAY + ":" + eventId + ":");
    cycle(beforeMidnight.plusMinutes(15));
    assertThat(pool()).hasSize(1);
    assertThat(pool().getFirst().id()).isEqualTo(firstRound.id());
    var trip = reserve(firstRound, 4);
    cycle(MONDAY.minusDays(1).atTime(16, 15, 30));
    assertThat(tasks.findById(firstRound.id()).state()).isEqualTo("EXPIRED");
    assertThat(trips.findById(trip.tripId()).state()).isEqualTo("CANCELLED");
    assertThat(stock(first).reservedIn()).isZero();
    assertThat(stock(pickup).reservedOut()).isZero();
    assertThat(intake.supplySnapshot(runId))
        .filteredOn(row -> row.stationId() == first)
        .singleElement()
        .satisfies(row -> assertThat(row.target()).isEqualTo(23));
    assertThatThrownBy(() -> intake.rerunEvent(eventId, MONDAY, adminId, request(), "late"))
        .isInstanceOfSatisfying(
            ApiException.class, failure -> assertThat(failure.code()).isEqualTo(3003));
  }

  @Test
  @Transactional
  void eventTakesOverReservedRealtimeDemandAndPreservesAlreadyLoadedDelivery() {
    open(10, 10, 24);
    event(first, LocalTime.of(8, 0), "ABSOLUTE", 22, "DEMAND");
    event(second, LocalTime.of(8, 0), "ABSOLUTE", 22, "DEMAND");
    cycle(START_UTC);
    var firstRealtime = pool().getFirst();
    var secondRealtime = pool().getLast();
    var loaded = reserve(firstRealtime, 5);
    takeOff(loaded);
    truck = newTruck("T02");
    var reserved = reserve(secondRealtime, 6);

    cycle(START_UTC.plusMinutes(1));

    assertThat(tasks.findById(firstRealtime.id()))
        .satisfies(
            task -> {
              assertThat(task.state()).isEqualTo("EXECUTING");
              assertThat(task.cancelRequested()).isTrue();
              assertThat(task.quantity()).isEqualTo(5);
            });
    assertThat(tasks.findById(secondRealtime.id()).state()).isEqualTo("CANCELLED");
    assertThat(plans.findById(reserved.planId()).state()).isEqualTo("FAILED");
    assertThat(trips.findById(reserved.tripId()).activeTruckId()).isNull();
    assertThat(batches.findById(reserved.loadId()).state()).isEqualTo("CANCELLED");
    assertThat(batches.findById(reserved.unloadId()).state()).isEqualTo("CANCELLED");
    assertThat(stock(first).reservedIn()).isEqualTo(5);
    assertThat(stock(second).reservedIn()).isZero();
    assertThat(stock(pickup).reservedOut()).isZero();
    assertThat(pool())
        .filteredOn(task -> task.taskType().equals("PRE_DISPATCH"))
        .extracting(DispatchTaskEntity::quantity)
        .containsExactly(7, 12);
    deliver(loaded);
    cycle(START_UTC.plusMinutes(2));
    assertThat(stock(first).onHand()).isEqualTo(15);
    assertThat(stock(first).reservedIn()).isZero();
    assertThat(pool())
        .filteredOn(task -> task.taskType().equals("PRE_DISPATCH"))
        .extracting(DispatchTaskEntity::quantity)
        .containsExactly(7, 12);
    assertThat(stocks.sumOnHandByRunId(runId) + trucks.sumCargoByRunId(runId)).isEqualTo(720);
  }

  @Test
  @Transactional
  void realtimeHysteresisCooldownAndPatrolMinuteAreMeasuredInSimulationTime() {
    open(12, 24, 24);
    cycle(START_UTC);
    assertThat(pool()).isEmpty();
    at(START_UTC.plusSeconds(1));
    ride(first, pickup, 1);
    cycle(simAt);
    assertThat(pool()).isEmpty();
    cycle(START_UTC.plusMinutes(1));
    var task = pool().getFirst();
    assertThat(task.quantity()).isEqualTo(13);
    assertThat(task.simAt()).isEqualTo(START_UTC.plusMinutes(1));
    assertThat(stock(first).alertCycle()).isEqualTo(1);
    ride(pickup, first, 12);
    cycle(simAt.plusMinutes(1));
    assertThat(stock(first).alertOpen()).isTrue();
    assertThat(pool()).hasSize(1);
    var trip = reserve(tasks.findById(task.id()), 1);
    takeOff(trip);
    deliver(trip);
    cycle(simAt);
    assertThat(stock(first).alertOpen()).isFalse();
    var until = simAt.plusMinutes(10);
    assertThat(stock(first).cooldownUntil()).isEqualTo(until);
    ride(first, pickup, 19);
    cycle(until.minusMinutes(1));
    assertThat(pool()).hasSize(1);
    assertThat(logs.findAllByRequestId("intake-" + runId + "-" + simAt))
        .anySatisfy(row -> assertThat(row.resultCode()).isEqualTo(3004));
    cycle(until);
    assertThat(stock(first).alertCycle()).isEqualTo(2);
    assertThat(pool().getLast().urgency()).isEqualTo("HIGH");
  }

  @Test
  @Transactional
  void fullyCommittedRealtimeInfluxCoversTheEventAndRerunWithoutADuplicate() {
    open(10, 24, 24);
    long eventId = event(first, LocalTime.of(8, 0), "ABSOLUTE", 18, "DEMAND");
    cycle(START_UTC);
    var realtime = pool().getFirst();
    var trip = reserve(realtime, 8);
    takeOff(trip);
    cycle(START_UTC.plusMinutes(1));
    var rerun = intake.rerunEvent(eventId, MONDAY, adminId, request(), "covered-event");
    assertThat(rerun.items())
        .singleElement()
        .satisfies(
            item -> {
              assertThat(item.taskId()).isNull();
              assertThat(item.resultCode()).isZero();
            });
    assertThat(pool())
        .singleElement()
        .satisfies(task -> assertThat(task.id()).isEqualTo(realtime.id()));
    assertThat(stock(first).reservedIn()).isEqualTo(8);
  }

  @Test
  @Transactional
  void eventTakeoverReleasesOnlyItsStopOnAReservedCombinedTrip() {
    open(10, 10, 24);
    event(first, LocalTime.of(8, 0), "ABSOLUTE", 22, "DEMAND");
    cycle(START_UTC);
    var firstTask = pool().getFirst();
    var secondTask = pool().getLast();
    var trip = reserve(firstTask, 5, secondTask, 6);

    cycle(START_UTC.plusMinutes(1));

    assertThat(tasks.findById(firstTask.id()).state()).isEqualTo("CANCELLED");
    assertThat(tasks.findById(secondTask.id()).state()).isEqualTo("CLAIMED");
    assertThat(trips.findById(trip.tripId()).quantity()).isEqualTo(6);
    assertThat(trips.findById(trip.tripId()).activeTruckId()).isEqualTo(truck);
    assertThat(batches.findById(trip.loadId()).quantity()).isEqualTo(6);
    assertThat(batches.findById(trip.unloadId()).state()).isEqualTo("CANCELLED");
    assertThat(batches.findByTripId(trip.tripId()).getLast().state()).isEqualTo("PENDING");
    assertThat(stock(first).reservedIn()).isZero();
    assertThat(stock(second).reservedIn()).isEqualTo(6);
    assertThat(stock(pickup).reservedOut()).isEqualTo(6);
  }

  @Test
  @Transactional
  void shortageReportsAndInspectionMergeAndKeepTheirAuditWhileSurplusOnlyMarksSupply() {
    open(6, 5, 24);
    long eventId = event(third, LocalTime.of(8, 0), "ABSOLUTE", 26, "DEMAND");
    at(START_UTC.plusMinutes(1));
    int initialMovements = movements.findByRunId(runId).size();
    var reportRequest = request();
    var report =
        intake.submitReport(first, ReportReason.SHORTAGE_REPORT, "站点车辆不足", adminId, reportRequest);
    assertThat(report.disposition()).isEqualTo("CREATED_TASK");
    assertThat(
            intake
                .submitReport(first, ReportReason.SHORTAGE_REPORT, null, adminId, request())
                .taskId())
        .isEqualTo(report.taskId());
    var inspection = intake.inspect(null, adminId, request());
    assertThat(inspection.checked()).isEqualTo(stationIds.size());
    assertThat(inspection.taskIds()).contains(report.taskId());
    assertThat(tasks.findById(report.taskId()).source()).isEqualTo("REPORT");
    assertThat(tasks.findById(report.taskId()).priority()).isEqualTo(4);
    assertThat(pool())
        .filteredOn(task -> task.stationId() == second)
        .singleElement()
        .satisfies(task -> assertThat(task.priority()).isEqualTo(2));
    var eventReport =
        intake.submitReport(third, ReportReason.SHORTAGE_REPORT, null, adminId, request());
    assertThat(eventReport.disposition()).isEqualTo("LINKED_EVENT");
    assertThat(tasks.findById(eventReport.taskId()).eventId()).isEqualTo(eventId);
    assertThat(logs.findAllByRequestId(reportRequest))
        .anySatisfy(
            row -> {
              assertThat(row.taskId()).isEqualTo(report.taskId());
              assertThat(row.detail()).contains("站点车辆不足");
            });
    assertThat(movements.findByRunId(runId)).hasSize(initialMovements);
  }

  @Test
  @Transactional
  void surplusIsOnlyACandidateEvenWhenNoDemandExistsAndManualOperationsAreIdempotent() {
    open(24, 24, 24);
    int initialMovements = movements.findByRunId(runId).size();
    for (int i = 0; i < 2; i++) {
      var result =
          intake.submitReport(pickup, ReportReason.SURPLUS_REPORT, null, adminId, request());
      assertThat(result.taskId()).isNull();
      assertThat(result.disposition()).isEqualTo("RECORDED_ONLY");
    }
    assertThat(pool()).isEmpty();
    assertThat(movements.findByRunId(runId)).hasSize(initialMovements);
    assertThat(intake.supplySnapshot(runId))
        .filteredOn(DemandIntakeService.SupplyStation::reportedCandidate)
        .singleElement()
        .satisfies(row -> assertThat(row.stationId()).isEqualTo(pickup));

    setMode("MANUAL");
    ride(first, pickup, 15);
    assertThat(intake.inspect(null, adminId, request()).taskIds()).isEmpty();
    assertThat(
            intake
                .submitReport(first, ReportReason.SHORTAGE_REPORT, null, adminId, request())
                .taskId())
        .isNull();
    assertThat(pool()).isEmpty();
    long task = intake.createManualTask(first, null, adminId, request(), "manual-key");
    assertThat(intake.createManualTask(first, null, adminId, request(), "manual-key"))
        .isEqualTo(task);
    assertThat(tasks.findById(task).source()).isEqualTo("MANUAL");
    assertThatThrownBy(
            () -> intake.createManualTask(second, null, adminId, request(), "manual-key"))
        .isInstanceOfSatisfying(
            ApiException.class, failure -> assertThat(failure.code()).isEqualTo(2002));

    long eventId = event(third, LocalTime.of(8, 0), "ABSOLUTE", 26, "DEMAND");
    cycle(START_UTC.plusMinutes(1));
    assertThat(pool()).hasSize(1);
    var rerun = intake.rerunEvent(eventId, MONDAY, adminId, request(), "manual-rerun");
    assertThat(intake.rerunEvent(eventId, MONDAY, adminId, request(), "manual-rerun"))
        .isEqualTo(rerun);
    assertThat(pool()).hasSize(2);
  }

  @Test
  void concurrentFullCampusAndSingleStationIntakeCommitTheSameDemand() throws Exception {
    var tx = new TransactionTemplate(transactions);
    tx.executeWithoutResult(status -> open(10, 24, 24));
    try (var executor = Executors.newFixedThreadPool(2)) {
      var ready = new CountDownLatch(2);
      var start = new CountDownLatch(1);
      var patrol =
          executor.submit(
              () -> {
                ready.countDown();
                assertThat(start.await(5, TimeUnit.SECONDS)).isTrue();
                intake.evaluateCycle(runId, START_UTC);
                return null;
              });
      var report =
          executor.submit(
              () -> {
                ready.countDown();
                assertThat(start.await(5, TimeUnit.SECONDS)).isTrue();
                return intake.submitReport(
                    first, ReportReason.SHORTAGE_REPORT, null, adminId, request());
              });
      assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
      start.countDown();
      patrol.get(10, TimeUnit.SECONDS);
      var result = report.get(10, TimeUnit.SECONDS);
      assertThat(pool())
          .singleElement()
          .satisfies(
              task -> {
                assertThat(task.id()).isEqualTo(result.taskId());
                assertThat(task.quantity()).isEqualTo(14);
              });
      assertThat(stock(first).alertCycle()).isEqualTo(1);
    } finally {
      tx.executeWithoutResult(
          status -> {
            jdbc.update("DELETE FROM operation_log WHERE run_id = ?", runId);
            jdbc.update("DELETE FROM dispatch_task WHERE run_id = ?", runId);
            jdbc.update("DELETE FROM inventory_movement WHERE run_id = ?", runId);
            jdbc.update("DELETE FROM dispatch_truck WHERE run_id = ?", runId);
            jdbc.update("DELETE FROM station_inventory WHERE run_id = ?", runId);
            jdbc.update("DELETE FROM simulation_run WHERE id = ?", runId);
            for (long id : stationIds) {
              jdbc.update("DELETE FROM station_policy WHERE station_id = ?", id);
              jdbc.update("DELETE FROM station WHERE id = ?", id);
            }
            if (previousRun != null) {
              jdbc.update("UPDATE simulation_run SET active_slot = 1 WHERE id = ?", previousRun);
            }
          });
    }
  }

  private void open(int firstCount, int secondCount, int thirdCount) {
    tag = UUID.randomUUID().toString().substring(0, 8);
    simAt = START_UTC;
    adminId =
        jdbc.queryForObject("SELECT id FROM admin_account WHERE username = 'admin'", Long.class);
    var previous = runs.findActiveForUpdate();
    if (previous != null) {
      previousRun = previous.id();
      assertThat(runs.archiveActive(previous.id(), previous.sceneSnapshot(), previous.version()))
          .isEqualTo(1);
    }
    runId =
        runs.insert(
            new SimulationRunEntity(
                0,
                1,
                "RUNNING",
                "AUTO",
                0,
                simAt,
                BigDecimal.ONE,
                60,
                20261219L,
                "nuist-pukou-v1",
                simAt,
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
    first = station("A", 60, 24);
    second = station("B", 60, 24);
    third = station("C", 60, 24);
    pickup = station("D", 240, 96);
    var initial = new LinkedHashMap<Long, Integer>();
    initial.put(first, firstCount);
    initial.put(second, secondCount);
    initial.put(third, thirdCount);
    initial.put(pickup, 240 - firstCount - secondCount - thirdCount);
    for (int i = 0; i < 20; i++) {
      initial.put(station("S" + i, 51, 24), 24);
    }
    stationIds = List.copyOf(initial.keySet());
    truck = newTruck("T01");
    inventory.initializeRoundInventory(runId, initial, simAt);
  }

  private long station(String suffix, int capacity, int baseTarget) {
    String code = suffix + "-" + tag;
    long id =
        stations.insert(new StationEntity(0, code, code, "WEST", code, capacity, null, null, 0));
    assertThat(
            policies.insertBatch(
                List.of(new StationPolicyEntity(0, id, baseTarget, 10, 20, 40, 10, null, null, 0))))
        .isEqualTo(1);
    return id;
  }

  private long newTruck(String code) {
    return trucks.insert(
        new DispatchTruckEntity(
            0, runId, code, "WEST", 20, true, "IDLE", "DEPOT", 0, simAt, null, null, 0));
  }

  private long event(
      long stationId, LocalTime localTime, String mode, int value, String direction) {
    long id =
        events.insert(
            new CampusEventEntity(
                0, "事件-" + tag, "CLASS_START", localTime, 1, true, null, null, 0));
    targets.insert(new EventTargetEntity(0, id, stationId, mode, value, direction, "作息目标", null));
    return id;
  }

  private void at(LocalDateTime time) {
    var run = runs.findById(runId);
    assertThat(
            runs.updateProgress(
                runId, time, run.cursorNo() + 1, "EVENT", null, null, 0, run.version()))
        .isEqualTo(1);
    simAt = time;
  }

  private void cycle(LocalDateTime time) {
    at(time);
    intake.evaluateCycle(runId, time);
  }

  private void setMode(String mode) {
    var run = runs.findById(runId);
    assertThat(
            runs.updateControl(
                runId,
                run.clock(),
                mode,
                run.modeEpoch() + 1,
                run.speed(),
                null,
                null,
                run.configVersion()))
        .isEqualTo(1);
  }

  private void ride(long from, long to, int quantity) {
    long cursor = ++rideNumber;
    inventory.applyRide(runId, "ride-" + cursor, cursor, from, to, quantity, simAt);
  }

  private Trip reserve(DispatchTaskEntity task, int quantity) {
    return reserve(task, quantity, null, 0);
  }

  private Trip reserve(
      DispatchTaskEntity task, int quantity, DispatchTaskEntity extra, int extraQty) {
    int total = quantity + extraQty;
    long plan =
        plans.insert(
            new DispatchPlanEntity(
                0,
                runId,
                "fixture-" + task.id(),
                task.id(),
                0,
                task.source(),
                "PENDING",
                total,
                0,
                simAt,
                null,
                false,
                0,
                "{}",
                null,
                null,
                0));
    long trip =
        trips.insert(
            new DispatchTripEntity(
                0,
                plan,
                1,
                truck,
                truck,
                pickup,
                "RESERVED",
                total,
                null,
                simAt,
                null,
                500,
                0,
                "{}",
                null,
                null,
                0));
    long allocation =
        allocations.insert(
            new TripAllocationEntity(
                0,
                trip,
                task.id(),
                task.id(),
                task.stationId(),
                1,
                quantity,
                0,
                simAt,
                null,
                null,
                0));
    claim(task, quantity);
    var dropoffs = new LinkedHashMap<Long, Integer>();
    dropoffs.put(task.stationId(), quantity);
    long load = batch(trip, "LOAD", 0, pickup, total);
    long unload = batch(trip, "UNLOAD", 1, task.stationId(), quantity);
    if (extra != null) {
      allocations.insert(
          new TripAllocationEntity(
              0,
              trip,
              extra.id(),
              extra.id(),
              extra.stationId(),
              2,
              extraQty,
              0,
              simAt,
              null,
              null,
              0));
      claim(extra, extraQty);
      dropoffs.put(extra.stationId(), extraQty);
      batch(trip, "UNLOAD", 2, extra.stationId(), extraQty);
    }
    inventory.reservePickupAndDropoff(runId, pickup, total, dropoffs, simAt);
    return new Trip(
        plan, trip, allocation, task.id(), task.stationId(), truck, quantity, load, unload);
  }

  private void claim(DispatchTaskEntity task, int quantity) {
    assertThat(tasks.claim(task.id(), truck, task.version())).isEqualTo(1);
    assertThat(tasks.updateClaimedPending(task.id(), quantity, task.version() + 1)).isEqualTo(1);
  }

  private void takeOff(Trip trip) {
    assertThat(plans.updateState(trip.planId(), "EXECUTING", 0, 0)).isEqualTo(1);
    assertThat(trips.markDeparted(trip.tripId(), simAt, 0)).isEqualTo(1);
    var task = tasks.findById(trip.taskId());
    assertThat(tasks.updateState(task.id(), "EXECUTING", 0, task.version())).isEqualTo(1);
    assertThat(batches.claim(trip.loadId(), 0)).isEqualTo(1);
    inventory.commitLoad(runId, trip.loadId(), pickup, trip.truckId(), trip.quantity(), simAt);
    assertThat(batches.updateState(trip.loadId(), "SUCCESS", 0, simAt, 1)).isEqualTo(1);
  }

  private void deliver(Trip trip) {
    assertThat(batches.claim(trip.unloadId(), 0)).isEqualTo(1);
    inventory.commitUnload(
        runId, trip.unloadId(), trip.stationId(), trip.truckId(), trip.quantity(), simAt);
    assertThat(batches.updateState(trip.unloadId(), "SUCCESS", 0, simAt, 1)).isEqualTo(1);
    assertThat(allocations.updateDelivered(trip.allocationId(), trip.quantity(), 0)).isEqualTo(1);
    assertThat(allocations.releaseActiveTask(trip.allocationId(), 1)).isEqualTo(1);
    assertThat(trips.releaseActiveTruck(trip.tripId(), "COMPLETED", simAt, 1)).isEqualTo(1);
    assertThat(plans.updateProgress(trip.planId(), "SUCCESS", trip.quantity(), simAt, 0, 1))
        .isEqualTo(1);
    var task = tasks.findById(trip.taskId());
    assertThat(tasks.updateClaimedPending(task.id(), 0, task.version())).isEqualTo(1);
    assertThat(tasks.updateDelivered(task.id(), trip.quantity(), task.version() + 1)).isEqualTo(1);
    assertThat(tasks.releaseClaim(task.id(), "COMPLETED", task.version() + 2)).isEqualTo(1);
  }

  private long batch(long trip, String stage, int stop, long stationId, int quantity) {
    return batches.insert(
        new ExecutionBatchEntity(
            0, trip, stage, stop, stationId, quantity, simAt, "PENDING", 0, null, 0, null, null,
            null, 0));
  }

  private List<DispatchTaskEntity> pool() {
    return tasks.findPage(
        new DispatchTaskQuery(
            runId, null, null, null, null, null, null, DispatchTaskSortColumn.ID, true, 0, 100));
  }

  private StationInventoryEntity stock(long stationId) {
    return stocks.findByRunIdAndStationId(runId, stationId);
  }

  private static String request() {
    return UUID.randomUUID().toString();
  }

  private record Trip(
      long planId,
      long tripId,
      long allocationId,
      long taskId,
      long stationId,
      long truckId,
      int quantity,
      long loadId,
      long unloadId) {}
}
