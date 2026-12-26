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
import java.util.List;
import org.junit.jupiter.api.Test;

/** 验证贪心多趟调度与沿途顺路合趟算法。 */
class DispatchPlannerTest {

  private final DispatchPlanner planner = new DispatchPlanner();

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
