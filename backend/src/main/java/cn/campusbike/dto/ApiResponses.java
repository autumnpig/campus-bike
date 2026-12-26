package cn.campusbike.dto;

import java.util.List;

/** 响应体 DTO 定义（严格对齐前后端冻结契约）。 */
public final class ApiResponses {

  private ApiResponses() {}

  public record AdminUser(Long id, String username, String role) {}

  public record MapView(
      String scenarioVersion,
      int widthM,
      int heightM,
      List<MapArea> areas,
      List<MapNode> nodes,
      List<MapEdge> edges,
      List<MapStationRef> stations,
      List<MapNode> buildings) {}

  public record MapArea(String code, String name, int xMin, int xMax, int yMin, int yMax) {}

  public record MapNode(String id, String type, String name, String area, int x, int y) {}

  public record MapEdge(String from, String to, int lengthM, String roadType) {}

  public record MapStationRef(
      Long id, String code, String name, String area, String nodeId, String buildingId) {}

  public record DashboardView(
      SimulationView simulation,
      ConservationView conservation,
      SummaryView summary,
      List<StationItem> stations,
      List<TruckItem> trucks,
      List<TaskItem> tasks,
      List<TripRoute> activeTripRoutes) {}

  public record SimulationView(
      String clock, String mode, String simAt, String startAt, int speed, long cursorNo) {}

  public record SimulationControlResponse(
      String clock,
      String mode,
      String simAt,
      String startAt,
      int speed,
      long cursorNo,
      ConservationView conservation) {}

  public record ConservationView(
      int atStation, int inTransit, int total, int expectedTotal, boolean conserved) {}

  public record SummaryView(
      int totalGap, int shortageStations, int activeTrips, int waitingTasks) {}

  public record StationItem(
      Long id,
      String code,
      String name,
      String area,
      String nodeCode,
      int capacity,
      int baseTarget,
      int urgentPct,
      int triggerPct,
      int clearPct,
      int onHand,
      int reservedOut,
      int reservedIn,
      int target,
      int gap,
      boolean alertOpen,
      String simAt) {}

  public record TruckItem(
      Long id,
      String code,
      String area,
      int capacity,
      boolean enabled,
      String state,
      String nodeCode,
      int cargo,
      String availableAt,
      Long activeTripId) {}

  public record TaskItem(
      Long id,
      String source,
      String taskType,
      Long stationId,
      String stationCode,
      String stationName,
      int priority,
      String urgency,
      int quantity,
      int delivered,
      String state,
      String deadline,
      String note,
      String simAt,
      String createdAt) {}

  public record TripRoute(
      Long tripId,
      Long truckId,
      String truckCode,
      Long pickupStationId,
      String pickupStationCode,
      String pickupStationName,
      List<String> nodeIds,
      List<Integer> edgeLengthsM,
      Integer pickupNodeIndex,
      int distanceM,
      int traveledM,
      List<TripStopItem> stops) {}

  public record TripStopItem(
      int stopNo,
      Long stationId,
      String stationCode,
      String stationName,
      String nodeId,
      int quantity) {}

  public record PlanItem(
      Long id,
      String source,
      String state,
      int totalBikes,
      int deliveredBikes,
      long totalDistanceM,
      String simAt,
      String finishAt,
      String createdAt,
      List<TripItem> trips) {}

  public record TripItem(
      Long id,
      int tripNo,
      Long truckId,
      String truckCode,
      Long pickupStationId,
      String pickupStationCode,
      String pickupStationName,
      Long dropoffStationId,
      String dropoffStationCode,
      String dropoffStationName,
      int quantity,
      int distanceM,
      int traveledM,
      String state,
      String departAt,
      String eta,
      String finishAt,
      List<String> nodeIds,
      List<String> routeStationNames,
      List<Integer> edgeLengthsM,
      Integer pickupNodeIndex,
      List<TripStopItem> stops) {}

  public record StationRidesView(
      Long stationId, String stationCode, String stationName, List<RideBucketItem> items) {}

  public record RideBucketItem(String simAt, int out, int in) {}

  public record EventItem(
      Long id,
      String code,
      String name,
      String kind,
      String localTime,
      int leadMinutes,
      List<Integer> weekdays,
      boolean enabled,
      List<EventTargetItem> targets) {}

  public record EventTargetItem(
      String stationCode,
      String stationName,
      String targetMode,
      int targetValue,
      String direction,
      String rationale) {}
}
