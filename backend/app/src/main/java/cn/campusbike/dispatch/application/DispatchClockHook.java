package cn.campusbike.dispatch.application;

import static java.time.ZoneOffset.UTC;

import cn.campusbike.simulation.application.SimulationPhaseHook;
import cn.campusbike.simulation.domain.SimulationPhase;
import java.time.LocalDateTime;
import java.util.EnumSet;
import org.springframework.stereotype.Component;

/**
 * 将调度搬运、重试、需求归并与排程阶段装配到仿真时钟协调器。
 *
 * <p>执行顺序遵循 {@code TRANSPORT → RETRY → (RIDE) → EVENT → DISPATCH → AUDIT}。
 */
@Component
public class DispatchClockHook implements SimulationPhaseHook {
  private static final int SECONDS_PER_MINUTE = 60;
  private static final EnumSet<SimulationPhase> HANDLED =
      EnumSet.of(
          SimulationPhase.TRANSPORT,
          SimulationPhase.RETRY,
          SimulationPhase.EVENT,
          SimulationPhase.DISPATCH,
          SimulationPhase.AUDIT);

  private final BatchExecutionService batchExecution;
  private final BatchRetryService batchRetry;
  private final DemandIntakeService demandIntake;
  private final DispatchSchedulingService scheduling;
  private final ReversalService reversal;

  public DispatchClockHook(
      BatchExecutionService batchExecution,
      BatchRetryService batchRetry,
      DemandIntakeService demandIntake,
      DispatchSchedulingService scheduling,
      ReversalService reversal) {
    this.batchExecution = batchExecution;
    this.batchRetry = batchRetry;
    this.demandIntake = demandIntake;
    this.scheduling = scheduling;
    this.reversal = reversal;
  }

  @Override
  public boolean handles(SimulationPhase phase) {
    return HANDLED.contains(phase);
  }

  @Override
  public void onPhase(SimulationPhase phase, Context context) {
    switch (phase) {
      case TRANSPORT ->
          batchExecution.executeDueBatches(context.roundId(), context.simAtUtc(), context.realAt());
      case RETRY ->
          batchRetry.processDueRetries(context.roundId(), context.simAtUtc(), context.realAt());
      case EVENT -> demandIntake.evaluateCycle(context.roundId(), context.simAtUtc());
      case DISPATCH -> {
        if (context.minuteBoundary()) {
          scheduling.scheduleCycle(
              context.roundId(),
              cycleOf(context.simAtUtc()),
              context.simAtUtc(),
              context.modeEpoch());
        }
      }
      case AUDIT -> {
        // 各阶段均在短事务内记录结构化审计，此处保留扩展位不制造空闲噪声。
      }
      default -> {
        // 其他内部阶段不订阅。
      }
    }
  }

  @Override
  public void onPausedRetry(Context context) {
    batchRetry.verifyPaused(context.roundId());
  }

  @Override
  public void onResume(Context context) {
    batchExecution.recoverProcessingBatches(
        context.roundId(), context.simAtUtc(), context.realAt());
    batchRetry.processDueRetries(context.roundId(), context.simAtUtc(), context.realAt());
  }

  @Override
  public void onModeChanged(
      long roundId, long newModeEpoch, LocalDateTime simAtUtc, Long adminId, String requestId) {
    reversal.invalidateUnDepartedOnModeChange(roundId, newModeEpoch, simAtUtc, adminId, requestId);
  }

  private static long cycleOf(LocalDateTime simAtUtc) {
    return Math.floorDiv(simAtUtc.toEpochSecond(UTC), SECONDS_PER_MINUTE);
  }
}
