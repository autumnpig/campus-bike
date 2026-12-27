package cn.campusbike.algorithm;

import java.time.Instant;

/**
 * 调度车行驶与装卸时间计算器。
 *
 * <p>校园调度车限速 15 km/h（即 25/6 m/s ≈ 4.17 m/s），单辆单车装车与卸车耗时默认各 15 秒。
 */
public record TravelTimeCalculator(int loadSecondsPerBike, int unloadSecondsPerBike) {

  public static final int DEFAULT_HANDLING_SECONDS = 15;
  public static final double SPEED_MPS = 25.0 / 6.0;
  private static final long SPEED_NUMERATOR = 25;
  private static final long SPEED_DENOMINATOR = 6;

  public TravelTimeCalculator {
    if (loadSecondsPerBike <= 0 || unloadSecondsPerBike <= 0) {
      throw new IllegalArgumentException("单车装卸耗时必须为正数");
    }
  }

  public static TravelTimeCalculator defaults() {
    return new TravelTimeCalculator(DEFAULT_HANDLING_SECONDS, DEFAULT_HANDLING_SECONDS);
  }

  /** 根据行驶距离（米）计算行驶耗时（秒，向上取整）。 */
  public long drivingSeconds(long distanceM) {
    if (distanceM < 0) {
      throw new IllegalArgumentException("距离不能为负");
    }
    long groups = distanceM / SPEED_NUMERATOR;
    long remainder = distanceM % SPEED_NUMERATOR;
    return groups * SPEED_DENOMINATOR
        + (remainder * SPEED_DENOMINATOR + SPEED_NUMERATOR - 1) / SPEED_NUMERATOR;
  }

  public long loadSeconds(int quantity) {
    return (long) quantity * loadSecondsPerBike;
  }

  public long unloadSeconds(int quantity) {
    return (long) quantity * unloadSecondsPerBike;
  }

  /**
   * 在截止时间约束下尝试装运尽可能多的车辆。
   *
   * <p>若满载会超过 deadline，则逐步减少装运辆数直至能在 deadline 前完成；连 1 辆都来不及则返回超时失败。
   */
  public Fit fit(
      Instant departAt, long deadheadM, long loadedM, int maxQuantity, Instant deadline) {
    long driving = drivingSeconds(deadheadM) + drivingSeconds(loadedM);
    long handlingPerBike = (long) loadSecondsPerBike + unloadSecondsPerBike;
    for (int qty = maxQuantity; qty > 0; qty--) {
      Instant finishAt = departAt.plusSeconds(driving + qty * handlingPerBike);
      if (deadline == null || !finishAt.isAfter(deadline)) {
        return new Fit(qty, finishAt, true);
      }
    }
    return new Fit(0, null, false);
  }

  public record Fit(int quantity, Instant finishAt, boolean feasible) {}
}
