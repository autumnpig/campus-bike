package cn.campusbike.planner.schedule;

import cn.campusbike.planner.graph.ShortestPath;
import cn.campusbike.planner.schedule.DispatchPlan.SkippedCandidate;
import cn.campusbike.planner.schedule.DispatchPlan.Stop;
import cn.campusbike.planner.schedule.DispatchPlan.TaskOutcome;
import cn.campusbike.planner.schedule.DispatchPlan.Trip;
import cn.campusbike.planner.schedule.PlanningRequest.StationSnapshot;
import cn.campusbike.planner.schedule.PlanningRequest.TruckSnapshot;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;

public final class DispatchPlanner {
  private static final Comparator<Candidate> CANDIDATE_ORDER =
      Comparator.comparing((Candidate candidate) -> candidate.trip.finishAt())
          .thenComparingLong(candidate -> candidate.trip.totalDistanceM())
          .thenComparing(Candidate::sameArea, Comparator.reverseOrder())
          .thenComparing(candidate -> candidate.trip.truckCode())
          .thenComparing(candidate -> candidate.trip.pickupStationCode());

  public DispatchPlan plan(PlanningRequest request) {
    if (request == null) {
      throw new IllegalArgumentException("Planning request is required");
    }
    var planning = new Planning(request);
    planning.schedule(true);
    planning.schedule(false);
    return planning.result();
  }

  private static final class Planning {
    private final PlanningRequest request;
    private final TravelTimeCalculator travel;
    private final Map<String, StationStock> stations = new TreeMap<>();
    private final Map<String, Vehicle> trucks = new TreeMap<>();
    private final Map<String, Demand> demands = new TreeMap<>();
    private final List<Trip> claimable = new ArrayList<>();
    private final List<Trip> estimates = new ArrayList<>();
    private final Set<SkippedCandidate> skipped = new LinkedHashSet<>();
    private int remainingLimit;

    Planning(PlanningRequest request) {
      this.request = request;
      travel = request.travelTime();
      remainingLimit = request.cycleBikesRemaining();
      for (StationSnapshot station : request.stations()) {
        requireNode(station.nodeId());
        if (stations.putIfAbsent(station.stationCode(), new StationStock(station)) != null) {
          throw new IllegalArgumentException("Duplicate station: " + station.stationCode());
        }
      }
      for (TruckSnapshot truck : request.trucks()) {
        requireNode(truck.nodeId());
        if (trucks.putIfAbsent(truck.truckCode(), new Vehicle(truck)) != null) {
          throw new IllegalArgumentException("Duplicate truck: " + truck.truckCode());
        }
      }
      for (DispatchTask task : request.tasks()) {
        StationStock destination = stations.get(task.destinationStationCode());
        if (destination == null) {
          throw new IllegalArgumentException(
              "Unknown destination: " + task.destinationStationCode());
        }
        var demand = new Demand(task, destination, request.simNow());
        if (demands.putIfAbsent(task.taskId(), demand) != null) {
          throw new IllegalArgumentException("Duplicate task: " + task.taskId());
        }
      }
    }

    private void requireNode(String nodeId) {
      request.distances().distanceM(nodeId, nodeId);
    }

    void schedule(boolean immediate) {
      List<DispatchTask> tasks = demands.values().stream().map(Demand::remainingTask).toList();
      List<Demand> queue =
          TaskPrioritizer.prioritize(request.simNow(), tasks).stream()
              .map(task -> demands.get(task.taskId()))
              .toList();
      for (int index = 0; index < queue.size(); index++) {
        Demand demand = queue.get(index);
        while (demand.canSchedule(immediate)) {
          Candidate candidate = select(demand, immediate);
          if (candidate == null) {
            break;
          }
          Trip trip = combine(candidate, queue.subList(index + 1, queue.size()), immediate);
          recordTrip(candidate, trip, immediate);
        }
      }
    }

    private Candidate select(Demand demand, boolean immediate) {
      if (remainingLimit == 0) {
        demand.reason = FailureReason.CYCLE_LIMIT_REACHED;
        return null;
      }
      int wanted = demand.fittableAtDestination();
      if (wanted == 0) {
        demand.reason = FailureReason.NO_DESTINATION_SPACE;
        return null;
      }
      List<Vehicle> available =
          trucks.values().stream()
              .filter(vehicle -> !immediate || !vehicle.availableAt.isAfter(request.simNow()))
              .toList();
      if (available.isEmpty()) {
        demand.reason = FailureReason.NO_TRUCK;
        return null;
      }

      demand.reason = FailureReason.NO_SOURCE;
      Candidate best = null;
      for (StationStock pickup : stations.values()) {
        if (pickup == demand.destination) {
          continue;
        }
        if (pickup.supply == 0) {
          skip(demand, pickup, null, FailureReason.NO_SOURCE);
          continue;
        }
        Optional<ShortestPath> loaded =
            request.distances().path(pickup.nodeId(), demand.destination.nodeId());
        if (loaded.isEmpty()) {
          skip(demand, pickup, null, FailureReason.ROUTE_UNREACHABLE);
          continue;
        }
        int allowed = Math.min(wanted, Math.min(pickup.supply, remainingLimit));
        for (Vehicle vehicle : available) {
          Candidate candidate = trySingle(demand, pickup, vehicle, loaded.orElseThrow(), allowed);
          if (candidate != null && (best == null || CANDIDATE_ORDER.compare(candidate, best) < 0)) {
            best = candidate;
          }
        }
      }
      return best;
    }

    private Candidate trySingle(
        Demand demand, StationStock pickup, Vehicle vehicle, ShortestPath loaded, int allowed) {
      Optional<ShortestPath> deadhead = request.distances().path(vehicle.nodeId, pickup.nodeId());
      if (deadhead.isEmpty()) {
        skip(demand, pickup, vehicle, FailureReason.ROUTE_UNREACHABLE);
        return null;
      }
      Instant departAt = later(demand.availableAt, later(request.simNow(), vehicle.availableAt));
      ShortestPath emptyPath = deadhead.orElseThrow();
      int quantity = Math.min(allowed, vehicle.snapshot.capacity());
      var fit =
          travel.fit(
              departAt,
              emptyPath.distanceM(),
              loaded.distanceM(),
              quantity,
              demand.task.deadline());
      if (fit.reason() != null) {
        skip(demand, pickup, vehicle, fit.reason());
        return null;
      }
      Instant arriveAt = fit.finishAt().minusSeconds(travel.unloadSeconds(fit.quantity()));
      var stop =
          new Stop(
              demand.task.taskId(),
              demand.destination.code(),
              fit.quantity(),
              arriveAt,
              fit.finishAt());
      var trip =
          new Trip(
              vehicle.snapshot.truckCode(),
              pickup.code(),
              demand.task.authorizationKey(),
              departAt,
              emptyPath,
              loaded,
              List.of(stop));
      boolean sameArea =
          vehicle.snapshot.areaCode() != null
              && vehicle.snapshot.areaCode().equals(pickup.snapshot.areaCode());
      return new Candidate(pickup, vehicle, trip, sameArea);
    }

    private void skip(Demand demand, StationStock pickup, Vehicle vehicle, FailureReason reason) {
      String truckCode = vehicle == null ? null : vehicle.snapshot.truckCode();
      skipped.add(new SkippedCandidate(demand.task.taskId(), pickup.code(), truckCode, reason));
      if (reason.code() > demand.reason.code()) {
        demand.reason = reason;
      }
    }

    private Trip combine(Candidate candidate, List<Demand> nextDemands, boolean immediate) {
      Trip trip = candidate.trip;
      int maxLoad =
          Math.min(
              candidate.vehicle.snapshot.capacity(),
              Math.min(candidate.pickup.supply, remainingLimit));
      for (Demand next : nextDemands) {
        if (!next.canSchedule(immediate)) {
          continue;
        }
        int quantity = next.fittableAtDestination();
        if (quantity == 0) {
          continue;
        }
        if (next.availableAt.isAfter(trip.departAt())
            || quantity > maxLoad - trip.quantity()
            || !trip.authorizationKey().equals(next.task.authorizationKey())) {
          break;
        }
        Trip merged = addStop(trip, next, quantity);
        if (merged == null) {
          // 保留任务池顺序，避免合趟占用排在前面的任务所需运力。
          break;
        }
        trip = merged;
      }
      return trip;
    }

    private Trip addStop(Trip trip, Demand next, int quantity) {
      ShortestPath route = trip.loadedPath();
      String nextNode = next.destination.nodeId();
      int nextIndex = route.nodeIds().indexOf(nextNode);
      if (nextIndex < 0) {
        Optional<ShortestPath> extended =
            request.distances().path(route.nodeIds().getFirst(), nextNode);
        if (extended.isEmpty() || !startsWith(extended.orElseThrow(), route)) {
          return null;
        }
        route = extended.orElseThrow();
        nextIndex = route.nodeIds().size() - 1;
      }
      if (nextIndex == 0) {
        return null;
      }

      // 同一目的站的多个兼容任务允许合为一次卸车，沿途按节点顺序分组累加卸车时长。
      Map<Integer, List<Drop>> drops = new TreeMap<>();
      for (Stop stop : trip.stops()) {
        Demand prior = demands.get(stop.taskId());
        if (prior.task.taskId().equals(next.task.taskId())) {
          return null;
        }
        int priorIndex = route.nodeIds().indexOf(prior.destination.nodeId());
        drops
            .computeIfAbsent(priorIndex, ignored -> new ArrayList<>())
            .add(new Drop(prior, stop.quantity()));
      }
      drops.computeIfAbsent(nextIndex, ignored -> new ArrayList<>()).add(new Drop(next, quantity));
      return timeStops(trip, route, drops, quantity);
    }

    private Trip timeStops(
        Trip trip, ShortestPath route, Map<Integer, List<Drop>> drops, int addedQuantity) {
      Instant time =
          trip.departAt()
              .plusSeconds(travel.drivingSeconds(trip.deadheadPath().distanceM()))
              .plusSeconds(travel.loadSeconds(trip.quantity() + addedQuantity));
      int previousIndex = 0;
      List<Stop> stops = new ArrayList<>();
      for (var entry : drops.entrySet()) {
        int index = entry.getKey();
        long segmentM = 0;
        for (int edge = previousIndex; edge < index; edge++) {
          segmentM += route.edgeLengthsM().get(edge);
        }
        Instant arriveAt = time.plusSeconds(travel.drivingSeconds(segmentM));
        int nodeUnloadQuantity = 0;
        for (Drop drop : entry.getValue()) {
          nodeUnloadQuantity += drop.quantity;
        }
        Instant finishAt = arriveAt.plusSeconds(travel.unloadSeconds(nodeUnloadQuantity));
        for (Drop drop : entry.getValue()) {
          DispatchTask task = drop.demand.task;
          if (task.deadline() != null && finishAt.isAfter(task.deadline())) {
            return null;
          }
          stops.add(
              new Stop(
                  task.taskId(),
                  drop.demand.destination.code(),
                  drop.quantity,
                  arriveAt,
                  finishAt));
        }
        time = finishAt;
        previousIndex = index;
      }
      return new Trip(
          trip.truckCode(),
          trip.pickupStationCode(),
          trip.authorizationKey(),
          trip.departAt(),
          trip.deadheadPath(),
          route,
          stops);
    }

    private void recordTrip(Candidate candidate, Trip trip, boolean immediate) {
      (immediate ? claimable : estimates).add(trip);
      int quantity = trip.quantity();
      remainingLimit -= quantity;
      candidate.pickup.supply -= quantity;
      candidate.pickup.onHand -= quantity;
      Instant finishAt = trip.finishAt();
      candidate.vehicle.nodeId = trip.loadedPath().nodeIds().getLast();
      candidate.vehicle.availableAt = finishAt;
      for (Stop stop : trip.stops()) {
        Demand demand = demands.get(stop.taskId());
        demand.gap -= stop.quantity();
        if (immediate) {
          demand.claimableQuantity = stop.quantity();
        }
        demand.availableAt = finishAt;
        demand.destination.space -= stop.quantity();
        demand.destination.onHand += stop.quantity();
      }
    }

    DispatchPlan result() {
      estimates.sort(Comparator.comparing(Trip::departAt));
      Map<String, Integer> projectedOnHand = new TreeMap<>();
      stations.forEach((code, stock) -> projectedOnHand.put(code, stock.onHand));
      List<TaskOutcome> outcomes = demands.values().stream().map(Demand::outcome).toList();
      long distanceM =
          claimable.stream().mapToLong(Trip::totalDistanceM).sum()
              + estimates.stream().mapToLong(Trip::totalDistanceM).sum();
      return new DispatchPlan(
          claimable,
          estimates,
          projectedOnHand,
          outcomes,
          List.copyOf(skipped),
          distanceM,
          request.cycleBikesRemaining() - remainingLimit);
    }
  }

  private static boolean startsWith(ShortestPath route, ShortestPath prefix) {
    int count = prefix.nodeIds().size();
    return route.nodeIds().size() > count
        && route.nodeIds().subList(0, count).equals(prefix.nodeIds());
  }

  private static Instant later(Instant first, Instant second) {
    return first.isAfter(second) ? first : second;
  }

  private record Candidate(StationStock pickup, Vehicle vehicle, Trip trip, boolean sameArea) {}

  private record Drop(Demand demand, int quantity) {}

  private static final class StationStock {
    private final StationSnapshot snapshot;
    // 计划内的到货和腾位不计入可供资源，确保每笔分配都有独立的库存和车位。
    private int supply;
    private int space;
    private int onHand;

    StationStock(StationSnapshot snapshot) {
      this.snapshot = snapshot;
      supply = Math.max(0, snapshot.onHand() - snapshot.reservedOut() - snapshot.effectiveTarget());
      space = snapshot.capacity() - snapshot.onHand() - snapshot.reservedIn();
      onHand = snapshot.onHand();
    }

    String code() {
      return snapshot.stationCode();
    }

    String nodeId() {
      return snapshot.nodeId();
    }
  }

  private static final class Vehicle {
    private final TruckSnapshot snapshot;
    private String nodeId;
    private Instant availableAt;

    Vehicle(TruckSnapshot snapshot) {
      this.snapshot = snapshot;
      nodeId = snapshot.nodeId();
      availableAt = snapshot.availableAt();
    }
  }

  private static final class Demand {
    private final DispatchTask task;
    private final StationStock destination;
    private int gap;
    private int claimableQuantity;
    private Instant availableAt;
    private FailureReason reason;

    Demand(DispatchTask task, StationStock destination, Instant simNow) {
      this.task = task;
      this.destination = destination;
      gap = task.remainingGap();
      availableAt = simNow;
      if (TaskPrioritizer.expired(simNow, task)) {
        reason = FailureReason.TIME_INSUFFICIENT;
      }
    }

    boolean canSchedule(boolean immediate) {
      return gap > 0 && (!immediate || claimableQuantity == 0);
    }

    int fittableAtDestination() {
      return Math.min(gap, destination.space);
    }

    DispatchTask remainingTask() {
      return new DispatchTask(
          task.taskId(),
          task.destinationStationCode(),
          task.kind(),
          gap,
          task.createdAt(),
          task.deadline(),
          task.authorizationKey());
    }

    TaskOutcome outcome() {
      return new TaskOutcome(
          task.taskId(),
          claimableQuantity,
          task.remainingGap() - gap - claimableQuantity,
          gap,
          gap == 0 ? null : reason);
    }
  }
}
