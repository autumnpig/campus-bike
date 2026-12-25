package cn.campusbike.reporting.application;

import cn.campusbike.dispatch.application.DispatchQueryService;
import cn.campusbike.dispatch.application.DispatchQueryService.DecisionRationaleView;
import cn.campusbike.dispatch.domain.FailureReasonText;
import cn.campusbike.dispatch.persistence.DispatchTaskEntity;
import cn.campusbike.dispatch.persistence.DispatchTaskMapper;
import cn.campusbike.dispatch.persistence.DispatchTripEntity;
import cn.campusbike.dispatch.persistence.DispatchTripMapper;
import cn.campusbike.http.ApiException;
import cn.campusbike.http.ErrorCode;
import cn.campusbike.inventory.application.InventoryQueryService;
import cn.campusbike.inventory.application.InventoryQueryService.ConservationView;
import cn.campusbike.inventory.application.InventoryQueryService.InventorySnapshotView;
import cn.campusbike.inventory.application.InventoryQueryService.StationInventoryItemView;
import cn.campusbike.inventory.persistence.DispatchTruckEntity;
import cn.campusbike.inventory.persistence.DispatchTruckMapper;
import cn.campusbike.inventory.persistence.StationInventoryEntity;
import cn.campusbike.inventory.persistence.StationInventoryMapper;
import cn.campusbike.simulation.application.TransportVersionCalculator;
import cn.campusbike.simulation.persistence.SimulationRunEntity;
import cn.campusbike.simulation.persistence.SimulationRunMapper;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.jdbc.core.DataClassRowMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 首页一致快照只读聚合。
 *
 * <p>在单一只读事务内读取轮次时钟、库存、车队、任务池与在途摘要，保证所有字段来自同一提交点；归档轮次按 {@code active_slot IS NULL} 标记为非活动轮次。{@code
 * transportVersion} 由当前轮次活动趟次、车辆载货、预留与冻结/重试批次按固定顺序拼接后取 SHA-256 前 16
 * 位小写十六进制字符，状态相同则值稳定，任一相关状态变化则值变化。
 */
@Service
public class DashboardQueryService {
  private static final DateTimeFormatter OFFSET_TIME = DateTimeFormatter.ISO_OFFSET_DATE_TIME;
  private static final Set<String> TERMINAL_TASK_STATES =
      Set.of("COMPLETED", "CANCELLED", "EXPIRED", "FAILED");
  private static final String ACTIVE_TASK_ORDER = " ORDER BY priority ASC, deadline ASC, id ASC";
  private static final DataClassRowMapper<DispatchTruckEntity> TRUCK_ROW =
      new DataClassRowMapper<>(DispatchTruckEntity.class);
  private static final DataClassRowMapper<DispatchTaskEntity> TASK_ROW =
      new DataClassRowMapper<>(DispatchTaskEntity.class);

  private final SimulationRunMapper runs;
  private final InventoryQueryService inventory;
  private final DispatchTripMapper trips;
  private final StationInventoryMapper inventories;
  private final TransportVersionCalculator transportVersions;
  private final ObjectMapper json;
  private final JdbcTemplate jdbc;

  public DashboardQueryService(
      SimulationRunMapper runs,
      InventoryQueryService inventory,
      DispatchTripMapper trips,
      StationInventoryMapper inventories,
      TransportVersionCalculator transportVersions,
      ObjectMapper json,
      JdbcTemplate jdbc) {
    this.runs = runs;
    this.inventory = inventory;
    this.trips = trips;
    this.inventories = inventories;
    this.transportVersions = transportVersions;
    this.json = json;
    this.jdbc = jdbc;
  }

  /** 读取指定轮次（默认活动轮次）的首页一致快照。 */
  @Transactional(readOnly = true)
  public DashboardSnapshotView dashboard(Long roundId) {
    SimulationRunEntity run = resolveRun(roundId);
    InventorySnapshotView snapshot = inventory.inventory(run.id(), null);
    List<StationInventoryEntity> stockRows = inventories.findByRunId(run.id());
    List<DispatchTripEntity> activeTrips = trips.findActiveByRunId(run.id());
    List<DispatchTruckEntity> truckRows =
        jdbc.query(
            "SELECT "
                + DispatchTruckMapper.COLUMNS
                + " FROM dispatch_truck WHERE run_id = ? ORDER BY id ASC",
            TRUCK_ROW,
            run.id());
    truckRows = new ArrayList<>(truckRows);
    truckRows.sort(Comparator.comparingLong(DispatchTruckEntity::id));

    List<DispatchTaskEntity> activeTaskRows =
        jdbc.query(
            "SELECT "
                + DispatchTaskMapper.COLUMNS
                + " FROM dispatch_task WHERE run_id = ?"
                + " AND state IN ('WAITING', 'CLAIMED', 'EXECUTING')"
                + ACTIVE_TASK_ORDER,
            TASK_ROW,
            run.id());
    List<DispatchTaskEntity> tasks = new ArrayList<>(activeTaskRows);

    Map<Long, Long> activeTripByTruck = new HashMap<>();
    for (DispatchTripEntity trip : activeTrips) {
      if (trip.activeTruckId() != null) {
        activeTripByTruck.putIfAbsent(trip.activeTruckId(), trip.id());
      }
    }

    List<StationInventoryItemView> stations = snapshot.items();
    long totalGap = stations.stream().mapToLong(StationInventoryItemView::gap).sum();
    long shortageStations = stations.stream().filter(item -> item.gap() > 0).count();

    TransportVersionCalculator.TransportSnapshot transport =
        transportVersions.snapshotFromLoaded(
            run.id(), tasks.size(), activeTrips, truckRows, stockRows);
    TransportSummaryView transportSummary =
        new TransportSummaryView(
            transport.activeTrips(),
            transport.blockedTrips(),
            transport.inTransitBikes(),
            transport.blockedBikes(),
            transport.activeReservations());
    String transportVersion = transport.transportVersion();

    List<TruckItemView> truckViews =
        truckRows.stream()
            .map(
                truck ->
                    new TruckItemView(
                        Long.toString(truck.id()),
                        Long.toString(truck.runId()),
                        truck.code(),
                        truck.area(),
                        truck.capacity(),
                        truck.enabled(),
                        truck.state(),
                        truck.nodeCode(),
                        truck.cargo(),
                        formatTime(truck.availableAt()),
                        activeTripByTruck.get(truck.id()) == null
                            ? null
                            : Long.toString(activeTripByTruck.get(truck.id())),
                        truck.version()))
            .toList();
    List<TaskItemView> taskViews = tasks.stream().map(task -> taskView(task, json)).toList();

    return new DashboardSnapshotView(
        Long.toString(run.id()),
        run.activeSlot() != null,
        run.sceneVersion(),
        run.clock(),
        run.mode(),
        run.modeEpoch(),
        formatTime(run.simAt()),
        run.speed(),
        run.configVersion(),
        transportVersion,
        snapshot.atStation(),
        snapshot.riding(),
        snapshot.inTransit(),
        snapshot.total(),
        snapshot.expectedTotal(),
        snapshot.conserved(),
        snapshot.conservation(),
        totalGap,
        shortageStations,
        transportSummary,
        stations,
        truckViews,
        taskViews);
  }

  private SimulationRunEntity resolveRun(Long roundId) {
    if (roundId == null) {
      SimulationRunEntity active = runs.findActive();
      if (active == null) {
        throw new ApiException(ErrorCode.NOT_FOUND, "当前没有活动的仿真轮次");
      }
      return active;
    }
    SimulationRunEntity run = runs.findById(roundId);
    if (run == null) {
      throw new ApiException(ErrorCode.NOT_FOUND, "仿真轮次不存在");
    }
    return run;
  }

  private static TaskItemView taskView(DispatchTaskEntity task, ObjectMapper json) {
    boolean terminal = TERMINAL_TASK_STATES.contains(task.state());
    int claimable =
        terminal ? 0 : Math.max(0, task.quantity() - task.claimedPending() - task.delivered());
    var derived = DispatchQueryService.derive(task, json, List.of());
    return new TaskItemView(
        Long.toString(task.id()),
        Long.toString(task.runId()),
        task.source(),
        task.taskType(),
        task.eventId() == null ? null : Long.toString(task.eventId()),
        task.eventInstanceId(),
        task.demandRound(),
        task.reason(),
        Long.toString(task.stationId()),
        task.pickupId() == null ? null : Long.toString(task.pickupId()),
        task.priority(),
        task.urgency(),
        formatTime(task.deadline()),
        formatTime(task.simAt()),
        formatTime(task.createdAt()),
        task.state(),
        task.quantity(),
        task.claimedPending(),
        task.delivered(),
        claimable,
        task.truckId() == null ? null : Long.toString(task.truckId()),
        task.cancelRequested(),
        task.resultCode(),
        FailureReasonText.of(task.resultCode()),
        formatTime(task.deadline()),
        derived.estimatedCompletionAt(),
        derived.overtimeMinutes(),
        derived.rationale(),
        derived.onTimeReservedIn(),
        derived.lateReservedIn(),
        derived.remainingGap(),
        derived.postDeadlineOverflowRisk(),
        derived.projectedOverflow());
  }

  private static String formatTime(LocalDateTime value) {
    return value == null ? null : OFFSET_TIME.format(value.atOffset(ZoneOffset.UTC));
  }

  public record TransportSummaryView(
      long activeTrips,
      long blockedTrips,
      long inTransitBikes,
      long blockedBikes,
      long activeReservations) {}

  public record DashboardSnapshotView(
      String roundId,
      boolean activeRound,
      String scenarioVersion,
      String clock,
      String mode,
      long modeEpoch,
      String simAt,
      BigDecimal speed,
      long configVersion,
      String transportVersion,
      long atStation,
      long riding,
      long inTransit,
      long total,
      long expectedTotal,
      boolean conserved,
      ConservationView conservation,
      long totalGap,
      long shortageStations,
      TransportSummaryView transportSummary,
      List<StationInventoryItemView> stations,
      List<TruckItemView> trucks,
      List<TaskItemView> activeTasks) {}

  public record TruckItemView(
      String id,
      String roundId,
      String code,
      String area,
      int capacity,
      boolean enabled,
      String state,
      String nodeCode,
      int cargo,
      String availableAt,
      @JsonInclude(JsonInclude.Include.NON_NULL) String activeTripId,
      long version) {}

  public record TaskItemView(
      String id,
      String roundId,
      String source,
      String taskType,
      @JsonInclude(JsonInclude.Include.NON_NULL) String eventId,
      String eventInstanceId,
      int demandRound,
      String reason,
      String stationId,
      String pickupId,
      int priority,
      String urgency,
      String deadline,
      String simAt,
      String createdAt,
      String state,
      int quantity,
      int claimedPending,
      int delivered,
      int claimable,
      String truckId,
      boolean cancelRequested,
      int resultCode,
      String failureReasonText,
      String deadlineAt,
      String estimatedCompletionAt,
      long overtimeMinutes,
      DecisionRationaleView decisionRationale,
      int onTimeReservedIn,
      int lateReservedIn,
      int remainingGap,
      boolean postDeadlineOverflowRisk,
      int projectedOverflow) {}
}
