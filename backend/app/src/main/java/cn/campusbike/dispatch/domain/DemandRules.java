package cn.campusbike.dispatch.domain;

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
    return Math.max(0, onHand - reservedOut - target);
  }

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
