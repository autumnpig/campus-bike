package cn.campusbike.simulation.application;

import cn.campusbike.dispatch.persistence.DispatchTripEntity;
import cn.campusbike.dispatch.persistence.DispatchTripMapper;
import cn.campusbike.inventory.persistence.DispatchTruckEntity;
import cn.campusbike.inventory.persistence.DispatchTruckMapper;
import cn.campusbike.inventory.persistence.DispatchTruckQuery;
import cn.campusbike.inventory.persistence.StationInventoryEntity;
import cn.campusbike.inventory.persistence.StationInventoryMapper;
import cn.campusbike.reporting.persistence.ReportingQueryMapper;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * 计算指定仿真轮次的在途摘要与确定性 {@code transportVersion} 签名。
 *
 * <p>首页聚合接口（{@code GET /api/v1/dashboard}）与场景重建服务（{@code POST /api/v1/simulation/rounds}）
 * 共用同一规范字符串与 SHA-256 截断算法，确保在途状态、活动任务、预留、故障车或失败批次的任何变化都能被重建校验准确捕获。
 */
@Component
public class TransportVersionCalculator {

  private final ReportingQueryMapper reporting;
  private final DispatchTripMapper trips;
  private final DispatchTruckMapper trucks;
  private final StationInventoryMapper stocks;
  private final JdbcTemplate jdbc;

  public TransportVersionCalculator(
      ReportingQueryMapper reporting,
      DispatchTripMapper trips,
      DispatchTruckMapper trucks,
      StationInventoryMapper stocks,
      JdbcTemplate jdbc) {
    this.reporting = reporting;
    this.trips = trips;
    this.trucks = trucks;
    this.stocks = stocks;
    this.jdbc = jdbc;
  }

  /** 计算确定性 16 位小写十六进制 {@code transportVersion}。 */
  public String computeTransportVersion(long runId) {
    return snapshot(runId).transportVersion();
  }

  /** 读取当前轮次的在途摘要与 {@code transportVersion}。 */
  public TransportSnapshot snapshot(long runId) {
    long activeTaskCount = reporting.countActiveTasksByRunId(runId);
    List<DispatchTripEntity> activeTrips = trips.findActiveByRunId(runId);
    List<DispatchTruckEntity> allTrucks =
        trucks
            .findPage(new DispatchTruckQuery(runId, null, null, null, 0, Integer.MAX_VALUE))
            .stream()
            .sorted(Comparator.comparingLong(DispatchTruckEntity::id))
            .toList();
    List<StationInventoryEntity> allStocks =
        stocks.findByRunId(runId).stream()
            .sorted(Comparator.comparingLong(StationInventoryEntity::stationId))
            .toList();
    return snapshotFromLoaded(runId, activeTaskCount, activeTrips, allTrucks, allStocks);
  }

  /** 基于调用方已在同一只读事务中读取的快照组装在途摘要与 {@code transportVersion}，避免重复查库。 */
  public TransportSnapshot snapshotFromLoaded(
      long runId,
      long activeTaskCount,
      List<DispatchTripEntity> activeTrips,
      List<DispatchTruckEntity> allTrucks,
      List<StationInventoryEntity> allStocks) {
    List<BatchSig> abnormalBatches =
        jdbc.query(
            """
            SELECT b.id, b.state, b.retry_count, b.version
            FROM execution_batch b
            JOIN dispatch_trip t ON t.id = b.trip_id
            JOIN dispatch_plan p ON p.id = t.plan_id
            WHERE p.run_id = ? AND b.state IN ('PROCESSING', 'RETRY_WAIT', 'FAILED')
            ORDER BY b.id ASC
            """,
            (rs, rowNum) ->
                new BatchSig(
                    rs.getLong("id"),
                    rs.getString("state"),
                    rs.getInt("retry_count"),
                    rs.getLong("version")),
            runId);

    String tripsPart =
        activeTrips.stream()
            .sorted(Comparator.comparingLong(DispatchTripEntity::id))
            .map(t -> t.id() + ":" + t.state() + ":" + t.version())
            .collect(Collectors.joining(","));
    String trucksPart =
        allTrucks.stream()
            .sorted(Comparator.comparingLong(DispatchTruckEntity::id))
            .map(
                t ->
                    t.id()
                        + ":"
                        + t.state()
                        + ":"
                        + t.cargo()
                        + ":"
                        + (t.enabled() ? 1 : 0)
                        + ":"
                        + t.version())
            .collect(Collectors.joining(","));
    String resPart =
        allStocks.stream()
            .filter(s -> s.reservedOut() > 0 || s.reservedIn() > 0)
            .sorted(Comparator.comparingLong(StationInventoryEntity::stationId))
            .map(s -> s.stationId() + ":" + s.reservedOut() + ":" + s.reservedIn())
            .collect(Collectors.joining(","));
    String batchesPart =
        abnormalBatches.stream()
            .sorted(Comparator.comparingLong(BatchSig::id))
            .map(b -> b.id() + ":" + b.state() + ":" + b.retryCount() + ":" + b.version())
            .collect(Collectors.joining(","));

    String canonical =
        "run="
            + runId
            + "|tasks="
            + activeTaskCount
            + "|trips="
            + tripsPart
            + "|trucks="
            + trucksPart
            + "|res="
            + resPart
            + "|batches="
            + batchesPart;

    String version = sha256Hex16(canonical);

    int activeTripCount = activeTrips.size();
    int blockedTripCount = 0;
    for (DispatchTripEntity trip : activeTrips) {
      if ("BLOCKED".equals(trip.state())) {
        blockedTripCount++;
      }
    }
    int inTransitBikes = 0;
    int blockedBikes = 0;
    for (DispatchTruckEntity truck : allTrucks) {
      inTransitBikes += truck.cargo();
      if ("BLOCKED".equals(truck.state())) {
        blockedBikes += truck.cargo();
      }
    }
    int activeReservations = 0;
    for (StationInventoryEntity stock : allStocks) {
      activeReservations += stock.reservedOut() + stock.reservedIn();
    }

    return new TransportSnapshot(
        version,
        activeTripCount,
        blockedTripCount,
        inTransitBikes,
        blockedBikes,
        activeReservations);
  }

  private static String sha256Hex16(String canonical) {
    try {
      MessageDigest digest = MessageDigest.getInstance("SHA-256");
      byte[] hash = digest.digest(canonical.getBytes(StandardCharsets.UTF_8));
      return HexFormat.of().formatHex(hash, 0, 8);
    } catch (NoSuchAlgorithmException failure) {
      throw new IllegalStateException("JVM 缺少 SHA-256 算法", failure);
    }
  }

  private record BatchSig(long id, String state, int retryCount, long version) {}

  public record TransportSnapshot(
      String transportVersion,
      int activeTrips,
      int blockedTrips,
      int inTransitBikes,
      int blockedBikes,
      int activeReservations) {}
}
