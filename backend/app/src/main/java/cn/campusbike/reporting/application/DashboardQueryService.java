package cn.campusbike.reporting.application;

import cn.campusbike.dispatch.persistence.DispatchTaskEntity;
import cn.campusbike.dispatch.persistence.DispatchTaskMapper;
import cn.campusbike.dispatch.persistence.DispatchTripEntity;
import cn.campusbike.dispatch.persistence.DispatchTripMapper;
import cn.campusbike.http.ApiException;
import cn.campusbike.http.ErrorCode;
import cn.campusbike.inventory.application.InventoryQueryService;
import cn.campusbike.inventory.application.InventoryQueryService.InventorySnapshotView;
import cn.campusbike.inventory.application.InventoryQueryService.StationInventoryItemView;
import cn.campusbike.inventory.persistence.DispatchTruckEntity;
import cn.campusbike.inventory.persistence.DispatchTruckMapper;
import cn.campusbike.inventory.persistence.StationInventoryEntity;
import cn.campusbike.inventory.persistence.StationInventoryMapper;
import cn.campusbike.simulation.persistence.SimulationRunEntity;
import cn.campusbike.simulation.persistence.SimulationRunMapper;
import com.fasterxml.jackson.annotation.JsonInclude;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.StringJoiner;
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
  private static final DataClassRowMapper<BatchSignature> BATCH_ROW =
      new DataClassRowMapper<>(BatchSignature.class);

  private final SimulationRunMapper runs;
  private final InventoryQueryService inventory;
  private final DispatchTripMapper trips;
  private final StationInventoryMapper inventories;
  private final JdbcTemplate jdbc;

  public DashboardQueryService(
      SimulationRunMapper runs,
      InventoryQueryService inventory,
      DispatchTripMapper trips,
      StationInventoryMapper inventories,
      JdbcTemplate jdbc) {
    this.runs = runs;
    this.inventory = inventory;
    this.trips = trips;
    this.inventories = inventories;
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

    List<BatchSignature> batchRows =
        jdbc.query(
            "SELECT "
                + " b.id AS id, b.state AS state, b.retry_count AS retryCount,"
                + " b.version AS version"
                + " FROM execution_batch b"
                + " JOIN dispatch_trip t ON t.id = b.trip_id"
                + " JOIN dispatch_plan p ON p.id = t.plan_id"
                + " WHERE p.run_id = ?"
                + " AND b.state IN ('PROCESSING', 'RETRY_WAIT', 'FAILED')"
                + " ORDER BY b.id ASC",
            BATCH_ROW,
            run.id());
    batchRows = new ArrayList<>(batchRows);
    batchRows.sort(Comparator.comparingLong(BatchSignature::id));

    Map<Long, Long> activeTripByTruck = new HashMap<>();
    for (DispatchTripEntity trip : activeTrips) {
      if (trip.activeTruckId() != null) {
        activeTripByTruck.putIfAbsent(trip.activeTruckId(), trip.id());
      }
    }

    List<StationInventoryItemView> stations = snapshot.items();
    long totalGap = stations.stream().mapToLong(StationInventoryItemView::gap).sum();
    long shortageStations = stations.stream().filter(item -> item.gap() > 0).count();

    long blockedTrips = activeTrips.stream().filter(trip -> "BLOCKED".equals(trip.state())).count();
    long inTransitBikes = truckRows.stream().mapToLong(DispatchTruckEntity::cargo).sum();
    long blockedBikes =
        truckRows.stream()
            .filter(truck -> "BLOCKED".equals(truck.state()))
            .mapToLong(DispatchTruckEntity::cargo)
            .sum();
    long activeReservations =
        stockRows.stream().mapToLong(row -> (long) row.reservedOut() + row.reservedIn()).sum();
    TransportSummaryView transportSummary =
        new TransportSummaryView(
            activeTrips.size(), blockedTrips, inTransitBikes, blockedBikes, activeReservations);

    String transportVersion =
        transportVersion(run.id(), tasks.size(), activeTrips, truckRows, stockRows, batchRows);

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
    List<TaskItemView> taskViews = tasks.stream().map(DashboardQueryService::taskView).toList();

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
        snapshot.inTransit(),
        snapshot.total(),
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

  private static TaskItemView taskView(DispatchTaskEntity task) {
    boolean terminal = TERMINAL_TASK_STATES.contains(task.state());
    int claimable =
        terminal ? 0 : Math.max(0, task.quantity() - task.claimedPending() - task.delivered());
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
        task.resultCode());
  }

  private static String transportVersion(
      long runId,
      int activeTaskCount,
      List<DispatchTripEntity> activeTrips,
      List<DispatchTruckEntity> truckRows,
      List<StationInventoryEntity> stockRows,
      List<BatchSignature> batchRows) {
    String tripPart =
        activeTrips.stream()
            .sorted(Comparator.comparingLong(DispatchTripEntity::id))
            .map(trip -> trip.id() + ":" + trip.state() + ":" + trip.version())
            .reduce((left, right) -> left + "," + right)
            .orElse("");
    String truckPart =
        truckRows.stream()
            .sorted(Comparator.comparingLong(DispatchTruckEntity::id))
            .map(
                truck ->
                    truck.id()
                        + ":"
                        + truck.state()
                        + ":"
                        + truck.cargo()
                        + ":"
                        + truck.enabled()
                        + ":"
                        + truck.version())
            .reduce((left, right) -> left + "," + right)
            .orElse("");
    String reservationPart =
        stockRows.stream()
            .filter(row -> row.reservedOut() > 0 || row.reservedIn() > 0)
            .sorted(Comparator.comparingLong(StationInventoryEntity::stationId))
            .map(row -> row.stationId() + ":" + row.reservedOut() + ":" + row.reservedIn())
            .reduce((left, right) -> left + "," + right)
            .orElse("");
    String batchPart =
        batchRows.stream()
            .sorted(Comparator.comparingLong(BatchSignature::id))
            .map(
                batch ->
                    batch.id()
                        + ":"
                        + batch.state()
                        + ":"
                        + batch.retryCount()
                        + ":"
                        + batch.version())
            .reduce((left, right) -> left + "," + right)
            .orElse("");
    StringJoiner canonical = new StringJoiner("|");
    canonical.add("run=" + runId);
    canonical.add("tasks=" + activeTaskCount);
    canonical.add("trips=" + tripPart);
    canonical.add("trucks=" + truckPart);
    canonical.add("res=" + reservationPart);
    canonical.add("batches=" + batchPart);
    return sha256Prefix(canonical.toString());
  }

  private static String sha256Prefix(String value) {
    try {
      MessageDigest digest = MessageDigest.getInstance("SHA-256");
      byte[] hash = digest.digest(value.getBytes(StandardCharsets.UTF_8));
      return HexFormat.of().formatHex(hash).substring(0, 16);
    } catch (NoSuchAlgorithmException failure) {
      throw new IllegalStateException("JVM 缺少 SHA-256 实现", failure);
    }
  }

  private static String formatTime(LocalDateTime value) {
    return value == null ? null : OFFSET_TIME.format(value.atOffset(ZoneOffset.UTC));
  }

  /** 仅用于 transportVersion 的批次签名行。 */
  record BatchSignature(long id, String state, int retryCount, long version) {}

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
      long inTransit,
      long total,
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
      int resultCode) {}
}
