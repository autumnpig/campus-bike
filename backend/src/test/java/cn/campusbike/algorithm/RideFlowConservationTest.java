package cn.campusbike.algorithm;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import cn.campusbike.config.ScenarioCatalog;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** 验证潮汐骑行生成器在全天早/午/晚高峰下严格保持 720 辆单车守恒与站点容量边界。 */
class RideFlowConservationTest {

  @Test
  void shouldConserve720BikesAcrossFullWeekdayTidalRides() {
    ScenarioCatalog catalog = ScenarioCatalog.loadStandard();
    TidalRideFlow flow = new TidalRideFlow(catalog);

    Map<String, Integer> stock = new HashMap<>();
    Map<String, Integer> cap = new HashMap<>();
    for (ScenarioCatalog.StationSpec s : catalog.stations()) {
      stock.put(s.code(), s.initialBikes());
      cap.put(s.code(), s.capacity());
    }
    assertEquals(720, sum(stock));

    // 模拟周一 00:00 ~ 23:59 全天 1440 分钟潮汐骑行
    LocalDateTime cursor = LocalDateTime.of(2026, 12, 21, 0, 0);
    LocalDateTime end = LocalDateTime.of(2026, 12, 22, 0, 0);
    int executedRides = 0;

    while (cursor.isBefore(end)) {
      List<TidalRideFlow.RideOrder> orders = flow.ridesForMinute(catalog.seed(), cursor);
      for (TidalRideFlow.RideOrder order : orders) {
        if (flow.applyIfPossible(stock, order)) {
          executedRides++;
        }
      }
      assertEquals(720, sum(stock), "时刻 " + cursor + " 总单车数必须守恒为 720");
      for (var entry : stock.entrySet()) {
        int val = entry.getValue();
        int capacity = cap.get(entry.getKey());
        assertTrue(val >= 0 && val <= capacity, "站点 " + entry.getKey() + " 库存越界: " + val);
      }
      cursor = cursor.plusMinutes(1);
    }

    assertTrue(executedRides > 300, "全天工作日应产生显著的潮汐骑行量，实际=" + executedRides);

    // 验证重放方法同样满足 720 辆守恒
    Map<String, Integer> replayed = flow.replayStockUntil(LocalDateTime.of(2026, 12, 21, 18, 0));
    assertEquals(720, sum(replayed));
  }

  @Test
  void shouldProduceNoTidalRidesOnWeekend() {
    ScenarioCatalog catalog = ScenarioCatalog.loadStandard();
    TidalRideFlow flow = new TidalRideFlow(catalog);
    // 2026-12-26 为周六早八点
    List<TidalRideFlow.RideOrder> saturday =
        flow.ridesForMinute(catalog.seed(), LocalDateTime.of(2026, 12, 26, 7, 45));
    assertTrue(saturday.isEmpty());
  }

  private static int sum(Map<String, Integer> map) {
    return map.values().stream().mapToInt(Integer::intValue).sum();
  }
}
