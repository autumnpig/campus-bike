package cn.campusbike.dispatch.domain;

import cn.campusbike.http.ErrorCode;
import java.time.Duration;
import java.time.Instant;

/** 结果码到可读中文原因的统一映射，供任务与行程视图解释失败决策。 */
public final class FailureReasonText {
  private FailureReasonText() {}

  public static String of(Integer resultCode) {
    if (resultCode == null || resultCode == 0) {
      return null;
    }
    return switch (resultCode) {
      case 3001 -> "可用车辆数量或站点空位不足";
      case 3002 -> "路线不可达";
      case 3003 -> "剩余时间不足，无法按期完成运输";
      case 3004 -> "站点处于冷却期或由作息事件接管";
      case 3005 -> "本轮调度派车额度已用尽";
      case 2001 -> "版本已更新，请重新读取";
      case 2002 -> "幂等键已用于不同的请求参数";
      case 2003 -> "当前状态或模式不允许该操作";
      case 2004 -> "任务认领或资源冲突";
      case 4001 -> "批次不可重试或重试次数已耗尽";
      case 4002 -> "补偿数量超过可撤回数量";
      case 5001 -> "服务未就绪";
      case 5002 -> "库存守恒异常，仿真已冻结";
      default -> {
        for (var code : ErrorCode.values()) {
          if (code.code() == resultCode) {
            yield code.message();
          }
        }
        yield "未知结果码 " + resultCode;
      }
    };
  }

  /** 估算完成时刻相对截止时刻的超时分钟数（向上取整），未超时返回 0。 */
  public static long overtimeMinutes(Instant estimatedCompletionAt, Instant deadlineAt) {
    if (estimatedCompletionAt == null || deadlineAt == null) {
      return 0;
    }
    if (!estimatedCompletionAt.isAfter(deadlineAt)) {
      return 0;
    }
    long seconds = Duration.between(deadlineAt, estimatedCompletionAt).getSeconds();
    return (seconds + 59) / 60;
  }
}
