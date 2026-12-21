package cn.campusbike.reporting.persistence;

import java.time.LocalDateTime;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/**
 * 报表只读查询，不写入任何业务表。
 *
 * <p>骑行曲线仅统计 {@code kind = 'RIDE'}；方案效果按分配关联的本方案 LOAD/UNLOAD 归因， 其他方案与自然骑行分开列示，见 {@code
 * docs/DATABASE.md} 4.15、第 9 节。
 */
@Mapper
public interface ReportingQueryMapper {

  /**
   * 查询单站仿真分钟骑行曲线，时间窗左闭右开，按仿真分钟升序。
   *
   * <p>仅统计 {@code kind = 'RIDE'}，排除 INIT、LOAD、UNLOAD。
   */
  @Select(
      """
      SELECT
        sim_at AS simAt,
        CAST(COALESCE(SUM(CASE WHEN from_station_id = #{stationId} THEN quantity ELSE 0 END), 0)
          AS SIGNED) AS outCount,
        CAST(COALESCE(SUM(CASE WHEN to_station_id = #{stationId} THEN quantity ELSE 0 END), 0)
          AS SIGNED) AS inCount
      FROM inventory_movement
      WHERE run_id = #{runId}
        AND kind = 'RIDE'
        AND sim_at >= #{simFrom}
        AND sim_at < #{simTo}
        AND (from_station_id = #{stationId} OR to_station_id = #{stationId})
      GROUP BY sim_at
      ORDER BY sim_at ASC
      """)
  List<StationRideAggregate> findStationRides(
      @Param("runId") long runId,
      @Param("stationId") long stationId,
      @Param("simFrom") LocalDateTime simFrom,
      @Param("simTo") LocalDateTime simTo);

  /** 查询当前轮次已提交的最大库存流水编号，无记录时返回 0。 */
  @Select("SELECT COALESCE(MAX(id), 0) FROM inventory_movement WHERE run_id = #{runId}")
  long findMaxMovementIdByRunId(@Param("runId") long runId);

  /**
   * 汇总方案在流水位置 {@code (afterMovementId, throughMovementId]} 区间内各站的移动归因。
   *
   * <p>以两端快照对应的库存流水位置界定区间，确保同一仿真时刻内结算前最后一次卸车计入归因， 而结算后同刻发生的其他流动不混入。本方案 LOAD/UNLOAD 经 {@code
   * execution_batch → dispatch_trip.plan_id} 关联；其他方案的 LOAD/UNLOAD 与 RIDE 分别汇总。
   */
  @Select(
      """
      SELECT
        t.station_id AS stationId,
        CAST(COALESCE(SUM(CASE
          WHEN t.scope = 'PLAN' AND t.plan_id = #{planId} AND t.delta < 0
          THEN t.delta ELSE 0 END), 0) AS SIGNED) AS planLoadDelta,
        CAST(COALESCE(SUM(CASE
          WHEN t.scope = 'PLAN' AND t.plan_id = #{planId} AND t.delta > 0
          THEN t.delta ELSE 0 END), 0) AS SIGNED) AS planUnloadDelta,
        CAST(COALESCE(SUM(CASE
          WHEN t.scope = 'PLAN' AND t.plan_id = #{planId}
          THEN t.delta ELSE 0 END), 0) AS SIGNED) AS planNetDelta,
        CAST(COALESCE(SUM(CASE
          WHEN t.scope = 'PLAN' AND t.plan_id <> #{planId}
          THEN t.delta ELSE 0 END), 0) AS SIGNED) AS otherPlansNetDelta,
        CAST(COALESCE(SUM(CASE
          WHEN t.scope = 'RIDE'
          THEN t.delta ELSE 0 END), 0) AS SIGNED) AS rideNetDelta
      FROM (
        SELECT m.from_station_id AS station_id,
               -CAST(m.quantity AS SIGNED) AS delta,
               p.id AS plan_id,
               'PLAN' AS scope
        FROM inventory_movement m
        JOIN execution_batch b ON b.id = m.batch_id
        JOIN dispatch_trip tr ON tr.id = b.trip_id
        JOIN dispatch_plan p ON p.id = tr.plan_id
        WHERE m.run_id = #{runId}
          AND m.kind = 'LOAD'
          AND m.id > #{afterMovementId}
          AND m.id <= #{throughMovementId}
        UNION ALL
        SELECT m.to_station_id,
               CAST(m.quantity AS SIGNED),
               p.id,
               'PLAN'
        FROM inventory_movement m
        JOIN execution_batch b ON b.id = m.batch_id
        JOIN dispatch_trip tr ON tr.id = b.trip_id
        JOIN dispatch_plan p ON p.id = tr.plan_id
        WHERE m.run_id = #{runId}
          AND m.kind = 'UNLOAD'
          AND m.id > #{afterMovementId}
          AND m.id <= #{throughMovementId}
        UNION ALL
        SELECT m.from_station_id,
               -CAST(m.quantity AS SIGNED),
               NULL,
               'RIDE'
        FROM inventory_movement m
        WHERE m.run_id = #{runId}
          AND m.kind = 'RIDE'
          AND m.id > #{afterMovementId}
          AND m.id <= #{throughMovementId}
        UNION ALL
        SELECT m.to_station_id,
               CAST(m.quantity AS SIGNED),
               NULL,
               'RIDE'
        FROM inventory_movement m
        WHERE m.run_id = #{runId}
          AND m.kind = 'RIDE'
          AND m.id > #{afterMovementId}
          AND m.id <= #{throughMovementId}
      ) t
      GROUP BY t.station_id
      ORDER BY t.station_id ASC
      """)
  List<PlanMovementSummary> summarizePlanStationMovements(
      @Param("runId") long runId,
      @Param("planId") long planId,
      @Param("afterMovementId") long afterMovementId,
      @Param("throughMovementId") long throughMovementId);

  /** 当前轮次仍处于 PENDING 或 EXECUTING 的方案编号，按编号升序。 */
  @Select(
      "SELECT id FROM dispatch_plan"
          + " WHERE run_id = #{runId} AND state IN ('PENDING', 'EXECUTING') ORDER BY id ASC")
  List<Long> listActivePlanIdsByRunId(@Param("runId") long runId);

  /** 当前轮次仍处于 WAITING、CLAIMED 或 EXECUTING 的任务数。 */
  @Select(
      "SELECT COUNT(*) FROM dispatch_task"
          + " WHERE run_id = #{runId}"
          + " AND state IN ('WAITING', 'CLAIMED', 'EXECUTING')")
  long countActiveTasksByRunId(@Param("runId") long runId);
}
