package cn.campusbike.planner.schedule;

import cn.campusbike.planner.graph.DistanceMatrix;
import java.time.Instant;
import java.util.List;

/** 车队快照只包含可参与规划的车辆。忙碌车辆的位置与可用时间表示现有趟次的预计终点。 */
public record PlanningRequest(
    Instant simNow,
    List<StationSnapshot> stations,
    DistanceMatrix distances,
    List<DispatchTask> tasks,
    List<TruckSnapshot> trucks,
    int cycleBikesRemaining,
    TravelTimeCalculator travelTime) {
  public static final int MAX_TRUCK_CAPACITY = 30;
  public static final int MAX_CYCLE_BIKES = 120;

  public PlanningRequest {
    if (simNow == null
        || distances == null
        || travelTime == null
        || cycleBikesRemaining < 0
        || cycleBikesRemaining > MAX_CYCLE_BIKES) {
      throw new IllegalArgumentException("Invalid planning configuration or cycle limit");
    }
    stations = snapshot(stations, "stations");
    tasks = snapshot(tasks, "tasks");
    trucks = snapshot(trucks, "trucks");
  }

  /**
   * 站点规划快照。
   *
   * <p>{@code reservedIn} 为该站全部在途预约调入量；{@code onTimeReservedIn}
   * 为其中预计不晚于本站适用截止时间的部分，缺省等于全部预约以保持旧调用方语义。{@code upcomingBorrowReserve}
   * 为下一调度窗口内预计发生的学生借车量，从可供调出量中预扣。
   */
  public record StationSnapshot(
      String stationCode,
      String nodeId,
      String areaCode,
      int onHand,
      int reservedOut,
      int reservedIn,
      int onTimeReservedIn,
      int upcomingBorrowReserve,
      int effectiveTarget,
      int capacity) {
    public StationSnapshot {
      requireText(stationCode, "stationCode");
      requireText(nodeId, "nodeId");
      requireText(areaCode, "areaCode");
      if (onHand < 0
          || onHand > capacity
          || reservedOut < 0
          || reservedOut > onHand
          || reservedIn < 0
          || reservedIn > capacity - onHand
          || onTimeReservedIn < 0
          || onTimeReservedIn > reservedIn
          || upcomingBorrowReserve < 0
          || effectiveTarget < 0
          || effectiveTarget > capacity) {
        throw new IllegalArgumentException("Invalid station inventory: " + stationCode);
      }
    }

    /** 兼容旧调用方：未区分 ETA 时全部预约视为按时，未预扣借车需求。 */
    public StationSnapshot(
        String stationCode,
        String nodeId,
        String areaCode,
        int onHand,
        int reservedOut,
        int reservedIn,
        int effectiveTarget,
        int capacity) {
      this(
          stationCode,
          nodeId,
          areaCode,
          onHand,
          reservedOut,
          reservedIn,
          reservedIn,
          0,
          effectiveTarget,
          capacity);
    }

    /** 迟到预约调入量。 */
    public int lateReservedIn() {
      return reservedIn - onTimeReservedIn;
    }

    /** 截止前剩余缺口：max(0, target - (onHand - reservedOut + onTimeReservedIn))。 */
    public int remainingGap() {
      return Math.max(0, effectiveTarget - (onHand - reservedOut + onTimeReservedIn));
    }

    /** 扣除后续借车预扣后的可供调出量。 */
    public int availableSupply() {
      return Math.max(0, onHand - reservedOut - effectiveTarget - upcomingBorrowReserve);
    }
  }

  public record TruckSnapshot(
      String truckCode, String nodeId, String areaCode, int capacity, Instant availableAt) {
    public TruckSnapshot {
      requireText(truckCode, "truckCode");
      requireText(nodeId, "nodeId");
      if (areaCode != null && areaCode.isBlank()) {
        throw new IllegalArgumentException("areaCode must not be blank");
      }
      if (capacity <= 0 || capacity > MAX_TRUCK_CAPACITY || availableAt == null) {
        throw new IllegalArgumentException("Invalid truck configuration: " + truckCode);
      }
    }
  }

  static void requireText(String value, String field) {
    if (value == null || value.isBlank()) {
      throw new IllegalArgumentException(field + " is required");
    }
  }

  private static <T> List<T> snapshot(List<T> values, String field) {
    if (values == null || values.stream().anyMatch(value -> value == null)) {
      throw new IllegalArgumentException(field + " must be a list of non-null values");
    }
    return List.copyOf(values);
  }
}
