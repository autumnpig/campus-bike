package cn.campusbike.dispatch;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cn.campusbike.campus.domain.ScenarioCatalog;
import cn.campusbike.campus.persistence.StationMapper;
import cn.campusbike.dispatch.application.DemandIntakeService;
import cn.campusbike.dispatch.application.DemandIntakeService.ReportReason;
import cn.campusbike.dispatch.application.DispatchSchedulingService;
import cn.campusbike.dispatch.application.DispatchSchedulingService.PlanningStarted;
import cn.campusbike.dispatch.application.DispatchSchedulingService.TaskSource;
import cn.campusbike.dispatch.persistence.DispatchPlanMapper;
import cn.campusbike.dispatch.persistence.DispatchTaskEntity;
import cn.campusbike.dispatch.persistence.DispatchTaskMapper;
import cn.campusbike.dispatch.persistence.DispatchTripMapper;
import cn.campusbike.dispatch.persistence.ExecutionBatchMapper;
import cn.campusbike.dispatch.persistence.TripAllocationMapper;
import cn.campusbike.http.ApiException;
import cn.campusbike.inventory.application.InventoryService;
import cn.campusbike.inventory.persistence.DispatchTruckEntity;
import cn.campusbike.inventory.persistence.DispatchTruckMapper;
import cn.campusbike.inventory.persistence.StationInventoryEntity;
import cn.campusbike.inventory.persistence.StationInventoryMapper;
import cn.campusbike.simulation.application.ScenarioBootstrapService;
import cn.campusbike.simulation.persistence.SimulationRunEntity;
import cn.campusbike.simulation.persistence.SimulationRunMapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Objects;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

@SpringBootTest
@ActiveProfiles("integration")
class DispatchClaimConcurrencyIT {
  private static final LocalDateTime START = LocalDateTime.of(2026, 12, 20, 23, 0);

  @Autowired private DispatchSchedulingService scheduler;
  @Autowired private DemandIntakeService intake;
  @Autowired private ScenarioBootstrapService bootstrap;
  @Autowired private ScenarioCatalog catalog;
  @Autowired private StationMapper stations;
  @Autowired private SimulationRunMapper runs;
  @Autowired private DispatchTaskMapper tasks;
  @Autowired private DispatchTruckMapper trucks;
  @Autowired private DispatchPlanMapper plans;
  @Autowired private DispatchTripMapper trips;
  @Autowired private ExecutionBatchMapper batches;
  @Autowired private TripAllocationMapper allocations;
  @Autowired private StationInventoryMapper stocks;
  @Autowired private InventoryService inventory;
  @Autowired private JdbcTemplate jdbc;
  @Autowired private ObjectMapper json;
  @Autowired private PlatformTransactionManager transactions;
  @Autowired private PlanningListener listener;

  private long runId;
  private long priorRunId;
  private List<Long> bootstrappedStations = List.of();
  private List<Long> bootstrappedEvents = List.of();

  @Test
  void concurrentInspectionReportAndClaimPreserveAnEightBikeGap() throws Exception {
    open(2);
    long station = stations.findByCode("S01").id();
    long source = stations.findByCode("S09").id();
    inventory.applyRide(runId, "fixture-fill", 1, source, station, 16, START);
    long admin = adminId();
    long task =
        intake
            .submitReport(station, ReportReason.SHORTAGE_REPORT, null, admin, requestId())
            .taskId();
    var start = new CyclicBarrier(3);
    try (var workers = Executors.newFixedThreadPool(3)) {
      var inspection =
          workers.submit(
              () -> {
                start.await(10, TimeUnit.SECONDS);
                return intake.inspect(station, admin, requestId());
              });
      var report =
          workers.submit(
              () -> {
                start.await(10, TimeUnit.SECONDS);
                return intake.submitReport(
                    station, ReportReason.SHORTAGE_REPORT, null, admin, requestId());
              });
      var claim =
          workers.submit(
              () -> {
                start.await(10, TimeUnit.SECONDS);
                return schedule(START);
              });
      inspection.get(15, TimeUnit.SECONDS);
      report.get(15, TimeUnit.SECONDS);
      assertThat(claim.get(15, TimeUnit.SECONDS).claimed()).isEqualTo(8);
    }
    assertThat(allocations.findByTaskId(task))
        .singleElement()
        .satisfies(
            row -> {
              assertThat(row.activeTaskId()).isEqualTo(task);
              assertThat(row.quantity()).isEqualTo(8);
            });
    assertThat(stock("S01").reservedIn()).isEqualTo(8);
    assertConservation();
  }

  @Test
  void manualRequestReplaysAndCombinedAllocationsShareOneUnloadBatch() throws Exception {
    open(1);
    control("RUNNING", "MANUAL", 1);
    long first = demand("S01", 8, "HIGH");
    long second = demand("S01", 8, "LOW");
    long unselected = demand("S02", 20, "HIGH");
    assertThat(schedule(START, 1).resultCode()).isEqualTo(2003);
    var requestedAt = START.plusSeconds(7);
    advance(requestedAt);
    long admin = adminId();
    String key = requestId();
    var accepted =
        scheduler.requestManual(
            runId, 1, List.of(first, second), TaskSource.PATROL, admin, requestId(), key);
    assertThat(accepted.state()).isEqualTo("ACCEPTED");
    assertThat(
            scheduler.requestManual(
                runId,
                1,
                List.of(second, first, first),
                TaskSource.PATROL,
                admin,
                requestId(),
                key))
        .isEqualTo(accepted);
    assertThatThrownBy(
            () ->
                scheduler.requestManual(
                    runId, 1, List.of(unselected), TaskSource.PATROL, admin, requestId(), key))
        .isInstanceOfSatisfying(
            ApiException.class, error -> assertThat(error.code()).isEqualTo(2002));
    assertThat(planCount()).isZero();
    var next = START.plusMinutes(1);
    advance(next);
    var result = schedule(next, 1);
    assertThat(result.claimed()).isEqualTo(16);
    assertThat(scheduler.manualResult(accepted.requestId()).planId()).isEqualTo(result.planId());
    assertThat(plans.findById(result.planId()).source()).isEqualTo("MANUAL");
    assertThat(tasks.findById(unselected).state()).isEqualTo("WAITING");
    var trip = trips.findByPlanId(result.planId()).getFirst();
    assertThat(allocations.findByTripId(trip.id())).hasSize(2).allMatch(row -> row.stopNo() == 1);
    var execution = batches.findByTripId(trip.id());
    assertThat(execution).hasSize(2);
    assertThat(execution.getLast().quantity()).isEqualTo(16);
    var route = json.readTree(trip.route());
    var pickupAt = Instant.parse(route.required("pickupArriveAt").asText());
    var unloadAt = Instant.parse(route.required("stops").get(0).required("arriveAt").asText());
    assertThat(execution.getFirst().dueAt().toInstant(ZoneOffset.UTC))
        .isEqualTo(pickupAt.plusSeconds(240));
    assertThat(execution.getLast().dueAt().toInstant(ZoneOffset.UTC))
        .isEqualTo(unloadAt.plusSeconds(240));
    assertConservation();
  }

  @Test
  void modeChangeBetweenSnapshotAndClaimInvalidatesAutomaticAuthorization() {
    open(1);
    long task = demand("S01", 8, "HIGH");
    listener.onPlanning = event -> control("RUNNING", "MANUAL", 1);
    assertThat(schedule(START).resultCode()).isEqualTo(2003);
    assertThat(tasks.findById(task).state()).isEqualTo("WAITING");
    assertThat(planCount()).isZero();
    assertThat(stock("S01").reservedIn()).isZero();
  }

  @Test
  void stepAllowsAutomaticClaimsWhilePaused() {
    open(1);
    long task = demand("S01", 8, "HIGH");
    control("PAUSED", "AUTO", 0);
    assertThat(schedule(START).resultCode()).isEqualTo(2003);
    assertThat(planCount()).isZero();
    transaction()
        .executeWithoutResult(
            status -> {
              var run = runs.findActiveForUpdate();
              assertThat(
                      runs.updateProgress(
                          runId,
                          START,
                          run.cursorNo(),
                          "DISPATCH",
                          START.plusMinutes(1),
                          requestId(),
                          0,
                          run.version()))
                  .isEqualTo(1);
            });
    assertThat(schedule(START).claimed()).isEqualTo(8);
    assertThat(tasks.findById(task).state()).isEqualTo("CLAIMED");
    assertThat(runs.findById(runId).clock()).isEqualTo("PAUSED");
  }

  @Test
  void preDispatchUsesIntakesEventWindowAndKeepsItsBaseline() throws Exception {
    open(1);
    control("RUNNING", "MANUAL", 1);
    var eventStart = START.plusMinutes(30).plusSeconds(2);
    advance(eventStart);
    var localDate = eventStart.plusHours(8).toLocalDate();
    long eventId = jdbc.queryForObject("SELECT id FROM campus_event WHERE name = '上课'", Long.class);
    long admin = adminId();
    var rerun = intake.rerunEvent(eventId, localDate, admin, requestId(), requestId());
    var demandIds =
        rerun.items().stream()
            .map(DemandIntakeService.PreDispatchItem::taskId)
            .filter(Objects::nonNull)
            .toList();
    assertThat(demandIds).hasSize(1);
    var request =
        scheduler.requestPreDispatch(
            runId, 1, demandIds, TaskSource.MANUAL, admin, requestId(), requestId());
    long destination = stations.findByCode("S02").id();
    inventory.applyRide(
        runId,
        "event-arrival",
        1,
        stations.findByCode("S09").id(),
        destination,
        8,
        eventStart.plusSeconds(1));
    var next = START.plusMinutes(31);
    advance(next);
    var result = schedule(next, 1);
    assertThat(result.claimed()).isPositive().isLessThanOrEqualTo(18);
    assertThat(scheduler.manualResult(request.requestId()).planId()).isEqualTo(result.planId());
    var baseline = json.readTree(plans.findById(result.planId()).snapshot());
    assertThat(baseline.required("afterMovementId").asLong()).isPositive();
    assertThat(baseline.required("stations"))
        .anySatisfy(
            station -> {
              assertThat(station.required("stationId").asLong()).isEqualTo(destination);
              assertThat(station.required("baselineAt").asText())
                  .isEqualTo(eventStart.toInstant(ZoneOffset.UTC).toString());
              assertThat(station.required("onHand").asInt()).isZero();
              assertThat(station.required("effectiveTarget").asInt()).isEqualTo(26);
              assertThat(station.required("gap").asInt()).isEqualTo(26);
              assertThat(station.required("afterMovementId").asLong())
                  .isLessThan(baseline.required("afterMovementId").asLong());
            });
    assertConservation();
  }

  @Test
  void competingPlannersShareOneTaskAndWriteReservationsOnce() throws Exception {
    open(2);
    long task = demand("S01", 8, "HIGH");
    var results = compete(START);
    assertThat(results.getFirst()).isEqualTo(results.getLast());
    assertThat(results.getFirst().claimed()).isEqualTo(8);
    var trip = trips.findByPlanId(results.getFirst().planId()).getFirst();
    assertThat(trips.findActiveByRunId(runId)).hasSize(1);
    assertThat(allocations.findByTaskId(task)).hasSize(1);
    assertThat(stock("S01").reservedIn()).isEqualTo(8);
    assertThat(stocks.findByRunIdAndStationId(runId, trip.pickupId()).reservedOut()).isEqualTo(8);
    assertConservation();
  }

  @Test
  void competingPlannersClaimOnlyOneOfTwoTripsWhenTheyShareOneTruck() throws Exception {
    open(1);
    long first = demand("S01", 20, "HIGH");
    long second = demand("S02", 20, "LOW");
    var results = compete(START);
    assertThat(results).containsOnly(results.getFirst());
    assertThat(results.getFirst().claimed()).isEqualTo(20);
    assertThat(trips.findActiveByRunId(runId)).hasSize(1);
    assertThat(allocations.findByTaskId(first)).hasSize(1);
    assertThat(allocations.findByTaskId(second)).isEmpty();
    assertThat(stock("S01").reservedIn()).isEqualTo(20);
    assertThat(stock("S02").reservedIn()).isZero();
    assertConservation();
  }

  @Test
  void planningHoldsNoTransactionOrRowLocksAndOneTruckClaimsOnlyOneTrip() throws Exception {
    open(1);
    long high = demand("S01", 20, "HIGH");
    long low = demand("S02", 20, "LOW");
    var truck = trucks.findIdleAvailable(runId).getFirst();
    listener.onPlanning =
        event -> {
          assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
          transaction()
              .executeWithoutResult(
                  status -> {
                    assertThat(
                            jdbc.queryForList(
                                "SELECT id FROM simulation_run WHERE id = ? FOR UPDATE NOWAIT",
                                Long.class,
                                runId))
                        .containsExactly(runId);
                    assertThat(
                            jdbc.queryForList(
                                "SELECT id FROM station_inventory WHERE run_id = ? FOR UPDATE NOWAIT",
                                Long.class,
                                runId))
                        .hasSize(24);
                    assertThat(
                            jdbc.queryForList(
                                "SELECT id FROM dispatch_truck WHERE id = ? FOR UPDATE NOWAIT",
                                Long.class,
                                truck.id()))
                        .containsExactly(truck.id());
                    assertThat(
                            jdbc.queryForList(
                                "SELECT id FROM dispatch_task WHERE id IN (?, ?) ORDER BY id FOR UPDATE NOWAIT",
                                Long.class,
                                high,
                                low))
                        .containsExactly(high, low);
                  });
        };
    var result = schedule(START);
    var trip = trips.findByPlanId(result.planId()).getFirst();
    assertThat(trips.findActiveByRunId(runId)).hasSize(1);
    assertThat(allocations.findByTaskId(high)).hasSize(1);
    assertThat(allocations.findByTaskId(low)).isEmpty();
    assertThat(trip.quantity()).isEqualTo(truck.capacity());
    var route = json.readTree(trip.route());
    var path = route.required("nodeIds");
    var lengths = route.required("edgeLengthsM");
    int total = 0;
    for (int i = 0; i < lengths.size(); i++) {
      String from = path.get(i).asText();
      String to = path.get(i + 1).asText();
      int length = lengths.get(i).asInt();
      assertThat(catalog.edges())
          .anyMatch(
              edge -> edge.from().equals(from) && edge.to().equals(to) && edge.lengthM() == length);
      total += length;
    }
    assertThat(path.size()).isEqualTo(lengths.size() + 1);
    assertThat(total).isEqualTo(trip.distanceM());
    var stopNode = route.required("stops").get(0);
    assertThat(path.get(stopNode.required("nodeIndex").asInt()).asText())
        .isEqualTo(stopNode.required("nodeId").asText());
    var execution = batches.findByTripId(trip.id());
    assertThat(execution).hasSize(2);
    assertThat(execution.getFirst().stopNo()).isZero();
    assertThat(execution.getLast().dueAt()).isEqualTo(trip.eta());
    assertThat(json.readTree(plans.findById(result.planId()).snapshot()).required("stations"))
        .hasSize(2);
  }

  @Test
  void emptyCycleCreatesNoPlanAndConcurrentRequestsCannotExceed120() throws Exception {
    open(7);
    assertThat(schedule(START).resultCode()).isEqualTo(3001);
    assertThat(planCount()).isZero();
    for (String station : List.of("S01", "S02", "S03", "S04", "S05", "S06")) {
      demand(station, 20, "HIGH");
    }
    long remainder = demand("S07", 1, "LOW");
    var results = compete(START);
    assertThat(results.getFirst()).isEqualTo(results.getLast());
    assertThat(results.getFirst().claimed()).isEqualTo(120);
    assertThat(planCount()).isEqualTo(1);
    assertThat(tasks.findById(remainder).state()).isEqualTo("WAITING");
    assertThat(tasks.findById(remainder).claimedPending()).isZero();
    assertThat(tasks.findById(remainder).resultCode()).isEqualTo(3005);
    assertThat(trips.findActiveByRunId(runId)).hasSize(6).allMatch(trip -> trip.quantity() <= 20);
    assertConservation();
    advance(START.plusMinutes(1));
    assertThat(schedule(START.plusMinutes(1)).claimed()).isEqualTo(1);
    assertThat(tasks.findById(remainder).resultCode()).isZero();
    assertConservation();
  }

  @Test
  void departedTripKeepsItsCargoAndNextTripClaimsNewHighPriorityDemand() {
    open(1);
    long low = demand("S01", 24, "LOW");
    var first = schedule(START);
    var trip = trips.findByPlanId(first.planId()).getFirst();
    var execution = batches.findByTripId(trip.id());
    var load = execution.getFirst();
    var unload = execution.getLast();
    transaction()
        .executeWithoutResult(
            status -> {
              assertThat(plans.updateState(first.planId(), "EXECUTING", 0, 0)).isEqualTo(1);
              assertThat(trips.markDeparted(trip.id(), START, 0)).isEqualTo(1);
              var task = tasks.findById(low);
              assertThat(tasks.updateState(low, "EXECUTING", 0, task.version())).isEqualTo(1);
              assertThat(batches.claim(load.id(), 0)).isEqualTo(1);
              inventory.commitLoad(
                  runId,
                  load.id(),
                  load.stationId(),
                  trip.truckId(),
                  load.quantity(),
                  load.dueAt());
              assertThat(batches.updateState(load.id(), "SUCCESS", 0, load.dueAt(), 1))
                  .isEqualTo(1);
            });
    assertThat(trucks.findById(trip.truckId()).cargo()).isEqualTo(20);
    long high = demand("S02", 20, "HIGH");
    transaction()
        .executeWithoutResult(
            status -> {
              var allocation = allocations.findByTaskId(low).getFirst();
              assertThat(batches.claim(unload.id(), 0)).isEqualTo(1);
              inventory.commitUnload(
                  runId,
                  unload.id(),
                  unload.stationId(),
                  trip.truckId(),
                  unload.quantity(),
                  unload.dueAt());
              assertThat(batches.updateState(unload.id(), "SUCCESS", 0, unload.dueAt(), 1))
                  .isEqualTo(1);
              assertThat(allocations.updateDelivered(allocation.id(), unload.quantity(), 0))
                  .isEqualTo(1);
              assertThat(allocations.releaseActiveTask(allocation.id(), 1)).isEqualTo(1);
              assertThat(trips.releaseActiveTruck(trip.id(), "COMPLETED", unload.dueAt(), 1))
                  .isEqualTo(1);
              assertThat(plans.updateProgress(first.planId(), "SUCCESS", 20, unload.dueAt(), 0, 1))
                  .isEqualTo(1);
              var task = tasks.findById(low);
              assertThat(tasks.updateClaimedPending(low, 0, task.version())).isEqualTo(1);
              assertThat(tasks.updateDelivered(low, 20, task.version() + 1)).isEqualTo(1);
              assertThat(tasks.releaseClaim(low, "WAITING", task.version() + 2)).isEqualTo(1);
              var truck = trucks.findById(trip.truckId());
              assertThat(
                      trucks.updateRuntime(
                          truck.id(), "IDLE", "S01", 0, unload.dueAt(), truck.version()))
                  .isEqualTo(1);
            });
    var nextMinute = unload.dueAt().withSecond(0).plusMinutes(1);
    advance(nextMinute);
    assertThat(schedule(nextMinute).claimed()).isEqualTo(20);
    assertThat(tasks.findById(high).state()).isEqualTo("CLAIMED");
    assertThat(tasks.findById(low).state()).isEqualTo("WAITING");
    assertConservation();
  }

  private List<DispatchSchedulingService.Result> compete(LocalDateTime at) throws Exception {
    var arrived = new CountDownLatch(2);
    listener.onPlanning =
        event -> {
          arrived.countDown();
          try {
            assertThat(arrived.await(10, TimeUnit.SECONDS)).isTrue();
          } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
            throw new AssertionError(failure);
          }
        };
    try (var executor = Executors.newFixedThreadPool(2)) {
      var first = executor.submit(() -> schedule(at));
      var second = executor.submit(() -> schedule(at));
      return List.of(first.get(15, TimeUnit.SECONDS), second.get(15, TimeUnit.SECONDS));
    } finally {
      listener.onPlanning = null;
    }
  }

  private void open(int truckCount) {
    transaction()
        .executeWithoutResult(
            status -> {
              var previous = runs.findActiveForUpdate();
              if (previous == null) {
                long lastEvent =
                    jdbc.queryForObject(
                        "SELECT COALESCE(MAX(id), 0) FROM campus_event", Long.class);
                long seededRound = bootstrap.bootstrapIfEmpty();
                bootstrappedStations =
                    stocks.findByRunId(seededRound).stream()
                        .map(StationInventoryEntity::stationId)
                        .toList();
                bootstrappedEvents =
                    jdbc.queryForList(
                        "SELECT id FROM campus_event WHERE id > ?", Long.class, lastEvent);
                previous = runs.findActiveForUpdate();
              }
              priorRunId = previous.id();
              assertThat(
                      runs.archiveActive(priorRunId, previous.sceneSnapshot(), previous.version()))
                  .isEqualTo(1);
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
                          "DISPATCH",
                          0,
                          null,
                          null,
                          0,
                          null,
                          null,
                          0));
              var counts = new TreeMap<Long, Integer>();
              for (int i = 0; i < catalog.stations().size(); i++) {
                int onHand = i < 7 ? 0 : i < 23 ? 44 : 16;
                counts.put(stations.findByCode(catalog.stations().get(i).code()).id(), onHand);
              }
              for (int i = 1; i <= truckCount; i++) {
                trucks.insert(
                    new DispatchTruckEntity(
                        0,
                        runId,
                        "T" + i,
                        "WEST",
                        20,
                        true,
                        "IDLE",
                        catalog.depots().getFirst().code(),
                        0,
                        START,
                        null,
                        null,
                        0));
              }
              inventory.initializeRoundInventory(runId, counts, START);
            });
  }

  private long demand(String station, int quantity, String urgency) {
    return transaction()
        .execute(
            status ->
                tasks.insert(
                    new DispatchTaskEntity(
                        0,
                        runId,
                        UUID.randomUUID().toString(),
                        null,
                        1,
                        "PATROL",
                        "REPLENISH",
                        "THRESHOLD",
                        stations.findByCode(station).id(),
                        null,
                        null,
                        urgency.equals("HIGH") ? 2 : 4,
                        null,
                        urgency,
                        "WAITING",
                        quantity,
                        0,
                        0,
                        null,
                        false,
                        START,
                        0,
                        "{}",
                        null,
                        null,
                        0)));
  }

  private void advance(LocalDateTime at) {
    transaction()
        .executeWithoutResult(
            status -> {
              var run = runs.findActiveForUpdate();
              assertThat(
                      runs.updateProgress(
                          runId, at, run.cursorNo() + 1, "DISPATCH", null, null, 0, run.version()))
                  .isEqualTo(1);
            });
  }

  private DispatchSchedulingService.Result schedule(LocalDateTime at) {
    return schedule(at, 0);
  }

  private DispatchSchedulingService.Result schedule(LocalDateTime at, long epoch) {
    return scheduler.scheduleCycle(runId, at.toEpochSecond(ZoneOffset.UTC) / 60, at, epoch);
  }

  private void control(String clock, String mode, long epoch) {
    transaction()
        .executeWithoutResult(
            status -> {
              var run = runs.findActiveForUpdate();
              assertThat(
                      runs.updateControl(
                          runId, clock, mode, epoch, run.speed(), null, null, run.configVersion()))
                  .isEqualTo(1);
            });
  }

  private long adminId() {
    return jdbc.queryForObject("SELECT id FROM admin_account WHERE username = 'admin'", Long.class);
  }

  private static String requestId() {
    return UUID.randomUUID().toString();
  }

  private long planCount() {
    return jdbc.queryForObject(
        "SELECT COUNT(*) FROM dispatch_plan WHERE run_id = ?", Long.class, runId);
  }

  private StationInventoryEntity stock(String code) {
    return stocks.findByRunIdAndStationId(runId, stations.findByCode(code).id());
  }

  private void assertConservation() {
    assertThat(stocks.sumOnHandByRunId(runId) + trucks.sumCargoByRunId(runId)).isEqualTo(720);
    assertThat(stocks.findByRunId(runId))
        .allMatch(
            stock ->
                stock.reservedOut() <= stock.onHand()
                    && stock.onHand() + stock.reservedIn()
                        <= stations.findById(stock.stationId()).capacity());
  }

  @AfterEach
  void cleanFixture() {
    listener.onPlanning = null;
    if (runId == 0) {
      return;
    }
    transaction()
        .executeWithoutResult(
            status -> {
              jdbc.update(
                  "DELETE claimed FROM operation_log claimed JOIN operation_log accepted"
                      + " ON JSON_UNQUOTE(JSON_EXTRACT(claimed.detail, '$.responseReference'))"
                      + " IN (accepted.request_id, CAST(accepted.id AS CHAR))"
                      + " WHERE accepted.run_id = ? AND claimed.action = 'IDEMPOTENCY_CLAIM'",
                  runId);
              jdbc.update("DELETE FROM operation_log WHERE run_id = ?", runId);
              jdbc.update("DELETE FROM inventory_movement WHERE run_id = ?", runId);
              jdbc.update(
                  "DELETE a FROM trip_allocation a JOIN dispatch_trip t ON t.id = a.trip_id JOIN dispatch_plan p ON p.id = t.plan_id WHERE p.run_id = ?",
                  runId);
              jdbc.update(
                  "DELETE b FROM execution_batch b JOIN dispatch_trip t ON t.id = b.trip_id JOIN dispatch_plan p ON p.id = t.plan_id WHERE p.run_id = ?",
                  runId);
              jdbc.update(
                  "DELETE t FROM dispatch_trip t JOIN dispatch_plan p ON p.id = t.plan_id WHERE p.run_id = ?",
                  runId);
              jdbc.update("DELETE FROM dispatch_plan WHERE run_id = ?", runId);
              jdbc.update("DELETE FROM dispatch_task WHERE run_id = ?", runId);
              deleteRound(runId);
              if (bootstrappedStations.isEmpty()) {
                jdbc.update("UPDATE simulation_run SET active_slot = 1 WHERE id = ?", priorRunId);
              } else {
                deleteRound(priorRunId);
                for (long eventId : bootstrappedEvents) {
                  jdbc.update("DELETE FROM event_target WHERE event_id = ?", eventId);
                  jdbc.update("DELETE FROM campus_event WHERE id = ?", eventId);
                }
                for (long stationId : bootstrappedStations) {
                  jdbc.update("DELETE FROM station_policy WHERE station_id = ?", stationId);
                  jdbc.update("DELETE FROM station WHERE id = ?", stationId);
                }
              }
            });
  }

  private void deleteRound(long id) {
    jdbc.update("DELETE FROM inventory_movement WHERE run_id = ?", id);
    jdbc.update("DELETE FROM dispatch_truck WHERE run_id = ?", id);
    jdbc.update("DELETE FROM station_inventory WHERE run_id = ?", id);
    jdbc.update("DELETE FROM simulation_run WHERE id = ?", id);
  }

  private TransactionTemplate transaction() {
    return new TransactionTemplate(transactions);
  }

  @TestConfiguration(proxyBeanMethods = false)
  static class Diagnostics {
    @Bean
    PlanningListener planningListener() {
      return new PlanningListener();
    }
  }

  static final class PlanningListener {
    volatile Consumer<PlanningStarted> onPlanning;

    @EventListener
    void planning(PlanningStarted event) {
      var observer = onPlanning;
      if (observer != null) {
        observer.accept(event);
      }
    }
  }
}
