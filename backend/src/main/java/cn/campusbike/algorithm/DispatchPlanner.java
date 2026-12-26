package cn.campusbike.algorithm;

import cn.campusbike.algorithm.ShortestPathSolver.DistanceMatrix;
import cn.campusbike.algorithm.ShortestPathSolver.ShortestPath;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;

/**
 * 校园单车贪心多趟与沿途合趟调度算法。
 *
 * <p>核心思路：
 * <ol>
 *   <li>四级任务排序：临近截止（10 分钟内）预调度 &gt; 紧急缺口(HIGH) &gt; 常规预调度 &gt; 普通补车(LOW)。
 *   <li>单趟贪心选优：枚举所有有余量的供车站和可用调度车，综合空驶+载货最短路与装卸时长，
 *       按“最早完成时间 → 最短总里程 → 本片区优先 → 车号 → 供车站号”选择最优单趟。
 *   <li>沿途顺路合趟：若调度车仍有剩余载重，且后续任务的终点恰好位于当前载货最短路径上（或其最短路延长线上），
 *       则合并为同一趟多站卸车，显著减少空驶里程。
 * </ol>
 */
public final class DispatchPlanner {

  private static final Duration NEAR_DEADLINE = Duration.ofMinutes(10);
  public static final int DEFAULT_MAX_CYCLE_BIKES = 120;

  private static final Comparator<Candidate> CANDIDATE_ORDER =
      Comparator.comparing((Candidate c) -> c.trip.finishAt())
          .thenComparingLong(c -> c.trip.totalDistanceM())
          .thenComparing(Candidate::sameArea, Comparator.reverseOrder())
          .thenComparing(c -> c.trip.truckCode())
          .thenComparing(c -> c.trip.pickupStationCode());

  /** 执行两阶段规划：阶段一生成当前空闲车辆可立即出发的趟次，阶段二估算后续多趟补齐方案。 */
  public PlanResult plan(PlanningInput input) {
    if (input == null) {
      throw new IllegalArgumentException("规划输入不能为空");
    }
    PlanningSession session = new PlanningSession(input);
    session.schedule(true);
    session.schedule(false);
    return session.toResult();
  }

  /** 对任务按四级优先级排序并过滤已过期或零缺口任务。 */
  public static List<TaskInput> prioritize(Instant simNow, List<TaskInput> tasks) {
    return tasks.stream()
        .filter(t -> t.remainingGap() > 0 && !isExpired(simNow, t))
        .sorted(
            Comparator.comparingInt((TaskInput t) -> priorityRank(simNow, t))
                .thenComparing(
                    t -> t.kind() == TaskKind.PRE_DISPATCH ? t.deadline() : Instant.MIN)
                .thenComparing(Comparator.comparingInt(TaskInput::remainingGap).reversed())
                .thenComparing(
                    t -> t.kind() == TaskKind.PRE_DISPATCH ? Instant.MIN : t.createdAt())
                .thenComparing(TaskInput::taskId))
        .toList();
  }

  private static boolean isExpired(Instant simNow, TaskInput task) {
    return task.deadline() != null && !simNow.isBefore(task.deadline());
  }

  private static int priorityRank(Instant simNow, TaskInput task) {
    return switch (task.kind()) {
      case PRE_DISPATCH ->
          Duration.between(simNow, task.deadline()).compareTo(NEAR_DEADLINE) <= 0 ? 1 : 3;
      case HIGH -> 2;
      case LOW -> 4;
    };
  }

  private static final class PlanningSession {
    private final PlanningInput input;
    private final TravelTimeCalculator travel;
    private final Map<String, StationStock> stations = new TreeMap<>();
    private final Map<String, VehicleState> trucks = new TreeMap<>();
    private final Map<String, DemandState> demands = new TreeMap<>();
    private final List<PlannedTrip> immediateTrips = new ArrayList<>();
    private final List<PlannedTrip> estimatedTrips = new ArrayList<>();
    private int remainingQuota;

    PlanningSession(PlanningInput input) {
      this.input = input;
      this.travel = input.travelTime();
      this.remainingQuota = input.cycleBikesLimit();
      for (StationSnapshot s : input.stations()) {
        stations.put(s.stationCode(), new StationStock(s));
      }
      for (TruckSnapshot t : input.trucks()) {
        trucks.put(t.truckCode(), new VehicleState(t));
      }
      for (TaskInput task : input.tasks()) {
        StationStock dest = stations.get(task.destinationStationCode());
        if (dest == null) {
          throw new IllegalArgumentException("未知目的站点: " + task.destinationStationCode());
        }
        demands.put(task.taskId(), new DemandState(task, dest, input.simNow()));
      }
    }

    void schedule(boolean immediateOnly) {
      List<TaskInput> active = demands.values().stream().map(DemandState::remainingTask).toList();
      List<DemandState> queue =
          prioritize(input.simNow(), active).stream()
              .map(t -> demands.get(t.taskId()))
              .toList();

      for (int i = 0; i < queue.size(); i++) {
        DemandState demand = queue.get(i);
        while (demand.canSchedule(immediateOnly)) {
          Candidate best = selectBestSingle(demand, immediateOnly);
          if (best == null) {
            break;
          }
          // 尝试将后续顺路任务合并进同一趟车
          PlannedTrip merged = combineEnRoute(best, queue.subList(i + 1, queue.size()), immediateOnly);
          commitTrip(best, merged, immediateOnly);
        }
      }
    }

    private Candidate selectBestSingle(DemandState demand, boolean immediateOnly) {
      if (remainingQuota <= 0) {
        demand.failureReason = "本周期调度辆数已达上限";
        return null;
      }
      int wanted = demand.fittableAtDestination();
      if (wanted <= 0) {
        demand.failureReason = "目的站点剩余空位不足";
        return null;
      }
      List<VehicleState> available =
          trucks.values().stream()
              .filter(v -> !immediateOnly || !v.availableAt.isAfter(input.simNow()))
              .toList();
      if (available.isEmpty()) {
        demand.failureReason = "当前没有空闲可用的调度车";
        return null;
      }

      demand.failureReason = "周边站点暂无可调出的富余单车";
      Candidate best = null;
      for (StationStock pickup : stations.values()) {
        if (pickup == demand.destination || pickup.supply <= 0) {
          continue;
        }
        Optional<ShortestPath> loadedOpt =
            input.distances().path(pickup.snapshot.nodeId(), demand.destination.snapshot.nodeId());
        if (loadedOpt.isEmpty()) {
          continue;
        }
        int allowed = Math.min(wanted, Math.min(pickup.supply, remainingQuota));
        for (VehicleState vehicle : available) {
          Candidate cand = tryCandidate(demand, pickup, vehicle, loadedOpt.get(), allowed);
          if (cand != null && (best == null || CANDIDATE_ORDER.compare(cand, best) < 0)) {
            best = cand;
          }
        }
      }
      return best;
    }

    private Candidate tryCandidate(
        DemandState demand,
        StationStock pickup,
        VehicleState vehicle,
        ShortestPath loaded,
        int allowed) {
      Optional<ShortestPath> deadheadOpt =
          input.distances().path(vehicle.nodeId, pickup.snapshot.nodeId());
      if (deadheadOpt.isEmpty()) {
        return null;
      }
      Instant departAt = later(demand.availableAt, later(input.simNow(), vehicle.availableAt));
      ShortestPath deadhead = deadheadOpt.get();
      int qty = Math.min(allowed, vehicle.snapshot.capacity());
      TravelTimeCalculator.Fit fit =
          travel.fit(departAt, deadhead.distanceM(), loaded.distanceM(), qty, demand.task.deadline());
      if (!fit.feasible()) {
        demand.failureReason = "距离事件截止时间不足，无法按时送达";
        return null;
      }
      Instant arriveAt = fit.finishAt().minusSeconds(travel.unloadSeconds(fit.quantity()));
      PlannedStop stop =
          new PlannedStop(
              demand.task.taskId(),
              demand.destination.snapshot.stationCode(),
              fit.quantity(),
              arriveAt,
              fit.finishAt());
      PlannedTrip trip =
          new PlannedTrip(
              vehicle.snapshot.truckCode(),
              pickup.snapshot.stationCode(),
              departAt,
              deadhead,
              loaded,
              List.of(stop));
      boolean sameArea =
          vehicle.snapshot.areaCode() != null
              && vehicle.snapshot.areaCode().equals(pickup.snapshot.areaCode());
      return new Candidate(pickup, vehicle, trip, sameArea);
    }

    /** 沿途合趟：在不增加绕路且不违背截止时间的前提下，把后续顺路任务并入同一趟次。 */
    private PlannedTrip combineEnRoute(
        Candidate candidate, List<DemandState> remaining, boolean immediateOnly) {
      PlannedTrip trip = candidate.trip;
      int maxLoad =
          Math.min(
              candidate.vehicle.snapshot.capacity(),
              Math.min(candidate.pickup.supply, remainingQuota));
      for (DemandState next : remaining) {
        if (!next.canSchedule(immediateOnly)) {
          continue;
        }
        int qty = next.fittableAtDestination();
        if (qty <= 0) {
          continue;
        }
        if (next.availableAt.isAfter(trip.departAt()) || qty > maxLoad - trip.quantity()) {
          break;
        }
        PlannedTrip merged = tryAddStop(trip, next, qty);
        if (merged == null) {
          break;
        }
        trip = merged;
      }
      return trip;
    }

    private PlannedTrip tryAddStop(PlannedTrip trip, DemandState next, int qty) {
      ShortestPath route = trip.loadedPath();
      String nextNode = next.destination.snapshot.nodeId();
      int nextIdx = route.nodeIds().indexOf(nextNode);
      if (nextIdx < 0) {
        // 若新站点不在现有路径中，则检查“取车站 -> 新站点”的最短路是否以当前载货路径为前缀
        Optional<ShortestPath> extended =
            input.distances().path(route.nodeIds().getFirst(), nextNode);
        if (extended.isEmpty() || !startsWith(extended.get(), route)) {
          return null;
        }
        route = extended.get();
        nextIdx = route.nodeIds().size() - 1;
      }
      if (nextIdx == 0) {
        return null;
      }

      // 按沿途节点索引重新排序停靠点，并重算每个停靠点的到达与卸车完成时刻
      Map<Integer, List<DropEntry>> drops = new TreeMap<>();
      for (PlannedStop stop : trip.stops()) {
        DemandState prior = demands.get(stop.taskId());
        if (prior.task.taskId().equals(next.task.taskId())) {
          return null;
        }
        int priorIdx = route.nodeIds().indexOf(prior.destination.snapshot.nodeId());
        drops.computeIfAbsent(priorIdx, k -> new ArrayList<>()).add(new DropEntry(prior, stop.quantity()));
      }
      drops.computeIfAbsent(nextIdx, k -> new ArrayList<>()).add(new DropEntry(next, qty));

      Instant clock =
          trip.departAt()
              .plusSeconds(travel.drivingSeconds(trip.deadheadPath().distanceM()))
              .plusSeconds(travel.loadSeconds(trip.quantity() + qty));
      int prevIdx = 0;
      List<PlannedStop> timedStops = new ArrayList<>();
      for (var entry : drops.entrySet()) {
        int idx = entry.getKey();
        long segM = 0;
        for (int e = prevIdx; e < idx; e++) {
          segM += route.edgeLengthsM().get(e);
        }
        Instant arriveAt = clock.plusSeconds(travel.drivingSeconds(segM));
        int nodeUnloadQty = entry.getValue().stream().mapToInt(DropEntry::quantity).sum();
        Instant finishAt = arriveAt.plusSeconds(travel.unloadSeconds(nodeUnloadQty));
        for (DropEntry drop : entry.getValue()) {
          Instant dl = drop.demand.task.deadline();
          if (dl != null && finishAt.isAfter(dl)) {
            return null;
          }
          timedStops.add(
              new PlannedStop(
                  drop.demand.task.taskId(),
                  drop.demand.destination.snapshot.stationCode(),
                  drop.quantity,
                  arriveAt,
                  finishAt));
        }
        clock = finishAt;
        prevIdx = idx;
      }
      return new PlannedTrip(
          trip.truckCode(),
          trip.pickupStationCode(),
          trip.departAt(),
          trip.deadheadPath(),
          route,
          timedStops);
    }

    private void commitTrip(Candidate candidate, PlannedTrip trip, boolean immediateOnly) {
      (immediateOnly ? immediateTrips : estimatedTrips).add(trip);
      int qty = trip.quantity();
      remainingQuota -= qty;
      candidate.pickup.supply -= qty;
      candidate.pickup.onHand -= qty;
      Instant finishAt = trip.finishAt();
      candidate.vehicle.nodeId = trip.loadedPath().nodeIds().getLast();
      candidate.vehicle.availableAt = finishAt;
      for (PlannedStop stop : trip.stops()) {
        DemandState demand = demands.get(stop.taskId());
        demand.gap -= stop.quantity();
        if (immediateOnly) {
          demand.immediateQty += stop.quantity();
        }
        demand.availableAt = finishAt;
        demand.destination.space -= stop.quantity();
        demand.destination.onHand += stop.quantity();
      }
    }

    PlanResult toResult() {
      estimatedTrips.sort(Comparator.comparing(PlannedTrip::departAt));
      Map<String, Integer> projected = new TreeMap<>();
      stations.forEach((code, stock) -> projected.put(code, stock.onHand));
      List<TaskOutcome> outcomes = demands.values().stream().map(DemandState::outcome).toList();
      long totalDist =
          immediateTrips.stream().mapToLong(PlannedTrip::totalDistanceM).sum()
              + estimatedTrips.stream().mapToLong(PlannedTrip::totalDistanceM).sum();
      return new PlanResult(
          List.copyOf(immediateTrips),
          List.copyOf(estimatedTrips),
          projected,
          outcomes,
          totalDist,
          input.cycleBikesLimit() - remainingQuota);
    }
  }

  private static boolean startsWith(ShortestPath route, ShortestPath prefix) {
    int count = prefix.nodeIds().size();
    return route.nodeIds().size() > count
        && route.nodeIds().subList(0, count).equals(prefix.nodeIds());
  }

  private static Instant later(Instant a, Instant b) {
    return a.isAfter(b) ? a : b;
  }

  private record Candidate(
      StationStock pickup, VehicleState vehicle, PlannedTrip trip, boolean sameArea) {}

  private record DropEntry(DemandState demand, int quantity) {}

  private static final class StationStock {
    final StationSnapshot snapshot;
    int supply;
    int space;
    int onHand;

    StationStock(StationSnapshot snapshot) {
      this.snapshot = snapshot;
      this.supply = snapshot.availableSupply();
      this.space = Math.max(0, snapshot.capacity() - snapshot.onHand() - snapshot.reservedIn());
      this.onHand = snapshot.onHand();
    }
  }

  private static final class VehicleState {
    final TruckSnapshot snapshot;
    String nodeId;
    Instant availableAt;

    VehicleState(TruckSnapshot snapshot) {
      this.snapshot = snapshot;
      this.nodeId = snapshot.nodeId();
      this.availableAt = snapshot.availableAt();
    }
  }

  private static final class DemandState {
    final TaskInput task;
    final StationStock destination;
    int gap;
    int immediateQty;
    Instant availableAt;
    String failureReason;

    DemandState(TaskInput task, StationStock destination, Instant simNow) {
      this.task = task;
      this.destination = destination;
      this.gap = task.remainingGap();
      this.availableAt = simNow;
      if (isExpired(simNow, task)) {
        this.failureReason = "任务已超过截止时间";
      }
    }

    boolean canSchedule(boolean immediateOnly) {
      return gap > 0 && (!immediateOnly || immediateQty == 0);
    }

    int fittableAtDestination() {
      return Math.min(gap, destination.space);
    }

    TaskInput remainingTask() {
      return new TaskInput(
          task.taskId(),
          task.destinationStationCode(),
          task.kind(),
          gap,
          task.createdAt(),
          task.deadline());
    }

    TaskOutcome outcome() {
      return new TaskOutcome(
          task.taskId(),
          immediateQty,
          task.remainingGap() - gap - immediateQty,
          gap,
          gap == 0 ? null : failureReason);
    }
  }

  // ==================== 算法输入与输出模型 ====================

  public enum TaskKind {
    PRE_DISPATCH,
    HIGH,
    LOW
  }

  public record PlanningInput(
      Instant simNow,
      List<StationSnapshot> stations,
      DistanceMatrix distances,
      List<TaskInput> tasks,
      List<TruckSnapshot> trucks,
      int cycleBikesLimit,
      TravelTimeCalculator travelTime) {}

  public record StationSnapshot(
      String stationCode,
      String nodeId,
      String areaCode,
      int onHand,
      int reservedOut,
      int reservedIn,
      int effectiveTarget,
      int capacity) {

    /** 可供调出量 = max(0, 现存 - 预约调出 - 有效目标)。 */
    public int availableSupply() {
      return Math.max(0, onHand - reservedOut - effectiveTarget);
    }
  }

  public record TruckSnapshot(
      String truckCode, String nodeId, String areaCode, int capacity, Instant availableAt) {}

  public record TaskInput(
      String taskId,
      String destinationStationCode,
      TaskKind kind,
      int remainingGap,
      Instant createdAt,
      Instant deadline) {}

  public record PlannedTrip(
      String truckCode,
      String pickupStationCode,
      Instant departAt,
      ShortestPath deadheadPath,
      ShortestPath loadedPath,
      List<PlannedStop> stops) {

    public int quantity() {
      return stops.stream().mapToInt(PlannedStop::quantity).sum();
    }

    public long totalDistanceM() {
      return deadheadPath.distanceM() + loadedPath.distanceM();
    }

    public Instant finishAt() {
      return stops.getLast().finishAt();
    }
  }

  public record PlannedStop(
      String taskId,
      String destinationStationCode,
      int quantity,
      Instant arriveAt,
      Instant finishAt) {}

  public record TaskOutcome(
      String taskId,
      int immediateQuantity,
      int estimatedQuantity,
      int unmetQuantity,
      String reason) {}

  public record PlanResult(
      List<PlannedTrip> immediateTrips,
      List<PlannedTrip> estimatedTrips,
      Map<String, Integer> projectedOnHand,
      List<TaskOutcome> taskOutcomes,
      long totalDistanceM,
      int totalBikes) {}
}
