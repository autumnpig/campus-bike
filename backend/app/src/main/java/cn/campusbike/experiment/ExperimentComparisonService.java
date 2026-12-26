package cn.campusbike.experiment;

import cn.campusbike.campus.domain.ScenarioCatalog;
import cn.campusbike.http.ApiException;
import cn.campusbike.http.ErrorCode;
import cn.campusbike.planner.graph.DirectedEdge;
import cn.campusbike.planner.graph.DistanceMatrix;
import cn.campusbike.planner.graph.RoadGraph;
import cn.campusbike.planner.graph.ShortestPathSolver;
import cn.campusbike.planner.schedule.DispatchPlan;
import cn.campusbike.planner.schedule.DispatchPlanner;
import cn.campusbike.planner.schedule.DispatchTask;
import cn.campusbike.planner.schedule.PlanningRequest;
import cn.campusbike.planner.schedule.TravelTimeCalculator;
import cn.campusbike.simulation.domain.StandardRideFlow;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.atomic.AtomicReference;
import org.springframework.stereotype.Service;

/**
 * 三组同条件对照实验：无调度、固定搬运与自动调度。
 *
 * <p>三组实验使用完全相同的初始库存、骑行需求序列、随机种子、车辆运力、道路图与仿真时段，在内存中确定性运行，不读写数据库中的实时轮次状态。固定搬运与自动调度分别统计，贪心算法不宣称全局最优。
 */
@Service
public class ExperimentComparisonService {
  private static final ZoneId CAMPUS_ZONE = ZoneId.of("Asia/Shanghai");
  private static final int FIXED_INTERVAL_MINUTES = 10;
  private static final int FIXED_BATCH_BIKES = 10;
  private static final int LOOKAHEAD_MINUTES = 30;
  private static final DateTimeFormatter OFFSET_TIME = DateTimeFormatter.ISO_OFFSET_DATE_TIME;
  private static final String AUTO_STRATEGY = "Dijkstra 最短路径 + 多趟贪心";
  private static final String FIXED_STRATEGY = "固定时段固定站点对搬运（每 10 分钟同区 k=1 → k=2，每趟最多 10 辆）";
  private static final TravelTimeCalculator TRAVEL = TravelTimeCalculator.defaults();
  private static final DispatchPlanner PLANNER = new DispatchPlanner();
  private static final List<String> SCENARIO_KEYS =
      List.of("NO_DISPATCH", "FIXED_REBALANCE", "AUTO_DISPATCH");

  private final ScenarioCatalog catalog;
  private final StandardRideFlow flow;
  private final DistanceMatrix distances;
  private final AtomicReference<ComparisonView> latest = new AtomicReference<>();

  public ExperimentComparisonService(ScenarioCatalog catalog) {
    this.catalog = catalog;
    this.flow = new StandardRideFlow(catalog);
    var nodes = new HashSet<String>();
    catalog.stations().forEach(station -> nodes.add(station.code()));
    catalog.buildings().forEach(building -> nodes.add(building.code()));
    catalog.junctions().forEach(junction -> nodes.add(junction.code()));
    catalog.depots().forEach(depot -> nodes.add(depot.code()));
    var edges =
        catalog.edges().stream()
            .map(edge -> new DirectedEdge(edge.from(), edge.to(), edge.lengthM()))
            .toList();
    this.distances = ShortestPathSolver.solve(new RoadGraph(nodes, edges));
  }

  public ComparisonView compare(Long seed, String windowStart, String windowEnd) {
    long effectiveSeed = seed == null ? catalog.seed() : seed;
    if (effectiveSeed <= 0) {
      throw new ApiException(ErrorCode.INVALID_ARGUMENT, "seed 必须为正整数");
    }
    Instant start = resolveInstant(windowStart, LocalTime.of(7, 30));
    Instant end = resolveInstant(windowEnd, LocalTime.of(8, 30));
    if (!end.isAfter(start)) {
      throw new ApiException(ErrorCode.INVALID_ARGUMENT, "windowEnd 必须晚于 windowStart");
    }
    if (Duration.between(start, end).toHours() > 8) {
      throw new ApiException(ErrorCode.INVALID_ARGUMENT, "对照实验窗口不能超过 8 小时");
    }
    int totalMinutes = Math.toIntExact(Duration.between(start, end).toMinutes());
    var noDispatch = runScenario("NO_DISPATCH", effectiveSeed, start, totalMinutes, Mode.NONE);
    var fixed = runScenario("FIXED_REBALANCE", effectiveSeed, start, totalMinutes, Mode.FIXED);
    var auto = runScenario("AUTO_DISPATCH", effectiveSeed, start, totalMinutes, Mode.AUTO);

    var stations = stationComparisons(noDispatch, fixed, auto);
    var unimproved =
        stations.stream()
            .filter(station -> hasBaselineProblem(station.noDispatch()))
            .filter(station -> !station.improvement().improved())
            .map(StationImprovement::stationCode)
            .toList();
    var capacityLimited =
        stations.stream()
            .filter(
                station ->
                    station.autoDispatch().returnFailures() > 0
                        || station.autoDispatch().borrowFailures() > 0
                        || station.autoDispatch().shortageMinutes() > 0)
            .map(StationImprovement::stationCode)
            .toList();

    var conditions =
        new Conditions(
            effectiveSeed,
            formatInstant(start),
            formatInstant(end),
            totalMinutes,
            catalog.totalInitialBikes(),
            catalog.stations().size(),
            catalog.trucks().size(),
            catalog.trucks().stream().mapToInt(ScenarioCatalog.Truck::capacity).sum(),
            catalog.scenarioVersion(),
            FIXED_STRATEGY,
            AUTO_STRATEGY,
            "shortageMinutes 为各站点在窗口内每仿真分钟低于基础目标（baseTarget）的站点-分钟累计；"
                + "relocatedBikes 为调度车实际装车搬运辆数；borrowFailures/returnFailures 分别为无车可借/无位可还次数。");
    var scenarios =
        List.of(
            noDispatch.toSummary("无调度", "不派车，仅观察自然骑行潮汐"),
            fixed.toSummary("固定搬运", FIXED_STRATEGY),
            auto.toSummary("自动调度", AUTO_STRATEGY));
    String limitations =
        "固定搬运与自动算法分别统计：FIXED_REBALANCE 按固定时段、固定站点对执行，不参考实时缺口；"
            + "AUTO_DISPATCH 使用 Dijkstra 最短路径 + 多趟贪心分配，不宣称全局最优。"
            + "基线存在问题（无调度时已出现借还失败或缺车）但仍未改善的站点："
            + (unimproved.isEmpty() ? "无" : String.join("、", unimproved))
            + "；仍存在失败或缺口（含运力受限）的站点："
            + (capacityLimited.isEmpty() ? "无" : String.join("、", capacityLimited))
            + "。学生步行未建模，walk 相关指标未纳入本实验。";
    var result =
        new ComparisonView(
            conditions, scenarios, stations, unimproved, capacityLimited, limitations);
    latest.set(result);
    return result;
  }

  public ComparisonView latest() {
    var value = latest.get();
    if (value == null) {
      throw new ApiException(ErrorCode.NOT_FOUND, "尚未运行对照实验");
    }
    return value;
  }

  private Instant resolveInstant(String raw, LocalTime defaultTime) {
    String value = raw == null ? defaultTime.toString() : raw.trim();
    if (value.matches("^\\d{2}:\\d{2}(:\\d{2})?$")) {
      try {
        LocalTime time = LocalTime.parse(value);
        LocalDate date =
            OffsetDateTime.parse(catalog.defaultStartAt())
                .atZoneSameInstant(CAMPUS_ZONE)
                .toLocalDate();
        return date.atTime(time).atZone(CAMPUS_ZONE).toInstant();
      } catch (DateTimeParseException failure) {
        throw new ApiException(ErrorCode.INVALID_ARGUMENT, "windowStart/windowEnd 时间格式无效");
      }
    }
    try {
      return OffsetDateTime.parse(value, DateTimeFormatter.ISO_OFFSET_DATE_TIME).toInstant();
    } catch (DateTimeParseException failure) {
      throw new ApiException(
          ErrorCode.INVALID_ARGUMENT, "windowStart/windowEnd 必须为 HH:mm 或带偏移的 ISO 8601 时刻");
    }
  }

  private ScenarioRun runScenario(
      String key, long seed, Instant start, int totalMinutes, Mode mode) {
    var stationList =
        catalog.stations().stream()
            .sorted(Comparator.comparing(ScenarioCatalog.Station::code))
            .toList();
    Map<String, ScenarioCatalog.Station> stationByCode = new LinkedHashMap<>();
    Map<String, Integer> onHand = new TreeMap<>();
    Map<String, Integer> pendingIn = new TreeMap<>();
    Map<String, Integer> borrowFailures = new TreeMap<>();
    Map<String, Integer> returnFailures = new TreeMap<>();
    Map<String, Integer> shortageMinutes = new TreeMap<>();
    Map<String, Integer> relocatedIn = new TreeMap<>();
    Map<String, Integer> relocatedOut = new TreeMap<>();
    for (var station : stationList) {
      stationByCode.put(station.code(), station);
      onHand.put(station.code(), station.initialBikes());
      pendingIn.put(station.code(), 0);
      borrowFailures.put(station.code(), 0);
      returnFailures.put(station.code(), 0);
      shortageMinutes.put(station.code(), 0);
      relocatedIn.put(station.code(), 0);
      relocatedOut.put(station.code(), 0);
    }
    Map<String, TruckState> trucks = new TreeMap<>();
    for (var truck : catalog.trucks()) {
      trucks.put(
          truck.code(),
          new TruckState(truck.code(), truck.area(), truck.capacity(), truck.depotCode(), start));
    }
    var arrivals = new ArrayList<Arrival>();
    long relocated = 0;
    long distanceM = 0;
    long cursor = 0;

    for (int minuteIndex = 0; minuteIndex < totalMinutes; minuteIndex++) {
      Instant now = start.plus(Duration.ofMinutes(minuteIndex));
      // 1. 先处理到点卸车，最终库存与车辆位置同顺序运行一致地落位。
      for (var iterator = arrivals.iterator(); iterator.hasNext(); ) {
        var arrival = iterator.next();
        if (!arrival.arriveAt().isAfter(now)) {
          pendingIn.merge(arrival.stationCode(), -arrival.quantity(), Integer::sum);
          onHand.merge(arrival.stationCode(), arrival.quantity(), Integer::sum);
          relocatedIn.merge(arrival.stationCode(), arrival.quantity(), Integer::sum);
          iterator.remove();
        }
      }

      // 2. 应用该仿真分钟的学生骑行需求。
      cursor++;
      for (var ride : flow.minute(seed, now, cursor).rides()) {
        String from = ride.fromStationCode();
        String to = ride.toStationCode();
        if (from.equals(to)) {
          continue;
        }
        if (onHand.getOrDefault(from, 0) <= 0) {
          borrowFailures.merge(from, 1, Integer::sum);
          continue;
        }
        if (onHand.getOrDefault(to, 0) + pendingIn.getOrDefault(to, 0)
            >= stationByCode.get(to).capacity()) {
          returnFailures.merge(to, 1, Integer::sum);
          continue;
        }
        onHand.merge(from, -1, Integer::sum);
        onHand.merge(to, 1, Integer::sum);
      }

      // 3. 分钟边界派车：固定搬运或自动调度。
      if (mode == Mode.FIXED && minuteIndex > 0 && minuteIndex % FIXED_INTERVAL_MINUTES == 0) {
        long[] totals =
            runFixed(now, stationList, onHand, pendingIn, relocatedOut, trucks, arrivals);
        relocated += totals[0];
        distanceM += totals[1];
      } else if (mode == Mode.AUTO) {
        long[] totals =
            runAuto(
                minuteIndex,
                seed,
                now,
                cursor,
                stationList,
                stationByCode,
                onHand,
                pendingIn,
                relocatedOut,
                trucks,
                arrivals);
        relocated += totals[0];
        distanceM += totals[1];
      }

      // 4. 统计站点-分钟缺口。
      for (var station : stationList) {
        if (onHand.getOrDefault(station.code(), 0) < station.baseTarget()) {
          shortageMinutes.merge(station.code(), 1, Integer::sum);
        }
      }
    }

    long finalAtStation = onHand.values().stream().mapToLong(Integer::longValue).sum();
    long finalInTransit = pendingIn.values().stream().mapToLong(Integer::longValue).sum();
    var stationResults = new ArrayList<StationMetrics>();
    for (var station : stationList) {
      stationResults.add(
          new StationMetrics(
              station.code(),
              station.name(),
              station.area(),
              station.capacity(),
              station.baseTarget(),
              station.initialBikes(),
              borrowFailures.getOrDefault(station.code(), 0),
              returnFailures.getOrDefault(station.code(), 0),
              shortageMinutes.getOrDefault(station.code(), 0),
              relocatedIn.getOrDefault(station.code(), 0),
              relocatedOut.getOrDefault(station.code(), 0),
              onHand.getOrDefault(station.code(), 0)));
    }
    return new ScenarioRun(
        key,
        stationResults,
        borrowFailures.values().stream().mapToLong(Integer::longValue).sum(),
        returnFailures.values().stream().mapToLong(Integer::longValue).sum(),
        shortageMinutes.values().stream().mapToLong(Integer::longValue).sum(),
        relocated,
        distanceM,
        finalAtStation,
        finalInTransit);
  }

  private long[] runFixed(
      Instant now,
      List<ScenarioCatalog.Station> stationList,
      Map<String, Integer> onHand,
      Map<String, Integer> pendingIn,
      Map<String, Integer> relocatedOut,
      Map<String, TruckState> trucks,
      List<Arrival> arrivals) {
    long relocated = 0;
    long distance = 0;
    for (var truck : trucks.values()) {
      if (truck.availableAt().isAfter(now)) {
        continue;
      }
      var pair = fixedPair(truck.area(), stationList);
      if (pair == null) {
        continue;
      }
      var donor = pair.get(0);
      var receiver = pair.get(1);
      int donorStock = onHand.getOrDefault(donor.code(), 0);
      int receiverSpace =
          receiver.capacity()
              - onHand.getOrDefault(receiver.code(), 0)
              - pendingIn.getOrDefault(receiver.code(), 0);
      int quantity = Math.min(FIXED_BATCH_BIKES, Math.min(donorStock, receiverSpace));
      if (quantity <= 0) {
        continue;
      }
      var deadhead = distances.path(truck.nodeId(), donor.code());
      var loaded = distances.path(donor.code(), receiver.code());
      if (deadhead.isEmpty() || loaded.isEmpty()) {
        continue;
      }
      Instant finish =
          TRAVEL.earliestFinish(
              now, deadhead.get().distanceM(), loaded.get().distanceM(), quantity);
      onHand.merge(donor.code(), -quantity, Integer::sum);
      relocatedOut.merge(donor.code(), quantity, Integer::sum);
      pendingIn.merge(receiver.code(), quantity, Integer::sum);
      arrivals.add(new Arrival(finish, receiver.code(), quantity));
      truck.nodeId = receiver.code();
      truck.availableAt = finish;
      relocated += quantity;
      distance += deadhead.get().distanceM() + loaded.get().distanceM();
    }
    return new long[] {relocated, distance};
  }

  private List<ScenarioCatalog.Station> fixedPair(
      String area, List<ScenarioCatalog.Station> stationList) {
    ScenarioCatalog.Station donor = null;
    ScenarioCatalog.Station receiver = null;
    for (var station : stationList) {
      if (!station.area().equals(area)) {
        continue;
      }
      if (station.k() == 1) {
        donor = station;
      } else if (station.k() == 2) {
        receiver = station;
      }
    }
    return donor == null || receiver == null ? null : List.of(donor, receiver);
  }

  private long[] runAuto(
      int minuteIndex,
      long seed,
      Instant now,
      long cursor,
      List<ScenarioCatalog.Station> stationList,
      Map<String, ScenarioCatalog.Station> stationByCode,
      Map<String, Integer> onHand,
      Map<String, Integer> pendingIn,
      Map<String, Integer> relocatedOut,
      Map<String, TruckState> trucks,
      List<Arrival> arrivals) {
    var upcoming = new HashMap<String, Integer>();
    for (var station : stationList) {
      upcoming.put(station.code(), upcomingBorrow(seed, now, cursor, station.code()));
    }
    var stationInputs = new ArrayList<PlanningRequest.StationSnapshot>();
    for (var station : stationList) {
      int pending = pendingIn.getOrDefault(station.code(), 0);
      stationInputs.add(
          new PlanningRequest.StationSnapshot(
              station.code(),
              station.code(),
              station.area(),
              onHand.getOrDefault(station.code(), 0),
              0,
              pending,
              pending,
              upcoming.getOrDefault(station.code(), 0),
              station.baseTarget(),
              station.capacity()));
    }
    var tasks = new ArrayList<DispatchTask>();
    for (var station : stationList) {
      int gap =
          station.baseTarget()
              - (onHand.getOrDefault(station.code(), 0)
                  + pendingIn.getOrDefault(station.code(), 0));
      if (gap > 0) {
        tasks.add(
            new DispatchTask(
                "auto:" + station.code() + ":" + minuteIndex,
                station.code(),
                DispatchTask.Kind.HIGH,
                gap,
                now,
                null,
                "AUTO:0"));
      }
    }
    if (tasks.isEmpty()) {
      return new long[] {0, 0};
    }
    var truckInputs = new ArrayList<PlanningRequest.TruckSnapshot>();
    for (var truck : trucks.values()) {
      if (!truck.availableAt().isAfter(now)) {
        truckInputs.add(
            new PlanningRequest.TruckSnapshot(
                truck.code(), truck.nodeId(), truck.area(), truck.capacity(), truck.availableAt()));
      }
    }
    if (truckInputs.isEmpty()) {
      return new long[] {0, 0};
    }
    var plan =
        PLANNER.plan(
            new PlanningRequest(now, stationInputs, distances, tasks, truckInputs, 120, TRAVEL));
    long relocated = 0;
    long distance = 0;
    for (DispatchPlan.Trip trip : plan.claimableTrips()) {
      int quantity = trip.quantity();
      onHand.merge(trip.pickupStationCode(), -quantity, Integer::sum);
      relocatedOut.merge(trip.pickupStationCode(), quantity, Integer::sum);
      for (var stop : trip.stops()) {
        pendingIn.merge(stop.destinationStationCode(), stop.quantity(), Integer::sum);
        arrivals.add(new Arrival(stop.finishAt(), stop.destinationStationCode(), stop.quantity()));
      }
      var truck = trucks.get(trip.truckCode());
      if (truck != null) {
        truck.nodeId = trip.loadedPath().nodeIds().getLast();
        truck.availableAt = trip.finishAt();
      }
      relocated += quantity;
      distance += trip.totalDistanceM();
    }
    return new long[] {relocated, distance};
  }

  private int upcomingBorrow(long seed, Instant now, long cursor, String stationCode) {
    int count = 0;
    for (int minute = 1; minute <= LOOKAHEAD_MINUTES; minute++) {
      for (var ride :
          flow.minute(seed, now.plus(Duration.ofMinutes(minute)), cursor + minute).rides()) {
        if (ride.fromStationCode().equals(stationCode)) {
          count++;
        }
      }
    }
    return count;
  }

  /**
   * 基线（无调度）本就存在借还失败或缺车的站点。只有这类站点未改善才有叙事意义：
   * 基线本来正常的站点不参与「未改善」统计，避免出现「21/24 个站点未改善」的误导性结论。
   */
  private static boolean hasBaselineProblem(StationMetrics metrics) {
    return metrics.borrowFailures() > 0
        || metrics.returnFailures() > 0
        || metrics.shortageMinutes() > 0;
  }

  private List<StationImprovement> stationComparisons(
      ScenarioRun noDispatch, ScenarioRun fixed, ScenarioRun auto) {
    Map<String, StationMetrics> base = index(noDispatch);
    Map<String, StationMetrics> fixedIndex = index(fixed);
    Map<String, StationMetrics> autoIndex = index(auto);
    List<StationImprovement> result = new ArrayList<>();
    for (var entry : base.entrySet()) {
      var no = entry.getValue();
      var fx = fixedIndex.get(entry.getKey());
      var au = autoIndex.get(entry.getKey());
      long borrowReduced = no.borrowFailures() - au.borrowFailures();
      long returnReduced = no.returnFailures() - au.returnFailures();
      long shortageReduced = no.shortageMinutes() - au.shortageMinutes();
      boolean improved =
          au.borrowFailures() <= no.borrowFailures()
              && au.returnFailures() <= no.returnFailures()
              && au.shortageMinutes() <= no.shortageMinutes()
              && (au.borrowFailures() < no.borrowFailures()
                  || au.returnFailures() < no.returnFailures()
                  || au.shortageMinutes() < no.shortageMinutes());
      result.add(
          new StationImprovement(
              no.stationCode(),
              no.stationName(),
              no.area(),
              no.capacity(),
              no.baseTarget(),
              no.initialOnHand(),
              no,
              fx,
              au,
              new Improvement(
                  borrowReduced,
                  returnReduced,
                  shortageReduced,
                  au.relocatedBikesIn(),
                  au.relocatedBikesOut(),
                  improved,
                  au.returnFailures() > 0 || au.borrowFailures() > 0 || au.shortageMinutes() > 0)));
    }
    return List.copyOf(result);
  }

  private static Map<String, StationMetrics> index(ScenarioRun run) {
    Map<String, StationMetrics> map = new LinkedHashMap<>();
    for (var metrics : run.stations()) {
      map.put(metrics.stationCode(), metrics);
    }
    return map;
  }

  private static String formatInstant(Instant instant) {
    return OFFSET_TIME.format(instant.atOffset(ZoneOffset.UTC));
  }

  private enum Mode {
    NONE,
    FIXED,
    AUTO
  }

  private static final class TruckState {
    private final String code;
    private final String area;
    private final int capacity;
    private String nodeId;
    private Instant availableAt;

    TruckState(String code, String area, int capacity, String nodeId, Instant availableAt) {
      this.code = code;
      this.area = area;
      this.capacity = capacity;
      this.nodeId = nodeId;
      this.availableAt = availableAt;
    }

    String code() {
      return code;
    }

    String area() {
      return area;
    }

    int capacity() {
      return capacity;
    }

    String nodeId() {
      return nodeId;
    }

    Instant availableAt() {
      return availableAt;
    }
  }

  private record Arrival(Instant arriveAt, String stationCode, int quantity) {}

  private record ScenarioRun(
      String key,
      List<StationMetrics> stations,
      long borrowFailures,
      long returnFailures,
      long shortageMinutes,
      long relocatedBikes,
      long truckDistanceMeters,
      long finalAtStation,
      long finalInTransit) {
    ScenarioSummary toSummary(String label, String algorithmNote) {
      return new ScenarioSummary(
          key,
          label,
          algorithmNote,
          borrowFailures,
          returnFailures,
          shortageMinutes,
          relocatedBikes,
          truckDistanceMeters,
          finalAtStation,
          finalInTransit,
          stations);
    }
  }

  public record CompareRequest(Long seed, String windowStart, String windowEnd) {}

  public record Conditions(
      long seed,
      String windowStart,
      String windowEnd,
      int windowMinutes,
      int initialBikesTotal,
      int stationCount,
      int truckCount,
      int truckCapacityTotal,
      String scenarioVersion,
      String fixedRebalanceRule,
      String autoDispatchRule,
      String metricDefinitions) {}

  public record ScenarioSummary(
      String key,
      String label,
      String algorithmNote,
      long borrowFailures,
      long returnFailures,
      long shortageMinutes,
      long relocatedBikes,
      long truckDistanceMeters,
      long finalAtStation,
      long finalInTransit,
      List<StationMetrics> stations) {}

  public record StationMetrics(
      String stationCode,
      String stationName,
      String area,
      int capacity,
      int baseTarget,
      int initialOnHand,
      long borrowFailures,
      long returnFailures,
      long shortageMinutes,
      long relocatedBikesIn,
      long relocatedBikesOut,
      int finalOnHand) {}

  public record Improvement(
      long borrowFailuresReduced,
      long returnFailuresReduced,
      long shortageMinutesReduced,
      long autoRelocatedBikesIn,
      long autoRelocatedBikesOut,
      boolean improved,
      boolean capacityLimited) {}

  public record StationImprovement(
      String stationCode,
      String stationName,
      String area,
      int capacity,
      int baseTarget,
      int initialOnHand,
      StationMetrics noDispatch,
      StationMetrics fixedRebalance,
      StationMetrics autoDispatch,
      Improvement improvement) {}

  public record ComparisonView(
      Conditions conditions,
      List<ScenarioSummary> scenarios,
      List<StationImprovement> stations,
      List<String> unimprovedStations,
      List<String> capacityLimitedStations,
      String limitationsNote) {}
}
