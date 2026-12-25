package cn.campusbike.dispatch.application;

import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * 基于近期学生借车速率预测下一调度窗口内的预期借车需求。
 *
 * <p>取最近 {@link #RATE_WINDOW_MINUTES} 个仿真分钟从该站成功借出的车辆数，按线性速率外推到未来 {@link #LOOKAHEAD_MINUTES}
 * 分钟。纯确定性读取，不写入任何状态；无近期借车记录时预测为 0，避免在早高峰到来前误扣供车余量。
 */
@Component
public class BorrowForecastService {
  /** 下一调度窗口长度（仿真分钟）。 */
  public static final int LOOKAHEAD_MINUTES = 30;

  /** 近期借车速率统计窗口（仿真分钟）。 */
  public static final int RATE_WINDOW_MINUTES = 10;

  private final JdbcTemplate jdbc;

  public BorrowForecastService(JdbcTemplate jdbc) {
    this.jdbc = jdbc;
  }

  /** 按站点编号返回未来调度窗口的预期借车预扣量。 */
  public Map<Long, Integer> upcomingBorrowsByStationId(long runId, LocalDateTime simAt) {
    LocalDateTime from = simAt.minusMinutes(RATE_WINDOW_MINUTES);
    Map<Long, Integer> recent = new HashMap<>();
    jdbc.query(
        """
        SELECT from_station_id, CAST(COALESCE(SUM(quantity), 0) AS SIGNED) AS recent_borrows
        FROM inventory_movement
        WHERE run_id = ?
          AND kind = 'RIDE'
          AND from_station_id IS NOT NULL
          AND sim_at > ?
          AND sim_at <= ?
        GROUP BY from_station_id
        """,
        row -> {
          recent.put(row.getLong("from_station_id"), row.getInt("recent_borrows"));
        },
        runId,
        from,
        simAt);
    Map<Long, Integer> reserve = new HashMap<>();
    recent.forEach(
        (stationId, quantity) -> {
          if (quantity > 0) {
            int projected =
                (int) Math.ceilDiv((long) quantity * LOOKAHEAD_MINUTES, (long) RATE_WINDOW_MINUTES);
            reserve.put(stationId, Math.max(1, projected));
          }
        });
    return reserve;
  }

  public int upcomingBorrows(long runId, long stationId, LocalDateTime simAt) {
    return upcomingBorrowsByStationId(runId, simAt).getOrDefault(stationId, 0);
  }
}
