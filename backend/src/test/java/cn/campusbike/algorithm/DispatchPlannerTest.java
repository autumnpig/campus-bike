package cn.campusbike.algorithm;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import cn.campusbike.algorithm.DispatchPlanner.PlanResult;
import cn.campusbike.algorithm.DispatchPlanner.PlanningInput;
import cn.campusbike.algorithm.DispatchPlanner.StationSnapshot;
import cn.campusbike.algorithm.DispatchPlanner.TaskInput;
import cn.campusbike.algorithm.DispatchPlanner.TaskKind;
import cn.campusbike.algorithm.DispatchPlanner.TruckSnapshot;
import cn.campusbike.algorithm.ShortestPathSolver.DistanceMatrix;
import cn.campusbike.config.ScenarioCatalog;
import java.time.Instant;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.HashMap;
import java.util.Map;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

/** 验证整支车队的多趟调度与多站卸车。 */
class DispatchPlannerTest {

  private final DispatchPlanner planner = new DispatchPlanner();

  private PlanningInput eventInput(LocalDateTime reset, LocalDateTime deadline) {
    var catalog = ScenarioCatalog.loadStandard();
    var flow = new TidalRideFlow(catalog);
    var stock = flow.replayStockUntil(reset);
    var minute = reset.plusMinutes(1);
    flow.ridesForMinute(catalog.seed(), minute).forEach(order -> flow.applyIfPossible(stock, order));
    var net = flow.netWithdrawals(catalog.seed(), minute, deadline);
    var targets = catalog.events().stream()
        .filter(e -> e.deadlineLocalTime().equals(deadline.toLocalTime().toString()))
        .findFirst().orElseThrow().targets().stream()
        .collect(Collectors.toMap(ScenarioCatalog.EventTargetSpec::stationCode, t -> t));
    var zone = ZoneId.of(catalog.timezone());
    Instant now = minute.atZone(zone).toInstant();
    List<StationSnapshot> stations = new ArrayList<>();
    List<TaskInput> tasks = new ArrayList<>();
    for (var station : catalog.stations()) {
      String code = station.code();
      var event = targets.get(code);
      int target = event == null ? station.baseTarget() : event.targetValue();
      if (event != null && event.targetMode().equals("DELTA")) target += station.baseTarget();
      int withdrawals = net.getOrDefault(code, 0);
      stations.add(new StationSnapshot(code, code, station.area(), stock.get(code), 0, 0,
          target + Math.max(0, withdrawals), station.capacity()));
      if (event != null && event.direction().equals("DEMAND") && target + withdrawals > stock.get(code)) {
        tasks.add(new TaskInput(code, code, TaskKind.PRE_DISPATCH,
            target + withdrawals - stock.get(code), now, deadline.atZone(zone).toInstant()));
      } else if (stock.get(code) == 0) {
        tasks.add(new TaskInput(code, code, TaskKind.HIGH, target, now, null));
      }
    }
    var trucks = catalog.trucks().stream()
        .map(t -> new TruckSnapshot(t.code(), t.depotCode(), t.area(), t.capacity(), now)).toList();
    return new PlanningInput(now, stations, ShortestPathSolver.solve(catalog.buildRoadGraph()),
        tasks, trucks, DispatchPlanner.DEFAULT_MAX_CYCLE_BIKES, TravelTimeCalculator.defaults());
  }

  @Test
  void morningPlanReservesSupplyForRidersAndSchedulesLaterLoads() {
    var input = eventInput(LocalDateTime.parse("2026-12-21T07:29"), LocalDateTime.parse("2026-12-21T08:00"));
    var result = planner.plan(input);
    assertEquals(72, result.totalBikes());
    assertEquals(3, result.immediateTrips().size());
    assertTrue(result.immediateTrips().stream().allMatch(t -> t.quantity() >= 14));
    assertFalse(result.estimatedTrips().isEmpty());
    for (var trip : result.estimatedTrips()) {
      assertTrue(trip.departAt().isAfter(input.simNow()));
      assertEquals(0, trip.departAt().getEpochSecond() % 60);
      assertFalse(trip.finishAt().isAfter(input.tasks().getFirst().deadline()));
    }
    for (var s : input.stations()) {
      assertTrue(result.projectedOnHand().get(s.stationCode()) >= s.onHand() - s.availableSupply());
    }
  }

  @Test
  void lunchRestoresEmptyStationsBeforeSendingFullLoads() {
    var input = eventInput(LocalDateTime.parse("2026-12-21T11:55"), LocalDateTime.parse("2026-12-21T12:00"));
    var result = planner.plan(input);
    assertEquals(72, result.totalBikes());
    assertEquals(3, result.immediateTrips().size());
    assertEquals(3, result.estimatedTrips().size());
    assertTrue(result.immediateTrips().stream().allMatch(t -> t.quantity() == 4));
    assertTrue(result.estimatedTrips().stream().allMatch(t -> t.quantity() == 20));
    assertTrue(result.taskOutcomes().stream().allMatch(t -> t.unmetQuantity() == 0));
  }

  @Test
  void eveningFleetServesTerminalStationsBeforeDeadline() {
    var input = eventInput(LocalDateTime.parse("2026-12-21T17:50"), LocalDateTime.parse("2026-12-21T18:00"));
    var result = planner.plan(input);
    assertEquals(50, input.tasks().stream().mapToInt(TaskInput::remainingGap).sum());
    assertEquals(32, result.totalBikes());
    assertEquals(eveningSingleTripUpperBound(input), result.totalBikes());
    assertTrue(result.immediateTrips().stream().anyMatch(t -> t.stops().size() > 1));
    assertEquals(3, result.immediateTrips().stream().map(t -> t.truckCode()).distinct().count());
    for (var trip : result.immediateTrips()) {
      assertTrue(trip.quantity() <= 20);
      assertFalse(trip.finishAt().isAfter(input.tasks().getFirst().deadline()));
      long meters = 0;
      String from = trip.pickupStationCode();
      for (var stop : trip.stops()) {
        meters += input.distances().distanceM(from, stop.destinationStationCode()).orElseThrow();
        from = stop.destinationStationCode();
      }
      assertEquals(meters, trip.loadedPath().distanceM());
      assertEquals(from, trip.loadedPath().nodeIds().getLast());
    }
  }

  // 独立枚举晚高峰一车一趟的路线。允许各车独享供车库存，得到送达量上界。
  private int eveningSingleTripUpperBound(PlanningInput input) {
    Map<Integer, Integer> fleet = Map.of(0, 0);
    for (var truck : input.trucks()) {
      Map<Integer, Integer> routes = new HashMap<>();
      for (var pickup : input.stations()) {
        int supply = Math.min(truck.capacity(), pickup.availableSupply());
        if (supply == 0) continue;
        long empty = input.distances().distanceM(truck.nodeId(), pickup.nodeId()).orElseThrow();
        long budget = Duration.between(truck.availableAt(), input.tasks().getFirst().deadline()).toSeconds();
        enumerateStops(input, routes, pickup.nodeId(), budget - input.travelTime().drivingSeconds(empty),
            supply, 0, 0);
      }
      Map<Integer, Integer> next = new HashMap<>(fleet);
      for (var plan : fleet.entrySet()) {
        for (var route : routes.entrySet()) {
          if ((plan.getKey() & route.getKey()) != 0) continue;
          next.merge(plan.getKey() | route.getKey(), plan.getValue() + route.getValue(), Math::max);
        }
      }
      fleet = next;
    }
    return fleet.values().stream().mapToInt(Integer::intValue).max().orElseThrow();
  }

  private void enumerateStops(PlanningInput input, Map<Integer, Integer> routes, String from,
      long seconds, int supply, int visited, int demand) {
    var travel = input.travelTime();
    long handling = travel.loadSeconds(1) + travel.unloadSeconds(1);
    for (int i = 0; i < input.tasks().size(); i++) {
      int bit = 1 << i;
      if ((visited & bit) != 0) continue;
      var task = input.tasks().get(i);
      String to = task.destinationStationCode();
      long left = seconds - travel.drivingSeconds(input.distances().distanceM(from, to).orElseThrow());
      int gap = demand + task.remainingGap();
      int quantity = (int) Math.min(Math.min(gap, supply), left / handling);
      if (quantity <= Integer.bitCount(visited)) continue;
      routes.merge(visited | bit, quantity, Math::max);
      enumerateStops(input, routes, to, left, supply, visited | bit, gap);
    }
  }

  @Test
  void shouldDispatchMorningShortageAcrossThreeCampusAreas() {
    ScenarioCatalog catalog = ScenarioCatalog.loadStandard();
    DistanceMatrix distances = ShortestPathSolver.solve(catalog.buildRoadGraph());
    Instant now = Instant.parse("2026-12-21T00:00:00Z");

    List<StationSnapshot> stations =
        catalog.stations().stream()
            .map(
                s ->
                    new StationSnapshot(
                        s.code(),
                        s.code(),
                        s.area(),
                        s.initialBikes(),
                        0,
                        0,
                        s.baseTarget(),
                        s.capacity()))
            .toList();

    List<TruckSnapshot> trucks =
        catalog.trucks().stream()
            .map(t -> new TruckSnapshot(t.code(), t.depotCode(), t.area(), t.capacity(), now))
            .toList();

    // 西/中/东三苑缺车宿舍站（初始 16 辆，目标 24 辆，各缺 8 辆）
    List<TaskInput> tasks =
        List.of(
            new TaskInput("1", "S02", TaskKind.HIGH, 8, now, null),
            new TaskInput("2", "S10", TaskKind.HIGH, 8, now, null),
            new TaskInput("3", "S18", TaskKind.HIGH, 8, now, null));

    PlanResult result =
        planner.plan(
            new PlanningInput(
                now,
                stations,
                distances,
                tasks,
                trucks,
                DispatchPlanner.DEFAULT_MAX_CYCLE_BIKES,
                TravelTimeCalculator.defaults()));

    assertEquals(3, result.immediateTrips().size());
    assertEquals(24, result.totalBikes());
    assertTrue(result.totalDistanceM() > 0);
    // 规划后 24 站预计总车数仍严格等于 720
    int projectedTotal = result.projectedOnHand().values().stream().mapToInt(Integer::intValue).sum();
    assertEquals(720, projectedTotal);
  }

  @Test
  void shouldCombineEnRouteStopsIntoSingleTrip() {
    // 线性路网：S01 --100m--> S02 --100m--> S03，一辆 20 座调度车顺路为 S02 与 S03 合趟补车
    RoadGraph line =
        new RoadGraph(
            List.of("S01", "S02", "S03"),
            List.of(
                new RoadGraph.DirectedEdge("S01", "S02", 100),
                new RoadGraph.DirectedEdge("S02", "S01", 100),
                new RoadGraph.DirectedEdge("S02", "S03", 100),
                new RoadGraph.DirectedEdge("S03", "S02", 100)));
    DistanceMatrix distances = ShortestPathSolver.solve(line);
    Instant now = Instant.parse("2026-12-21T00:00:00Z");

    List<StationSnapshot> stations =
        List.of(
            new StationSnapshot("S01", "S01", "WEST", 50, 0, 0, 20, 60),
            new StationSnapshot("S02", "S02", "WEST", 10, 0, 0, 20, 60),
            new StationSnapshot("S03", "S03", "WEST", 10, 0, 0, 20, 60));
    List<TruckSnapshot> trucks = List.of(new TruckSnapshot("T01", "S01", "WEST", 20, now));
    List<TaskInput> tasks =
        List.of(
            new TaskInput("101", "S02", TaskKind.HIGH, 8, now, null),
            new TaskInput("102", "S03", TaskKind.HIGH, 8, now, null));

    PlanResult result =
        planner.plan(
            new PlanningInput(
                now,
                stations,
                distances,
                tasks,
                trucks,
                DispatchPlanner.DEFAULT_MAX_CYCLE_BIKES,
                TravelTimeCalculator.defaults()));

    assertEquals(1, result.immediateTrips().size(), "应合并为单趟多站卸车");
    DispatchPlanner.PlannedTrip trip = result.immediateTrips().getFirst();
    assertEquals(2, trip.stops().size());
    assertEquals(16, trip.quantity());
    assertEquals(200L, trip.totalDistanceM());
    assertFalse(result.taskOutcomes().stream().anyMatch(o -> o.unmetQuantity() > 0));
  }
}
