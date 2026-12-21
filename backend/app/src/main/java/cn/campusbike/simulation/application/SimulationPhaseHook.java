package cn.campusbike.simulation.application;

import cn.campusbike.simulation.domain.SimulationPhase;
import cn.campusbike.simulation.domain.SimulationState.Mode;
import java.time.Instant;
import java.time.LocalDateTime;

/**
 * 调度阶段扩展。使用 Spring Bean 注册，按 Spring 顺序调用。回调各自负责短事务， 可在事务外排程。进程可能在回调提交后、阶段标记提交前中断，同一轮次、仿真时间、
 * 阶段下的工作必须幂等。写入时须复核活动轮次和模式授权。
 */
public interface SimulationPhaseHook {
  /** 订阅 TRANSPORT、RETRY、EVENT、DISPATCH 或 AUDIT。 */
  boolean handles(SimulationPhase phase);

  void onPhase(SimulationPhase phase, Context context);

  /** 真实时间仍在推进，只允许核实已提交批次与重试计时。 */
  default void onPausedRetry(Context context) {}

  /** 恢复时立即核对到期重试。 */
  default void onResume(Context context) {}

  /** 模式切换递增 modeEpoch 时在同事务内失效旧授权下的未发车趟次并释放预留。 */
  default void onModeChanged(
      long roundId, long newModeEpoch, LocalDateTime simAtUtc, Long adminId, String requestId) {}

  record Context(
      long roundId,
      LocalDateTime simAtUtc,
      Instant realAt,
      Mode mode,
      long modeEpoch,
      boolean minuteBoundary,
      boolean singleStep) {}
}
