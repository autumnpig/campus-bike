package cn.campusbike.dispatch.application;

import cn.campusbike.dispatch.domain.DemandRules.ReservedInEta;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** 读取当前轮次尚未卸车的预约调入批次及其预计到达时间，用于按截止时间逐笔核算有效补车。 */
@Component
public class ReservationEtaProvider {
  private final JdbcTemplate jdbc;

  public ReservationEtaProvider(JdbcTemplate jdbc) {
    this.jdbc = jdbc;
  }

  /** 按站点返回所有未完成卸车批次的 (eta, quantity)。 */
  public Map<Long, List<ReservedInEta>> pendingUnloads(long runId) {
    Map<Long, List<ReservedInEta>> result = new HashMap<>();
    jdbc.query(
        """
        SELECT eb.station_id, eb.due_at, eb.quantity
        FROM execution_batch eb
        JOIN dispatch_trip t ON t.id = eb.trip_id
        JOIN dispatch_plan p ON p.id = t.plan_id
        WHERE p.run_id = ?
          AND eb.stage = 'UNLOAD'
          AND eb.state <> 'CANCELLED'
          AND t.state IN ('RESERVED', 'DEPARTED', 'BLOCKED')
          AND NOT EXISTS (SELECT 1 FROM inventory_movement m WHERE m.batch_id = eb.id)
        ORDER BY eb.station_id ASC, eb.due_at ASC, eb.id ASC
        """,
        row -> {
          long stationId = row.getLong("station_id");
          LocalDateTime eta = row.getObject("due_at", LocalDateTime.class);
          int quantity = row.getInt("quantity");
          if (quantity > 0) {
            result
                .computeIfAbsent(stationId, ignored -> new ArrayList<>())
                .add(new ReservedInEta(eta, quantity));
          }
        },
        runId);
    return result;
  }

  public List<ReservedInEta> pendingUnloads(long runId, long stationId) {
    return pendingUnloads(runId).getOrDefault(stationId, List.of());
  }
}
