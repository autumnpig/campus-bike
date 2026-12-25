package cn.campusbike.simulation.application;

import static java.time.ZoneOffset.UTC;

import cn.campusbike.campus.persistence.StationEntity;
import cn.campusbike.campus.persistence.StationMapper;
import cn.campusbike.campus.persistence.StationQuery;
import cn.campusbike.campus.persistence.StationSortColumn;
import cn.campusbike.http.ApiException;
import cn.campusbike.http.ErrorCode;
import cn.campusbike.simulation.persistence.SimulationRunEntity;
import cn.campusbike.simulation.persistence.SimulationRunMapper;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 逐笔学生流动与调度装卸流水只读查询。
 *
 * <p>学生骑行来自 {@code inventory_movement.kind = 'RIDE'}；调度搬运来自 {@code LOAD/UNLOAD} 批次流水。
 * 当前模型不建模步行时间，故步行汇总人数恒为 0。
 */
@Service
public class SimulationMovementService {
  public static final int DEFAULT_LIMIT = 100;
  public static final int MAX_LIMIT = 500;
  private static final DateTimeFormatter OFFSET_TIME = DateTimeFormatter.ISO_OFFSET_DATE_TIME;
  private static final int FLOW_WINDOW_MINUTES = 30;

  private final SimulationRunMapper runs;
  private final StationMapper stations;
  private final JdbcTemplate jdbc;

  public SimulationMovementService(
      SimulationRunMapper runs, StationMapper stations, JdbcTemplate jdbc) {
    this.runs = runs;
    this.stations = stations;
    this.jdbc = jdbc;
  }

  @Transactional(readOnly = true)
  public MovementsView movements(LocalDateTime since, Integer limit) {
    SimulationRunEntity run = runs.findActive();
    if (run == null) {
      throw new ApiException(ErrorCode.NOT_FOUND, "当前没有活动的仿真轮次");
    }
    int effectiveLimit = limit == null ? DEFAULT_LIMIT : limit;
    if (effectiveLimit <= 0 || effectiveLimit > MAX_LIMIT) {
      throw new ApiException(ErrorCode.INVALID_ARGUMENT, "limit 必须为 1 到 " + MAX_LIMIT + " 的整数");
    }
    Map<Long, StationEntity> byId = new HashMap<>();
    for (StationEntity station :
        stations.findPage(
            new StationQuery(null, null, StationSortColumn.ID, true, 0, Integer.MAX_VALUE))) {
      byId.put(station.id(), station);
    }
    List<StudentMovementView> studentMovements =
        studentMovements(run.id(), since, effectiveLimit, byId);
    List<DispatchMovementView> dispatchMovements =
        dispatchMovements(run.id(), since, effectiveLimit, byId);
    LocalDateTime flowFrom = run.simAt().minusMinutes(FLOW_WINDOW_MINUTES);
    List<StudentFlowView> studentFlows = studentFlows(run.id(), flowFrom, run.simAt(), byId);
    return new MovementsView(
        Long.toString(run.id()),
        formatTime(run.simAt()),
        formatTime(since),
        effectiveLimit,
        studentMovements,
        dispatchMovements,
        studentFlows,
        "学生骑行在同一仿真分钟完成站间转移（riding 恒为 0）；步行需求未建模，studentFlows.walkCount 恒为 0。"
            + " studentFlows 统计最近 "
            + FLOW_WINDOW_MINUTES
            + " 仿真分钟内的骑行 OD 汇总。");
  }

  private List<StudentMovementView> studentMovements(
      long runId, LocalDateTime since, int limit, Map<Long, StationEntity> byId) {
    String sql =
        """
        SELECT id, from_station_id, to_station_id, quantity, sim_at
        FROM inventory_movement
        WHERE run_id = ? AND kind = 'RIDE' AND from_station_id IS NOT NULL AND to_station_id IS NOT NULL
        """
            + (since == null ? "" : " AND sim_at > ?")
            + " ORDER BY sim_at ASC, id ASC LIMIT ?";
    Object[] args =
        since == null ? new Object[] {runId, limit} : new Object[] {runId, since, limit};
    List<StudentMovementView> items = new ArrayList<>();
    jdbc.query(
        sql,
        rs -> {
          long movementId = rs.getLong("id");
          long fromId = rs.getLong("from_station_id");
          long toId = rs.getLong("to_station_id");
          int quantity = rs.getInt("quantity");
          LocalDateTime simAt = rs.getObject("sim_at", LocalDateTime.class);
          String fromName = stationName(byId, fromId);
          String toName = stationName(byId, toId);
          items.add(
              new StudentMovementView(
                  movementId + "-from",
                  movementId,
                  "BORROW",
                  Long.toString(fromId),
                  fromName,
                  Long.toString(fromId),
                  Long.toString(toId),
                  -quantity,
                  "学生借车 -" + quantity,
                  formatTime(simAt)));
          items.add(
              new StudentMovementView(
                  movementId + "-to",
                  movementId,
                  "RETURN",
                  Long.toString(toId),
                  toName,
                  Long.toString(fromId),
                  Long.toString(toId),
                  quantity,
                  "学生还车 +" + quantity,
                  formatTime(simAt)));
        },
        args);
    if (items.size() > limit) {
      return List.copyOf(items.subList(0, limit));
    }
    return List.copyOf(items);
  }

  private List<DispatchMovementView> dispatchMovements(
      long runId, LocalDateTime since, int limit, Map<Long, StationEntity> byId) {
    String sql =
        """
        SELECT m.id, m.batch_id, m.kind, m.quantity, m.sim_at,
               b.trip_id, t.truck_id, tk.code AS truck_code,
               COALESCE(m.from_station_id, m.to_station_id) AS station_id
        FROM inventory_movement m
        LEFT JOIN execution_batch b ON b.id = m.batch_id
        LEFT JOIN dispatch_trip t ON t.id = b.trip_id
        LEFT JOIN dispatch_truck tk ON tk.id = t.truck_id
        WHERE m.run_id = ? AND m.kind IN ('LOAD', 'UNLOAD')
        """
            + (since == null ? "" : " AND m.sim_at > ?")
            + " ORDER BY m.sim_at ASC, m.id ASC LIMIT ?";
    Object[] args =
        since == null ? new Object[] {runId, limit} : new Object[] {runId, since, limit};
    return jdbc.query(
        sql,
        (rs, rowNum) -> {
          long movementId = rs.getLong("id");
          String kind = rs.getString("kind");
          int quantity = rs.getInt("quantity");
          long stationId = rs.getLong("station_id");
          LocalDateTime simAt = rs.getObject("sim_at", LocalDateTime.class);
          Long batchId = nullableLong(rs, "batch_id");
          Long tripId = nullableLong(rs, "trip_id");
          Long truckId = nullableLong(rs, "truck_id");
          String truckCode = rs.getString("truck_code");
          boolean load = "LOAD".equals(kind);
          int delta = load ? -quantity : quantity;
          String label = load ? "调度装车 -" + quantity : "调度卸车 +" + quantity;
          return new DispatchMovementView(
              Long.toString(movementId),
              movementId,
              batchId == null ? null : Long.toString(batchId),
              tripId == null ? null : Long.toString(tripId),
              truckId == null ? null : Long.toString(truckId),
              truckCode,
              Long.toString(stationId),
              stationName(byId, stationId),
              kind,
              delta,
              label,
              formatTime(simAt));
        },
        args);
  }

  private List<StudentFlowView> studentFlows(
      long runId, LocalDateTime fromTime, LocalDateTime toTime, Map<Long, StationEntity> byId) {
    return jdbc.query(
        """
        SELECT from_station_id, to_station_id, CAST(SUM(quantity) AS SIGNED) AS rides
        FROM inventory_movement
        WHERE run_id = ? AND kind = 'RIDE'
          AND sim_at >= ? AND sim_at <= ?
          AND from_station_id IS NOT NULL AND to_station_id IS NOT NULL
        GROUP BY from_station_id, to_station_id
        ORDER BY rides DESC, from_station_id ASC, to_station_id ASC
        """,
        (rs, rowNum) -> {
          long fromId = rs.getLong("from_station_id");
          long toId = rs.getLong("to_station_id");
          long rides = rs.getLong("rides");
          StationEntity from = byId.get(fromId);
          StationEntity to = byId.get(toId);
          return new StudentFlowView(
              Long.toString(fromId),
              from == null ? null : from.code(),
              stationName(byId, fromId),
              Long.toString(toId),
              to == null ? null : to.code(),
              stationName(byId, toId),
              "RIDE",
              rides,
              0,
              rides);
        },
        runId,
        fromTime,
        toTime);
  }

  private static Long nullableLong(ResultSet rs, String column) throws SQLException {
    long value = rs.getLong(column);
    return rs.wasNull() ? null : value;
  }

  private static String stationName(Map<Long, StationEntity> byId, long stationId) {
    StationEntity station = byId.get(stationId);
    return station == null ? null : station.name();
  }

  private static String formatTime(LocalDateTime value) {
    return value == null ? null : OFFSET_TIME.format(value.atOffset(UTC));
  }

  public record MovementsView(
      String roundId,
      String simAt,
      String since,
      int limit,
      List<StudentMovementView> studentMovements,
      List<DispatchMovementView> dispatchMovements,
      List<StudentFlowView> studentFlows,
      String note) {}

  public record StudentMovementView(
      String id,
      long movementId,
      String kind,
      String stationId,
      String stationName,
      String fromStationId,
      String toStationId,
      int delta,
      String reasonLabel,
      String simTime) {}

  public record DispatchMovementView(
      String id,
      long movementId,
      String batchId,
      String tripId,
      String truckId,
      String truckCode,
      String stationId,
      String stationName,
      String kind,
      int delta,
      String reasonLabel,
      String simTime) {}

  public record StudentFlowView(
      String fromStationId,
      String fromStationCode,
      String fromStationName,
      String toStationId,
      String toStationCode,
      String toStationName,
      String mode,
      long rideCount,
      long walkCount,
      long totalCount) {}
}
