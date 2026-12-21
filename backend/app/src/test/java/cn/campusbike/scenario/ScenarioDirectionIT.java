package cn.campusbike.scenario;

import static org.assertj.core.api.Assertions.assertThat;

import cn.campusbike.campus.domain.ScenarioCatalog;
import cn.campusbike.campus.persistence.StationEntity;
import cn.campusbike.campus.persistence.StationMapper;
import cn.campusbike.reporting.application.PlanEffectsService;
import cn.campusbike.simulation.application.RoundRebuildService;
import cn.campusbike.simulation.application.RoundRebuildService.RebuildCommand;
import cn.campusbike.simulation.application.ScenarioBootstrapService;
import cn.campusbike.simulation.application.SimulationClockCoordinator;
import cn.campusbike.simulation.application.SimulationClockCoordinator.Command;
import cn.campusbike.simulation.application.SimulationClockCoordinator.Operator;
import cn.campusbike.simulation.application.TransportVersionCalculator;
import cn.campusbike.simulation.domain.SimulationState;
import cn.campusbike.simulation.domain.SimulationState.Mode;
import cn.campusbike.simulation.persistence.SimulationRunEntity;
import cn.campusbike.simulation.persistence.SimulationRunMapper;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;

/**
 * 标准场景六个作息时段的固定方向对照验证。
 *
 * <p>全部用例连接真实 MySQL 8，通过真实 {@link RoundRebuildService}/仿真时钟推进，不 Mock、不直接修改库存。 每个时段先在
 * MANUAL（基准组）下观察自然骑行，再在 AUTO（对照组）下观察作息预调度与实时补车， 逐分钟核对 {@code 站内 + 车载 = 720}、非负、容量与 {@code
 * docs/SCENARIO.md} 第 5 节的固定方向断言。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("integration")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ScenarioDirectionIT {
  private static final ZoneId CAMPUS_ZONE = ZoneId.of("Asia/Shanghai");
  private static final LocalDate DEMO_DATE = LocalDate.of(2026, 12, 21);
  private static final String SCENARIO_VERSION = ScenarioCatalog.STANDARD_SCENARIO_VERSION;
  private static final String TAG = "t34-dir-" + UUID.randomUUID().toString().substring(0, 8);

  @Autowired private ScenarioCatalog catalog;
  @Autowired private ScenarioBootstrapService bootstrap;
  @Autowired private RoundRebuildService rebuildService;
  @Autowired private TransportVersionCalculator transportVersions;
  @Autowired private SimulationClockCoordinator clock;
  @Autowired private SimulationRunMapper runs;
  @Autowired private StationMapper stations;
  @Autowired private PlanEffectsService planEffects;
  @Autowired private JdbcTemplate jdbc;

  private final List<Long> createdRuns = new ArrayList<>();
  private Long previousActiveRunId;
  private boolean seededCampus;
  private long adminId;
  private Map<String, Long> stationIds;

  @BeforeAll
  void setUp() {
    assertThat(jdbc.queryForObject("SELECT VERSION()", String.class)).startsWith("8.");
    adminId =
        jdbc.queryForObject(
            "SELECT id FROM admin_account WHERE username = 'admin' LIMIT 1", Long.class);
    SimulationRunEntity active = runs.findActive();
    if (active != null) {
      previousActiveRunId = active.id();
      jdbc.update("UPDATE simulation_run SET active_slot = NULL WHERE id = ?", previousActiveRunId);
    }
    if (stations.findByCode("S01") == null) {
      seededCampus = true;
      long seeded = bootstrap.bootstrapIfEmpty();
      createdRuns.add(seeded);
      jdbc.update("UPDATE simulation_run SET active_slot = NULL WHERE id = ?", seeded);
    }
    long initial =
        bootstrap.initializeStandardRound(
            bootstrap.prepareStandardRound(localStart(DEMO_DATE, LocalTime.of(7, 29))));
    createdRuns.add(initial);
    stationIds = new LinkedHashMap<>();
    for (ScenarioCatalog.Station spec : catalog.stations()) {
      StationEntity entity = stations.findByCode(spec.code());
      assertThat(entity).as("标准场景站点 %s", spec.code()).isNotNull();
      stationIds.put(spec.code(), entity.id());
    }
  }

  @AfterAll
  void tearDown() {
    for (Long runId : createdRuns) {
      deleteRunCascade(runId);
    }
    jdbc.update("DELETE FROM operation_log WHERE request_id LIKE ?", TAG + "%");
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

  @Test
  void earlyClassBaselineMissesFifteenAndPreDispatchEliminatesShortage() {
    Window baseline = play("E1-baseline", LocalTime.of(7, 29), LocalTime.of(8, 10), Mode.MANUAL);
    assertThat(baseline.successes()).as("基准组 90 次请求成功 75 次").isEqualTo(75);
    assertThat(baseline.unmet()).as("基准组缺车 15 次").isEqualTo(15);
    assertThat(baseline.origins()).isEqualTo(expected(Map.of("k1", 27L, "k2", 48L)));
    assertThat(baseline.destinations()).isEqualTo(expected(Map.of("k3", 60L, "k4", 15L)));
    assertThat(baseline.stationOnHand("S02")).isZero();
    assertThat(baseline.stationOnHand("S10")).isZero();
    assertThat(baseline.stationOnHand("S18")).isZero();
    assertThat(baseline.planCount()).isZero();
    assertThat(baseline.taskCount()).isZero();

    Window control = play("E1-control", LocalTime.of(7, 29), LocalTime.of(8, 10), Mode.AUTO);
    assertThat(control.successes()).as("对照组 90 次请求全部成功").isEqualTo(90);
    assertThat(control.unmet()).as("对照组缺车 0 次").isZero();
    assertThat(control.origins()).isEqualTo(expected(Map.of("k1", 27L, "k2", 63L)));
    assertThat(control.destinations()).isEqualTo(expected(Map.of("k3", 72L, "k4", 18L)));
    assertThat(control.eventTasks()).hasSizeGreaterThanOrEqualTo(3);
    assertThat(control.eventTasks().stream().map(TaskRow::stationCode).distinct().toList())
        .containsExactlyInAnyOrder("S02", "S10", "S18");
    assertThat(control.eventTasks())
        .allSatisfy(
            task -> {
              assertThat(task.source()).isEqualTo("EVENT");
              assertThat(task.stationCode()).isIn("S02", "S10", "S18");
            });
    for (String station : List.of("S02", "S10", "S18")) {
      assertThat(control.eventTasks())
          .as("E1 首轮预调度在 %s 自动生成并完成 10 辆", station)
          .anyMatch(
              task ->
                  station.equals(task.stationCode())
                      && task.quantity() == 10
                      && task.delivered() == 10
                      && "COMPLETED".equals(task.state()));
    }
    assertThat(control.plans()).isNotEmpty();
    assertThat(control.plans()).allSatisfy(plan -> assertThat(plan.state()).isEqualTo("SUCCESS"));
    List<PlanEffectsService.PlanEffectsView> effects =
        control.plans().stream().map(plan -> planEffects.effects(plan.id())).toList();
    assertThat(effects).allSatisfy(effect -> assertThat(effect.completionRate()).isEqualTo(1.0d));
    assertThat(effects)
        .as("至少一个 E1 方案的四项归因显示目标站缺口被消除")
        .anyMatch(
            effect ->
                effect.attributableShortageStations() == 0
                    && effect.attributableTotalGap() == 0
                    && effect.baselineTotalGap() > 0);
  }

  @Test
  void libraryOpeningFlowsToLibraryAndE2OnlyTargetsCentralArea() {
    Window baseline = play("E2-baseline", LocalTime.of(8, 39), LocalTime.of(8, 50), Mode.MANUAL);
    assertThat(baseline.successes()).as("基准组 k2 已在前序回放中耗尽的自然结果").isEqualTo(15);
    assertThat(baseline.unmet()).isEqualTo(15);
    assertThat(baseline.origins()).isEqualTo(expected(Map.of("k1", 15L)));
    assertThat(baseline.destinations()).isEqualTo(expected(Map.of("k5", 15L)));

    Window control = play("E2-control", LocalTime.of(8, 39), LocalTime.of(8, 50), Mode.AUTO);

    assertThat(control.successes()).as("自动模式下 E2 事件预调度与实时补车提升成功骑行数").isEqualTo(23);
    assertThat(control.unmet()).isEqualTo(7);
    assertThat(control.origins()).isEqualTo(expected(Map.of("k1", 15L, "k2", 8L)));
    assertThat(control.destinations()).isEqualTo(expected(Map.of("k5", 23L)));
    assertThat(control.successes()).isGreaterThan(baseline.successes());
    assertThat(control.unmet()).isLessThan(baseline.unmet());
    List<TaskRow> e2Tasks =
        control.eventTasks().stream().filter(task -> "E2".equals(task.eventCode())).toList();
    assertThat(e2Tasks).as("E2 在截止前自动生成预调度需求").isNotEmpty();
    assertThat(e2Tasks.stream().map(TaskRow::stationCode).toList())
        .as("E2 只对中苑沁园东需求站生效，不波及东西苑")
        .contains("S10")
        .allMatch(code -> java.util.Set.of("S10", "S13").contains(code));
    assertThat(control.stationOnHand("S13")).isGreaterThanOrEqualTo(20);
  }

  @Test
  void classEndFlowsFromTeachingToCanteenInBothGroups() {
    assertWindow(
        "E3",
        LocalTime.of(11, 39),
        LocalTime.of(12, 10),
        Map.of("k3", 72L, "k4", 18L),
        Map.of("k6", 90L),
        90);
  }

  @Test
  void lunchEndFlowsFromCanteenToDormitoriesAndStudyArea() {
    assertWindow(
        "E4",
        LocalTime.of(12, 39),
        LocalTime.of(13, 10),
        Map.of("k6", 90L),
        Map.of("k1", 36L, "k2", 36L, "k5", 18L),
        90);
  }

  @Test
  void dinnerFlowsFromTeachingAndSportsToCanteen() {
    assertWindow(
        "E5",
        LocalTime.of(17, 39),
        LocalTime.of(18, 0),
        Map.of("k3", 24L, "k4", 24L, "k7", 12L),
        Map.of("k6", 60L),
        60);
  }

  @Test
  void libraryClosingReturnsBikesToDormitoriesAtNight() {
    assertWindow(
        "E6",
        LocalTime.of(21, 39),
        LocalTime.of(22, 10),
        Map.of("k5", 72L, "k6", 18L),
        Map.of("k1", 45L, "k2", 45L),
        90);
  }

  private void assertWindow(
      String code,
      LocalTime start,
      LocalTime end,
      Map<String, Long> expectedOrigins,
      Map<String, Long> expectedDestinations,
      int expectedSuccesses) {
    Window baseline = play(code + "-baseline", start, end, Mode.MANUAL);
    assertThat(baseline.successes()).as("%s 基准组骑行次数", code).isEqualTo(expectedSuccesses);
    assertThat(baseline.unmet()).as("%s 基准组缺车", code).isZero();
    assertThat(baseline.origins()).as("%s 基准组借出方向", code).isEqualTo(expectedOrigins);
    assertThat(baseline.destinations()).as("%s 基准组归还方向", code).isEqualTo(expectedDestinations);

    Window control = play(code + "-control", start, end, Mode.AUTO);
    assertThat(control.successes()).as("%s 对照组骑行次数", code).isEqualTo(expectedSuccesses);
    assertThat(control.unmet()).as("%s 对照组缺车", code).isZero();
    assertThat(control.origins()).as("%s 对照组借出方向", code).isEqualTo(expectedOrigins);
    assertThat(control.destinations()).as("%s 对照组归还方向", code).isEqualTo(expectedDestinations);
  }

  private Window play(String name, LocalTime start, LocalTime end, Mode mode) {
    Instant startAt = localStart(DEMO_DATE, start);
    Instant windowStart = localStart(DEMO_DATE, start.plusMinutes(1));
    Instant windowEnd = localStart(DEMO_DATE, end);
    long roundId = rebuild(startAt);
    SimulationState state = clock.state();
    assertThat(state.roundId()).isEqualTo(roundId);
    if (mode == Mode.MANUAL) {
      state = clock.changeMode(Mode.MANUAL, state.configVersion(), operator());
    }
    assertThat(state.mode()).isEqualTo(mode);

    while (state.simAt().isBefore(windowEnd)) {
      state =
          clock.step(
              state.configVersion(),
              new Command(operator(), TAG + "-" + name + "-" + UUID.randomUUID()));
      assertConservation(roundId);
    }
    assertThat(state.simAt()).isEqualTo(windowEnd);
    LocalDateTime from = utc(windowStart);
    LocalDateTime to = utc(windowEnd);
    Window window = collect(roundId, from, to, name);
    System.out.printf(
        "[T-34] %s mode=%s round=%d successes=%d unmet=%d origins=%s destinations=%s atStation=%d inTransit=%d total=%d%n",
        name,
        mode,
        roundId,
        window.successes(),
        window.unmet(),
        window.origins(),
        window.destinations(),
        window.atStation(),
        window.inTransit(),
        window.total());
    return window;
  }

  private long rebuild(Instant startAt) {
    SimulationRunEntity active = runs.findActive();
    assertThat(active).isNotNull();
    var rebuilt =
        rebuildService.rebuild(
            active.configVersion(),
            new RebuildCommand(
                active.id(),
                transportVersions.snapshot(active.id()).transportVersion(),
                SCENARIO_VERSION,
                startAt,
                true,
                adminId,
                TAG + "-rebuild-" + UUID.randomUUID(),
                TAG + "-rebuild-key-" + UUID.randomUUID()));
    createdRuns.add(rebuilt.roundId());
    return rebuilt.roundId();
  }

  private Window collect(long roundId, LocalDateTime from, LocalDateTime to, String name) {
    List<MovementRow> movements =
        jdbc.query(
            """
            SELECT s.area, s.code, COUNT(*) AS amount
            FROM inventory_movement m JOIN station s ON s.id = m.from_station_id
            WHERE m.run_id = ? AND m.kind = 'RIDE' AND m.sim_at >= ? AND m.sim_at < ?
            GROUP BY s.area, s.code
            """,
            (rs, row) ->
                new MovementRow(rs.getString("area"), rs.getString("code"), rs.getLong("amount")),
            roundId,
            from,
            to);
    List<MovementRow> destinationRows =
        jdbc.query(
            """
            SELECT s.area, s.code, COUNT(*) AS amount
            FROM inventory_movement m JOIN station s ON s.id = m.to_station_id
            WHERE m.run_id = ? AND m.kind = 'RIDE' AND m.sim_at >= ? AND m.sim_at < ?
            GROUP BY s.area, s.code
            """,
            (rs, row) ->
                new MovementRow(rs.getString("area"), rs.getString("code"), rs.getLong("amount")),
            roundId,
            from,
            to);
    long successes =
        jdbc.queryForObject(
            "SELECT COUNT(*) FROM inventory_movement WHERE run_id = ? AND kind = 'RIDE'"
                + " AND sim_at >= ? AND sim_at < ?",
            Long.class,
            roundId,
            from,
            to);
    long unmet =
        jdbc.queryForObject(
            "SELECT COUNT(*) FROM operation_log WHERE run_id = ? AND action = 'RIDE_UNFULFILLED'"
                + " AND sim_at >= ? AND sim_at < ?",
            Long.class,
            roundId,
            from,
            to);
    LocalDateTime taskFrom = from.minusMinutes(1);
    Map<String, Long> origins = aggregate(movements);
    Map<String, Long> destinations = aggregate(destinationRows);
    List<PlanRow> plans =
        jdbc.query(
            "SELECT id, source, state, claimed, delivered FROM dispatch_plan"
                + " WHERE run_id = ? AND sim_at >= ? AND sim_at < ? ORDER BY id",
            (rs, row) ->
                new PlanRow(
                    rs.getLong("id"),
                    rs.getString("source"),
                    rs.getString("state"),
                    rs.getInt("claimed"),
                    rs.getInt("delivered")),
            roundId,
            taskFrom,
            to);
    List<TaskRow> eventTasks =
        jdbc.query(
            """
            SELECT t.id, s.code, t.source, t.quantity, t.delivered, t.state, e.name AS event_name
            FROM dispatch_task t JOIN station s ON s.id = t.station_id
            JOIN campus_event e ON e.id = t.event_id
            WHERE t.run_id = ? AND t.sim_at >= ? AND t.sim_at < ? AND t.source = 'EVENT'
            ORDER BY t.id
            """,
            (rs, row) ->
                new TaskRow(
                    rs.getLong("id"),
                    rs.getString("code"),
                    rs.getString("source"),
                    rs.getInt("quantity"),
                    rs.getInt("delivered"),
                    rs.getString("state"),
                    eventCode(rs.getString("event_name"))),
            roundId,
            taskFrom,
            to);
    long atStation =
        jdbc.queryForObject(
            "SELECT COALESCE(SUM(on_hand), 0) FROM station_inventory WHERE run_id = ?",
            Long.class,
            roundId);
    long inTransit =
        jdbc.queryForObject(
            "SELECT COALESCE(SUM(cargo), 0) FROM dispatch_truck WHERE run_id = ?",
            Long.class,
            roundId);
    Map<String, Integer> onHand = new LinkedHashMap<>();
    jdbc.query(
        """
        SELECT s.code, i.on_hand FROM station_inventory i JOIN station s ON s.id = i.station_id
        WHERE i.run_id = ? ORDER BY s.code
        """,
        rs -> {
          onHand.put(rs.getString("code"), rs.getInt("on_hand"));
        },
        roundId);
    return new Window(
        name,
        roundId,
        successes,
        unmet,
        origins,
        destinations,
        plans,
        eventTasks,
        atStation,
        inTransit,
        onHand);
  }

  private static String eventCode(String name) {
    return switch (name) {
      case "上课" -> "E1";
      case "图书馆开馆" -> "E2";
      case "下课" -> "E3";
      case "午饭结束" -> "E4";
      case "晚饭" -> "E5";
      case "图书馆闭馆" -> "E6";
      default -> name;
    };
  }

  private int kOf(String code) {
    return catalog.stations().stream()
        .filter(spec -> spec.code().equals(code))
        .findFirst()
        .map(ScenarioCatalog.Station::k)
        .orElseThrow();
  }

  private Map<String, Long> aggregate(List<MovementRow> rows) {
    Map<String, Long> result = new LinkedHashMap<>();
    for (int k = 1; k <= 8; k++) {
      int position = k;
      long sum =
          rows.stream()
              .filter(row -> kOf(row.code()) == position)
              .mapToLong(MovementRow::amount)
              .sum();
      if (sum > 0) {
        result.put("k" + k, sum);
      }
    }
    return result;
  }

  private static Map<String, Long> expected(Map<String, Long> values) {
    Map<String, Long> sorted = new LinkedHashMap<>();
    values.keySet().stream().sorted().forEach(key -> sorted.put(key, values.get(key)));
    return sorted;
  }

  private void assertConservation(long roundId) {
    long total =
        jdbc.queryForObject(
            """
            SELECT (SELECT COALESCE(SUM(on_hand), 0) FROM station_inventory WHERE run_id = ?)
                 + (SELECT COALESCE(SUM(cargo), 0) FROM dispatch_truck WHERE run_id = ?)
            """,
            Long.class,
            roundId,
            roundId);
    assertThat(total).as("每笔变动后 站内 + 车载 = 720").isEqualTo(720);
    long invalid =
        jdbc.queryForObject(
            """
            SELECT COUNT(*) FROM station_inventory
            WHERE run_id = ? AND (on_hand > 60 OR reserved_out > on_hand)
               OR (run_id = ? AND reserved_in > 60 - on_hand)
            """,
            Long.class,
            roundId,
            roundId);
    assertThat(invalid).as("负库存 / 超容量 / 超额预留").isZero();
    long truckInvalid =
        jdbc.queryForObject(
            "SELECT COUNT(*) FROM dispatch_truck WHERE run_id = ? AND cargo > capacity",
            Long.class,
            roundId);
    assertThat(truckInvalid).as("调度车载货超过容量").isZero();
  }

  private Operator operator() {
    return new Operator(adminId, TAG + "-" + UUID.randomUUID());
  }

  private static Instant localStart(LocalDate date, LocalTime time) {
    return date.atTime(time).atZone(CAMPUS_ZONE).toInstant();
  }

  private static LocalDateTime utc(Instant instant) {
    return LocalDateTime.ofInstant(instant, ZoneOffset.UTC);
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

  private record MovementRow(String area, String code, long amount) {}

  private record PlanRow(long id, String source, String state, int claimed, int delivered) {}

  private record TaskRow(
      long id,
      String stationCode,
      String source,
      int quantity,
      int delivered,
      String state,
      String eventCode) {}

  private record Window(
      String name,
      long roundId,
      long successes,
      long unmet,
      Map<String, Long> origins,
      Map<String, Long> destinations,
      List<PlanRow> plans,
      List<TaskRow> eventTasks,
      long atStation,
      long inTransit,
      Map<String, Integer> onHand) {
    long total() {
      return atStation + inTransit;
    }

    int stationOnHand(String code) {
      return onHand.getOrDefault(code, -1);
    }

    int planCount() {
      return plans.size();
    }

    int taskCount() {
      return eventTasks.size();
    }
  }
}
