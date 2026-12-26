package cn.campusbike.dto;

import java.util.List;

/** 请求体 DTO 定义。 */
public final class ApiRequests {

  private ApiRequests() {}

  public record LoginRequest(String username, String password) {}

  public record SimulationControlRequest(
      String action, Integer speed, String mode, String targetTime) {}

  public record ReportTaskRequest(Long stationId, Integer quantity, String urgency, String note) {}

  public record ExecuteDispatchRequest(List<Long> taskIds) {}

  public record StationUpdateRequest(
      String name,
      Integer capacity,
      Integer baseTarget,
      Integer urgentPct,
      Integer triggerPct,
      Integer clearPct) {}

  public record EventUpsertRequest(
      String name,
      String kind,
      String localTime,
      Integer leadMinutes,
      List<Integer> weekdays,
      Boolean enabled,
      List<ApiResponses.EventTargetItem> targets) {}

  public record TruckUpdateRequest(String area, Integer capacity, Boolean enabled) {}
}
