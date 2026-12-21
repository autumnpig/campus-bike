package cn.campusbike.inventory.application;

import cn.campusbike.campus.persistence.StationEntity;
import cn.campusbike.campus.persistence.StationMapper;
import cn.campusbike.campus.persistence.StationPolicyEntity;
import cn.campusbike.campus.persistence.StationPolicyMapper;
import cn.campusbike.http.ApiException;
import cn.campusbike.http.ErrorCode;
import cn.campusbike.inventory.persistence.DispatchTruckMapper;
import cn.campusbike.inventory.persistence.StationInventoryEntity;
import cn.campusbike.inventory.persistence.StationInventoryMapper;
import cn.campusbike.reporting.persistence.ReportingQueryMapper;
import cn.campusbike.reporting.persistence.StationRideAggregate;
import cn.campusbike.simulation.persistence.SimulationRunEntity;
import cn.campusbike.simulation.persistence.SimulationRunMapper;
import com.fasterxml.jackson.annotation.JsonInclude;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 库存一致快照与单站骑行曲线只读查询。
 *
 * <p>快照在单一只读事务内读取活动轮次的站点库存、车辆载货与策略，保证全校汇总和站点明细同源；骑行曲线只统计 {@code kind = 'RIDE'} 的流水，时间窗左闭右开。
 */
@Service
public class InventoryQueryService {
  private static final DateTimeFormatter OFFSET_TIME = DateTimeFormatter.ISO_OFFSET_DATE_TIME;

  private final SimulationRunMapper runs;
  private final StationMapper stations;
  private final StationPolicyMapper policies;
  private final StationInventoryMapper inventories;
  private final DispatchTruckMapper trucks;
  private final ReportingQueryMapper reporting;

  public InventoryQueryService(
      SimulationRunMapper runs,
      StationMapper stations,
      StationPolicyMapper policies,
      StationInventoryMapper inventories,
      DispatchTruckMapper trucks,
      ReportingQueryMapper reporting) {
    this.runs = runs;
    this.stations = stations;
    this.policies = policies;
    this.inventories = inventories;
    this.trucks = trucks;
    this.reporting = reporting;
  }

  /** 读取指定轮次（默认活动轮次）的全校库存汇总与站点明细；单站筛选不改变全校汇总。 */
  @Transactional(readOnly = true)
  public InventorySnapshotView inventory(Long roundId, Long stationId) {
    SimulationRunEntity run = resolveRun(roundId);
    List<StationInventoryEntity> rows = inventories.findByRunId(run.id());
    long atStation = rows.stream().mapToLong(StationInventoryEntity::onHand).sum();
    long inTransit = trucks.sumCargoByRunId(run.id());

    Map<Long, StationPolicyEntity> policyByStation = new HashMap<>();
    for (StationPolicyEntity policy : policies.findAll()) {
      policyByStation.put(policy.stationId(), policy);
    }

    List<StationInventoryItemView> items =
        rows.stream()
            .filter(row -> stationId == null || row.stationId() == stationId)
            .map(row -> item(row, policyByStation.get(row.stationId())))
            .toList();
    return new InventorySnapshotView(
        Long.toString(run.id()),
        formatSimTime(run.simAt()),
        atStation,
        inTransit,
        atStation + inTransit,
        items);
  }

  /** 按左闭右开仿真时间窗读取单站自然骑行曲线，仅统计 RIDE 流水。 */
  @Transactional(readOnly = true)
  public StationRidesView rides(
      long stationId, LocalDateTime simFrom, LocalDateTime simTo, Long roundId) {
    StationEntity station = stations.findById(stationId);
    if (station == null) {
      throw new ApiException(ErrorCode.NOT_FOUND, "站点不存在");
    }
    SimulationRunEntity run = resolveRun(roundId);
    List<StationRidePointView> items =
        reporting.findStationRides(run.id(), stationId, simFrom, simTo).stream()
            .map(InventoryQueryService::ridePoint)
            .toList();
    return new StationRidesView(Long.toString(run.id()), Long.toString(stationId), items);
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

  private StationInventoryItemView item(StationInventoryEntity row, StationPolicyEntity policy) {
    StationEntity station = stations.findById(row.stationId());
    if (station == null) {
      throw new IllegalStateException("库存记录引用了不存在的站点: " + row.stationId());
    }
    int target = policy != null ? policy.baseTarget() : 0;
    long gap = Math.max(0L, (long) target - (row.onHand() - row.reservedOut() + row.reservedIn()));
    long surplus = Math.max(0L, (long) row.onHand() - row.reservedOut() - target);
    return new StationInventoryItemView(
        Long.toString(row.stationId()),
        station.code(),
        station.name(),
        station.area(),
        station.capacity(),
        row.onHand(),
        row.reservedOut(),
        row.reservedIn(),
        target,
        "BASE",
        null,
        gap,
        surplus,
        row.alertOpen(),
        row.alertCycle(),
        row.cooldownUntil() == null ? null : formatSimTime(row.cooldownUntil()),
        formatSimTime(row.simAt()));
  }

  private static StationRidePointView ridePoint(StationRideAggregate aggregate) {
    return new StationRidePointView(
        formatSimTime(aggregate.simAt()), aggregate.outCount(), aggregate.inCount());
  }

  private static String formatSimTime(LocalDateTime value) {
    return OFFSET_TIME.format(value.atOffset(ZoneOffset.UTC));
  }

  public record InventorySnapshotView(
      String roundId,
      String simAt,
      long atStation,
      long inTransit,
      long total,
      List<StationInventoryItemView> items) {}

  public record StationInventoryItemView(
      String stationId,
      String code,
      String name,
      String area,
      int capacity,
      int onHand,
      int reservedOut,
      int reservedIn,
      int target,
      String targetSource,
      @JsonInclude(JsonInclude.Include.NON_NULL) String activeEventId,
      long gap,
      long availableSurplus,
      boolean alertOpen,
      long alertCycle,
      @JsonInclude(JsonInclude.Include.NON_NULL) String cooldownUntil,
      String simAt) {}

  public record StationRidesView(
      String roundId, String stationId, List<StationRidePointView> items) {}

  public record StationRidePointView(String simAt, long out, long in) {}
}
