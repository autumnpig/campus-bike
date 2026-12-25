package cn.campusbike.simulation.application;

import static cn.campusbike.campus.domain.ScenarioCatalog.STANDARD_SCENARIO_VERSION;
import static cn.campusbike.simulation.domain.StandardRideFlow.SECONDS_PER_MINUTE;
import static java.time.ZoneOffset.UTC;

import cn.campusbike.http.ApiException;
import cn.campusbike.http.ErrorCode;
import cn.campusbike.http.IdempotencyGuard;
import cn.campusbike.http.OperationLogEntity;
import cn.campusbike.http.OperationLogMapper;
import cn.campusbike.inventory.application.InventoryService;
import cn.campusbike.simulation.domain.SimulationPhase;
import cn.campusbike.simulation.domain.SimulationState;
import cn.campusbike.simulation.domain.SimulationState.Clock;
import cn.campusbike.simulation.domain.SimulationState.Mode;
import cn.campusbike.simulation.persistence.SimulationRunEntity;
import cn.campusbike.simulation.persistence.SimulationRunMapper;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.TransientDataAccessException;
import org.springframework.http.HttpMethod;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** 单进程串行推进。真实时间只在内存累计，数据库保存业务断点。 */
@Service
public class SimulationClockCoordinator {
  private static final Logger LOGGER = LoggerFactory.getLogger(SimulationClockCoordinator.class);
  private static final BigDecimal MAX_SPEED = BigDecimal.valueOf(3600);
  private static final BigDecimal NANOS_PER_SECOND = BigDecimal.valueOf(1_000_000_000);
  private static final int MAX_SECONDS_PER_WAKE = SECONDS_PER_MINUTE;
  private static final String STEP_ACTION = "SIMULATION_STEP";

  private final SimulationRunMapper runs;
  private final RideGeneratorService rides;
  private final InventoryService inventory;
  private final List<SimulationPhaseHook> hooks;
  private final EnumMap<SimulationPhase, List<SimulationPhaseHook>> phaseHooks =
      new EnumMap<>(SimulationPhase.class);
  private final OperationLogMapper logs;
  private final IdempotencyGuard idempotency;
  private final ObjectMapper json;
  private final JdbcTemplate jdbc;
  private final TransactionTemplate transaction;

  private long timedRound;
  private long lastWakeNanos;
  private BigDecimal sampledSpeed;
  private BigDecimal dueSimNanos = BigDecimal.ZERO;

  public SimulationClockCoordinator(
      SimulationRunMapper runs,
      RideGeneratorService rides,
      InventoryService inventory,
      List<SimulationPhaseHook> hooks,
      OperationLogMapper logs,
      IdempotencyGuard idempotency,
      ObjectMapper json,
      JdbcTemplate jdbc,
      PlatformTransactionManager transactions) {
    this.runs = runs;
    this.rides = rides;
    this.inventory = inventory;
    this.hooks = List.copyOf(hooks);
    this.logs = logs;
    this.idempotency = idempotency;
    this.json = json;
    this.jdbc = jdbc;
    transaction = new TransactionTemplate(transactions);
    for (var phase :
        List.of(
            SimulationPhase.TRANSPORT,
            SimulationPhase.RETRY,
            SimulationPhase.EVENT,
            SimulationPhase.DISPATCH,
            SimulationPhase.AUDIT)) {
      phaseHooks.put(phase, hooks.stream().filter(hook -> hook.handles(phase)).toList());
    }
  }

  public SimulationState state() {
    return stateOf(active());
  }

  /** 启动时校验持久化断点。首个调度唤醒从当前进程重新计量真实时间。 */
  public synchronized void recover() {
    resetTimer();
    var run = active();
    try {
      transaction.executeWithoutResult(
          status -> {
            var locked = activeForUpdate();
            verifyCheckpoint(locked);
            inventory.verifyRecoveryConsistency(locked.id());
          });
      if (clock(run) == Clock.RUNNING) {
        resumeRetries(run, Instant.now());
      }
    } catch (RuntimeException failure) {
      freeze(run.id(), failure);
      if (failure instanceof TransientDataAccessException) {
        throw failure;
      }
      LOGGER.error("仿真轮次 {} 恢复失败", run.id(), failure);
    }
  }

  public synchronized SimulationState start(long expectedVersion, Command command) {
    return control(
        "start", Clock.RUNNING, EnumSet.of(Clock.STOPPED, Clock.PAUSED), expectedVersion, command);
  }

  public synchronized SimulationState pause(long expectedVersion, Command command) {
    return control("pause", Clock.PAUSED, EnumSet.of(Clock.RUNNING), expectedVersion, command);
  }

  public synchronized SimulationState stop(long expectedVersion, Command command) {
    return control(
        "stop", Clock.STOPPED, EnumSet.of(Clock.RUNNING, Clock.PAUSED), expectedVersion, command);
  }

  public synchronized SimulationState changeSpeed(
      BigDecimal speed, long expectedVersion, Operator operator) {
    if (speed == null
        || speed.signum() <= 0
        || speed.compareTo(MAX_SPEED) > 0
        || speed.stripTrailingZeros().scale() > 2) {
      throw new ApiException(ErrorCode.INVALID_ARGUMENT, "倍速须大于零、不超过 3600 且最多有两位小数");
    }
    var updated = changeConfig(speed, null, expectedVersion, operator);
    if (timedRound == updated.roundId()) {
      accrueTime(System.nanoTime());
      sampledSpeed = updated.speed();
    }
    return updated;
  }

  public synchronized SimulationState changeMode(
      Mode mode, long expectedVersion, Operator operator) {
    return changeConfig(null, Objects.requireNonNull(mode), expectedVersion, operator);
  }

  public synchronized SimulationState step(long expectedVersion, Command command) {
    String requestId =
        transaction.execute(
            status ->
                idempotency
                    .execute(
                        command.operator().adminId(),
                        command.idempotencyKey(),
                        HttpMethod.POST,
                        "/api/v1/simulation/step",
                        expectedVersion,
                        null,
                        () -> acceptStep(expectedVersion, command.operator()))
                    .responseReference());
    var run = active();
    if (requestId.equals(run.stepRequestId())) {
      advanceStep(run, Instant.now());
    }
    return completedOperation(requestId, STEP_ACTION);
  }

  /**
   * 确定性跳转到目标仿真时刻。
   *
   * <p>仅在暂停状态可用：从当前断点按与单步完全相同的阶段顺序（TRANSPORT → RETRY → RIDE → EVENT → DISPATCH →
   * AUDIT）逐秒推进到目标时刻，使库存、车辆位置、任务状态与顺序运行到该时刻一致。
   */
  public synchronized SimulationState jump(LocalDateTime targetAt, Operator operator) {
    if (targetAt == null || targetAt.getSecond() != 0 || targetAt.getNano() != 0) {
      throw new ApiException(ErrorCode.INVALID_ARGUMENT, "targetTime 必须为整分钟边界");
    }
    Instant realAt = Instant.now();
    var before = active();
    if (!targetAt.isAfter(before.simAt())) {
      throw new ApiException(ErrorCode.INVALID_ARGUMENT, "targetTime 必须晚于当前仿真时刻");
    }
    if (Duration.between(before.simAt(), targetAt).toMinutes() > 24 * 60) {
      throw new ApiException(ErrorCode.INVALID_ARGUMENT, "targetTime 与当前仿真时刻相差不能超过 24 小时");
    }
    transaction.executeWithoutResult(
        status -> {
          var run = activeForUpdate();
          if (clock(run) != Clock.PAUSED || run.stepTargetSimAt() != null) {
            throw new ApiException(ErrorCode.STATE_CONFLICT, "仅暂停且无待完成单步时可跳转");
          }
          progress(
              run,
              run.simAt(),
              run.cursorNo(),
              phase(run),
              targetAt,
              operator.requestId(),
              run.lastCode());
        });
    try {
      boolean regularDeadlines = hasOnlyMinuteAlignedDeadlines();
      var current = active();
      while (current.id() == before.id()
          && clock(current) == Clock.PAUSED
          && current.stepTargetSimAt() != null
          && current.simAt().isBefore(targetAt)) {
        // 分钟中段没有到期的装卸批次、也没有秒级非常规期限时，这些秒的阶段不会写入任何状态；
        // 直接跳到下一个实际工作秒或分钟最后一秒，仍按单步相同顺序处理到期秒与分钟边界，结果与顺序运行一致。
        if (regularDeadlines
            && phase(current) == SimulationPhase.READY
            && current.simAt().getSecond() == 0) {
          LocalDateTime from = current.simAt();
          LocalDateTime end = from.plusMinutes(1);
          LocalDateTime nextDue =
              earliest(nextDueBatch(from, end), nextRouteTransition(before.id(), from, end));
          LocalDateTime skipTo = nextDue == null ? end.minusSeconds(1) : nextDue.minusSeconds(1);
          if (skipTo.isAfter(from) && skipTo.isBefore(targetAt)) {
            LocalDateTime destination = skipTo;
            transaction.executeWithoutResult(
                status -> {
                  var run = activeForUpdate();
                  progress(
                      run,
                      destination,
                      run.cursorNo(),
                      SimulationPhase.READY,
                      targetAt,
                      operator.requestId(),
                      run.lastCode());
                });
            current = active();
            continue;
          }
        }
        finishSecond(current, realAt, true);
        current = active();
      }
    } catch (RuntimeException failure) {
      freeze(before.id(), failure);
      throw failure;
    }
    var after = active();
    if (!after.simAt().equals(targetAt) || after.stepTargetSimAt() != null) {
      throw new ApiException(ErrorCode.INTERNAL_ERROR, "仿真跳转未到达目标时刻");
    }
    transaction.executeWithoutResult(
        status -> {
          var run = activeForUpdate();
          log(
              run,
              operator.adminId(),
              operator.requestId(),
              "SIMULATION_JUMP",
              "SUCCEEDED",
              json.valueToTree(stateOf(run)).toString());
        });
    return stateOf(after);
  }

  private boolean hasOnlyMinuteAlignedDeadlines() {
    Integer irregularEvents =
        jdbc.queryForObject(
            "SELECT COUNT(*) FROM campus_event WHERE enabled = 1 AND SECOND(local_time) <> 0",
            Integer.class);
    if (irregularEvents != null && irregularEvents > 0) {
      return false;
    }
    Integer irregularTasks =
        jdbc.queryForObject(
            """
            SELECT COUNT(*) FROM dispatch_task
            WHERE state IN ('WAITING', 'CLAIMED', 'EXECUTING') AND cancel_requested = 0
              AND deadline IS NOT NULL AND SECOND(deadline) <> 0
            """,
            Integer.class);
    return irregularTasks == null || irregularTasks == 0;
  }

  private LocalDateTime nextDueBatch(LocalDateTime from, LocalDateTime to) {
    return jdbc.queryForObject(
        """
        SELECT MIN(due_at) FROM execution_batch
        WHERE state IN ('PENDING', 'PROCESSING') AND due_at > ? AND due_at < ?
        """,
        LocalDateTime.class,
        from,
        to);
  }

  /** 进行中趟次的到达时刻会驱动车辆状态从 TO_PICKUP/IN_TRANSIT 变为 LOADING/UNLOADING。 */
  private LocalDateTime nextRouteTransition(long runId, LocalDateTime from, LocalDateTime to) {
    java.time.Instant fromInstant = from.toInstant(UTC);
    java.time.Instant toInstant = to.toInstant(UTC);
    java.time.Instant earliest = null;
    List<String> routes =
        jdbc.queryForList(
            """
            SELECT t.route FROM dispatch_trip t
            JOIN dispatch_plan p ON p.id = t.plan_id
            WHERE p.run_id = ? AND t.state IN ('RESERVED', 'DEPARTED')
            """,
            String.class,
            runId);
    for (String raw : routes) {
      if (raw == null || raw.isBlank()) {
        continue;
      }
      try {
        var node = json.readTree(raw);
        earliest =
            earlier(
                earliest,
                transition(node.path("pickupArriveAt").asText(null), fromInstant, toInstant));
        for (var stop : node.path("stops")) {
          earliest =
              earlier(
                  earliest, transition(stop.path("arriveAt").asText(null), fromInstant, toInstant));
        }
      } catch (Exception ignored) {
        // 无法解析的路由快照不影响其余趟次
      }
    }
    return earliest == null ? null : LocalDateTime.ofInstant(earliest, UTC);
  }

  private static java.time.Instant transition(
      String text, java.time.Instant from, java.time.Instant to) {
    if (text == null || text.isBlank()) {
      return null;
    }
    try {
      java.time.Instant at = java.time.Instant.parse(text);
      return at.isAfter(from) && at.isBefore(to) ? at : null;
    } catch (RuntimeException ignored) {
      return null;
    }
  }

  private static java.time.Instant earlier(java.time.Instant current, java.time.Instant candidate) {
    if (candidate == null) {
      return current;
    }
    return current == null || candidate.isBefore(current) ? candidate : current;
  }

  private static LocalDateTime earliest(LocalDateTime first, LocalDateTime second) {
    if (first == null) {
      return second;
    }
    if (second == null) {
      return first;
    }
    return first.isBefore(second) ? first : second;
  }

  /** 使用同一进程的单调时间采样驱动业务，真实时间供重试回调判断退避期限。 */
  public synchronized void wakeUp(long monotonicNanos, Instant realAt) {
    var run = active();
    try {
      switch (clock(run)) {
        case RUNNING -> advanceRunning(run, monotonicNanos, realAt);
        case PAUSED -> {
          resetTimer();
          checkPausedRetries(run, realAt);
          if (run.stepTargetSimAt() != null) {
            advanceStep(run, realAt);
          }
        }
        case STOPPED, FAULTED -> resetTimer();
      }
    } catch (RuntimeException failure) {
      freeze(run.id(), failure);
      throw failure;
    }
  }

  public synchronized void checkPausedRetries(Instant realAt) {
    var run = active();
    if (clock(run) == Clock.PAUSED) {
      checkPausedRetries(run, realAt);
    }
  }

  private SimulationState control(
      String operation,
      Clock target,
      EnumSet<Clock> allowed,
      long expectedVersion,
      Command command) {
    String action = "SIMULATION_" + operation.toUpperCase(Locale.ROOT);
    var operator = command.operator();
    var accepted = new AtomicBoolean();
    String reference =
        transaction.execute(
            status ->
                idempotency
                    .execute(
                        operator.adminId(),
                        command.idempotencyKey(),
                        HttpMethod.POST,
                        "/api/v1/simulation/" + operation,
                        expectedVersion,
                        null,
                        () -> {
                          var run = editable(expectedVersion);
                          if (!allowed.contains(clock(run))) {
                            throw new ApiException(ErrorCode.STATE_CONFLICT);
                          }
                          if (target == Clock.RUNNING) {
                            verifyCheckpoint(run);
                            inventory.verifyRecoveryConsistency(run.id());
                          }
                          updateControl(run, target, mode(run), run.modeEpoch(), run.speed());
                          var after = activeForUpdate();
                          log(
                              after,
                              operator.adminId(),
                              operator.requestId(),
                              action,
                              "SUCCEEDED",
                              json.valueToTree(stateOf(after)).toString());
                          accepted.set(true);
                          return operator.requestId();
                        })
                    .responseReference());
    var result = completedOperation(reference, action);
    if (accepted.get()) {
      resetTimer();
      if (target == Clock.RUNNING) {
        var run = active();
        try {
          resumeRetries(run, Instant.now());
        } catch (RuntimeException failure) {
          freeze(run.id(), failure);
          throw failure;
        }
      }
    }
    return result;
  }

  private SimulationState changeConfig(
      BigDecimal speed, Mode mode, long expectedVersion, Operator operator) {
    return transaction.execute(
        status -> {
          var run = editable(expectedVersion);
          Mode targetMode = mode == null ? mode(run) : mode;
          boolean modeChanged = targetMode != mode(run);
          long epoch = modeChanged ? Math.incrementExact(run.modeEpoch()) : run.modeEpoch();
          updateControl(run, clock(run), targetMode, epoch, speed == null ? run.speed() : speed);
          var after = activeForUpdate();
          if (modeChanged) {
            for (var hook : hooks) {
              hook.onModeChanged(
                  after.id(),
                  after.modeEpoch(),
                  after.simAt(),
                  operator.adminId(),
                  operator.requestId());
            }
          }
          var result = stateOf(after);
          log(
              after,
              operator.adminId(),
              operator.requestId(),
              mode == null ? "SIMULATION_SPEED" : "SIMULATION_MODE",
              "SUCCEEDED",
              json.valueToTree(result).toString());
          return result;
        });
  }

  private String acceptStep(long expectedVersion, Operator operator) {
    var run = editable(expectedVersion);
    if (clock(run) != Clock.PAUSED) {
      throw new ApiException(ErrorCode.STATE_CONFLICT);
    }
    var target = run.simAt().plusSeconds(SECONDS_PER_MINUTE);
    progress(
        run, run.simAt(), run.cursorNo(), phase(run), target, operator.requestId(), run.lastCode());
    log(
        run,
        operator.adminId(),
        operator.requestId(),
        STEP_ACTION,
        "ACCEPTED",
        json.createObjectNode()
            .put("stepTargetSimAt", target.toInstant(UTC).toString())
            .toString());
    return operator.requestId();
  }

  private void advanceStep(SimulationRunEntity run, Instant realAt) {
    try {
      long roundId = run.id();
      while (run.id() == roundId && run.stepTargetSimAt() != null && clock(run) == Clock.PAUSED) {
        finishSecond(run, realAt, true);
        run = active();
      }
    } catch (RuntimeException failure) {
      freeze(run.id(), failure);
      throw failure;
    }
  }

  private void advanceRunning(SimulationRunEntity run, long monotonicNanos, Instant realAt) {
    if (timedRound != run.id()) {
      resetTimer();
      timedRound = run.id();
      lastWakeNanos = monotonicNanos;
    } else {
      accrueTime(monotonicNanos);
    }
    sampledSpeed = run.speed();
    if (phase(run) != SimulationPhase.READY) {
      finishSecond(run, realAt, false);
      run = active();
    }
    for (int count = 0;
        count < MAX_SECONDS_PER_WAKE
            && dueSimNanos.compareTo(NANOS_PER_SECOND) >= 0
            && run.id() == timedRound
            && clock(run) == Clock.RUNNING;
        count++) {
      // 时钟推进一经提交即消耗真实时间预算，后续阶段恢复不再扣除一次。
      var current = run;
      var advanced = transaction.execute(status -> openSecond(current, false));
      if (advanced == null) {
        return;
      }
      dueSimNanos = dueSimNanos.subtract(NANOS_PER_SECOND);
      finishSecond(advanced, realAt, false);
      run = active();
    }
  }

  private void accrueTime(long monotonicNanos) {
    long elapsedNanos = monotonicNanos - lastWakeNanos;
    dueSimNanos = dueSimNanos.add(sampledSpeed.multiply(BigDecimal.valueOf(elapsedNanos)));
    lastWakeNanos = monotonicNanos;
  }

  private SimulationRunEntity openSecond(SimulationRunEntity expected, boolean step) {
    var run = activeForUpdate();
    if (!mayAdvance(run, expected, step)) {
      return null;
    }
    if (phase(run) == SimulationPhase.READY) {
      progress(
          run,
          run.simAt().plusSeconds(1),
          run.cursorNo(),
          SimulationPhase.CLOCK,
          run.stepTargetSimAt(),
          run.stepRequestId(),
          run.lastCode());
      return activeForUpdate();
    }
    return run;
  }

  private void finishSecond(SimulationRunEntity expected, Instant realAt, boolean step) {
    var pending =
        transaction.execute(
            status -> {
              var run = openSecond(expected, step);
              return run == null ? null : advanceInternal(run, phase(run));
            });
    while (pending != null) {
      var work = pending;
      var phase = phase(work);
      var context = hookContext(work, realAt);
      for (var hook : phaseHooks.get(phase)) {
        hook.onPhase(phase, context);
      }
      pending =
          transaction.execute(
              status -> {
                var run = activeForUpdate();
                return mayAdvance(run, work, step) ? advanceInternal(run, phase.next()) : null;
              });
    }
  }

  private SimulationRunEntity advanceInternal(SimulationRunEntity run, SimulationPhase next) {
    long cursor = run.cursorNo();
    boolean boundary = minuteBoundary(run.simAt());
    while (next != SimulationPhase.READY && !hasExternalWork(next, boundary)) {
      if (next == SimulationPhase.RIDE && boundary) {
        cursor = rides.applyMinute(run.id(), run.seed(), run.simAt(), cursor);
      }
      next = next.next();
    }
    boolean complete = next == SimulationPhase.READY && run.simAt().equals(run.stepTargetSimAt());
    progress(
        run,
        run.simAt(),
        cursor,
        next,
        complete ? null : run.stepTargetSimAt(),
        complete ? null : run.stepRequestId(),
        run.lastCode());
    if (complete) {
      var after = activeForUpdate();
      updateControl(after, Clock.PAUSED, mode(after), after.modeEpoch(), after.speed());
      after = activeForUpdate();
      var accepted =
          logs.findAllByRequestId(run.stepRequestId()).stream()
              .filter(
                  entry -> STEP_ACTION.equals(entry.action()) && "ACCEPTED".equals(entry.state()))
              .findFirst();
      if (accepted.isPresent()) {
        log(
            after,
            accepted.get().adminId(),
            run.stepRequestId(),
            STEP_ACTION,
            "SUCCEEDED",
            json.valueToTree(stateOf(after)).toString());
      }
    }
    return next == SimulationPhase.READY ? null : activeForUpdate();
  }

  private boolean hasExternalWork(SimulationPhase phase, boolean boundary) {
    return (boundary || phase != SimulationPhase.DISPATCH)
        && !phaseHooks.getOrDefault(phase, List.of()).isEmpty();
  }

  private static boolean mayAdvance(
      SimulationRunEntity run, SimulationRunEntity expected, boolean step) {
    return run.id() == expected.id()
        && run.simAt().equals(expected.simAt())
        && phase(run) == phase(expected)
        && (step
            ? clock(run) == Clock.PAUSED && run.stepTargetSimAt() != null
            : clock(run) == Clock.RUNNING);
  }

  private void checkPausedRetries(SimulationRunEntity run, Instant realAt) {
    var context = hookContext(run, realAt);
    hooks.forEach(hook -> hook.onPausedRetry(context));
  }

  private void resumeRetries(SimulationRunEntity run, Instant realAt) {
    var context = hookContext(run, realAt);
    hooks.forEach(hook -> hook.onResume(context));
  }

  private static SimulationPhaseHook.Context hookContext(SimulationRunEntity run, Instant realAt) {
    return new SimulationPhaseHook.Context(
        run.id(),
        run.simAt(),
        realAt,
        mode(run),
        run.modeEpoch(),
        minuteBoundary(run.simAt()),
        run.stepTargetSimAt() != null);
  }

  private static boolean minuteBoundary(LocalDateTime simAt) {
    return simAt.getSecond() == 0 && simAt.getNano() == 0;
  }

  private void verifyCheckpoint(SimulationRunEntity run) {
    long elapsedSeconds = Duration.between(run.startAt(), run.simAt()).getSeconds();
    long cursor = elapsedSeconds / SECONDS_PER_MINUTE + 1;
    if (minuteBoundary(run.simAt())
        && phase(run) != SimulationPhase.READY
        && phase(run).ordinal() <= SimulationPhase.RIDE.ordinal()) {
      cursor--;
    }
    boolean stepValid =
        run.stepTargetSimAt() == null
            ? run.stepRequestId() == null
            : run.stepRequestId() != null
                && (clock(run) == Clock.PAUSED || clock(run) == Clock.FAULTED)
                && !run.stepTargetSimAt().isBefore(run.simAt())
                && !run.stepTargetSimAt().isAfter(run.simAt().plusSeconds(SECONDS_PER_MINUTE))
                && (phase(run) != SimulationPhase.READY
                    || !run.stepTargetSimAt().equals(run.simAt()));
    if (elapsedSeconds < 0
        || !STANDARD_SCENARIO_VERSION.equals(run.sceneVersion())
        || run.tickSeconds() != SECONDS_PER_MINUTE
        || !minuteBoundary(run.startAt())
        || run.simAt().getNano() != 0
        || run.cursorNo() != cursor
        || !stepValid) {
      throw new IllegalStateException("仿真时钟断点与输入游标不一致");
    }
  }

  private void freeze(long roundId, RuntimeException failure) {
    if (failure instanceof TransientDataAccessException) {
      return;
    }
    int code =
        failure instanceof ApiException error ? error.code() : ErrorCode.INTERNAL_ERROR.code();
    transaction.executeWithoutResult(
        status -> {
          var run = activeForUpdate();
          if (run.id() == roundId && clock(run) != Clock.FAULTED) {
            updateOne(
                runs.updateControl(
                    run.id(),
                    Clock.FAULTED.name(),
                    run.mode(),
                    run.modeEpoch(),
                    run.speed(),
                    run.stepTargetSimAt(),
                    run.stepRequestId(),
                    run.configVersion()));
            var frozen = activeForUpdate();
            progress(
                frozen,
                frozen.simAt(),
                frozen.cursorNo(),
                phase(frozen),
                frozen.stepTargetSimAt(),
                frozen.stepRequestId(),
                code);
          }
        });
  }

  private void resetTimer() {
    timedRound = 0;
    dueSimNanos = BigDecimal.ZERO;
  }

  private SimulationRunEntity editable(long expectedVersion) {
    var run = activeForUpdate();
    if (run.configVersion() != expectedVersion) {
      throw new ApiException(ErrorCode.VERSION_CONFLICT);
    }
    if (clock(run) == Clock.FAULTED || run.stepTargetSimAt() != null) {
      throw new ApiException(ErrorCode.STATE_CONFLICT);
    }
    return run;
  }

  private void updateControl(
      SimulationRunEntity run, Clock clock, Mode mode, long modeEpoch, BigDecimal speed) {
    updateOne(
        runs.updateControl(
            run.id(),
            clock.name(),
            mode.name(),
            modeEpoch,
            speed,
            null,
            null,
            run.configVersion()));
  }

  private void progress(
      SimulationRunEntity run,
      LocalDateTime simAt,
      long cursorNo,
      SimulationPhase phase,
      LocalDateTime stepTarget,
      String stepRequestId,
      int lastCode) {
    updateOne(
        runs.updateProgress(
            run.id(),
            simAt,
            cursorNo,
            phase.name(),
            stepTarget,
            stepRequestId,
            lastCode,
            run.version()));
  }

  private static void updateOne(int affectedRows) {
    if (affectedRows != 1) {
      throw new IllegalStateException("仿真轮次在写入期间发生变化");
    }
  }

  private SimulationRunEntity active() {
    return requireActive(runs.findActive());
  }

  private SimulationRunEntity activeForUpdate() {
    return requireActive(runs.findActiveForUpdate());
  }

  private static SimulationRunEntity requireActive(SimulationRunEntity run) {
    if (run == null) {
      throw new ApiException(ErrorCode.SERVICE_NOT_READY, "当前仿真轮次尚未初始化");
    }
    return run;
  }

  private void log(
      SimulationRunEntity run,
      Long adminId,
      String requestId,
      String action,
      String state,
      String detail) {
    logs.insert(
        new OperationLogEntity(
            0,
            adminId,
            requestId,
            action,
            state,
            0,
            run.simAt(),
            detail,
            null,
            run.id(),
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null));
  }

  private SimulationState completedOperation(String requestId, String action) {
    var completed =
        logs.findAllByRequestId(requestId).stream()
            .filter(entry -> action.equals(entry.action()) && "SUCCEEDED".equals(entry.state()))
            .findFirst()
            .orElseThrow(() -> new ApiException(ErrorCode.STATE_CONFLICT, "仿真控制操作尚未完成"));
    try {
      return json.readValue(completed.detail(), SimulationState.class);
    } catch (JsonProcessingException failure) {
      throw new IllegalStateException("仿真控制结果无法读取", failure);
    }
  }

  private static SimulationState stateOf(SimulationRunEntity run) {
    return new SimulationState(
        run.id(),
        run.sceneVersion(),
        run.seed(),
        clock(run),
        mode(run),
        run.modeEpoch(),
        run.simAt().toInstant(UTC),
        run.startAt().toInstant(UTC),
        run.speed(),
        run.tickSeconds(),
        run.cursorNo(),
        phase(run),
        run.configVersion(),
        run.stepTargetSimAt() == null ? null : run.stepTargetSimAt().toInstant(UTC),
        run.lastCode());
  }

  private static Clock clock(SimulationRunEntity run) {
    return Clock.valueOf(run.clock());
  }

  private static Mode mode(SimulationRunEntity run) {
    return Mode.valueOf(run.mode());
  }

  private static SimulationPhase phase(SimulationRunEntity run) {
    return SimulationPhase.valueOf(run.phase());
  }

  public record Operator(long adminId, String requestId) {
    public Operator {
      if (adminId <= 0 || requestId == null || requestId.isBlank() || requestId.length() > 64) {
        throw new ApiException(ErrorCode.INVALID_ARGUMENT, "仿真控制操作缺少管理员或有效请求编号");
      }
    }
  }

  public record Command(Operator operator, String idempotencyKey) {}
}
