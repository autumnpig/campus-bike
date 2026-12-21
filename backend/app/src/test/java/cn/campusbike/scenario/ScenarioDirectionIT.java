package cn.campusbike.scenario;

import static org.assertj.core.api.Assertions.assertThat;

import cn.campusbike.campus.domain.ScenarioCatalog;
import cn.campusbike.campus.persistence.StationEntity;
import cn.campusbike.campus.persistence.StationMapper;
import cn.campusbike.inventory.application.InventoryService;
import cn.campusbike.inventory.domain.MovementResult;
import cn.campusbike.reporting.application.PlanEffectsService;
import cn.campusbike.simulation.application.RoundRebuildService;
import cn.campusbike.simulation.application.RoundRebuildService.RebuildCommand;
import cn.campusbike.simulation.application.ScenarioBootstrapService;
import cn.campusbike.simulation.application.SimulationClockCoordinator;
import cn.campusbike.simulation.application.SimulationClockCoordinator.Command;
import cn.campusbike.simulation.application.SimulationClockCoordinator.Operator;
import cn.campusbike.simulation.application.TransportVersionCalculator;
import cn.campusbike.simulation.domain.InventorySource.Ride;
import cn.campusbike.simulation.domain.SimulationState;
import cn.campusbike.simulation.domain.SimulationState.Mode;
import cn.campusbike.simulation.domain.StandardRideFlow;
import cn.campusbike.simulation.persistence.SimulationRunEntity;
import cn.campusbike.simulation.persistence.SimulationRunMapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.sql.Time;
import java.sql.Timestamp;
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
import java.util.Set;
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
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 标准场景六个作息时段的固定方向单因素对照测试与正式自动派车验收。
 *
 * <p>严格对齐 {@code docs/SCENARIO.md} 第 5 节：
 *
 * <ol>
 *   <li>固定方向单因素对照：基准组与对照组从同一标准初值（{@code 07:29}）连续应用全日同一组 OD 骑行序列；对照组仅在 {@code 07:40} 前完成各苑 {@code
 *       k1 → k2} 各 10 辆的真实装卸后切回 {@code MANUAL}，不再启用其他补车，按苑区与站点校验 6 个时段全部流向、下课食堂达容以及每笔实物流水的边界与 720
 *       守恒。
 *   <li>正式自动派车验收：独立在 {@code AUTO} 模式下验证 E1 早课预调度消缺与四项效果归因、E2 仅作用于中苑，以及 {@code 11:29} / {@code
 *       21:29} 快捷起点重建守恒。
 * </ol>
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
  private static final List<String> AREAS = List.of("WEST", "CENTRAL", "EAST");

  @Autowired private ScenarioCatalog catalog;
  @Autowired private ScenarioBootstrapService bootstrap;
  @Autowired private RoundRebuildService rebuildService;
  @Autowired private TransportVersionCalculator transportVersions;
  @Autowired private SimulationClockCoordinator clock;
  @Autowired private SimulationRunMapper runs;
  @Autowired private StationMapper stations;
  @Autowired private InventoryService inventory;
  @Autowired private PlanEffectsService planEffects;
  @Autowired private JdbcTemplate jdbc;
  @Autowired private ObjectMapper json;
  @Autowired private PlatformTransactionManager txManager;

  private final List<Long> createdRuns = new ArrayList<>();
  private Long previousActiveRunId;
  private Timestamp previousActiveRunUpdatedAt;
  private boolean seededCampus;
  private CampusSnapshot campusSnapshot;
  private long adminId;
  private Map<String, Integer> capacityByCode;
  private Map<String, Long> stationIdByCode;
  private StandardRideFlow rideFlow;

  @BeforeAll
  void setUp() {
    assertThat(jdbc.queryForObject("SELECT VERSION()", String.class)).startsWith("8.");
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
            bootstrap.prepareStandardRound(localStart(DEMO_DATE, LocalTime.of(7, 29))));
    createdRuns.add(initial);
    capacityByCode = new LinkedHashMap<>();
    stationIdByCode = new LinkedHashMap<>();
    for (ScenarioCatalog.Station spec : catalog.stations()) {
      StationEntity entity = stations.findByCode(spec.code());
      assertThat(entity).as("标准场景站点 %s", spec.code()).isNotNull();
      capacityByCode.put(spec.code(), spec.capacity());
      stationIdByCode.put(spec.code(), entity.id());
    }
    rideFlow = new StandardRideFlow(catalog);
  }

  @AfterAll
  void tearDown() {
    new TransactionTemplate(txManager)
        .executeWithoutResult(
            status -> {
              for (Long runId : createdRuns) {
                deleteRunCascade(runId);
              }
              jdbc.update("DELETE FROM operation_log WHERE request_id LIKE ?", TAG + "%");
              if (seededCampus) {
                jdbc.update("DELETE FROM event_target");
                jdbc.update("DELETE FROM campus_event");
                jdbc.update("DELETE FROM station_policy");
                jdbc.update("DELETE FROM station");
              } else if (campusSnapshot != null) {
                restoreCampusSnapshot(campusSnapshot);
              }
              if (previousActiveRunId != null && previousActiveRunUpdatedAt != null) {
                jdbc.update(
                    "UPDATE simulation_run SET active_slot = 1, updated_at = ? WHERE id = ?",
                    previousActiveRunUpdatedAt,
                    previousActiveRunId);
              }
            });
    if (!seededCampus && campusSnapshot != null) {
      assertThat(captureCampusSnapshot())
          .as("清理后校园配置（含时间戳与 event_target）必须逐行与测试前完全一致")
          .isEqualTo(campusSnapshot);
    }
  }

  /**
   * 对应 {@code docs/SCENARIO.md} 第 5 节固定方向单因素对照： 同一工作日 {@code 07:29 -> 22:10} 连续运行，对照组仅在 {@code
   * 07:40} 前完成各苑 {@code k1 -> k2} 10 辆装卸后切回 {@code MANUAL}，不再启用其他补车。
   */
  @Test
  void fixedDirectionSingleFactorComparisonMatchesAllSixWindows() throws Exception {
    // 1. 基准组：标准初值 07:29，全程 MANUAL 不启用任何补车，连续应用全日 6 个骑行窗口的相同 OD 输入。
    long baselineRound = rebuild(localStart(DEMO_DATE, LocalTime.of(7, 29)));
    SimulationState baselineState = clock.state();
    baselineState = clock.changeMode(Mode.MANUAL, baselineState.configVersion(), operator());
    assertThat(baselineState.mode()).isEqualTo(Mode.MANUAL);

    Map<String, WindowSnapshot> baselineWindows = new LinkedHashMap<>();
    runSixWindowsDirectly(baselineRound, "base", baselineWindows);
    assertThat(countDispatchMovements(baselineRound)).as("基准组全程禁止任何装卸调度").isZero();
    assertEveryMovementBoundsAndConservation(baselineRound);

    // 2. 对照组：标准初值 07:29，全程 MANUAL 不启用其他自动补车，
    // 仅在 07:40 前通过真实 InventoryService 预留与装卸完成各苑 k1 -> k2 各 10 辆（S01->S02、S09->S10、S17->S18）。
    long controlRound = rebuild(localStart(DEMO_DATE, LocalTime.of(7, 29)));
    SimulationState controlState = clock.state();
    controlState = clock.changeMode(Mode.MANUAL, controlState.configVersion(), operator());
    assertThat(controlState.mode()).isEqualTo(Mode.MANUAL);

    executeSingleFactorPreEarlyTransfers(controlRound);
    assertExactPreEarlyTransfer(controlRound);

    Map<String, WindowSnapshot> controlWindows = new LinkedHashMap<>();
    runSixWindowsDirectly(controlRound, "ctrl", controlWindows);
    assertThat(countDispatchMovements(controlRound))
        .as("对照组在 07:40 前 6 笔装卸后不再产生任何其他调度装卸")
        .isEqualTo(6);
    assertEveryMovementBoundsAndConservation(controlRound);

    // 3. 逐窗口、按苑区与站点精确核对 SCENARIO.md §5 全部 6 项断言：

    // 窗口 0：早课 (07:40–08:10)
    WindowSnapshot baseEarly = baselineWindows.get("E1");
    WindowSnapshot ctrlEarly = controlWindows.get("E1");
    assertThat(baseEarly.successes()).isEqualTo(75);
    assertThat(baseEarly.unmet()).isEqualTo(15);
    assertThat(ctrlEarly.successes()).isEqualTo(90);
    assertThat(ctrlEarly.unmet()).isZero();
    for (String area : AREAS) {
      assertThat(baseEarly.originCount(area, 1)).as("%s 基准早课 k1 出发", area).isEqualTo(9);
      assertThat(baseEarly.originCount(area, 2)).as("%s 基准早课 k2 实际出发", area).isEqualTo(16);
      assertThat(baseEarly.unmetCount(area, 2)).as("%s 基准早课 k2 缺车", area).isEqualTo(5);
      assertThat(baseEarly.onHand(stationCode(area, 2))).as("%s 基准早课后 k2 归零", area).isZero();

      assertThat(ctrlEarly.originCount(area, 1)).as("%s 对照早课 k1 出发", area).isEqualTo(9);
      assertThat(ctrlEarly.originCount(area, 2)).as("%s 对照早课 k2 出发", area).isEqualTo(21);
      assertThat(ctrlEarly.destinationCount(area, 3)).as("%s 对照早课 k3 接收", area).isEqualTo(24);
      assertThat(ctrlEarly.destinationCount(area, 4)).as("%s 对照早课 k4 接收", area).isEqualTo(6);
    }

    // 窗口 1：开馆 (08:40–08:50) — 对照组延续早课搬运后的库存，三苑各成功 10 次、0 缺车。
    WindowSnapshot baseOpen = baselineWindows.get("E2");
    WindowSnapshot ctrlOpen = controlWindows.get("E2");
    assertThat(baseOpen.successes()).isEqualTo(15);
    assertThat(baseOpen.unmet()).isEqualTo(15);
    assertThat(ctrlOpen.successes()).isEqualTo(30);
    assertThat(ctrlOpen.unmet()).isZero();
    for (String area : AREAS) {
      assertThat(baseOpen.originCount(area, 1)).as("%s 基准开馆 k1 出发", area).isEqualTo(5);
      assertThat(baseOpen.unmetCount(area, 2)).as("%s 基准开馆 k2 缺车", area).isEqualTo(5);

      assertThat(ctrlOpen.originCount(area, 1)).as("%s 对照开馆 k1 出发", area).isEqualTo(5);
      assertThat(ctrlOpen.originCount(area, 2)).as("%s 对照开馆 k2 出发", area).isEqualTo(5);
      assertThat(ctrlOpen.destinationCount(area, 5)).as("%s 对照开馆 k5 接收", area).isEqualTo(10);
    }

    // 窗口 2：下课 (11:40–12:10) — 对照组每苑 k3/k4 分别流出 24/6，三苑食堂收到 30 辆且全部达到容量 60；
    // 同步核对基准组后四个时段的精确流量与 OD 配对。
    WindowSnapshot baseClassEnd = baselineWindows.get("E3");
    WindowSnapshot ctrlClassEnd = controlWindows.get("E3");
    assertThat(baseClassEnd.successes()).isEqualTo(90);
    assertThat(baseClassEnd.unmet()).isZero();
    assertThat(baseClassEnd.odPairs()).isEqualTo(ctrlClassEnd.odPairs());
    assertThat(ctrlClassEnd.successes()).isEqualTo(90);
    assertThat(ctrlClassEnd.unmet()).isZero();
    for (String area : AREAS) {
      assertThat(baseClassEnd.originCount(area, 3)).as("%s 基准下课 k3 流出", area).isEqualTo(24);
      assertThat(baseClassEnd.originCount(area, 4)).as("%s 基准下课 k4 流出", area).isEqualTo(6);
      assertThat(baseClassEnd.destinationCount(area, 6)).as("%s 基准下课食堂收到", area).isEqualTo(30);

      assertThat(ctrlClassEnd.originCount(area, 3)).as("%s 下课 k3 流出", area).isEqualTo(24);
      assertThat(ctrlClassEnd.originCount(area, 4)).as("%s 下课 k4 流出", area).isEqualTo(6);
      assertThat(ctrlClassEnd.destinationCount(area, 6)).as("%s 下课食堂收到", area).isEqualTo(30);
      String canteen = stationCode(area, 6);
      assertThat(ctrlClassEnd.onHand(canteen))
          .as("%s 食堂 %s 下课后达到容量", area, canteen)
          .isEqualTo(capacityByCode.get(canteen));
    }

    // 窗口 3：午饭结束 (12:40–13:10) — 每苑食堂流出 30，两宿舍各流入 12，自习区流入 6。
    WindowSnapshot baseLunchEnd = baselineWindows.get("E4");
    WindowSnapshot ctrlLunchEnd = controlWindows.get("E4");
    assertThat(baseLunchEnd.successes()).isEqualTo(90);
    assertThat(baseLunchEnd.unmet()).isZero();
    assertThat(baseLunchEnd.odPairs()).isEqualTo(ctrlLunchEnd.odPairs());
    assertThat(ctrlLunchEnd.successes()).isEqualTo(90);
    assertThat(ctrlLunchEnd.unmet()).isZero();
    for (String area : AREAS) {
      assertThat(ctrlLunchEnd.originCount(area, 6)).as("%s 午饭结束食堂流出", area).isEqualTo(30);
      assertThat(ctrlLunchEnd.destinationCount(area, 1)).as("%s 午饭结束 k1 流入", area).isEqualTo(12);
      assertThat(ctrlLunchEnd.destinationCount(area, 2)).as("%s 午饭结束 k2 流入", area).isEqualTo(12);
      assertThat(ctrlLunchEnd.destinationCount(area, 5)).as("%s 午饭结束 k5 流入", area).isEqualTo(6);
    }

    // 窗口 4：晚饭 (17:40–18:00) — 每苑教学区和场馆合计流出 20，食堂流入 20。
    WindowSnapshot baseDinner = baselineWindows.get("E5");
    WindowSnapshot ctrlDinner = controlWindows.get("E5");
    assertThat(baseDinner.successes()).isEqualTo(60);
    assertThat(baseDinner.unmet()).isZero();
    assertThat(baseDinner.odPairs()).isEqualTo(ctrlDinner.odPairs());
    assertThat(ctrlDinner.successes()).isEqualTo(60);
    assertThat(ctrlDinner.unmet()).isZero();
    for (String area : AREAS) {
      long teachingAndSports =
          ctrlDinner.originCount(area, 3)
              + ctrlDinner.originCount(area, 4)
              + ctrlDinner.originCount(area, 7);
      assertThat(teachingAndSports).as("%s 晚饭教学区和场馆合计流出", area).isEqualTo(20);
      assertThat(ctrlDinner.destinationCount(area, 6)).as("%s 晚饭食堂流入", area).isEqualTo(20);
    }

    // 窗口 5：闭馆 (21:40–22:10) — 每苑 k5/k6 流出 24/6，两宿舍各收到 15。
    WindowSnapshot baseClosing = baselineWindows.get("E6");
    WindowSnapshot ctrlClosing = controlWindows.get("E6");
    assertThat(baseClosing.successes()).isEqualTo(90);
    assertThat(baseClosing.unmet()).isZero();
    assertThat(baseClosing.odPairs()).isEqualTo(ctrlClosing.odPairs());
    assertThat(ctrlClosing.successes()).isEqualTo(90);
    assertThat(ctrlClosing.unmet()).isZero();
    for (String area : AREAS) {
      assertThat(ctrlClosing.originCount(area, 5)).as("%s 闭馆 k5 流出", area).isEqualTo(24);
      assertThat(ctrlClosing.originCount(area, 6)).as("%s 闭馆 k6 流出", area).isEqualTo(6);
      assertThat(ctrlClosing.destinationCount(area, 1)).as("%s 闭馆 k1 收到", area).isEqualTo(15);
      assertThat(ctrlClosing.destinationCount(area, 2)).as("%s 闭馆 k2 收到", area).isEqualTo(15);
    }

    // 逐窗口按 SCENARIO.md §3 独立公式计算预期 OD 配对集合（不依赖 StandardRideFlow 实现），
    // 验证对照组成功 OD 与基准组（成功 + 未满足）OD 均精确等于规范公式推导结果。
    List<ExpectedWindowFormula> formulas =
        List.of(
            new ExpectedWindowFormula("E1", 0, 30, "2222222111", "3333333344"),
            new ExpectedWindowFormula("E2", 1, 10, "1111122222", "5555555555"),
            new ExpectedWindowFormula("E3", 2, 30, "3333333344", "6666666666"),
            new ExpectedWindowFormula("E4", 3, 30, "6666666666", "1111222255"),
            new ExpectedWindowFormula("E5", 4, 20, "3333444477", "6666666666"),
            new ExpectedWindowFormula("E6", 5, 30, "5555555566", "1111122222"));
    for (ExpectedWindowFormula f : formulas) {
      Map<String, Long> independentExpected =
          independentExpectedOdPairs(
              catalog.seed(), f.profileIndex(), f.minutes(), f.originSeq(), f.destSeq());
      WindowSnapshot b = baselineWindows.get(f.code());
      WindowSnapshot c = controlWindows.get(f.code());
      assertThat(c.odPairs())
          .as("%s 对照组 OD 配对必须精确匹配 SCENARIO.md §3 独立公式", f.code())
          .isEqualTo(independentExpected);
      assertThat(mergeMaps(b.odPairs(), b.unmetOdPairs()))
          .as("%s 基准组（成功 + 未满足）OD 配对必须精确匹配 SCENARIO.md §3 独立公式", f.code())
          .isEqualTo(independentExpected);
    }
  }

  /**
   * 独立于固定方向单因素对照的正式自动派车验收： 验证 AUTO 模式下 E1 早课预调度消缺与四项效果归因、E2 仅作用于中苑（不波及东西苑），以及 11:29 / 21:29 快捷重建。
   */
  @Test
  void formalAutoDispatchAcceptanceCoversE1EffectsCentralOnlyE2AndDemoRebuilds() throws Exception {
    long autoRound = rebuild(localStart(DEMO_DATE, LocalTime.of(7, 29)));
    SimulationState state = clock.state();
    assertThat(state.mode()).isEqualTo(Mode.AUTO);

    state = stepTo(autoRound, state, LocalTime.of(8, 10), "auto-e1");
    WindowSnapshot early = collectWindow(autoRound, LocalTime.of(7, 40), LocalTime.of(8, 10));
    assertThat(early.successes()).isEqualTo(90);
    assertThat(early.unmet()).isZero();
    for (String area : AREAS) {
      assertThat(early.originCount(area, 2)).isEqualTo(21);
      assertThat(early.destinationCount(area, 3)).isEqualTo(24);
      assertThat(early.destinationCount(area, 4)).isEqualTo(6);
    }

    List<TaskRow> e1Tasks = queryEventTasks(autoRound, LocalTime.of(7, 29), LocalTime.of(8, 10));
    assertThat(e1Tasks.stream().map(TaskRow::stationCode).distinct().toList())
        .containsExactlyInAnyOrder("S02", "S10", "S18");
    List<PlanRow> e1Plans = queryPlans(autoRound, LocalTime.of(7, 29), LocalTime.of(8, 10));
    assertThat(e1Plans).isNotEmpty();
    assertThat(e1Plans).allSatisfy(plan -> assertThat(plan.state()).isEqualTo("SUCCESS"));
    List<PlanEffectsService.PlanEffectsView> effects =
        e1Plans.stream().map(plan -> planEffects.effects(plan.id())).toList();
    assertThat(effects).allSatisfy(effect -> assertThat(effect.completionRate()).isEqualTo(1.0d));
    assertThat(effects)
        .anyMatch(
            effect ->
                effect.attributableShortageStations() == 0
                    && effect.attributableTotalGap() == 0
                    && effect.baselineTotalGap() > 0);

    // 继续运行到 08:50：校验 E2 图书馆开馆仅作用于中苑，且开馆窗口 30/30 零缺车。
    state = stepTo(autoRound, state, LocalTime.of(8, 50), "auto-e2");
    WindowSnapshot opening = collectWindow(autoRound, LocalTime.of(8, 40), LocalTime.of(8, 50));
    assertThat(opening.successes()).isEqualTo(30);
    assertThat(opening.unmet()).isZero();
    List<TaskRow> e2Tasks =
        queryEventTasks(autoRound, LocalTime.of(8, 29), LocalTime.of(8, 50)).stream()
            .filter(task -> "E2".equals(task.eventCode()))
            .toList();
    assertThat(e2Tasks).as("E2 自动生成预调度任务").isNotEmpty();
    assertThat(e2Tasks.stream().map(TaskRow::stationCode).toList())
        .as("E2 仅针对中苑站点，不波及东西苑")
        .contains("S10")
        .allMatch(code -> Set.of("S10", "S13").contains(code));
    assertEveryMovementBoundsAndConservation(autoRound);

    // 演示快捷起点 11:29 与 21:29 重建后均满足 720 守恒与有效快照。
    for (LocalTime demoStart : List.of(LocalTime.of(11, 29), LocalTime.of(21, 29))) {
      long demoRound = rebuild(localStart(DEMO_DATE, demoStart));
      assertConservation(demoRound);
      SimulationState demoState = clock.state();
      demoState =
          clock.step(
              demoState.configVersion(),
              new Command(
                  operator(), TAG + "-demo-" + demoStart.getHour() + "-" + UUID.randomUUID()));
      assertConservation(demoRound);
      assertThat(demoState.simAt()).isEqualTo(localStart(DEMO_DATE, demoStart.plusMinutes(1)));
    }
  }

  /**
   * 仅在 6 个有骑行需求的时段逐分钟通过真实 {@link StandardRideFlow} 与 {@link InventoryService#applyRide}
   * 写入实物转移，每笔转移后立即校验非负、容量与 720 总量守恒（空骑行时段按规范为 0 请求且处于 MANUAL 模式）。
   */
  private void runSixWindowsDirectly(long roundId, String prefix, Map<String, WindowSnapshot> out) {
    List<WindowSpec> specs =
        List.of(
            new WindowSpec("E1", LocalTime.of(7, 40), LocalTime.of(8, 10)),
            new WindowSpec("E2", LocalTime.of(8, 40), LocalTime.of(8, 50)),
            new WindowSpec("E3", LocalTime.of(11, 40), LocalTime.of(12, 10)),
            new WindowSpec("E4", LocalTime.of(12, 40), LocalTime.of(13, 10)),
            new WindowSpec("E5", LocalTime.of(17, 40), LocalTime.of(18, 0)),
            new WindowSpec("E6", LocalTime.of(21, 40), LocalTime.of(22, 10)));
    long cursor = 1;
    for (WindowSpec spec : specs) {
      Map<String, Long> originsByCode = new LinkedHashMap<>();
      Map<String, Long> destinationsByCode = new LinkedHashMap<>();
      Map<String, Long> unmetByCode = new LinkedHashMap<>();
      Map<String, Long> odPairs = new LinkedHashMap<>();
      Map<String, Long> unmetOdPairs = new LinkedHashMap<>();
      Instant start = localStart(DEMO_DATE, spec.start());
      Instant end = localStart(DEMO_DATE, spec.end());
      for (Instant t = start; t.isBefore(end); t = t.plusSeconds(60)) {
        List<Ride> rides = rideFlow.minute(catalog.seed(), t, cursor).rides();
        assertThat(rides).as("%s %s 应有 3 笔骑行请求", spec.code(), t).hasSize(3);
        int ordinal = 0;
        for (Ride ride : rides) {
          String key = "RIDE:" + prefix + ":" + spec.code() + ":" + cursor + ":" + ordinal++;
          String pair = ride.fromStationCode() + "->" + ride.toStationCode();
          MovementResult result =
              inventory.applyRide(
                  roundId,
                  key,
                  cursor,
                  stationIdByCode.get(ride.fromStationCode()),
                  stationIdByCode.get(ride.toStationCode()),
                  1,
                  utc(t));
          // 每笔变动后立即核对非负、容量、预留和总量 720。
          assertConservation(roundId);
          if (result == MovementResult.APPLIED) {
            originsByCode.merge(ride.fromStationCode(), 1L, Long::sum);
            destinationsByCode.merge(ride.toStationCode(), 1L, Long::sum);
            odPairs.merge(pair, 1L, Long::sum);
          } else {
            assertThat(result).isEqualTo(MovementResult.INSUFFICIENT_RESOURCES);
            unmetByCode.merge(ride.fromStationCode(), 1L, Long::sum);
            unmetOdPairs.merge(pair, 1L, Long::sum);
          }
        }
        cursor++;
      }
      long successes = originsByCode.values().stream().mapToLong(Long::longValue).sum();
      long unmet = unmetByCode.values().stream().mapToLong(Long::longValue).sum();
      out.put(
          spec.code(),
          new WindowSnapshot(
              successes,
              unmet,
              originsByCode,
              destinationsByCode,
              unmetByCode,
              odPairs,
              unmetOdPairs,
              queryOnHand(roundId)));
    }
  }

  private SimulationState stepTo(
      long roundId, SimulationState state, LocalTime endLocal, String label) {
    Instant end = localStart(DEMO_DATE, endLocal);
    SimulationState current = state;
    while (current.simAt().isBefore(end)) {
      current =
          clock.step(
              current.configVersion(),
              new Command(operator(), TAG + "-" + label + "-" + UUID.randomUUID()));
      assertConservation(roundId);
    }
    return current;
  }

  /**
   * 按 {@code docs/SCENARIO.md} 第 5 节单因素对照组定义：在 07:40 前通过真实 {@link InventoryService} 预留、装车、卸车将各苑
   * {@code k1} 搬运 10 辆至 {@code k2}，每笔变动后立即校验非负、容量与 720 守恒。
   */
  private void executeSingleFactorPreEarlyTransfers(long roundId) {
    LocalDateTime loadAt = utc(localStart(DEMO_DATE, LocalTime.of(7, 32)));
    LocalDateTime unloadAt = utc(localStart(DEMO_DATE, LocalTime.of(7, 36)));
    List<Long> truckIds =
        jdbc.queryForList(
            "SELECT id FROM dispatch_truck WHERE run_id = ? ORDER BY code", Long.class, roundId);
    assertThat(truckIds).hasSize(3);

    jdbc.update(
        """
        INSERT INTO dispatch_plan
          (run_id, execution_key, cycle_no, mode_epoch, source, state, claimed, delivered, sim_at,
           finish_at, cancel_requested, result_code, snapshot, version)
        VALUES (?, ?, 1, 0, 'MANUAL', 'EXECUTING', 30, 0, ?, NULL, 0, 0, '{}', 0)
        """,
        roundId,
        TAG + "-single-factor-" + roundId,
        loadAt);
    long planId =
        jdbc.queryForObject(
            "SELECT id FROM dispatch_plan WHERE run_id = ? AND cycle_no = 1", Long.class, roundId);

    for (int i = 0; i < AREAS.size(); i++) {
      String area = AREAS.get(i);
      long pickupId = stationIdByCode.get(stationCode(area, 1));
      long dropoffId = stationIdByCode.get(stationCode(area, 2));
      long truckId = truckIds.get(i);

      jdbc.update(
          """
          INSERT INTO dispatch_trip
            (plan_id, trip_no, truck_id, active_truck_id, pickup_id, state, quantity,
             depart_at, eta, finish_at, distance_m, traveled_m, route, version)
          VALUES (?, ?, ?, NULL, ?, 'COMPLETED', 10, ?, ?, ?, 100, 100, '{}', 0)
          """,
          planId,
          i + 1,
          truckId,
          pickupId,
          loadAt,
          unloadAt,
          unloadAt);
      long tripId =
          jdbc.queryForObject(
              "SELECT id FROM dispatch_trip WHERE plan_id = ? AND trip_no = ?",
              Long.class,
              planId,
              i + 1);

      jdbc.update(
          """
          INSERT INTO execution_batch
            (trip_id, stage, stop_no, station_id, quantity, due_at, state, retry_count,
             retry_at, result_code, finish_at, version)
          VALUES (?, 'LOAD', 0, ?, 10, ?, 'PROCESSING', 0, NULL, 0, NULL, 0)
          """,
          tripId,
          pickupId,
          loadAt);
      long loadBatchId =
          jdbc.queryForObject(
              "SELECT id FROM execution_batch WHERE trip_id = ? AND stage = 'LOAD' AND stop_no = 0",
              Long.class,
              tripId);

      jdbc.update(
          """
          INSERT INTO execution_batch
            (trip_id, stage, stop_no, station_id, quantity, due_at, state, retry_count,
             retry_at, result_code, finish_at, version)
          VALUES (?, 'UNLOAD', 1, ?, 10, ?, 'PROCESSING', 0, NULL, 0, NULL, 0)
          """,
          tripId,
          dropoffId,
          unloadAt);
      long unloadBatchId =
          jdbc.queryForObject(
              "SELECT id FROM execution_batch WHERE trip_id = ? AND stage = 'UNLOAD'"
                  + " AND stop_no = 1",
              Long.class,
              tripId);

      inventory.reservePickupAndDropoff(roundId, pickupId, 10, Map.of(dropoffId, 10), loadAt);
      assertConservation(roundId);
      assertThat(inventory.commitLoad(roundId, loadBatchId, pickupId, truckId, 10, loadAt))
          .isEqualTo(MovementResult.APPLIED);
      jdbc.update(
          "UPDATE execution_batch SET state = 'SUCCESS', finish_at = ? WHERE id = ?",
          loadAt,
          loadBatchId);
      assertConservation(roundId);
      assertThat(inventory.commitUnload(roundId, unloadBatchId, dropoffId, truckId, 10, unloadAt))
          .isEqualTo(MovementResult.APPLIED);
      jdbc.update(
          "UPDATE execution_batch SET state = 'SUCCESS', finish_at = ? WHERE id = ?",
          unloadAt,
          unloadBatchId);
      assertConservation(roundId);
    }
    jdbc.update(
        "UPDATE dispatch_plan SET state = 'SUCCESS', delivered = 30, finish_at = ? WHERE id = ?",
        unloadAt,
        planId);
  }

  private void assertExactPreEarlyTransfer(long roundId) {
    List<Map<String, Object>> dispatchRows =
        jdbc.queryForList(
            """
            SELECT m.kind, fs.code AS from_code, ts.code AS to_code, m.quantity, m.sim_at
            FROM inventory_movement m
            LEFT JOIN station fs ON fs.id = m.from_station_id
            LEFT JOIN station ts ON ts.id = m.to_station_id
            WHERE m.run_id = ? AND m.kind IN ('LOAD', 'UNLOAD')
            ORDER BY m.id
            """,
            roundId);
    assertThat(dispatchRows).as("07:40 前应恰好完成 3 笔装车和 3 笔卸车").hasSize(6);
    LocalDateTime cutoffUtc = utc(localStart(DEMO_DATE, LocalTime.of(7, 40)));
    List<String> loadedFrom = new ArrayList<>();
    List<String> unloadedTo = new ArrayList<>();
    for (Map<String, Object> row : dispatchRows) {
      Object rawSimAt = row.get("sim_at");
      LocalDateTime simAt =
          rawSimAt instanceof Timestamp ts ? ts.toLocalDateTime() : (LocalDateTime) rawSimAt;
      assertThat(simAt).as("搬运提交时刻严格早于 07:40").isBefore(cutoffUtc);
      assertThat(((Number) row.get("quantity")).intValue()).isEqualTo(10);
      if ("LOAD".equals(row.get("kind"))) {
        loadedFrom.add((String) row.get("from_code"));
      } else {
        unloadedTo.add((String) row.get("to_code"));
      }
    }
    assertThat(loadedFrom).containsExactlyInAnyOrder("S01", "S09", "S17");
    assertThat(unloadedTo).containsExactlyInAnyOrder("S02", "S10", "S18");
    assertThat(currentInTransit(roundId)).isZero();

    Map<String, Integer> onHand = queryOnHand(roundId);
    for (String area : AREAS) {
      assertThat(onHand.get(stationCode(area, 1))).isEqualTo(34);
      assertThat(onHand.get(stationCode(area, 2))).isEqualTo(26);
    }
    assertThat(
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM inventory_movement WHERE run_id = ? AND kind = 'RIDE'",
                Long.class,
                roundId))
        .isZero();
  }

  private void assertEveryMovementBoundsAndConservation(long roundId) throws Exception {
    List<Map<String, Object>> rows =
        jdbc.queryForList(
            "SELECT kind, quantity, balances FROM inventory_movement WHERE run_id = ? ORDER BY id",
            roundId);
    assertThat(rows).isNotEmpty();
    Map<Long, Integer> runningStationOnHand = new LinkedHashMap<>();
    Map<Long, Integer> runningTruckCargo = new LinkedHashMap<>();
    boolean initialized = false;
    for (Map<String, Object> row : rows) {
      String kind = (String) row.get("kind");
      int qty = ((Number) row.get("quantity")).intValue();
      JsonNode detail = json.readTree((String) row.get("balances"));
      JsonNode stationNodes = detail.path("stations");
      assertThat(stationNodes.isArray()).as("%s 流水必须包含 stations 数组", kind).isTrue();
      if ("RIDE".equals(kind)) {
        assertThat(stationNodes).as("RIDE 流水必须记录起终两站").hasSize(2);
      } else {
        assertThat(stationNodes).as("%s 流水必须记录 1 个站点", kind).hasSize(1);
      }
      for (JsonNode station : stationNodes) {
        long sid = station.path("stationId").asLong();
        for (String side : List.of("before", "after")) {
          JsonNode stock = station.path(side);
          int cap = stock.path("capacity").asInt();
          int onHand = stock.path("onHand").asInt();
          int reservedOut = stock.path("reservedOut").asInt();
          int reservedIn = stock.path("reservedIn").asInt();
          assertThat(cap).as("stationId=%d %s capacity", sid, side).isPositive();
          assertThat(onHand).as("stationId=%d %s onHand", sid, side).isBetween(0, cap);
          assertThat(reservedOut).as("stationId=%d %s reservedOut", sid, side).isBetween(0, onHand);
          assertThat(reservedIn)
              .as("stationId=%d %s reservedIn", sid, side)
              .isBetween(0, cap - onHand);
        }
        runningStationOnHand.put(sid, station.path("after").path("onHand").asInt());
      }
      JsonNode truck = detail.path("truck");
      if ("LOAD".equals(kind) || "UNLOAD".equals(kind)) {
        assertThat(truck.isObject()).as("%s 流水必须包含 truck 审计字段", kind).isTrue();
        int before = truck.path("cargoBefore").asInt();
        int after = truck.path("cargoAfter").asInt();
        assertThat(before).isBetween(0, 30);
        assertThat(after).isBetween(0, 30);
        if ("LOAD".equals(kind)) {
          assertThat(after - before).as("LOAD 车载增量等于批量").isEqualTo(qty);
        } else {
          assertThat(before - after).as("UNLOAD 车载减量等于批量").isEqualTo(qty);
        }
        runningTruckCargo.put(truck.path("truckId").asLong(), after);
      } else {
        assertThat(truck.isMissingNode() || truck.isNull()).as("%s 流水不应包含 truck 字段", kind).isTrue();
      }
      if (!"INIT".equals(kind)) {
        initialized = true;
      }
      if (initialized) {
        long runningTotal =
            runningStationOnHand.values().stream().mapToLong(Integer::longValue).sum()
                + runningTruckCargo.values().stream().mapToLong(Integer::longValue).sum();
        assertThat(runningTotal).as("单笔 %s 流水后全校守恒总量 = 720", kind).isEqualTo(720);
      }
    }
    long finalTotal =
        runningStationOnHand.values().stream().mapToLong(Integer::longValue).sum()
            + runningTruckCargo.values().stream().mapToLong(Integer::longValue).sum();
    assertThat(finalTotal).as("流水重放终态全校总量 = 720").isEqualTo(720);
    assertConservation(roundId);
  }

  private static Map<String, Long> independentExpectedOdPairs(
      long seed, int profileIndex, int minutes, String originSeq, String destSeq) {
    Map<String, Long> pairs = new LinkedHashMap<>();
    int s = Math.floorMod(seed, 10);
    for (int j = 0; j < minutes; j++) {
      int destIdx = (s + 7 * j + 3 * profileIndex + (j / 10)) % 10;
      boolean cross = ((s + 7 * j + profileIndex) % 10) >= 8;
      int destK = Character.digit(destSeq.charAt(destIdx), 10);
      for (int z = 0; z < 3; z++) {
        int origIdx = (s + 3 * j + z + 7 * profileIndex) % 10;
        int origK = Character.digit(originSeq.charAt(origIdx), 10);
        int destAreaIdx = cross ? (z + 1) % 3 : z;
        String pair =
            stationCode(AREAS.get(z), origK) + "->" + stationCode(AREAS.get(destAreaIdx), destK);
        pairs.merge(pair, 1L, Long::sum);
      }
    }
    return pairs;
  }

  private record ExpectedWindowFormula(
      String code, int profileIndex, int minutes, String originSeq, String destSeq) {}

  private static Map<String, Long> mergeMaps(Map<String, Long> a, Map<String, Long> b) {
    Map<String, Long> merged = new LinkedHashMap<>(a);
    b.forEach((k, v) -> merged.merge(k, v, Long::sum));
    return merged;
  }

  private long countDispatchMovements(long roundId) {
    return jdbc.queryForObject(
        "SELECT COUNT(*) FROM inventory_movement WHERE run_id = ? AND kind IN ('LOAD', 'UNLOAD')",
        Long.class,
        roundId);
  }

  private long currentInTransit(long roundId) {
    return jdbc.queryForObject(
        "SELECT COALESCE(SUM(cargo), 0) FROM dispatch_truck WHERE run_id = ?", Long.class, roundId);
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

  private WindowSnapshot collectWindow(long roundId, LocalTime start, LocalTime end) {
    LocalDateTime from = utc(localStart(DEMO_DATE, start));
    LocalDateTime to = utc(localStart(DEMO_DATE, end));
    Map<String, Long> originsByCode = new LinkedHashMap<>();
    jdbc.query(
        """
        SELECT s.code, COUNT(*) AS amount
        FROM inventory_movement m JOIN station s ON s.id = m.from_station_id
        WHERE m.run_id = ? AND m.kind = 'RIDE' AND m.sim_at >= ? AND m.sim_at < ?
        GROUP BY s.code
        """,
        rs -> {
          originsByCode.put(rs.getString("code"), rs.getLong("amount"));
        },
        roundId,
        from,
        to);
    Map<String, Long> destinationsByCode = new LinkedHashMap<>();
    jdbc.query(
        """
        SELECT s.code, COUNT(*) AS amount
        FROM inventory_movement m JOIN station s ON s.id = m.to_station_id
        WHERE m.run_id = ? AND m.kind = 'RIDE' AND m.sim_at >= ? AND m.sim_at < ?
        GROUP BY s.code
        """,
        rs -> {
          destinationsByCode.put(rs.getString("code"), rs.getLong("amount"));
        },
        roundId,
        from,
        to);
    Map<String, Long> unmetByCode = new LinkedHashMap<>();
    jdbc.query(
        """
        SELECT s.code, COUNT(*) AS amount
        FROM operation_log l JOIN station s ON s.id = l.station_id
        WHERE l.run_id = ? AND l.action = 'RIDE_UNFULFILLED' AND l.sim_at >= ? AND l.sim_at < ?
        GROUP BY s.code
        """,
        rs -> {
          unmetByCode.put(rs.getString("code"), rs.getLong("amount"));
        },
        roundId,
        from,
        to);
    long successes = originsByCode.values().stream().mapToLong(Long::longValue).sum();
    long unmet = unmetByCode.values().stream().mapToLong(Long::longValue).sum();
    return new WindowSnapshot(
        successes,
        unmet,
        originsByCode,
        destinationsByCode,
        unmetByCode,
        Map.of(),
        Map.of(),
        queryOnHand(roundId));
  }

  private Map<String, Integer> queryOnHand(long roundId) {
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
    return onHand;
  }

  private List<PlanRow> queryPlans(long roundId, LocalTime start, LocalTime end) {
    return jdbc.query(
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
        utc(localStart(DEMO_DATE, start)),
        utc(localStart(DEMO_DATE, end)));
  }

  private List<TaskRow> queryEventTasks(long roundId, LocalTime start, LocalTime end) {
    return jdbc.query(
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
        utc(localStart(DEMO_DATE, start)),
        utc(localStart(DEMO_DATE, end)));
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

  private static String stationCode(String area, int k) {
    int offset =
        switch (area) {
          case "WEST" -> 0;
          case "CENTRAL" -> 8;
          case "EAST" -> 16;
          default -> throw new IllegalArgumentException(area);
        };
    return String.format("S%02d", offset + k);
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
    assertThat(total).as("每步推进后 站内 + 车载 = 720").isEqualTo(720);
    long invalidStations =
        jdbc.queryForObject(
            """
            SELECT COUNT(*)
            FROM station_inventory i JOIN station s ON s.id = i.station_id
            WHERE i.run_id = ?
              AND (i.on_hand < 0 OR i.on_hand > s.capacity
                   OR i.reserved_out < 0 OR i.reserved_out > i.on_hand
                   OR i.reserved_in < 0 OR i.reserved_in > s.capacity - i.on_hand)
            """,
            Long.class,
            roundId);
    assertThat(invalidStations).as("站点非负、容量与预留边界").isZero();
    long invalidTrucks =
        jdbc.queryForObject(
            "SELECT COUNT(*) FROM dispatch_truck WHERE run_id = ? AND (cargo < 0 OR cargo > capacity)",
            Long.class,
            roundId);
    assertThat(invalidTrucks).as("调度车载货非负且不超过容量").isZero();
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
        snapshot.events().stream().map(EventSnap::id).collect(java.util.stream.Collectors.toSet());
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

  private record WindowSpec(String code, LocalTime start, LocalTime end) {}

  private record WindowSnapshot(
      long successes,
      long unmet,
      Map<String, Long> originsByCode,
      Map<String, Long> destinationsByCode,
      Map<String, Long> unmetByCode,
      Map<String, Long> odPairs,
      Map<String, Long> unmetOdPairs,
      Map<String, Integer> onHandByCode) {
    long originCount(String area, int k) {
      return originsByCode.getOrDefault(stationCode(area, k), 0L);
    }

    long destinationCount(String area, int k) {
      return destinationsByCode.getOrDefault(stationCode(area, k), 0L);
    }

    long unmetCount(String area, int k) {
      return unmetByCode.getOrDefault(stationCode(area, k), 0L);
    }

    int onHand(String code) {
      return onHandByCode.getOrDefault(code, -1);
    }
  }

  private record PlanRow(long id, String source, String state, int claimed, int delivered) {}

  private record TaskRow(
      long id,
      String stationCode,
      String source,
      int quantity,
      int delivered,
      String state,
      String eventCode) {}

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
