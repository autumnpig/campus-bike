package cn.campusbike.planner.schedule;

import java.time.Instant;

/** 已完成业务归并的任务，可认领余额由调用方扣除已承诺数量后提供。 */
public record DispatchTask(
    String taskId,
    String destinationStationCode,
    Kind kind,
    int remainingGap,
    Instant createdAt,
    Instant deadline,
    String authorizationKey) {
  public enum Kind {
    PRE_DISPATCH,
    HIGH,
    LOW
  }

  public DispatchTask {
    PlanningRequest.requireText(taskId, "taskId");
    PlanningRequest.requireText(destinationStationCode, "destinationStationCode");
    PlanningRequest.requireText(authorizationKey, "authorizationKey");
    if (kind == null
        || createdAt == null
        || remainingGap < 0
        || (kind == Kind.PRE_DISPATCH && deadline == null)) {
      throw new IllegalArgumentException("Invalid dispatch task: " + taskId);
    }
  }
}
