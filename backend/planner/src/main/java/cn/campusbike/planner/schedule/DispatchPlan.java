package cn.campusbike.planner.schedule;

import cn.campusbike.planner.graph.ShortestPath;
import java.time.Instant;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** 当前可认领趟次供调用方复核并提交，后续趟次只用于估算。预计库存按本计划的搬运量计算。 */
public record DispatchPlan(
    List<Trip> claimableTrips,
    List<Trip> estimatedTrips,
    Map<String, Integer> projectedOnHand,
    List<TaskOutcome> taskOutcomes,
    List<SkippedCandidate> skippedCandidates,
    long totalDistanceM,
    int totalBikes) {
  public DispatchPlan {
    claimableTrips = List.copyOf(claimableTrips);
    estimatedTrips = List.copyOf(estimatedTrips);
    projectedOnHand = Collections.unmodifiableMap(new TreeMap<>(projectedOnHand));
    taskOutcomes = List.copyOf(taskOutcomes);
    skippedCandidates = List.copyOf(skippedCandidates);
  }

  public record Trip(
      String truckCode,
      String pickupStationCode,
      String authorizationKey,
      Instant departAt,
      ShortestPath deadheadPath,
      ShortestPath loadedPath,
      List<Stop> stops) {
    public Trip {
      stops = List.copyOf(stops);
    }

    public int quantity() {
      return stops.stream().mapToInt(Stop::quantity).sum();
    }

    public long totalDistanceM() {
      return deadheadPath.distanceM() + loadedPath.distanceM();
    }

    public Instant finishAt() {
      return stops.getLast().finishAt();
    }
  }

  public record Stop(
      String taskId,
      String destinationStationCode,
      int quantity,
      Instant arriveAt,
      Instant finishAt) {}

  /** reason 为剩余未满足量的业务原因，全部排入计划时为空。 */
  public record TaskOutcome(
      String taskId,
      int claimableQuantity,
      int estimatedQuantity,
      int unmetQuantity,
      FailureReason reason) {}

  /** 仅因来源余量或载货路径被排除的候选不涉及车辆，truckCode 为空。 */
  public record SkippedCandidate(
      String taskId, String pickupStationCode, String truckCode, FailureReason reason) {}
}
