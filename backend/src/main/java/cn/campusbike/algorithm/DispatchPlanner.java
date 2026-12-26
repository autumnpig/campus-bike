package cn.campusbike.algorithm;

import cn.campusbike.algorithm.ShortestPathSolver.DistanceMatrix;
import cn.campusbike.algorithm.ShortestPathSolver.ShortestPath;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;

/** 以整支车队的多趟计划为单位进行束搜索，按实时库存滚动重算。 */
public final class DispatchPlanner {
  public static final int DEFAULT_MAX_CYCLE_BIKES = 120;
  private static final int BEAM_WIDTH = 640;
  // 行驶时间和车队完工时间每增加一秒，计入 20 辆单车各等待一秒的成本。
  private static final int DRIVER_WEIGHT = 20;
  private static final int EMPTY_WEIGHT = 5;
  private static final int TRIP_OVERHEAD_SECONDS = 60;
  private static final Duration NEAR_DEADLINE = Duration.ofMinutes(10);

  public PlanResult plan(PlanningInput input) {
    return new Search(input).solve();
  }

  public static List<TaskInput> prioritize(Instant now, List<TaskInput> tasks) {
    return tasks.stream()
        .filter(t -> t.remainingGap() > 0 && (t.deadline() == null || now.isBefore(t.deadline())))
        .sorted(Comparator.comparingInt((TaskInput t) -> priorityRank(now, t))
            .thenComparing(TaskInput::deadline, Comparator.nullsLast(Comparator.naturalOrder()))
            .thenComparing(Comparator.comparingInt(TaskInput::remainingGap).reversed())
            .thenComparing(TaskInput::createdAt)
            .thenComparing(TaskInput::taskId))
        .toList();
  }

  private static int priorityRank(Instant now, TaskInput task) {
    return switch (task.kind()) {
      case PRE_DISPATCH -> Duration.between(now, task.deadline()).compareTo(NEAR_DEADLINE) <= 0 ? 0 : 2;
      case HIGH -> 1;
      case LOW -> 3;
    };
  }

  private record Drop(int task, int quantity, long drivingSeconds) {}

  /** 时间均为相对本轮起点的秒数。装完全部单车后才可离开供车站。 */
  private record Run(int truck, int pickup, long depart, long emptyMeters, long emptySeconds,
                     List<Drop> drops, int quantity, long loadedMeters, long finish) {
    int lastTask() { return drops.getLast().task(); }
  }

  private static final class Schedule {
    final Schedule parent;
    final Run last;
    final int[] supply, space, remaining;
    final long[] taskReady, truckReady;
    final String[] locations;
    final int[] delivered;
    final int quota;
    final int trips;
    final int reliefTrips;
    final long cost;
    final long makespan;
    final long sequence;

    Schedule(Search search) {
      parent = null;
      last = null;
      supply = search.stations.stream().mapToInt(StationSnapshot::availableSupply).toArray();
      space = search.stations.stream()
          .mapToInt(s -> Math.max(0, s.capacity() - s.onHand() - s.reservedIn())).toArray();
      remaining = search.tasks.stream().mapToInt(TaskInput::remainingGap).toArray();
      taskReady = new long[remaining.length];
      truckReady = search.trucks.stream().mapToLong(t -> Math.max(0, search.seconds(t.availableAt()))).toArray();
      locations = search.trucks.stream().map(TruckSnapshot::nodeId).toArray(String[]::new);
      delivered = new int[4];
      quota = search.input.cycleBikesLimit();
      trips = reliefTrips = 0;
      cost = makespan = sequence = 0;
    }

    Schedule(Schedule parent, Run run, Search search, long cost, long sequence) {
      this.parent = parent;
      last = run;
      supply = parent.supply.clone();
      space = parent.space.clone();
      remaining = parent.remaining.clone();
      taskReady = parent.taskReady.clone();
      truckReady = parent.truckReady.clone();
      locations = parent.locations.clone();
      delivered = parent.delivered.clone();
      quota = parent.quota - run.quantity();
      trips = parent.trips + 1;
      reliefTrips = parent.reliefTrips + (search.isRelief(parent, run) ? 1 : 0);
      this.cost = cost;
      makespan = Math.max(parent.makespan, run.finish());
      this.sequence = sequence;
      supply[run.pickup()] -= run.quantity();
      locations[run.truck()] = search.node(run.lastTask());
      truckReady[run.truck()] = search.nextDispatch(run.finish());
      long clock = run.depart() + run.emptySeconds() + search.travel.loadSeconds(run.quantity());
      for (Drop d : run.drops()) {
        clock += d.drivingSeconds() + search.travel.unloadSeconds(d.quantity());
        remaining[d.task()] -= d.quantity();
        space[search.dest[d.task()]] -= d.quantity();
        delivered[search.rank[d.task()]] += d.quantity();
        taskReady[d.task()] = search.nextDispatch(clock);
      }
    }
  }

  private static final Comparator<Schedule> ORDER = (a, b) -> {
    int coverage = Arrays.compare(b.delivered, a.delivered);
    if (coverage != 0) return coverage;
    int cost = Long.compare(a.cost, b.cost);
    return cost != 0 ? cost : Long.compare(a.sequence, b.sequence);
  };

  private static final class Search {
    final PlanningInput input;
    final TravelTimeCalculator travel;
    final List<StationSnapshot> stations;
    final List<TaskInput> tasks;
    final List<TruckSnapshot> trucks;
    final int[] dest, rank;
    final long[] deadlines;
    // 分别保留不同出车次数的候选，兼顾多站配送、并行出车和空站补车。
    record Group(int trips, int reliefTrips) implements Comparable<Group> {
      public int compareTo(Group other) {
        int c = Integer.compare(trips, other.trips);
        return c == 0 ? Integer.compare(reliefTrips, other.reliefTrips) : c;
      }
    }
    final Map<Group, TreeSet<Schedule>> next = new TreeMap<>();
    long sequence;

    Search(PlanningInput input) {
      this.input = input;
      travel = input.travelTime();
      stations = input.stations().stream().sorted(Comparator.comparing(StationSnapshot::stationCode)).toList();
      trucks = input.trucks().stream().sorted(Comparator.comparing(TruckSnapshot::truckCode)).toList();
      tasks = prioritize(input.simNow(), input.tasks());
      Map<String, Integer> indices = new HashMap<>();
      for (int i = 0; i < stations.size(); i++) indices.put(stations.get(i).stationCode(), i);
      dest = tasks.stream().mapToInt(t -> indices.get(t.destinationStationCode())).toArray();
      rank = tasks.stream().mapToInt(t -> priorityRank(input.simNow(), t)).toArray();
      deadlines = tasks.stream().mapToLong(t -> t.deadline() == null ? Long.MAX_VALUE : seconds(t.deadline())).toArray();
    }

    long seconds(Instant time) { return Duration.between(input.simNow(), time).getSeconds(); }

    long nextDispatch(long finish) {
      long phase = Math.floorMod(input.simNow().getEpochSecond(), 60);
      return Math.ceilDiv(finish + phase, 60) * 60 - phase;
    }

    String node(int task) { return stations.get(dest[task]).nodeId(); }

    long distance(String a, String b) { return input.distances().distanceM(a, b).orElse(-1); }

    PlanResult solve() {
      Schedule best = new Schedule(this);
      List<Schedule> frontier = List.of(best);
      while (!frontier.isEmpty()) {
        next.clear();
        for (Schedule s : frontier) {
          if (s.quota <= 0 || Arrays.stream(s.remaining).sum() == 0) continue;
          // 每层增加一个卸车站。延长最后一趟时，从该趟出发前重新核算装载和时间。
          if (s.last != null) {
            Run run = s.last;
            int capacity = Math.min(s.parent.quota,
                Math.min(s.parent.supply[run.pickup()], trucks.get(run.truck()).capacity()));
            if (run.quantity() < capacity) extend(s.parent, run, node(run.lastTask()), capacity);
          }
          for (int v = 0; v < trucks.size(); v++) {
            for (int p = 0; p < stations.size(); p++) {
              int capacity = Math.min(s.quota, Math.min(s.supply[p], trucks.get(v).capacity()));
              if (capacity <= 0) continue;
              String pickup = stations.get(p).nodeId();
              long empty = distance(s.locations[v], pickup);
              if (empty < 0) continue;
              Run start = new Run(v, p, s.truckReady[v], empty, travel.drivingSeconds(empty),
                  List.of(), 0, 0, 0);
              extend(s, start, pickup, capacity);
            }
          }
        }
        List<Schedule> candidates = new ArrayList<>();
        for (TreeSet<Schedule> group : next.values()) {
          if (ORDER.compare(group.first(), best) < 0) best = group.first();
          candidates.addAll(group.stream().limit(Math.max(1, BEAM_WIDTH / next.size())).toList());
        }
        frontier = candidates;
      }
      return result(best);
    }

    // 每个停靠点单独使用最短路连接，允许进入末端站点再返回干道。
    void extend(Schedule s, Run run, String from, int capacity) {
      for (int i = 0; i < tasks.size(); i++) {
        if (s.remaining[i] <= 0 || dest[i] == run.pickup() || s.space[dest[i]] <= 0) continue;
        long depart = Math.max(run.depart(), s.taskReady[i]);
        if (depart >= deadlines[i]) continue;
        if (!run.drops().isEmpty() && (depart != run.depart() || containsStation(run, dest[i]))) continue;
        // 同一批次的独立车辆只按一个顺序展开，避免重复排列。
        if (s.last != null) {
          Run prev = s.last;
          if (depart < prev.depart() || (depart == prev.depart() && run.truck() <= prev.truck())) continue;
        }
        long meters = distance(from, node(i));
        if (meters < 0) continue;
        long drive = travel.drivingSeconds(meters);
        int limit = Math.min(capacity - run.quantity(), Math.min(s.remaining[i], s.space[dest[i]]));
        long clock = depart + run.emptySeconds() + travel.loadSeconds(run.quantity());
        for (Drop d : run.drops()) {
          clock += d.drivingSeconds() + travel.unloadSeconds(d.quantity());
          if (deadlines[d.task()] != Long.MAX_VALUE) {
            limit = (int) Math.min(limit, (deadlines[d.task()] - clock) / travel.loadSecondsPerBike());
          }
        }
        long fixed = clock + drive;
        if (fixed > deadlines[i]) continue;
        int handling = travel.loadSecondsPerBike() + travel.unloadSecondsPerBike();
        if (deadlines[i] != Long.MAX_VALUE) {
          limit = (int) Math.min(limit, (deadlines[i] - fixed) / handling);
        }
        if (limit <= 0) continue;
        // 空站同时比较先恢复借车、下一趟满载补足，以及本趟尽量多送。
        int residual = s.remaining[i] % trucks.get(run.truck()).capacity();
        if (run.drops().isEmpty() && firstAtEmpty(s, i) && residual > 0 && residual < limit) {
          consider(s, new Run(run.truck(), run.pickup(), depart, run.emptyMeters(), run.emptySeconds(),
              List.of(new Drop(i, residual, drive)), residual, meters, fixed + (long) handling * residual));
        }
        List<Drop> drops = new ArrayList<>(run.drops());
        drops.add(new Drop(i, limit, drive));
        Run candidate = new Run(run.truck(), run.pickup(), depart, run.emptyMeters(), run.emptySeconds(),
            drops, run.quantity() + limit, run.loadedMeters() + meters, fixed + (long) handling * limit);
        consider(s, candidate);
      }
    }

    boolean containsStation(Run run, int station) {
      for (Drop drop : run.drops()) if (dest[drop.task()] == station) return true;
      return false;
    }

    boolean firstAtEmpty(Schedule s, int task) {
      StationSnapshot station = stations.get(dest[task]);
      return s.space[dest[task]] == station.capacity();
    }

    boolean isRelief(Schedule s, Run run) {
      int task = run.drops().getFirst().task();
      return firstAtEmpty(s, task) && run.quantity() <= s.remaining[task] % trucks.get(run.truck()).capacity();
    }

    void consider(Schedule s, Run run) {
      // 先比较各级按期送达量，再按全车队行驶时间、空驶、出车次数和缺车等待时间计费。
      long finish = run.depart() + run.emptySeconds() + travel.loadSeconds(run.quantity());
      long waiting = 0;
      for (Drop d : run.drops()) {
        finish += d.drivingSeconds() + travel.unloadSeconds(d.quantity());
        waiting += finish * d.quantity();
        if (firstAtEmpty(s, d.task())) waiting += finish * stations.get(dest[d.task()]).capacity();
      }
      long drive = finish - run.depart() - travel.loadSeconds(run.quantity()) - travel.unloadSeconds(run.quantity());
      long cost = s.cost + DRIVER_WEIGHT * (drive + TRIP_OVERHEAD_SECONDS)
          + EMPTY_WEIGHT * run.emptySeconds() + waiting
          + DRIVER_WEIGHT * Math.max(0, finish - s.makespan);
      Group key = new Group(s.trips + 1, s.reliefTrips + (isRelief(s, run) ? 1 : 0));
      TreeSet<Schedule> group = next.computeIfAbsent(key, k -> new TreeSet<>(ORDER));
      if (group.size() == BEAM_WIDTH) {
        Schedule worst = group.last();
        int comparison = 0;
        for (int k = 0; k < 4 && comparison == 0; k++) {
          int qty = s.delivered[k];
          for (Drop d : run.drops()) if (rank[d.task()] == k) qty += d.quantity();
          comparison = Integer.compare(qty, worst.delivered[k]);
        }
        if (comparison < 0 || (comparison == 0 && cost >= worst.cost)) return;
        group.pollLast();
      }
      group.add(new Schedule(s, run, this, cost, sequence++));
    }

    PlannedTrip materialize(Schedule parent, Run run) {
      String from = stations.get(run.pickup()).nodeId();
      ShortestPath empty = input.distances().path(parent.locations[run.truck()], from).orElseThrow();
      List<String> nodes = new ArrayList<>(List.of(from));
      List<Integer> lengths = new ArrayList<>();
      List<PlannedStop> stops = new ArrayList<>();
      Instant depart = input.simNow().plusSeconds(run.depart());
      Instant clock = depart.plusSeconds(run.emptySeconds() + travel.loadSeconds(run.quantity()));
      for (Drop drop : run.drops()) {
        ShortestPath path = input.distances().path(from, node(drop.task())).orElseThrow();
        nodes.addAll(path.nodeIds().subList(1, path.nodeIds().size()));
        lengths.addAll(path.edgeLengthsM());
        Instant arrival = clock.plusSeconds(drop.drivingSeconds());
        clock = arrival.plusSeconds(travel.unloadSeconds(drop.quantity()));
        TaskInput task = tasks.get(drop.task());
        stops.add(new PlannedStop(task.taskId(), task.destinationStationCode(), drop.quantity(), arrival, clock));
        from = node(drop.task());
      }
      return new PlannedTrip(trucks.get(run.truck()).truckCode(), stations.get(run.pickup()).stationCode(),
          depart, empty, new ShortestPath(nodes, lengths, run.loadedMeters()), List.copyOf(stops));
    }

    PlanResult result(Schedule best) {
      List<PlannedTrip> now = new ArrayList<>(), later = new ArrayList<>();
      Map<String, Integer> stock = new TreeMap<>();
      stations.forEach(s -> stock.put(s.stationCode(), s.onHand()));
      Map<String, Integer> immediate = new HashMap<>(), estimated = new HashMap<>();
      List<Schedule> chain = new ArrayList<>();
      for (Schedule s = best; s.last != null; s = s.parent) chain.add(s);
      long distance = 0;
      for (Schedule step : chain.reversed()) {
        Run run = step.last;
        PlannedTrip trip = materialize(step.parent, run);
        (run.depart() == 0 ? now : later).add(trip);
        distance += trip.totalDistanceM();
        stock.merge(trip.pickupStationCode(), -trip.quantity(), Integer::sum);
        for (PlannedStop stop : trip.stops()) {
          stock.merge(stop.destinationStationCode(), stop.quantity(), Integer::sum);
          (run.depart() == 0 ? immediate : estimated).merge(stop.taskId(), stop.quantity(), Integer::sum);
        }
      }
      List<TaskOutcome> outcomes = new ArrayList<>();
      for (TaskInput task : input.tasks()) {
        int first = immediate.getOrDefault(task.taskId(), 0);
        int future = estimated.getOrDefault(task.taskId(), 0);
        int gap = task.remainingGap() - first - future;
        String reason = null;
        if (gap > 0) {
          if (task.deadline() != null && !task.deadline().isAfter(input.simNow())) reason = "任务已超过截止时间";
          else if (best.quota == 0) reason = "本周期调度辆数已达上限";
          else if (task.deadline() != null) reason = "当前运力和库存无法在截止前补齐";
          else reason = "当前运力、可调库存或目的站空位不足";
        }
        outcomes.add(new TaskOutcome(task.taskId(), first, future, gap, reason));
      }
      return new PlanResult(List.copyOf(now), List.copyOf(later), stock, outcomes, distance,
          input.cycleBikesLimit() - best.quota);
    }
  }

  public enum TaskKind { PRE_DISPATCH, HIGH, LOW }

  public record PlanningInput(Instant simNow, List<StationSnapshot> stations, DistanceMatrix distances,
      List<TaskInput> tasks, List<TruckSnapshot> trucks, int cycleBikesLimit, TravelTimeCalculator travelTime) {}

  public record StationSnapshot(String stationCode, String nodeId, String areaCode, int onHand,
      int reservedOut, int reservedIn, int effectiveTarget, int capacity) {
    public int availableSupply() { return Math.max(0, onHand - reservedOut - effectiveTarget); }
  }

  public record TruckSnapshot(String truckCode, String nodeId, String areaCode, int capacity, Instant availableAt) {}
  public record TaskInput(String taskId, String destinationStationCode, TaskKind kind, int remainingGap,
      Instant createdAt, Instant deadline) {}
  public record PlannedTrip(String truckCode, String pickupStationCode, Instant departAt,
      ShortestPath deadheadPath, ShortestPath loadedPath, List<PlannedStop> stops) {
    public int quantity() { return stops.stream().mapToInt(PlannedStop::quantity).sum(); }
    public long totalDistanceM() { return deadheadPath.distanceM() + loadedPath.distanceM(); }
    public Instant finishAt() { return stops.getLast().finishAt(); }
  }
  public record PlannedStop(String taskId, String destinationStationCode, int quantity,
      Instant arriveAt, Instant finishAt) {}
  public record TaskOutcome(String taskId, int immediateQuantity, int estimatedQuantity, int unmetQuantity,
      String reason) {}
  public record PlanResult(List<PlannedTrip> immediateTrips, List<PlannedTrip> estimatedTrips,
      Map<String, Integer> projectedOnHand, List<TaskOutcome> taskOutcomes, long totalDistanceM, int totalBikes) {}
}
