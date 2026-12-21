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

  public record StationSnapshot(
      String stationCode,
      String nodeId,
      String areaCode,
      int onHand,
      int reservedOut,
      int reservedIn,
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
          || effectiveTarget < 0
          || effectiveTarget > capacity) {
        throw new IllegalArgumentException("Invalid station inventory: " + stationCode);
      }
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
