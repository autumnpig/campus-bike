package cn.campusbike.planner.schedule;

import cn.campusbike.planner.graph.DistanceMatrix;
import java.time.Instant;
import java.util.OptionalLong;

public record TravelTimeCalculator(int loadSecondsPerBike, int unloadSecondsPerBike) {
  private static final int DEFAULT_HANDLING_SECONDS_PER_BIKE = 15;
  private static final long SPEED_NUMERATOR = 25;
  private static final long SPEED_DENOMINATOR = 6;

  public TravelTimeCalculator {
    if (loadSecondsPerBike <= 0 || unloadSecondsPerBike <= 0) {
      throw new IllegalArgumentException("Handling times must be positive");
    }
  }

  public static TravelTimeCalculator defaults() {
    return new TravelTimeCalculator(
        DEFAULT_HANDLING_SECONDS_PER_BIKE, DEFAULT_HANDLING_SECONDS_PER_BIKE);
  }

  public long drivingSeconds(long distanceM) {
    if (distanceM < 0) {
      throw new IllegalArgumentException("Distance must be nonnegative");
    }
    // 先计算整组距离，避免乘法溢出，再对剩余距离向上取整。
    long groups = distanceM / SPEED_NUMERATOR;
    long remainder = distanceM % SPEED_NUMERATOR;
    return groups * SPEED_DENOMINATOR
        + (remainder * SPEED_DENOMINATOR + SPEED_NUMERATOR - 1) / SPEED_NUMERATOR;
  }

  public Fit fit(
      Instant simNow,
      Instant truckAvailableAt,
      DistanceMatrix distances,
      String truckNodeId,
      String pickupNodeId,
      String destinationNodeId,
      int quantity,
      Instant deadline) {
    if (simNow == null
        || truckAvailableAt == null
        || distances == null
        || quantity <= 0
        || quantity > PlanningRequest.MAX_TRUCK_CAPACITY) {
      throw new IllegalArgumentException("Invalid trip timing input");
    }
    OptionalLong deadheadM = distances.distanceM(truckNodeId, pickupNodeId);
    OptionalLong loadedM = distances.distanceM(pickupNodeId, destinationNodeId);
    if (deadheadM.isEmpty() || loadedM.isEmpty()) {
      return new Fit(0, null, FailureReason.ROUTE_UNREACHABLE);
    }
    Instant departAt = simNow.isAfter(truckAvailableAt) ? simNow : truckAvailableAt;
    return fit(departAt, deadheadM.getAsLong(), loadedM.getAsLong(), quantity, deadline);
  }

  /** 忽略截止时间，按给定车辆数计算最早完成时刻，用于说明 3003 的超时程度。 */
  public Instant earliestFinish(Instant departAt, long deadheadM, long loadedM, int quantity) {
    if (departAt == null || deadheadM < 0 || loadedM < 0 || quantity <= 0) {
      throw new IllegalArgumentException("Invalid trip timing input");
    }
    long drivingSeconds = drivingSeconds(deadheadM) + drivingSeconds(loadedM);
    long handlingSecondsPerBike = (long) loadSecondsPerBike + unloadSecondsPerBike;
    return departAt.plusSeconds(drivingSeconds + quantity * handlingSecondsPerBike);
  }

  /** 估算按给定车辆数完成时相对截止时刻的超时分钟数（向上取整），未超时返回 0。 */
  public long overtimeMinutes(
      Instant departAt, long deadheadM, long loadedM, int quantity, Instant deadline) {
    Instant finishAt = earliestFinish(departAt, deadheadM, loadedM, quantity);
    if (deadline == null || !finishAt.isAfter(deadline)) {
      return 0;
    }
    long overtimeSeconds = finishAt.getEpochSecond() - deadline.getEpochSecond();
    return (overtimeSeconds + 59) / 60;
  }

  Fit fit(Instant departAt, long deadheadM, long loadedM, int quantity, Instant deadline) {
    long drivingSeconds = drivingSeconds(deadheadM) + drivingSeconds(loadedM);
    long handlingSecondsPerBike = (long) loadSecondsPerBike + unloadSecondsPerBike;
    for (int fitted = quantity; fitted > 0; fitted--) {
      Instant finishAt = departAt.plusSeconds(drivingSeconds + fitted * handlingSecondsPerBike);
      if (deadline == null || !finishAt.isAfter(deadline)) {
        return new Fit(fitted, finishAt, null);
      }
    }
    return new Fit(0, null, FailureReason.TIME_INSUFFICIENT);
  }

  long loadSeconds(int quantity) {
    return (long) quantity * loadSecondsPerBike;
  }

  long unloadSeconds(int quantity) {
    return (long) quantity * unloadSecondsPerBike;
  }

  public record Fit(int quantity, Instant finishAt, FailureReason reason) {}
}
