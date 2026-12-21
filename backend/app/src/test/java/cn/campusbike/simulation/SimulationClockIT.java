package cn.campusbike.simulation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cn.campusbike.CampusBikeApplication;
import cn.campusbike.http.ApiException;
import cn.campusbike.simulation.application.ScenarioBootstrapService;
import cn.campusbike.simulation.application.SimulationClockCoordinator;
import cn.campusbike.simulation.application.SimulationClockCoordinator.Command;
import cn.campusbike.simulation.application.SimulationClockCoordinator.Operator;
import cn.campusbike.simulation.application.SimulationPhaseHook;
import cn.campusbike.simulation.domain.SimulationPhase;
import cn.campusbike.simulation.domain.SimulationState.Clock;
import cn.campusbike.simulation.domain.SimulationState.Mode;
import cn.campusbike.simulation.persistence.SimulationRunMapper;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@SpringBootTest(classes = {CampusBikeApplication.class, SimulationClockIT.TraceConfiguration.class})
@ActiveProfiles("integration")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class SimulationClockIT {
  private static final Instant DEFAULT_START = Instant.parse("2026-12-20T23:29:00Z");
  private static final Instant RIDE_START = Instant.parse("2026-12-20T23:40:00Z");
  private static final Instant REAL_START = Instant.parse("2026-12-21T04:00:00Z");
  private static final long NANOS_PER_SECOND = 1_000_000_000L;
  private static final String REQUEST_PREFIX = "t15-clock-";

  @Autowired private ScenarioBootstrapService bootstrap;
  @Autowired private SimulationClockCoordinator clock;
  @Autowired private SimulationRunMapper runs;
  @Autowired private JdbcTemplate jdbc;
  @Autowired private PlatformTransactionManager transactions;
  @Autowired private PhaseTrace trace;
  private final List<Long> rounds = new ArrayList<>();
  private List<Long> events;
  private List<Long> stations;
  private long bootstrapRound;
  private long adminId;

  @BeforeAll
  void initialize() throws Exception {
    assertThat(jdbc.queryForObject("SELECT VERSION()", String.class)).startsWith("8.");
    assertThat(runs.countRounds()).isZero();
    long previousEvent = count("SELECT COALESCE(MAX(id), 0) FROM campus_event");
    awaitExit(launch(processLog(0), "bootstrap"), processLog(0));
    bootstrapRound = clock.state().roundId();
    rounds.add(bootstrapRound);
    events =
        jdbc.queryForList("SELECT id FROM campus_event WHERE id > ?", Long.class, previousEvent);
    stations =
        jdbc.queryForList(
            "SELECT station_id FROM station_inventory WHERE run_id = ?",
            Long.class,
            bootstrapRound);
    adminId = count("SELECT id FROM admin_account WHERE username = 'admin'");
  }

  @AfterAll
  void removeTestData() {
    if (rounds.isEmpty()) {
      return;
    }
    jdbc.update("DELETE FROM operation_log WHERE request_id LIKE ?", REQUEST_PREFIX + "%");
    for (long round : rounds) {
      jdbc.update("DELETE FROM operation_log WHERE run_id = ?", round);
      jdbc.update("DELETE FROM inventory_movement WHERE run_id = ?", round);
      jdbc.update(
          "DELETE FROM batch_failure WHERE batch_id IN ("
              + "SELECT eb.id FROM execution_batch eb"
              + " JOIN dispatch_trip tr ON tr.id = eb.trip_id"
              + " JOIN dispatch_plan p ON p.id = tr.plan_id WHERE p.run_id = ?)",
          round);
      jdbc.update(
          "DELETE FROM execution_batch WHERE trip_id IN ("
              + "SELECT tr.id FROM dispatch_trip tr"
              + " JOIN dispatch_plan p ON p.id = tr.plan_id WHERE p.run_id = ?)",
          round);
      jdbc.update("DELETE FROM reversal WHERE run_id = ?", round);
      jdbc.update(
          "DELETE FROM trip_allocation WHERE trip_id IN ("
              + "SELECT tr.id FROM dispatch_trip tr"
              + " JOIN dispatch_plan p ON p.id = tr.plan_id WHERE p.run_id = ?)",
          round);
      jdbc.update(
          "DELETE FROM dispatch_trip WHERE plan_id IN ("
              + "SELECT id FROM dispatch_plan WHERE run_id = ?)",
          round);
      jdbc.update("DELETE FROM dispatch_plan WHERE run_id = ?", round);
      jdbc.update("DELETE FROM dispatch_task WHERE run_id = ?", round);
      jdbc.update("DELETE FROM station_inventory WHERE run_id = ?", round);
      jdbc.update("DELETE FROM dispatch_truck WHERE run_id = ?", round);
      jdbc.update("DELETE FROM simulation_run WHERE id = ?", round);
    }
    for (long event : events) {
      jdbc.update("DELETE FROM event_target WHERE event_id = ?", event);
      jdbc.update("DELETE FROM campus_event WHERE id = ?", event);
    }
    for (long station : stations) {
      jdbc.update("DELETE FROM station_policy WHERE station_id = ?", station);
      jdbc.update("DELETE FROM station WHERE id = ?", station);
    }
  }

  @Test
  void bootstrapsTheStandardSceneAndKeepsItOnRepeatedInitialization() {
    var run = runs.findById(bootstrapRound);
    assertThat(run.clock()).isEqualTo("PAUSED");
    assertThat(run.mode()).isEqualTo("AUTO");
    assertThat(run.startAt().toInstant(java.time.ZoneOffset.UTC)).isEqualTo(DEFAULT_START);
    assertThat(run.seed()).isEqualTo(20261219);
    assertThat(run.sceneVersion()).isEqualTo("nuist-pukou-v1");
    assertThat(run.speed()).isEqualByComparingTo(BigDecimal.ONE);
    assertThat(
            count(
                """
        SELECT SUM(s.capacity) FROM station s JOIN station_inventory i ON i.station_id = s.id
        WHERE i.run_id = ?
        """,
                bootstrapRound))
        .isEqualTo(1440);
    assertThat(stations).hasSize(24);
    assertThat(
            count(
                """
        SELECT COUNT(*) FROM station_policy p JOIN station_inventory i ON i.station_id = p.station_id
        WHERE i.run_id = ?
        """,
                bootstrapRound))
        .isEqualTo(24);
    assertThat(events).hasSize(6);
    assertThat(
            events.stream()
                .mapToLong(id -> count("SELECT COUNT(*) FROM event_target WHERE event_id = ?", id))
                .sum())
        .isEqualTo(56);
    assertThat(
            jdbc.queryForList(
                "SELECT code FROM dispatch_truck WHERE run_id = ? ORDER BY code",
                String.class,
                bootstrapRound))
        .containsExactly("T1", "T2", "T3");
    assertThat(
            count(
                "SELECT COUNT(*) FROM inventory_movement WHERE run_id = ? AND kind = 'INIT'",
                bootstrapRound))
        .isEqualTo(24);
    assertConservation(bootstrapRound);
    long roundCount = runs.countRounds();
    assertThat(bootstrap.bootstrapIfEmpty()).isEqualTo(clock.state().roundId());
    assertThat(runs.countRounds()).isEqualTo(roundCount);
  }

  @Test
  void runsStopsAndResumesWithStableVersionsAndChecksStepConflicts() {
    long round = newRound(DEFAULT_START);
    var started = clock.start(0, command());
    assertThat(started.clock()).isEqualTo(Clock.RUNNING);
    assertThatThrownBy(() -> clock.step(started.configVersion(), command()))
        .isInstanceOfSatisfying(
            ApiException.class,
            failure -> {
              assertThat(failure.httpStatus()).isEqualTo(409);
              assertThat(failure.code()).isEqualTo(2003);
            });
    for (var speed : List.of(BigDecimal.ZERO, BigDecimal.ONE.negate(), new BigDecimal("1.001"))) {
      assertThatThrownBy(() -> clock.changeSpeed(speed, started.configVersion(), operator()))
          .isInstanceOfSatisfying(
              ApiException.class,
              failure -> {
                assertThat(failure.httpStatus()).isEqualTo(400);
                assertThat(failure.code()).isEqualTo(1001);
              });
    }
    assertThat(clock.state().speed()).isEqualByComparingTo(BigDecimal.ONE);
    var stopped = clock.stop(started.configVersion(), command());
    wake(120);
    assertThat(clock.state()).isEqualTo(stopped);
    assertThat(stopped.clock()).isEqualTo(Clock.STOPPED);
    var resumed = clock.start(stopped.configVersion(), command());
    assertThat(resumed.roundId()).isEqualTo(round);
    assertThat(resumed.clock()).isEqualTo(Clock.RUNNING);
    var manual = clock.changeMode(Mode.MANUAL, resumed.configVersion(), operator());
    assertThat(manual.modeEpoch()).isEqualTo(1);
    assertThat(manual.mode()).isEqualTo(Mode.MANUAL);
    var paused = clock.pause(manual.configVersion(), command());
    wake(240);
    assertThat(clock.state()).isEqualTo(paused);
    assertConservation(round);
  }

  @Test
  void appliesOnePausedStepAndAdvancesEvenAcrossEmptyMinutes() {
    long round = newRound(DEFAULT_START);
    var command = command();
    var stepped = clock.step(0, command);
    assertThat(stepped.clock()).isEqualTo(Clock.PAUSED);
    assertThat(stepped.phase()).isEqualTo(SimulationPhase.READY);
    assertThat(stepped.configVersion()).isEqualTo(1);
    assertThat(stepped.stepTargetSimAt()).isNull();
    assertThat(stepped.simAt()).isEqualTo(DEFAULT_START.plusSeconds(60));
    assertThat(stepped.cursorNo()).isEqualTo(2);
    assertThat(trajectory(round)).isEmpty();
    assertThat(clock.step(0, new Command(operator(), command.idempotencyKey()))).isEqualTo(stepped);
    clock.recover();
    wake(10_000);
    assertThat(clock.state()).isEqualTo(stepped);
    assertConservation(round);
  }

  @Test
  void advancesTheSameSecondsAndRideTrajectoryAtOneAndSixtyTimesSpeed() {
    var baseline = playAtSpeed(1);
    var fast = playAtSpeed(60);
    assertThat(fast).isEqualTo(baseline);
    assertThat(fast.cursor()).isEqualTo(4);
    assertThat(fast.trajectory()).hasSize(12);
    assertThat(fast.trajectory().getFirst()).contains("S01>S12");
  }

  @Test
  void advancesThreeMinuteBoundariesWithTheBackgroundScheduler() throws Exception {
    long round = newRound(RIDE_START);
    var speed = clock.changeSpeed(BigDecimal.valueOf(60), 0, operator());
    clock.start(speed.configVersion(), command());
    var log = processLog(round);
    awaitExit(launch(log, "scheduled"), log);
    assertThat(clock.state().simAt()).isAfterOrEqualTo(RIDE_START.plusSeconds(180));
    assertThat(clock.state().cursorNo()).isEqualTo(4);
    assertThat(trajectory(round)).hasSize(12);
    assertConservation(round);
  }

  @Test
  void ordersHooksAroundCommittedRidesAndChecksRealTimeDuringPause() {
    long round = newRound(RIDE_START);
    trace.entries.clear();
    clock.checkPausedRetries(REAL_START);
    assertThat(clock.state().cursorNo()).isZero();
    clock.step(0, command());
    assertThat(trace.entries.subList(0, 6))
        .containsExactly(
            "PAUSED_RETRY:0", "TRANSPORT:0", "RETRY:0", "EVENT:3", "DISPATCH:3", "AUDIT:3");
    assertThat(trace.entries).containsSubsequence("TRANSPORT:3", "RETRY:3", "EVENT:3", "AUDIT:3");
    var beforeResume = clock.state();
    trace.entries.clear();
    clock.start(beforeResume.configVersion(), command());
    assertThat(trace.entries).containsExactly("RESUME:6");
    assertThat(trajectory(round)).hasSize(6);
    assertConservation(round);
  }

  @Test
  void restartsAnInterruptedProcessAtTheLastCommittedPhase() throws Exception {
    long round = newRound(RIDE_START);
    var speed = clock.changeSpeed(BigDecimal.valueOf(60), 0, operator());
    clock.start(speed.configVersion(), command());
    Path log = processLog(round);
    interruptAtEvent(round, log, "interrupt");
    var interruptedState = clock.state();
    var originalRides = trajectory(round);
    resumeProcess(log);
    assertThat(clock.state().phase()).isEqualTo(SimulationPhase.READY);
    assertThat(clock.state().simAt()).isEqualTo(interruptedState.simAt());
    assertThat(clock.state().cursorNo()).isEqualTo(interruptedState.cursorNo());
    assertThat(trajectory(round)).isEqualTo(originalRides);
    assertConservation(round);
  }

  @Test
  void resumesTheOriginalStepTargetAfterProcessInterruption() throws Exception {
    long round = newRound(RIDE_START);
    var operator = operator();
    Path log = processLog(round);
    interruptAtEvent(round, log, "interrupt-step", operator.requestId());
    assertThat(clock.state().clock()).isEqualTo(Clock.PAUSED);
    assertThat(clock.state().stepTargetSimAt()).isEqualTo(RIDE_START.plusSeconds(60));
    resumeProcess(log);
    var stepped = clock.state();
    assertThat(stepped.clock()).isEqualTo(Clock.PAUSED);
    assertThat(stepped.simAt()).isEqualTo(RIDE_START.plusSeconds(60));
    assertThat(stepped.stepTargetSimAt()).isNull();
    assertThat(stepped.configVersion()).isEqualTo(1);
    assertThat(trajectory(round)).hasSize(6);
    assertThat(clock.step(0, new Command(operator(), operator.requestId()))).isEqualTo(stepped);
    assertConservation(round);
  }

  private void interruptAtEvent(long round, Path log, String... arguments) throws Exception {
    Process interrupted = launch(log, arguments);
    try {
      long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
      while (!"EVENT".equals(runs.findById(round).phase())
          && interrupted.isAlive()
          && System.nanoTime() < deadline) {
        Thread.sleep(20);
      }
      assertThat(runs.findById(round).phase()).as("应用日志 %s", log).isEqualTo("EVENT");
      assertThat(trajectory(round)).hasSize(3);
    } finally {
      interrupted.destroyForcibly();
      assertThat(interrupted.waitFor(10, TimeUnit.SECONDS)).isTrue();
    }
  }

  private void resumeProcess(Path log) throws Exception {
    awaitExit(launch(log, "resume"), log);
  }

  private void awaitExit(Process process, Path log) throws Exception {
    try {
      assertThat(process.waitFor(30, TimeUnit.SECONDS)).as("应用日志 %s", log).isTrue();
      assertThat(process.exitValue()).as("应用日志 %s", log).isZero();
    } finally {
      process.destroyForcibly();
    }
  }

  @Test
  void freezesAnInconsistentRecoveryCheckpoint() {
    long round = newRound(DEFAULT_START);
    var run = runs.findById(round);
    assertThat(
            runs.updateProgress(round, run.simAt(), 9, run.phase(), null, null, 0, run.version()))
        .isEqualTo(1);
    clock.recover();
    wake(180);
    assertThat(clock.state().clock()).isEqualTo(Clock.FAULTED);
    assertThat(clock.state().lastCode()).isEqualTo(5003);
    assertThat(clock.state().simAt()).isEqualTo(DEFAULT_START);
  }

  @Test
  void freezesWhenTruckCargoOrReservationsDoNotMatchLedger() {
    long roundWithOrphanCargo = newRound(DEFAULT_START);
    Long stationId =
        jdbc.queryForObject(
            "SELECT station_id FROM station_inventory WHERE run_id = ? AND on_hand >= 10 LIMIT 1",
            Long.class,
            roundWithOrphanCargo);
    Long truckId =
        jdbc.queryForObject(
            "SELECT id FROM dispatch_truck WHERE run_id = ? LIMIT 1",
            Long.class,
            roundWithOrphanCargo);
    // 全校总量仍为 720，但车载 10 辆缺乏对应的 LOAD 流水
    jdbc.update(
        "UPDATE station_inventory SET on_hand = on_hand - 10 WHERE run_id = ? AND station_id = ?",
        roundWithOrphanCargo,
        stationId);
    jdbc.update("UPDATE dispatch_truck SET cargo = 10 WHERE id = ?", truckId);
    clock.recover();
    assertThat(clock.state().clock()).isEqualTo(Clock.FAULTED);
    assertThat(clock.state().lastCode()).isEqualTo(5002);

    long roundWithOrphanReservation = newRound(DEFAULT_START);
    Long destStationId =
        jdbc.queryForObject(
            "SELECT i.station_id FROM station_inventory i JOIN station s ON s.id = i.station_id"
                + " WHERE i.run_id = ? AND s.capacity - i.on_hand >= 5 LIMIT 1",
            Long.class,
            roundWithOrphanReservation);
    // 全校总量仍为 720，但目的站 reserved_in = 5 缺乏对应未提交 UNLOAD 批次
    jdbc.update(
        "UPDATE station_inventory SET reserved_in = 5 WHERE run_id = ? AND station_id = ?",
        roundWithOrphanReservation,
        destStationId);
    clock.recover();
    assertThat(clock.state().clock()).isEqualTo(Clock.FAULTED);
    assertThat(clock.state().lastCode()).isEqualTo(5002);
  }

  private PlayResult playAtSpeed(int speed) {
    long round = newRound(RIDE_START);
    var configured = clock.changeSpeed(BigDecimal.valueOf(speed), 0, operator());
    clock.start(configured.configVersion(), command());
    wake(0);
    for (int minute = 1; minute <= 3; minute++) {
      wake(60L * minute / speed);
      assertThat(clock.state().simAt()).isEqualTo(RIDE_START.plusSeconds(60L * minute));
      assertThat(clock.state().cursorNo()).isEqualTo(minute + 1);
      assertConservation(round);
    }
    var state = clock.state();
    var inventory =
        jdbc.queryForList(
            """
        SELECT i.on_hand FROM station_inventory i JOIN station s ON s.id = i.station_id
        WHERE i.run_id = ? ORDER BY s.code
        """,
            Integer.class,
            round);
    return new PlayResult(state.simAt(), state.cursorNo(), inventory, trajectory(round));
  }

  private long newRound(Instant start) {
    var snapshot = bootstrap.prepareStandardRound(start);
    long id =
        new TransactionTemplate(transactions)
            .execute(
                status -> {
                  var current = runs.findActiveForUpdate();
                  assertThat(
                          runs.archiveActive(
                              current.id(), current.sceneSnapshot(), current.version()))
                      .isEqualTo(1);
                  return bootstrap.initializeStandardRound(snapshot);
                });
    rounds.add(id);
    trace.entries.clear();
    return id;
  }

  private void wake(long elapsedSeconds) {
    clock.wakeUp(elapsedSeconds * NANOS_PER_SECOND, REAL_START.plusSeconds(elapsedSeconds));
  }

  private Path processLog(long round) throws Exception {
    var directory = Path.of("..", "..", ".work", "t15-process-tests").toAbsolutePath().normalize();
    Files.createDirectories(directory);
    return directory.resolve("simulation-clock-" + round + ".log");
  }

  private Process launch(Path log, String... arguments) throws Exception {
    var command =
        new ArrayList<>(
            List.of(
                Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-Djava.io.tmpdir=" + log.getParent(),
                "-cp",
                System.getProperty("java.class.path"),
                RestartProcess.class.getName()));
    command.addAll(List.of(arguments));
    return new ProcessBuilder(command)
        .redirectErrorStream(true)
        .redirectOutput(ProcessBuilder.Redirect.appendTo(log.toFile()))
        .start();
  }

  private Command command() {
    var operator = operator();
    return new Command(operator, operator.requestId());
  }

  private Operator operator() {
    return new Operator(adminId, REQUEST_PREFIX + UUID.randomUUID());
  }

  private void assertConservation(long round) {
    assertThat(
            count(
                """
        SELECT (SELECT SUM(on_hand) FROM station_inventory WHERE run_id = ?)
             + (SELECT SUM(cargo) FROM dispatch_truck WHERE run_id = ?)
        """,
                round,
                round))
        .isEqualTo(720);
  }

  private long count(String sql, Object... params) {
    return jdbc.queryForObject(sql, Long.class, params);
  }

  private List<String> trajectory(long round) {
    return jdbc.queryForList(
        """
        SELECT CONCAT(m.sim_at, ':', m.cursor_no, ':', a.code, '>', b.code, ':', m.quantity)
        FROM inventory_movement m
        JOIN station a ON a.id = m.from_station_id JOIN station b ON b.id = m.to_station_id
        WHERE m.run_id = ? AND m.kind = 'RIDE' ORDER BY m.cursor_no, m.id
        """,
        String.class,
        round);
  }

  private record PlayResult(
      Instant simAt, long cursor, List<Integer> inventory, List<String> trajectory) {}

  @TestConfiguration(proxyBeanMethods = false)
  static class TraceConfiguration {
    @Bean
    PhaseTrace phaseTrace(JdbcTemplate jdbc) {
      return new PhaseTrace(jdbc);
    }
  }

  static class PhaseTrace implements SimulationPhaseHook {
    private final JdbcTemplate jdbc;
    private final List<String> entries = new ArrayList<>();

    PhaseTrace(JdbcTemplate jdbc) {
      this.jdbc = jdbc;
    }

    @Override
    public boolean handles(SimulationPhase phase) {
      return true;
    }

    @Override
    public void onPhase(SimulationPhase phase, Context context) {
      record(phase.name(), context);
    }

    @Override
    public void onPausedRetry(Context context) {
      record("PAUSED_RETRY", context);
    }

    @Override
    public void onResume(Context context) {
      record("RESUME", context);
    }

    private void record(String phase, Context context) {
      long rides =
          jdbc.queryForObject(
              "SELECT COUNT(*) FROM inventory_movement WHERE run_id = ? AND kind = 'RIDE'",
              Long.class,
              context.roundId());
      entries.add(phase + ":" + rides);
    }
  }

  public static class RestartProcess {
    public static void main(String[] args) throws Exception {
      String operation = args[0];
      var application =
          new SpringApplicationBuilder(CampusBikeApplication.class)
              .profiles("integration")
              .properties("server.port=0");
      if (operation.startsWith("interrupt")) {
        application.sources(InterruptionConfiguration.class);
      }
      if ("bootstrap".equals(operation) || "scheduled".equals(operation)) {
        application.profiles("simulation-runtime");
      }
      try (var context = application.run()) {
        var coordinator = context.getBean(SimulationClockCoordinator.class);
        if ("bootstrap".equals(operation)) {
          return;
        }
        if ("scheduled".equals(operation)) {
          long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
          while (coordinator.state().cursorNo() < 4 && System.nanoTime() < deadline) {
            Thread.sleep(20);
          }
          coordinator.pause(
              coordinator.state().configVersion(),
              new Command(
                  operator(context.getBean(JdbcTemplate.class)),
                  REQUEST_PREFIX + UUID.randomUUID()));
          return;
        }
        coordinator.recover();
        if ("interrupt-step".equals(operation)) {
          long adminId =
              context
                  .getBean(JdbcTemplate.class)
                  .queryForObject(
                      "SELECT id FROM admin_account WHERE username = 'admin'", Long.class);
          var operator = new Operator(adminId, args[1]);
          coordinator.step(0, new Command(operator, operator.requestId()));
        } else {
          coordinator.wakeUp(System.nanoTime(), Instant.now());
        }
      }
    }

    private static Operator operator(JdbcTemplate jdbc) {
      long adminId =
          jdbc.queryForObject("SELECT id FROM admin_account WHERE username = 'admin'", Long.class);
      return new Operator(adminId, REQUEST_PREFIX + UUID.randomUUID());
    }
  }

  @TestConfiguration(proxyBeanMethods = false)
  static class InterruptionConfiguration {
    @Bean
    SimulationPhaseHook blockAfterRide() {
      return new SimulationPhaseHook() {
        @Override
        public boolean handles(SimulationPhase phase) {
          return phase == SimulationPhase.EVENT;
        }

        @Override
        public void onPhase(SimulationPhase phase, Context context) {
          if (!context.minuteBoundary()) {
            return;
          }
          // 父进程在读取到已提交的 EVENT 阶段后终止子进程。
          try {
            new CountDownLatch(1).await();
          } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(interrupted);
          }
        }
      };
    }
  }
}
