package cn.campusbike.simulation;

import static org.assertj.core.api.Assertions.assertThat;

import cn.campusbike.CampusBikeApplication;
import cn.campusbike.dispatch.application.DemandIntakeService;
import cn.campusbike.dispatch.application.DemandIntakeService.ReportReason;
import cn.campusbike.dispatch.application.DispatchQueryService;
import cn.campusbike.dispatch.application.DispatchQueryService.TaskFilter;
import cn.campusbike.dispatch.domain.DemandRules;
import cn.campusbike.dispatch.domain.FailureReasonText;
import cn.campusbike.experiment.ExperimentComparisonService;
import cn.campusbike.http.PageRequest;
import cn.campusbike.inventory.application.InventoryQueryService;
import cn.campusbike.inventory.application.InventoryQueryService.StationInventoryItemView;
import cn.campusbike.inventory.application.InventoryService;
import cn.campusbike.simulation.application.ScenarioBootstrapService;
import cn.campusbike.simulation.application.SimulationClockCoordinator;
import cn.campusbike.simulation.application.SimulationClockCoordinator.Operator;
import cn.campusbike.simulation.application.SimulationMovementService;
import cn.campusbike.simulation.application.SimulationMovementService.MovementsView;
import cn.campusbike.simulation.domain.SimulationState;
import cn.campusbike.simulation.persistence.SimulationRunEntity;
import cn.campusbike.simulation.persistence.SimulationRunMapper;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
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
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

@SpringBootTest(classes = CampusBikeApplication.class)
@ActiveProfiles("integration")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class DefenseEnhancementIT {
  private static final Instant START_AT = Instant.parse("2026-12-20T23:29:00Z");
  private static final List<String> CLEANUP_TABLES =
      List.of(
          "operation_log",
          "batch_failure",
          "reversal",
          "trip_allocation",
          "inventory_movement",
          "execution_batch",
          "dispatch_trip",
          "dispatch_plan",
          "dispatch_task",
          "dispatch_truck",
          "station_inventory",
          "simulation_run",
          "event_target",
          "campus_event",
          "station_policy",
          "station");

  @Autowired private ScenarioBootstrapService bootstrap;
  @Autowired private SimulationRunMapper runs;
  @Autowired private JdbcTemplate jdbc;
  @Autowired private DemandIntakeService intake;
  @Autowired private InventoryService inventory;
  @Autowired private InventoryQueryService inventoryQueries;
  @Autowired private DispatchQueryService dispatchQueries;
  @Autowired private SimulationClockCoordinator clock;
  @Autowired private SimulationMovementService movements;
  @Autowired private ExperimentComparisonService experiments;

  private final Map<String, Long> maxIds = new LinkedHashMap<>();
  private final List<Long> createdRuns = new ArrayList<>();
  private long runId;
  private long adminId;
  private Long previousActiveRunId;
  private long reportStationId;
  private long reportTaskId;
  private int reportQuantity;

  @BeforeAll
  void setUp() {
    assertThat(jdbc.queryForObject("SELECT VERSION()", String.class)).startsWith("8.");
    for (String table : CLEANUP_TABLES) {
      maxIds.put(
          table, jdbc.queryForObject("SELECT COALESCE(MAX(id), 0) FROM " + table, Long.class));
    }
    SimulationRunEntity previous = runs.findActive();
    if (previous != null) {
      previousActiveRunId = previous.id();
      jdbc.update("UPDATE simulation_run SET active_slot = NULL WHERE id = ?", previous.id());
    }
    if (runs.countRounds() == 0) {
      long seeded = bootstrap.bootstrapIfEmpty();
      createdRuns.add(seeded);
      jdbc.update("UPDATE simulation_run SET active_slot = NULL WHERE id = ?", seeded);
    }
    runId = bootstrap.initializeStandardRound(bootstrap.prepareStandardRound(START_AT));
    createdRuns.add(runId);
    adminId =
        jdbc.queryForObject("SELECT id FROM admin_account WHERE username = 'admin'", Long.class);
  }

  @AfterAll
  void cleanUp() {
    for (String table : CLEANUP_TABLES) {
      jdbc.update("DELETE FROM " + table + " WHERE id > ?", maxIds.get(table));
    }
    if (previousActiveRunId != null) {
      jdbc.update("UPDATE simulation_run SET active_slot = 1 WHERE id = ?", previousActiveRunId);
    } else if (!createdRuns.isEmpty()) {
      jdbc.update("UPDATE simulation_run SET active_slot = 1 WHERE id = ?", createdRuns.getFirst());
    }
  }

  @Test
  @Order(1)
  void reportDedupExtraDemandAndInTransitCoverageRecalculateWithoutDuplicates() {
    setClock("RUNNING");
    var items = inventoryQueries.inventory(null, null).items();
    StationInventoryItemView target =
        items.stream()
            .filter(item -> item.remainingGap() > 0)
            .min(Comparator.comparingInt(StationInventoryItemView::remainingGap))
            .orElseThrow();
    StationInventoryItemView donor =
        items.stream()
            .filter(item -> !item.stationId().equals(target.stationId()))
            .max(Comparator.comparingLong(StationInventoryItemView::donorAvailableSupply))
            .orElseThrow();
    reportStationId = Long.parseLong(target.stationId());
    int gap = target.remainingGap();
    assertThat(donor.donorAvailableSupply()).isGreaterThanOrEqualTo(gap + 2);

    // 供车预扣与 ETA 字段口径自洽。
    for (var item : items) {
      assertThat(item.donorAvailableSupply())
          .isEqualTo(
              DemandRules.availableSupply(
                  item.target(), item.onHand(), item.reservedOut(), item.donorReservedBorrow()));
      assertThat(item.remainingGap())
          .isEqualTo(
              DemandRules.deadlineGap(
                      item.target(),
                      item.onHand(),
                      item.reservedOut(),
                      item.capacity(),
                      item.onTimeReservedIn(),
                      item.lateReservedIn())
                  .remainingGap());
    }

    var first =
        intake.submitReport(
            reportStationId,
            ReportReason.SHORTAGE_REPORT,
            "突发缺车",
            "surge-S-0745",
            null,
            null,
            null,
            adminId,
            request());
    assertThat(first.disposition()).isEqualTo("CREATED_TASK");
    assertThat(first.deduplicated()).isFalse();
    assertThat(first.remainingGap()).isEqualTo(gap);
    reportTaskId = first.taskId();
    reportQuantity = gap;
    long taskCountBefore = taskCount(reportStationId);

    var duplicateEventKey =
        intake.submitReport(
            reportStationId,
            ReportReason.SHORTAGE_REPORT,
            "突发缺车重复",
            "surge-S-0745",
            null,
            null,
            null,
            adminId,
            request());
    assertThat(duplicateEventKey.deduplicated()).isTrue();
    assertThat(duplicateEventKey.disposition()).isEqualTo("DEDUPLICATED");
    assertThat(duplicateEventKey.taskId()).isEqualTo(reportTaskId);
    assertThat(taskCount(reportStationId)).isEqualTo(taskCountBefore);
    assertThat(taskQuantity(reportTaskId)).isEqualTo(reportQuantity);

    var extra =
        intake.submitReport(
            reportStationId,
            ReportReason.SHORTAGE_REPORT,
            "新增独立需求",
            "surge-S-0800",
            2,
            null,
            null,
            adminId,
            request());
    assertThat(extra.taskId()).isEqualTo(reportTaskId);
    assertThat(taskQuantity(reportTaskId)).isEqualTo(reportQuantity + 2);
    assertThat(taskCount(reportStationId)).isEqualTo(taskCountBefore);

    var duplicateExtra =
        intake.submitReport(
            reportStationId,
            ReportReason.SHORTAGE_REPORT,
            "重复新增",
            "surge-S-0800",
            2,
            null,
            null,
            adminId,
            request());
    assertThat(duplicateExtra.deduplicated()).isTrue();
    assertThat(taskQuantity(reportTaskId)).isEqualTo(reportQuantity + 2);

    String key = UUID.randomUUID().toString();
    var keyed =
        intake.submitReport(
            reportStationId,
            ReportReason.SHORTAGE_REPORT,
            "幂等键上报",
            "surge-S-0815",
            1,
            null,
            key,
            adminId,
            request());
    assertThat(keyed.deduplicated()).isFalse();
    assertThat(keyed.taskId()).isEqualTo(reportTaskId);
    assertThat(taskQuantity(reportTaskId)).isEqualTo(reportQuantity + 3);
    int afterKeyed = taskQuantity(reportTaskId);
    var keyReplay =
        intake.submitReport(
            reportStationId,
            ReportReason.SHORTAGE_REPORT,
            "幂等键上报",
            "surge-S-0815",
            1,
            null,
            key,
            adminId,
            request());
    assertThat(keyReplay.deduplicated()).isTrue();
    assertThat(keyReplay.taskId()).isEqualTo(reportTaskId);
    assertThat(taskQuantity(reportTaskId)).isEqualTo(afterKeyed);

    // 已存在有效在途运力覆盖剩余缺口时，新事件不再追加需求。
    int covered = afterKeyed;
    inventory.reservePickupAndDropoff(
        runId,
        Long.parseLong(donor.stationId()),
        covered,
        Map.of(reportStationId, covered),
        LocalDateTime.ofInstant(START_AT, ZoneOffset.UTC));
    var coveredReport =
        intake.submitReport(
            reportStationId,
            ReportReason.SHORTAGE_REPORT,
            "在途已覆盖",
            "surge-S-0830",
            null,
            null,
            null,
            adminId,
            request());
    assertThat(coveredReport.remainingGap()).isZero();
    assertThat(coveredReport.taskId()).isNull();
    assertThat(taskQuantity(reportTaskId)).isEqualTo(afterKeyed);
    assertThat(taskCount(reportStationId)).isEqualTo(taskCountBefore);
  }

  @Test
  @Order(2)
  void jumpIsDeterministicKeepsTernaryConservationAndExposesMovements() {
    setClock("PAUSED");
    LocalDateTime target = LocalDateTime.ofInstant(START_AT.plusSeconds(21 * 60), ZoneOffset.UTC);
    SimulationState state = clock.jump(target, new Operator(adminId, request()));
    assertThat(state.simAt()).isEqualTo(START_AT.plusSeconds(21 * 60));
    assertThat(state.clock().name()).isEqualTo("PAUSED");

    var conservation = inventory.verifyConservation(runId);
    assertThat(conservation.conserved()).isTrue();
    assertThat(conservation.expectedTotal()).isEqualTo(720);
    assertThat(conservation.total()).isEqualTo(720);
    assertThat(conservation.riding()).isZero();
    assertThat(conservation.atStation() + conservation.riding() + conservation.inTransit())
        .isEqualTo(720);
    var view = inventoryQueries.conservation(runId);
    assertThat(view.conserved()).isTrue();
    assertThat(view.total()).isEqualTo(720);
    assertThat(inventoryQueries.inventory(null, null).items())
        .anySatisfy(item -> assertThat(item.donorReservedBorrow()).isGreaterThan(0));

    MovementsView movementsView = movements.movements(null, 200);
    assertThat(movementsView.roundId()).isEqualTo(Long.toString(runId));
    assertThat(movementsView.studentMovements())
        .isNotEmpty()
        .anySatisfy(
            movement -> {
              assertThat(movement.reasonLabel()).isEqualTo("学生借车 -1");
              assertThat(movement.delta()).isEqualTo(-1);
              assertThat(movement.kind()).isEqualTo("BORROW");
            })
        .anySatisfy(
            movement -> {
              assertThat(movement.reasonLabel()).isEqualTo("学生还车 +1");
              assertThat(movement.delta()).isEqualTo(1);
              assertThat(movement.kind()).isEqualTo("RETURN");
            });
    assertThat(movementsView.studentFlows()).isNotEmpty();
    assertThat(movementsView.studentFlows().stream().mapToLong(flow -> flow.rideCount()).sum())
        .isPositive();
    assertThat(movementsView.dispatchMovements())
        .isNotEmpty()
        .allSatisfy(
            movement -> {
              assertThat(movement.reasonLabel()).matches("^调度(装车 -|卸车 \\+)\\d+$");
              assertThat(movement.tripId()).isNotBlank();
              assertThat(movement.truckCode()).isNotBlank();
            });
    LocalDateTime since = target.minusMinutes(1);
    var recent = movements.movements(since, 50);
    assertThat(recent.studentMovements())
        .allSatisfy(movement -> assertThat(movement.simTime()).isNotBlank());
    assertThat(movements.movements(null, 10).studentMovements().size()).isLessThanOrEqualTo(20);
  }

  @Test
  @Order(3)
  void taskViewsExposeFailureReasonAndDecisionRationale() {
    var detail = dispatchQueries.getTask(reportTaskId);
    assertThat(detail.decisionRationale()).isNotNull();
    assertThat(detail.decisionRationale().targetStock()).isPositive();
    assertThat(detail.decisionRationale().remainingGap()).isGreaterThanOrEqualTo(0);
    assertThat(detail.onTimeReservedIn()).isGreaterThanOrEqualTo(0);
    assertThat(detail.lateReservedIn()).isGreaterThanOrEqualTo(0);
    assertThat(detail.remainingGap()).isGreaterThanOrEqualTo(0);
    assertThat(detail.failureReasonText()).isEqualTo(FailureReasonText.of(detail.resultCode()));
    assertThat(detail.deadlineAt()).isEqualTo(detail.deadline());
    if (detail.estimatedCompletionAt() != null) {
      assertThat(detail.overtimeMinutes()).isGreaterThanOrEqualTo(0);
    }

    var page =
        dispatchQueries.listTasks(
            new TaskFilter(null, null, null, null, null, null),
            PageRequest.parse("1", "50", null, Set.of()),
            null);
    assertThat(page.items())
        .allSatisfy(
            item -> {
              assertThat(item.failureReasonText())
                  .isEqualTo(FailureReasonText.of(item.resultCode()));
              assertThat(item.decisionRationale()).isNotNull();
              assertThat(item.remainingGap()).isGreaterThanOrEqualTo(0);
            });
    var plans =
        dispatchQueries.listPlans(
            new DispatchQueryService.PlanFilter(null, null, null, null),
            PageRequest.parse("1", "20", "createdAt,desc", Set.of("createdAt", "id")),
            null);
    if (!plans.items().isEmpty()) {
      var planDetail = dispatchQueries.getPlan(Long.parseLong(plans.items().getFirst().id()));
      assertThat(planDetail.trips())
          .allSatisfy(
              trip -> {
                assertThat(trip.estimatedCompletionAt()).isNotNull();
                assertThat(trip.decisionRationale()).isNotNull();
                assertThat(trip.decisionRationale().strategy()).contains("Dijkstra");
              });
    }
  }

  @Test
  @Order(4)
  void experimentComparisonRunsInMemoryAndIsReproducible() {
    var first = experiments.compare(20261219L, "07:30", "08:30");
    var second = experiments.compare(20261219L, "07:30", "08:30");
    assertThat(first).isEqualTo(second);
    assertThat(experiments.latest()).isEqualTo(first);
    assertThat(first.scenarios()).hasSize(3);
    assertThat(first.scenarios())
        .allSatisfy(
            scenario ->
                assertThat(scenario.finalAtStation() + scenario.finalInTransit()).isEqualTo(720));
    assertThat(first.limitationsNote()).contains("不宣称全局最优");
  }

  private void setClock(String value) {
    assertThat(
            jdbc.update(
                "UPDATE simulation_run SET clock = ?, version = version + 1 WHERE id = ?",
                value,
                runId))
        .isEqualTo(1);
  }

  private long taskCount(long stationId) {
    return jdbc.queryForObject(
        "SELECT COUNT(*) FROM dispatch_task WHERE run_id = ? AND station_id = ?",
        Long.class,
        runId,
        stationId);
  }

  private int taskQuantity(long taskId) {
    return jdbc.queryForObject(
        "SELECT quantity FROM dispatch_task WHERE id = ?", Integer.class, taskId);
  }

  private static String request() {
    return UUID.randomUUID().toString();
  }
}
