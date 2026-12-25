package cn.campusbike.planner.schedule;

import static cn.campusbike.planner.schedule.DispatchTask.Kind.HIGH;
import static cn.campusbike.planner.schedule.DispatchTask.Kind.LOW;
import static cn.campusbike.planner.schedule.DispatchTask.Kind.PRE_DISPATCH;
import static cn.campusbike.planner.schedule.FailureReason.NO_DESTINATION_SPACE;
import static cn.campusbike.planner.schedule.FailureReason.NO_SOURCE;
import static cn.campusbike.planner.schedule.FailureReason.ROUTE_UNREACHABLE;
import static cn.campusbike.planner.schedule.FailureReason.TIME_INSUFFICIENT;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import cn.campusbike.planner.graph.DirectedEdge;
import cn.campusbike.planner.graph.DistanceMatrix;
import cn.campusbike.planner.graph.RoadGraph;
import cn.campusbike.planner.graph.ShortestPathSolver;
import cn.campusbike.planner.schedule.PlanningRequest.StationSnapshot;
import cn.campusbike.planner.schedule.PlanningRequest.TruckSnapshot;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class DispatchPlannerTest {
  private static final Instant NOW = Instant.parse("2026-12-21T07:50:00Z");
  private static final TravelTimeCalculator TRAVEL = TravelTimeCalculator.defaults();
  private final DispatchPlanner planner = new DispatchPlanner();

  @Test
  void protectsSourceTargetAndReservedBikes() {
    var distances = matrix(List.of("P", "D"), edge("P", "D", 100), edge("D", "P", 100));
    var plan =
        plan(
            distances,
            List.of(new StationSnapshot("P", "P", "east", 30, 4, 0, 20, 60), station("D", 0, 8)),
            List.of(task("d", "D", HIGH, 8, null, "auto")),
            List.of(truck("T", "P", "east", 20)),
            120);

    assertEquals(6, plan.totalBikes());
    assertEquals(Map.of("P", 24, "D", 6), plan.projectedOnHand());
    assertEquals(
        new DispatchPlan.TaskOutcome("d", 6, 0, 2, NO_SOURCE), plan.taskOutcomes().getFirst());
  }

  @Test
  void recordsUnreachableAndDepletedSourcesAlongsideAFeasibleCandidate() {
    var distances = matrix(List.of("A", "B", "P", "D"), edge("P", "D", 100), edge("D", "P", 100));
    var stations =
        List.of(
            new StationSnapshot("P", "P", "east", 30, 4, 0, 20, 60),
            station("A", 0, 0),
            station("B", 10, 0),
            station("D", 0, 8));
    var plan =
        plan(
            distances,
            stations,
            List.of(task("d", "D", HIGH, 8, null, "auto")),
            List.of(truck("T", "P", "east", 20)),
            120);

    assertEquals(6, plan.totalBikes());
    assertEquals(Map.of("A", 0, "B", 10, "P", 24, "D", 6), plan.projectedOnHand());
    assertEquals(
        new DispatchPlan.TaskOutcome("d", 6, 0, 2, ROUTE_UNREACHABLE),
        plan.taskOutcomes().getFirst());
    assertTrue(
        plan.skippedCandidates().stream()
            .anyMatch(skip -> "A".equals(skip.pickupStationCode()) && skip.reason() == NO_SOURCE));
    assertTrue(
        plan.skippedCandidates().stream()
            .anyMatch(
                skip ->
                    "B".equals(skip.pickupStationCode()) && skip.reason() == ROUTE_UNREACHABLE));
  }

  @Test
  void splitsA26BikeTaskIntoTwoTripsStartingTheSecondAtThePreviousDrop() {
    var distances =
        matrix(
            List.of("X", "P", "D"), edge("X", "P", 500), edge("P", "D", 1000), edge("D", "P", 250));
    var stations = List.of(station("P", 50, 20), station("D", 0, 26));
    var request =
        request(
            distances,
            stations,
            List.of(task("d", "D", HIGH, 26, null, "auto")),
            List.of(truck("T", "X", "east", 20)),
            120);
    var plan = planner.plan(request);

    var first = plan.claimableTrips().getFirst();
    var second = plan.estimatedTrips().getFirst();
    assertEquals(List.of(20, 6), List.of(first.quantity(), second.quantity()));
    assertEquals(first.finishAt(), second.departAt());
    assertEquals(List.of("D", "P"), second.deadheadPath().nodeIds());
    assertEquals(second.departAt().plusSeconds(480), second.finishAt());
    assertEquals(2750, plan.totalDistanceM());
    assertEquals(new DispatchPlan.TaskOutcome("d", 20, 6, 0, null), plan.taskOutcomes().getFirst());
    assertEquals(plan, planner.plan(request));
  }

  @Test
  void fitsEightInExactlyTenMinutesAndLeavesTheNinthUnplanned() {
    var distances =
        matrix(
            List.of("X", "P", "D"),
            edge("X", "P", 500),
            edge("P", "D", 1000),
            edge("D", "P", 1000));
    Instant deadline = NOW.plusSeconds(600);
    assertEquals(
        NOW.plusSeconds(630), TRAVEL.fit(NOW, NOW, distances, "X", "P", "D", 9, null).finishAt());
    assertEquals(
        new TravelTimeCalculator.Fit(8, deadline, null),
        TRAVEL.fit(NOW, NOW, distances, "X", "P", "D", 9, deadline));
    assertEquals(1, TRAVEL.drivingSeconds(1));
    assertEquals(2, TRAVEL.drivingSeconds(5));

    var plan =
        plan(
            distances,
            List.of(station("P", 30, 10), station("D", 0, 9)),
            List.of(task("d", "D", PRE_DISPATCH, 9, deadline, "auto")),
            List.of(truck("T", "X", "east", 20)),
            120);

    var trip = plan.claimableTrips().getFirst();
    assertEquals(8, trip.quantity());
    assertEquals(deadline, trip.finishAt());
    assertTrue(plan.estimatedTrips().isEmpty());
    assertEquals(1, plan.taskOutcomes().getFirst().unmetQuantity());
    assertEquals(TIME_INSUFFICIENT, plan.taskOutcomes().getFirst().reason());
  }

  @Test
  void distinguishesAnUnreachableRouteFromAWindowTooShortForOneBike() {
    var distances = matrix(List.of("P", "D"), edge("P", "D", 100));
    var stations = List.of(station("P", 10, 0), station("D", 0, 1));
    var tasks = List.of(task("d", "D", PRE_DISPATCH, 1, NOW.plusSeconds(20), "auto"));

    var shortWindow = plan(distances, stations, tasks, List.of(truck("T", "P", "east", 20)), 120);
    var unreachable = plan(distances, stations, tasks, List.of(truck("T", "D", "east", 20)), 120);

    assertTrue(shortWindow.claimableTrips().isEmpty());
    assertTrue(unreachable.claimableTrips().isEmpty());
    assertEquals(1, shortWindow.taskOutcomes().getFirst().unmetQuantity());
    assertEquals(1, unreachable.taskOutcomes().getFirst().unmetQuantity());
    assertEquals(3003, shortWindow.taskOutcomes().getFirst().reason().code());
    assertEquals(3002, unreachable.taskOutcomes().getFirst().reason().code());
  }

  @Test
  void mergesAlongTheShortestPathAndAccountsForEveryUnload() {
    var plan = mergePlan(false, 20, 180, "auto");
    var trip = plan.claimableTrips().getFirst();

    assertEquals(1, plan.claimableTrips().size());
    assertTrue(plan.estimatedTrips().isEmpty());
    assertEquals(List.of("P", "A", "B"), trip.loadedPath().nodeIds());
    assertEquals(
        List.of("near", "far"), trip.stops().stream().map(DispatchPlan.Stop::taskId).toList());
    assertEquals(List.of(2, 2), trip.stops().stream().map(DispatchPlan.Stop::quantity).toList());
    assertEquals(NOW.plusSeconds(84), trip.stops().getFirst().arriveAt());
    assertEquals(NOW.plusSeconds(114), trip.stops().getFirst().finishAt());
    assertEquals(NOW.plusSeconds(138), trip.stops().getLast().arriveAt());
    assertEquals(NOW.plusSeconds(168), trip.finishAt());
    assertEquals(200, plan.totalDistanceM());
  }

  @Test
  void rejectsMergeWhenTheAdditionalStopRequiresADetour() {
    assertSeparateTrips(mergePlan(true, 20, 180, "auto"));
  }

  @Test
  void rejectsMergeWhenTheCombinedLoadExceedsCapacity() {
    assertSeparateTrips(mergePlan(false, 3, 180, "auto"));
  }

  @Test
  void rejectsMergeWhenLoadingBothTasksMakesThePriorityStopLate() {
    assertSeparateTrips(mergePlan(false, 20, 100, "auto"));
  }

  @Test
  void rejectsMergeWithIncompatibleAuthorization() {
    assertSeparateTrips(mergePlan(false, 20, 180, "manual"));
  }

  @Test
  void insertsStopsInRoadOrderAndRoundsEachLegSeparately() {
    var distances =
        matrix(
            List.of("P", "A", "B", "C"), edge("P", "A", 4), edge("A", "B", 4), edge("B", "C", 4));
    var stations =
        List.of(station("P", 10, 0), station("A", 0, 1), station("B", 0, 1), station("C", 0, 1));
    var tasks =
        List.of(
            task("terminal", "C", PRE_DISPATCH, 1, NOW.plusSeconds(93), "auto"),
            task("middle", "B", PRE_DISPATCH, 1, NOW.plusSeconds(200), "auto"),
            task("first", "A", PRE_DISPATCH, 1, NOW.plusSeconds(300), "auto"));
    var request =
        new PlanningRequest(
            NOW,
            stations,
            distances,
            tasks,
            List.of(truck("T", "P", "east", 20)),
            120,
            new TravelTimeCalculator(20, 10));
    var trip = planner.plan(request).claimableTrips().getFirst();

    assertEquals(
        List.of("first", "middle", "terminal"),
        trip.stops().stream().map(DispatchPlan.Stop::taskId).toList());
    assertEquals(
        List.of(NOW.plusSeconds(71), NOW.plusSeconds(82), NOW.plusSeconds(93)),
        trip.stops().stream().map(DispatchPlan.Stop::finishAt).toList());
  }

  @Test
  void prefersLocalOnATieAndDoesNotPutABusyTruckInClaimableTrips() {
    var distances = matrix(List.of("P", "D"), edge("P", "D", 100));
    var stations = List.of(station("P", 10, 0), station("D", 0, 2));
    var tasks = List.of(task("d", "D", HIGH, 2, null, "auto"));
    var cross = truck("A", "P", "west", 20);
    var local = truck("Z", "P", "east", 20);
    var busy = new TruckSnapshot("Z", "P", "east", 20, NOW.plusSeconds(1));

    assertEquals(
        "Z",
        plan(distances, stations, tasks, List.of(cross, local), 120)
            .claimableTrips()
            .getFirst()
            .truckCode());
    assertEquals(
        "A",
        plan(distances, stations, tasks, List.of(cross, busy), 120)
            .claimableTrips()
            .getFirst()
            .truckCode());
    var estimates = plan(distances, stations, tasks, List.of(busy), 120);
    assertTrue(estimates.claimableTrips().isEmpty());
    assertEquals(busy.availableAt(), estimates.estimatedTrips().getFirst().departAt());
  }

  @Test
  void selectsByFinishThenDistanceThenVehicleAndSourceCodes() {
    var distances =
        matrix(
            List.of("X", "Y", "P", "Q", "D"),
            edge("X", "P", 2),
            edge("X", "Q", 2),
            edge("Y", "Q", 1),
            edge("P", "D", 100),
            edge("Q", "D", 100));
    var stations = List.of(station("Q", 10, 0), station("P", 10, 0), station("D", 0, 1));
    var tasks = List.of(task("d", "D", LOW, 1, null, "auto"));
    var a = truck("A", "X", "east", 20);
    var b = truck("B", "Y", "west", 20);
    var z = truck("Z", "X", "east", 20);

    assertEquals(
        "B",
        plan(distances, stations, tasks, List.of(a, b), 120)
            .claimableTrips()
            .getFirst()
            .truckCode());
    var tie = plan(distances, stations, tasks, List.of(z, a), 120).claimableTrips().getFirst();
    assertEquals("A", tie.truckCode());
    assertEquals("P", tie.pickupStationCode());

    var earlier =
        matrix(
            List.of("X", "Y", "P", "D"), edge("X", "P", 9), edge("Y", "P", 1), edge("P", "D", 100));
    assertEquals(
        "B",
        plan(earlier, List.of(stations.get(1), stations.get(2)), tasks, List.of(a, b), 120)
            .claimableTrips()
            .getFirst()
            .truckCode());
  }

  @Test
  void enforcesTheEntireCycleLimitAndDoesNotClaimTwoTripsForOneTask() {
    var distances = matrix(List.of("P", "D"), edge("P", "D", 100), edge("D", "P", 100));
    var stations =
        List.of(
            new StationSnapshot("P", "P", "east", 121, 0, 0, 0, 121),
            new StationSnapshot("D", "D", "east", 0, 0, 0, 121, 121));
    var tasks = List.of(task("d", "D", HIGH, 121, null, "auto"));
    var trucks = List.of(truck("A", "P", "east", 20), truck("B", "P", "east", 20));
    var plan = plan(distances, stations, tasks, trucks, 120);

    assertEquals(120, plan.totalBikes());
    assertEquals(1, plan.claimableTrips().size());
    assertEquals(5, plan.estimatedTrips().size());
    assertEquals(
        plan.claimableTrips().getFirst().finishAt(), plan.estimatedTrips().getFirst().departAt());
    assertEquals(1, plan.taskOutcomes().getFirst().unmetQuantity());
    assertEquals(3005, plan.taskOutcomes().getFirst().reason().code());
    assertThrows(
        IllegalArgumentException.class, () -> request(distances, stations, tasks, trucks, 121));
    assertThrows(IllegalArgumentException.class, () -> truck("oversize", "P", "east", 31));
  }

  @Test
  void allocatesDifferentTasksToTwoIdleTrucksBeforeEstimatingFollowUpTrips() {
    var distances =
        matrix(
            List.of("P", "D", "E"),
            edge("P", "D", 100),
            edge("P", "E", 200),
            edge("D", "P", 100),
            edge("E", "P", 200));
    var stations = List.of(station("P", 40, 0), station("D", 0, 26), station("E", 0, 6));
    var tasks =
        List.of(
            task("large", "D", HIGH, 26, null, "auto"), task("small", "E", LOW, 6, null, "auto"));
    var trucks = List.of(truck("A", "P", "east", 20), truck("B", "P", "east", 20));
    var plan = plan(distances, stations, tasks, trucks, 120);

    assertEquals(
        List.of("A", "B"),
        plan.claimableTrips().stream().map(DispatchPlan.Trip::truckCode).toList());
    assertEquals(
        List.of(20, 6), plan.claimableTrips().stream().map(DispatchPlan.Trip::quantity).toList());
    assertEquals(6, plan.estimatedTrips().getFirst().quantity());
    assertEquals(
        plan, plan(distances, stations.reversed(), tasks.reversed(), trucks.reversed(), 120));
  }

  @Test
  void accountsForReservedDestinationSlotsAndDoesNotReusePlannedStockForAnotherTrip() {
    var distances =
        matrix(
            List.of("P", "D", "X"), edge("P", "D", 100), edge("D", "X", 100), edge("X", "P", 100));
    var stations =
        List.of(
            station("P", 3, 0),
            new StationSnapshot("D", "D", "east", 57, 0, 2, 57, 60),
            station("X", 0, 3));
    var plan =
        plan(
            distances,
            stations,
            List.of(
                task("first", "D", HIGH, 3, null, "auto"),
                task("later", "X", LOW, 3, null, "auto")),
            List.of(truck("T", "P", "east", 20)),
            120);

    assertEquals(1, plan.claimableTrips().getFirst().quantity());
    assertEquals(NO_DESTINATION_SPACE, plan.taskOutcomes().getFirst().reason());
    assertEquals("P", plan.estimatedTrips().getFirst().pickupStationCode());
    assertEquals(2, plan.estimatedTrips().getFirst().quantity());
    assertEquals(Map.of("P", 0, "D", 58, "X", 2), plan.projectedOnHand());
  }

  @Test
  void rejectsMissingConfigurationAndInvalidStationSnapshots() {
    assertThrows(
        IllegalArgumentException.class,
        () -> new PlanningRequest(NOW, List.of(), null, List.of(), List.of(), 120, TRAVEL));
    assertThrows(
        IllegalArgumentException.class,
        () -> new StationSnapshot("P", "P", "east", 1, 0, 0, 0, -1));
    assertThrows(IllegalArgumentException.class, () -> TRAVEL.drivingSeconds(-1));
  }

  private DispatchPlan mergePlan(
      boolean detour, int capacity, long nearDeadline, String authorization) {
    var distances =
        matrix(
            List.of("P", "A", "B"),
            edge("P", "A", 100),
            edge("A", "B", 100),
            edge("P", "B", detour ? 150 : 300),
            edge("A", "P", 100),
            edge("B", "P", 100));
    return plan(
        distances,
        List.of(station("P", 20, 0), station("A", 0, 2), station("B", 0, 2)),
        List.of(
            task("far", "B", PRE_DISPATCH, 2, NOW.plusSeconds(500), authorization),
            task("near", "A", PRE_DISPATCH, 2, NOW.plusSeconds(nearDeadline), "auto")),
        List.of(truck("T", "P", "east", capacity)),
        120);
  }

  private static void assertSeparateTrips(DispatchPlan plan) {
    assertEquals(4, plan.totalBikes());
    assertEquals(1, plan.claimableTrips().size());
    assertEquals(1, plan.estimatedTrips().size());
    assertEquals(
        List.of("near"),
        plan.claimableTrips().getFirst().stops().stream().map(DispatchPlan.Stop::taskId).toList());
    assertEquals(
        List.of("far"),
        plan.estimatedTrips().getFirst().stops().stream().map(DispatchPlan.Stop::taskId).toList());
  }

  @Test
  void mergesCompatibleTasksTargetingTheSameStationIntoOneUnload() {
    var distances = matrix(List.of("P", "D"), edge("P", "D", 100));
    var stations = List.of(station("P", 20, 0), station("D", 0, 10));
    var tasks =
        List.of(
            task("t1", "D", PRE_DISPATCH, 3, NOW.plusSeconds(300), "auto"),
            task("t2", "D", PRE_DISPATCH, 4, NOW.plusSeconds(300), "auto"));

    var plan = plan(distances, stations, tasks, List.of(truck("T1", "P", "east", 20)), 120);

    assertEquals(1, plan.claimableTrips().size());
    assertTrue(plan.estimatedTrips().isEmpty());
    var trip = plan.claimableTrips().getFirst();
    assertEquals(7, trip.quantity());
    assertEquals(
        List.of("t2", "t1"), trip.stops().stream().map(DispatchPlan.Stop::taskId).toList());
    assertEquals(List.of(4, 3), trip.stops().stream().map(DispatchPlan.Stop::quantity).toList());
  }

  @Test
  void prefersTruckMatchingPickupStationAreaPerRuleA4AndSupportsNullCampusArea() {
    var distances = matrix(List.of("P", "D"), edge("P", "D", 100));
    var pickup = new StationSnapshot("P", "P", "WEST", 20, 0, 0, 0, 60);
    var dest = new StationSnapshot("D", "D", "EAST", 0, 0, 0, 4, 60);
    var tasks = List.of(task("t1", "D", HIGH, 4, null, "auto"));
    var destAreaTruck = truck("A", "P", "EAST", 20);
    var campusWideTruck = truck("B", "P", null, 20);
    var pickupAreaTruck = truck("Z", "P", "WEST", 20);

    var plan =
        plan(
            distances,
            List.of(pickup, dest),
            tasks,
            List.of(destAreaTruck, campusWideTruck, pickupAreaTruck),
            120);

    assertEquals("Z", plan.claimableTrips().getFirst().truckCode());
  }

  private DispatchPlan plan(
      DistanceMatrix distances,
      List<StationSnapshot> stations,
      List<DispatchTask> tasks,
      List<TruckSnapshot> trucks,
      int limit) {
    return planner.plan(request(distances, stations, tasks, trucks, limit));
  }

  private static PlanningRequest request(
      DistanceMatrix distances,
      List<StationSnapshot> stations,
      List<DispatchTask> tasks,
      List<TruckSnapshot> trucks,
      int limit) {
    return new PlanningRequest(NOW, stations, distances, tasks, trucks, limit, TRAVEL);
  }

  private static DispatchTask task(
      String id,
      String destination,
      DispatchTask.Kind kind,
      int gap,
      Instant deadline,
      String authorization) {
    return new DispatchTask(id, destination, kind, gap, NOW, deadline, authorization);
  }

  private static StationSnapshot station(String code, int onHand, int target) {
    return new StationSnapshot(code, code, "east", onHand, 0, 0, target, 60);
  }

  private static TruckSnapshot truck(String code, String node, String area, int capacity) {
    return new TruckSnapshot(code, node, area, capacity, NOW);
  }

  private static DirectedEdge edge(String from, String to, int distanceM) {
    return new DirectedEdge(from, to, distanceM);
  }

  private static DistanceMatrix matrix(List<String> nodes, DirectedEdge... edges) {
    return ShortestPathSolver.solve(new RoadGraph(nodes, List.of(edges)));
  }

  @Test
  void upcomingBorrowReserveReducesDonorSupplyAndTravelCalculatorExplainsOvertime() {
    var distances = matrix(List.of("P", "D"), edge("P", "D", 100), edge("D", "P", 100));
    var donor = new StationSnapshot("P", "P", "east", 40, 0, 0, 0, 15, 20, 60);
    var destination = new StationSnapshot("D", "D", "east", 0, 0, 0, 0, 0, 24, 60);
    assertEquals(5, donor.availableSupply());
    assertEquals(0, donor.remainingGap());
    var plan =
        plan(
            distances,
            List.of(donor, destination),
            List.of(task("d", "D", HIGH, 10, null, "auto")),
            List.of(truck("T", "P", "east", 20)),
            120);
    assertEquals(5, plan.totalBikes());
    assertEquals(
        new DispatchPlan.TaskOutcome("d", 5, 0, 5, NO_SOURCE), plan.taskOutcomes().getFirst());

    Instant depart = Instant.parse("2026-12-21T07:50:00Z");
    Instant finish = TRAVEL.earliestFinish(depart, 100, 100, 8);
    assertEquals(depart.plusSeconds(24 + 24 + 8 * 30), finish);
    assertEquals(0L, TRAVEL.overtimeMinutes(depart, 100, 100, 8, finish));
    assertEquals(2L, TRAVEL.overtimeMinutes(depart, 100, 100, 8, finish.minusSeconds(120)));
    assertEquals(3L, TRAVEL.overtimeMinutes(depart, 100, 100, 8, finish.minusSeconds(121)));
  }
}
