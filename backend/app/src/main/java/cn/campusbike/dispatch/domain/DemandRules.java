package cn.campusbike.dispatch.domain;

import java.time.LocalDateTime;
import java.util.List;

public final class DemandRules {
  private DemandRules() {}

  public static int target(int baseTarget, int capacity, String mode, int value) {
    int target =
        switch (mode) {
          case "ABSOLUTE" -> value;
          case "DELTA" -> Math.addExact(baseTarget, value);
          default -> throw new IllegalArgumentException("未知的事件目标计算方式 " + mode);
        };
    if (target < 0 || target > capacity) {
      throw new IllegalArgumentException("事件目标超出站点容量");
    }
    return target;
  }

  public static int netGap(int target, int onHand, int reservedOut, int reservedIn) {
    return Math.max(0, target - (onHand - reservedOut + reservedIn));
  }

  public static int availableSupply(int target, int onHand, int reservedOut) {
    return availableSupply(target, onHand, reservedOut, 0);
  }

  /** 可供调出量同时扣除下一调度窗口预期的学生借车需求，避免提前制造下一次缺车。 */
  public static int availableSupply(
      int target, int onHand, int reservedOut, int upcomingBorrowReserve) {
    return Math.max(0, onHand - reservedOut - target - Math.max(0, upcomingBorrowReserve));
  }

  /**
   * 按预计到达时间拆分预约调入：{@code eta == null} 或未晚于 {@code dueAt} 视为按时，其余为迟到。
   *
   * <p>{@code dueAt == null} 表示没有截止时间约束，全部预约视为按时，保持旧口径。
   */
  public static ReservationSplit splitReservations(
      LocalDateTime dueAt, List<ReservedInEta> reservations) {
    int onTime = 0;
    int late = 0;
    if (reservations != null) {
      for (var reservation : reservations) {
        if (reservation == null || reservation.quantity() <= 0) {
          continue;
        }
        boolean isLate =
            dueAt != null && reservation.eta() != null && reservation.eta().isAfter(dueAt);
        if (isLate) {
          late += reservation.quantity();
        } else {
          onTime += reservation.quantity();
        }
      }
    }
    return new ReservationSplit(onTime, late);
  }

  /**
   * 逐笔核算截止前有效补车与迟到积压风险。
   *
   * <p>截止前剩余缺口 = {@code max(0, target - (onHand - reservedOut + onTimeReservedIn))}。
   * 若保留全部迟到预约且追加新派车后，站点最终库存超过容量，则给出溢出预警。
   */
  public static DeadlineGap deadlineGap(
      int target,
      int onHand,
      int reservedOut,
      int capacity,
      LocalDateTime dueAt,
      List<ReservedInEta> reservations) {
    var split = splitReservations(dueAt, reservations);
    return deadlineGap(
        target, onHand, reservedOut, capacity, split.onTimeReservedIn(), split.lateReservedIn());
  }

  /** 已拆分按时/迟到预约量时的核心计算。 */
  public static DeadlineGap deadlineGap(
      int target,
      int onHand,
      int reservedOut,
      int capacity,
      int onTimeReservedIn,
      int lateReservedIn) {
    int onTime = Math.max(0, onTimeReservedIn);
    int late = Math.max(0, lateReservedIn);
    int remainingGap = Math.max(0, target - (onHand - reservedOut + onTime));
    int projectedOnHand = onHand - reservedOut + onTime + late + remainingGap;
    int projectedOverflow = Math.max(0, projectedOnHand - capacity);
    return new DeadlineGap(
        target,
        onHand,
        reservedOut,
        onTime + late,
        onTime,
        late,
        remainingGap,
        projectedOverflow > 0,
        projectedOverflow);
  }

  public record ReservedInEta(LocalDateTime eta, int quantity) {
    public ReservedInEta {
      if (quantity <= 0) {
        throw new IllegalArgumentException("预约调入量必须为正整数");
      }
    }
  }

  public record ReservationSplit(int onTimeReservedIn, int lateReservedIn) {}

  public record DeadlineGap(
      int target,
      int onHand,
      int reservedOut,
      int reservedIn,
      int onTimeReservedIn,
      int lateReservedIn,
      int remainingGap,
      boolean postDeadlineOverflowRisk,
      int projectedOverflow) {}

  public record Policy(int urgent, int trigger, int clear) {
    public static Policy fromPercentages(
        int capacity, int baseTarget, int urgentPct, int triggerPct, int clearPct) {
      int urgent = quantity(capacity, urgentPct);
      int trigger = quantity(capacity, triggerPct);
      int clear = quantity(capacity, clearPct);
      if (!(0 < urgentPct
          && urgentPct < triggerPct
          && triggerPct < clearPct
          && clearPct <= 100
          && 0 < trigger
          && trigger < clear
          && clear <= baseTarget
          && baseTarget <= capacity)) {
        throw new IllegalArgumentException("站点阈值或基础目标无效");
      }
      return new Policy(urgent, trigger, clear);
    }

    public boolean alertOpen(boolean wasOpen, int onHand) {
      return onHand < (wasOpen ? clear : trigger);
    }

    public int priority(int onHand) {
      return onHand < urgent ? 2 : 4;
    }

    private static int quantity(int capacity, int percentage) {
      return Math.toIntExact(Math.ceilDiv((long) capacity * percentage, 100));
    }
  }
}
