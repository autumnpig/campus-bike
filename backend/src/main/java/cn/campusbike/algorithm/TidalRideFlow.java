package cn.campusbike.algorithm;

import cn.campusbike.config.ScenarioCatalog;
import java.time.DayOfWeek;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 校园早/午/晚潮汐骑行生成器。
 *
 * <p>按工作日 6 个潮汐高峰时段（早课、开馆、下课、午饭、晚饭、闭馆）在西/中/东三苑生成确定性的学生骑行 OD 订单，
 * 约 20% 概率发生跨苑骑行。每次骑行严格在“借车站 -1、还车站 +1”之间成对转移，保证全校 720 辆单车守恒。
 */
public final class TidalRideFlow {

  private static final int SEQUENCE_LENGTH = 10;
  private static final int CROSS_AREA_THRESHOLD = 8;
  private static final List<String> AREAS = List.of("WEST", "CENTRAL", "EAST");

  private final long defaultSeed;
  private final List<Window> windows;
  private final Map<StationPos, String> stationCodeByPos;
  private final Map<String, ScenarioCatalog.StationSpec> stationByCode;

  public TidalRideFlow(ScenarioCatalog catalog) {
    this.defaultSeed = catalog.seed();
    this.windows = catalog.rideProfiles().stream().map(Window::new).toList();
    this.stationCodeByPos =
        catalog.stations().stream()
            .collect(
                Collectors.toUnmodifiableMap(
                    s -> new StationPos(s.area(), s.k()), ScenarioCatalog.StationSpec::code));
    this.stationByCode =
        catalog.stations().stream()
            .collect(
                Collectors.toUnmodifiableMap(
                    ScenarioCatalog.StationSpec::code, Function.identity()));
  }

  /** 生成指定仿真整分钟对应的学生骑行列表（每分钟西/中/东各 1 笔，非高峰或周末为空）。 */
  public List<RideOrder> ridesForMinute(long seed, LocalDateTime simAt) {
    if (simAt.getDayOfWeek().getValue() > DayOfWeek.FRIDAY.getValue()) {
      return List.of();
    }
    LocalTime time = simAt.toLocalTime();
    for (Window w : windows) {
      if (!time.isBefore(w.start) && time.isBefore(w.end)) {
        int offset = (int) ChronoUnit.MINUTES.between(w.start, time);
        return buildRides(w.profile, seed, offset);
      }
    }
    return List.of();
  }

  /** 从下一分钟至截止前，统计各站预期借出减去归还的数量。 */
  public Map<String, Integer> netWithdrawals(long seed, LocalDateTime now, LocalDateTime deadline) {
    Map<String, Integer> net = new HashMap<>();
    for (LocalDateTime at = now.withSecond(0).withNano(0).plusMinutes(1);
        at.isBefore(deadline); at = at.plusMinutes(1)) {
      for (RideOrder ride : ridesForMinute(seed, at)) {
        net.merge(ride.fromStationCode(), 1, Integer::sum);
        net.merge(ride.toStationCode(), -1, Integer::sum);
      }
    }
    return net;
  }

  /** 从当日 00:00 重放潮汐骑行至指定时刻，返回各站点初始库存（保证 720 辆守恒）。 */
  public Map<String, Integer> replayStockUntil(LocalDateTime targetSimAt) {
    Map<String, Integer> stock = new HashMap<>();
    stationByCode.forEach((code, spec) -> stock.put(code, spec.initialBikes()));
    LocalDateTime cursor = targetSimAt.toLocalDate().atStartOfDay();
    while (cursor.isBefore(targetSimAt)) {
      for (RideOrder ride : ridesForMinute(defaultSeed, cursor)) {
        applyIfPossible(stock, ride);
      }
      cursor = cursor.plusMinutes(1);
    }
    return stock;
  }

  /** 在库存表上执行一笔骑行：借车站有车且还车站未满时各加减 1，返回是否成功执行。 */
  public boolean applyIfPossible(Map<String, Integer> stock, RideOrder ride) {
    int fromStock = stock.getOrDefault(ride.fromStationCode(), 0);
    int toStock = stock.getOrDefault(ride.toStationCode(), 0);
    ScenarioCatalog.StationSpec toSpec = stationByCode.get(ride.toStationCode());
    if (toSpec == null || fromStock <= 0 || toStock >= toSpec.capacity()) {
      return false;
    }
    stock.put(ride.fromStationCode(), fromStock - 1);
    stock.put(ride.toStationCode(), toStock + 1);
    return true;
  }

  private List<RideOrder> buildRides(
      ScenarioCatalog.RideProfileSpec profile, long seed, int minuteOffset) {
    int seedOffset = Math.floorMod(seed, SEQUENCE_LENGTH);
    int pIdx = profile.index();
    int destIdx =
        (seedOffset + 7 * minuteOffset + 3 * pIdx + minuteOffset / SEQUENCE_LENGTH)
            % SEQUENCE_LENGTH;
    boolean crossArea =
        (seedOffset + 7 * minuteOffset + pIdx) % SEQUENCE_LENGTH >= CROSS_AREA_THRESHOLD;
    int destPos = Character.digit(profile.destinationSequence().charAt(destIdx), 10);

    List<RideOrder> list = new ArrayList<>(AREAS.size());
    for (int area = 0; area < AREAS.size(); area++) {
      int origIdx = (seedOffset + 3 * minuteOffset + area + 7 * pIdx) % SEQUENCE_LENGTH;
      int origPos = Character.digit(profile.originSequence().charAt(origIdx), 10);
      int destArea = crossArea ? (area + 1) % AREAS.size() : area;
      String fromCode = stationCodeByPos.get(new StationPos(AREAS.get(area), origPos));
      String toCode = stationCodeByPos.get(new StationPos(AREAS.get(destArea), destPos));
      if (fromCode != null && toCode != null && !fromCode.equals(toCode)) {
        list.add(new RideOrder(fromCode, toCode));
      }
    }
    return list;
  }

  public record RideOrder(String fromStationCode, String toStationCode) {}

  private record StationPos(String area, int k) {}

  private record Window(ScenarioCatalog.RideProfileSpec profile, LocalTime start, LocalTime end) {
    Window(ScenarioCatalog.RideProfileSpec profile) {
      this(profile, LocalTime.parse(profile.startLocalTime()), LocalTime.parse(profile.endLocalTime()));
    }
  }
}
