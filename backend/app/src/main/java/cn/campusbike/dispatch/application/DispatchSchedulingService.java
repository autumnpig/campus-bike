package cn.campusbike.dispatch.application;

import static cn.campusbike.campus.domain.ScenarioCatalog.STANDARD_TOTAL_INITIAL_BIKES;
import static cn.campusbike.planner.schedule.PlanningRequest.MAX_CYCLE_BIKES;
import static java.time.ZoneOffset.UTC;
import static java.util.stream.Collectors.toMap;

import cn.campusbike.campus.persistence.CampusEventMapper;
import cn.campusbike.campus.persistence.EventTargetEntity;
import cn.campusbike.campus.persistence.EventTargetMapper;
import cn.campusbike.campus.persistence.StationEntity;
import cn.campusbike.campus.persistence.StationMapper;
import cn.campusbike.campus.persistence.StationPolicyEntity;
import cn.campusbike.campus.persistence.StationPolicyMapper;
import cn.campusbike.campus.persistence.StationQuery;
import cn.campusbike.campus.persistence.StationSortColumn;
import cn.campusbike.dispatch.domain.DemandRules;
import cn.campusbike.dispatch.domain.EventWindow;
import cn.campusbike.dispatch.persistence.DispatchPlanEntity;
import cn.campusbike.dispatch.persistence.DispatchPlanMapper;
import cn.campusbike.dispatch.persistence.DispatchTaskEntity;
import cn.campusbike.dispatch.persistence.DispatchTaskMapper;
import cn.campusbike.dispatch.persistence.DispatchTripEntity;
import cn.campusbike.dispatch.persistence.DispatchTripMapper;
import cn.campusbike.dispatch.persistence.ExecutionBatchEntity;
import cn.campusbike.dispatch.persistence.ExecutionBatchMapper;
import cn.campusbike.dispatch.persistence.TripAllocationEntity;
import cn.campusbike.dispatch.persistence.TripAllocationMapper;
import cn.campusbike.http.ApiException;
import cn.campusbike.http.ErrorCode;
import cn.campusbike.http.IdempotencyGuard;
import cn.campusbike.http.OperationLogEntity;
import cn.campusbike.http.OperationLogMapper;
import cn.campusbike.inventory.application.InventoryService;
import cn.campusbike.inventory.persistence.DispatchTruckEntity;
import cn.campusbike.inventory.persistence.DispatchTruckMapper;
import cn.campusbike.inventory.persistence.StationInventoryEntity;
import cn.campusbike.inventory.persistence.StationInventoryMapper;
import cn.campusbike.planner.graph.DistanceMatrix;
import cn.campusbike.planner.graph.ShortestPath;
import cn.campusbike.planner.schedule.DispatchPlan;
import cn.campusbike.planner.schedule.DispatchPlanner;
import cn.campusbike.planner.schedule.DispatchTask;
import cn.campusbike.planner.schedule.PlanningRequest;
import cn.campusbike.planner.schedule.TaskPrioritizer;
import cn.campusbike.planner.schedule.TravelTimeCalculator;
import cn.campusbike.reporting.persistence.ReportingQueryMapper;
import cn.campusbike.simulation.persistence.SimulationRunEntity;
import cn.campusbike.simulation.persistence.SimulationRunMapper;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Function;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.http.HttpMethod;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class DispatchSchedulingService {
  private static final int SECONDS_PER_MINUTE = 60;
  private static final int MAX_CLAIM_ATTEMPTS = 3;
  private static final String MANUAL_REQUEST = "DISPATCH_MANUAL_REQUEST";
  private static final String MANUAL_RESULT = "DISPATCH_MANUAL_RESULT";
  private static final String CYCLE_RESULT = "DISPATCH_CYCLE_RESULT";
  private static final TravelTimeCalculator TRAVEL = TravelTimeCalculator.defaults();
  private static final Comparator<EffectiveEvent> EVENT_ORDER =
      Comparator.comparing((EffectiveEvent event) -> event.window().deadline())
          .thenComparingLong(event -> event.window().eventId());

  private final SimulationRunMapper runs;
  private final StationMapper stations;
  private final StationPolicyMapper policies;
  private final CampusEventMapper events;
  private final EventTargetMapper eventTargets;
  private final StationInventoryMapper stocks;
  private final DispatchTruckMapper trucks;
  private final DispatchTaskMapper tasks;
  private final DispatchPlanMapper plans;
  private final DispatchTripMapper trips;
  private final TripAllocationMapper allocations;
  private final ExecutionBatchMapper batches;
  private final ReportingQueryMapper reporting;
  private final OperationLogMapper logs;
  private final InventoryService inventory;
  private final CampusRoadMatrixProvider roads;
  private final IdempotencyGuard idempotency;
  private final ObjectMapper json;
  private final JdbcTemplate jdbc;
  private final ApplicationEventPublisher diagnostics;
  private final TransactionTemplate snapshotTransaction;
  private final TransactionTemplate claimTransaction;
  private final DispatchPlanner planner = new DispatchPlanner();

  public DispatchSchedulingService(
      SimulationRunMapper runs,
      StationMapper stations,
      StationPolicyMapper policies,
      CampusEventMapper events,
      EventTargetMapper eventTargets,
      StationInventoryMapper stocks,
      DispatchTruckMapper trucks,
      DispatchTaskMapper tasks,
      DispatchPlanMapper plans,
      DispatchTripMapper trips,
      TripAllocationMapper allocations,
      ExecutionBatchMapper batches,
      ReportingQueryMapper reporting,
      OperationLogMapper logs,
      InventoryService inventory,
      CampusRoadMatrixProvider roads,
      IdempotencyGuard idempotency,
      ObjectMapper json,
      JdbcTemplate jdbc,
      ApplicationEventPublisher diagnostics,
      PlatformTransactionManager transactions) {
    this.runs = runs;
    this.stations = stations;
    this.policies = policies;
    this.events = events;
    this.eventTargets = eventTargets;
    this.stocks = stocks;
    this.trucks = trucks;
    this.tasks = tasks;
    this.plans = plans;
    this.trips = trips;
    this.allocations = allocations;
    this.batches = batches;
    this.reporting = reporting;
    this.logs = logs;
    this.inventory = inventory;
    this.roads = roads;
    this.idempotency = idempotency;
    this.json = json;
    this.jdbc = jdbc;
    this.diagnostics = diagnostics;
    snapshotTransaction = new TransactionTemplate(transactions);
    snapshotTransaction.setReadOnly(true);
    snapshotTransaction.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
    claimTransaction = new TransactionTemplate(transactions);
    claimTransaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
  }

  /** 由 DISPATCH 阶段在分钟边界调用，返回本分钟已经提交的方案或本次未认领的原因。 */
  public Result scheduleCycle(long runId, long cycleNo, LocalDateTime simAt, long modeEpoch) {
    if (TransactionSynchronizationManager.isActualTransactionActive()) {
      throw new IllegalStateException("排程入口必须在调用方事务之外执行");
    }
    if (simAt.getSecond() != 0 || simAt.getNano() != 0 || cycleNo != cycleOf(simAt)) {
      throw new ApiException(ErrorCode.INVALID_ARGUMENT, "派车周期必须对应 UTC 仿真分钟边界");
    }
    var cycle = new Cycle(runId, cycleNo, simAt, modeEpoch);
    for (int attempt = 0; attempt < MAX_CLAIM_ATTEMPTS; attempt++) {
      var read = snapshotTransaction.execute(status -> read(cycle));
      if (read.result() != null) {
        return read.result();
      }
      var proposal = read.snapshot() == null ? null : propose(cycle, read.snapshot());
      try {
        return claimTransaction.execute(status -> claim(cycle, read.snapshot(), proposal));
      } catch (StaleClaim | DuplicateKeyException | PessimisticLockingFailureException conflict) {
        // 认领事务已回滚，下一次从当前轮次读取独立快照。
      }
    }
    return claimTransaction.execute(
        status -> {
          var run = runs.findActiveForUpdate();
          var existing = plans.findByRunIdAndCycleNo(runId, cycleNo);
          return existing != null
              ? result(existing)
              : rejected(cycle, run, ErrorCode.RESOURCE_CONFLICT);
        });
  }

  /** 持久化管理员授权，返回可通过 manualResult 查询的受理编号。空任务列表选择符合条件的任务。 */
  public ManualResult requestManual(
      long runId,
      long modeEpoch,
      List<Long> taskIds,
      TaskSource source,
      long adminId,
      String requestId,
      String idempotencyKey) {
    return acceptManual(
        runId, modeEpoch, taskIds, source, false, adminId, requestId, idempotencyKey);
  }

  /** 登记已由需求服务归并的作息补跑任务，供分钟边界统一认领。 */
  public ManualResult requestPreDispatch(
      long runId,
      long modeEpoch,
      List<Long> taskIds,
      TaskSource source,
      long adminId,
      String requestId,
      String idempotencyKey) {
    return acceptManual(
        runId, modeEpoch, taskIds, source, true, adminId, requestId, idempotencyKey);
  }

  public ManualResult manualResult(String requestId) {
    var entries = logs.findAllByRequestId(requestId);
    return entries.stream()
        .filter(
            entry -> MANUAL_REQUEST.equals(entry.action()) || MANUAL_RESULT.equals(entry.action()))
        .reduce((accepted, latest) -> latest)
        .map(
            entry ->
                new ManualResult(
                    entry.requestId(), entry.state(), entry.planId(), entry.resultCode()))
        .orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND));
  }

  private ManualResult acceptManual(
      long runId,
      long modeEpoch,
      List<Long> taskIds,
      TaskSource source,
      boolean preDispatch,
      long adminId,
      String requestId,
      String idempotencyKey) {
    if (requestId == null
        || requestId.isBlank()
        || requestId.length() > 64
        || (taskIds != null && taskIds.stream().anyMatch(id -> id == null || id <= 0))) {
      throw new ApiException(ErrorCode.INVALID_ARGUMENT);
    }
    var body =
        json.createObjectNode()
            .put("runId", runId)
            .put("modeEpoch", modeEpoch)
            .put("preDispatch", preDispatch)
            .put("source", source == null ? null : source.name());
    var ids = body.putArray("taskIds");
    if (taskIds != null) {
      taskIds.stream().distinct().sorted().forEach(ids::add);
    }
    var entry =
        idempotency.execute(
            adminId,
            idempotencyKey,
            HttpMethod.POST,
            "/dispatch/scheduling/manual",
            null,
            body,
            () -> {
              var run = runs.findActiveForUpdate();
              if (run == null || run.id() != runId || run.modeEpoch() != modeEpoch) {
                throw new ApiException(ErrorCode.STATE_CONFLICT);
              }
              if ("FAULTED".equals(run.clock())) {
                throw new ApiException(ErrorCode.INVARIANT_VIOLATION);
              }
              if (!"RUNNING".equals(run.clock())) {
                throw new ApiException(ErrorCode.STATE_CONFLICT);
              }
              audit(
                  run.id(),
                  run.simAt(),
                  adminId,
                  requestId,
                  MANUAL_REQUEST,
                  "MANUAL",
                  "ACCEPTED",
                  0,
                  null,
                  body);
              return requestId;
            });
    return manualResult(entry.responseReference());
  }

  private Read read(Cycle cycle) {
    var existing = plans.findByRunIdAndCycleNo(cycle.runId(), cycle.number());
    if (existing != null) {
      return new Read(result(existing), null);
    }
    var run = runs.findActive();
    if (validate(cycle, run) != null) {
      return new Read(null, null);
    }
    var requests = pendingRequests(cycle.runId());
    var waiting = tasks.findClaimCandidates(run.id());
    var fleet = fleet(run);
    var activeEvents = effectiveEvents(run.simAt());
    var definitions =
        stations
            .findPage(
                new StationQuery(null, null, StationSortColumn.ID, true, 0, Integer.MAX_VALUE))
            .stream()
            .collect(toMap(StationEntity::id, Function.identity()));
    var stationPolicies =
        policies.findAll().stream()
            .collect(toMap(StationPolicyEntity::stationId, Function.identity()));
    Map<String, StationView> stationViews = new TreeMap<>();
    for (var stock : stocks.findByRunId(run.id())) {
      var station = definitions.get(stock.stationId());
      var policy = stationPolicies.get(stock.stationId());
      var event = activeEvents.get(stock.stationId());
      stationViews.put(
          station.code(),
          new StationView(station, stock, policy.version(), target(station, policy, event), event));
    }
    return new Read(null, new Snapshot(run, requests, waiting, fleet, stationViews));
  }

  private Map<String, DispatchTruckEntity> fleet(SimulationRunEntity run) {
    return trucks.findIdleAvailable(run.id()).stream()
        .filter(truck -> truck.cargo() == 0 && !truck.availableAt().isAfter(run.simAt()))
        .collect(toMap(DispatchTruckEntity::code, Function.identity()));
  }

  private Proposal propose(Cycle cycle, Snapshot snapshot) {
    diagnostics.publishEvent(new PlanningStarted(cycle.runId(), cycle.number()));
    var stationViews =
        snapshot.stations().values().stream()
            .collect(toMap(view -> view.station().id(), Function.identity()));
    Map<Long, DispatchTaskEntity> eligible = new HashMap<>();
    var allCandidates = new ArrayList<DispatchTask>();
    for (var task : snapshot.waiting()) {
      var station = stationViews.get(task.stationId());
      if (station == null
          || task.cancelRequested()
          || task.truckId() != null
          || task.claimedPending() != 0
          || remaining(task) <= 0) {
        continue;
      }
      boolean manual = authorized(snapshot, task);
      if (!manual && !"AUTO".equals(snapshot.run().mode())) {
        continue;
      }
      boolean isComp = "COMPENSATE".equals(task.taskType());
      if (isComp) {
        if (task.pickupId() == null || !stationViews.containsKey(task.pickupId())) {
          continue;
        }
      } else if (task.pickupId() != null || !currentDemand(task, station)) {
        continue;
      }
      eligible.put(task.id(), task);
      allCandidates.add(
          new DispatchTask(
              taskKey(task.id()),
              station.station().code(),
              kind(task),
              remaining(task),
              task.simAt().toInstant(UTC),
              task.deadline() == null ? null : task.deadline().toInstant(UTC),
              (manual ? "MANUAL:" : "AUTO:") + cycle.modeEpoch()));
    }

    // 所有普通任务与反向补偿任务统一按四级优先级排序，避免低优先级普通任务抢占高优先级补偿任务的车辆或周期额度。
    var prioritized = TaskPrioritizer.prioritize(cycle.simAt().toInstant(UTC), allCandidates);
    DistanceMatrix distances = roads.distances(snapshot.run().sceneVersion());
    var prepared = new ArrayList<PreparedTrip>();
    var unmetReasons = new LinkedHashMap<Long, Integer>();
    var availableGap = new HashMap<String, Integer>();
    Map<String, DispatchTruckEntity> availableTrucks = new TreeMap<>(snapshot.trucks());
    Map<Long, Integer> addedReservedOut = new HashMap<>();
    Map<Long, Integer> addedReservedIn = new HashMap<>();
    int remainingQuota = MAX_CYCLE_BIKES;

    int index = 0;
    while (index < prioritized.size()) {
      DispatchTask head = prioritized.get(index);
      DispatchTaskEntity headEntity = eligible.get(Long.parseLong(head.taskId()));
      if ("COMPENSATE".equals(headEntity.taskType())) {
        remainingQuota =
            planSingleCompensationTask(
                cycle,
                snapshot,
                stationViews,
                distances,
                headEntity,
                availableTrucks,
                addedReservedOut,
                addedReservedIn,
                remainingQuota,
                prepared,
                unmetReasons);
        index++;
        continue;
      }

      // 将连续普通任务交由纯 Java planner 排程，保留同源同路合趟与多车贪心能力。
      var regularBatch = new ArrayList<DispatchTask>();
      while (index < prioritized.size()) {
        DispatchTask candidate = prioritized.get(index);
        DispatchTaskEntity entity = eligible.get(Long.parseLong(candidate.taskId()));
        if ("COMPENSATE".equals(entity.taskType())) {
          break;
        }
        int gap =
            availableGap.computeIfAbsent(
                candidate.destinationStationCode(), code -> snapshot.stations().get(code).gap());
        int quantity = Math.min(candidate.remainingGap(), gap);
        if (quantity > 0) {
          regularBatch.add(
              new DispatchTask(
                  candidate.taskId(),
                  candidate.destinationStationCode(),
                  candidate.kind(),
                  quantity,
                  candidate.createdAt(),
                  candidate.deadline(),
                  candidate.authorizationKey()));
          availableGap.put(candidate.destinationStationCode(), gap - quantity);
        }
        index++;
      }
      if (regularBatch.isEmpty()) {
        continue;
      }
      if (remainingQuota <= 0) {
        for (DispatchTask skipped : regularBatch) {
          unmetReasons.put(Long.parseLong(skipped.taskId()), ErrorCode.QUOTA_EXHAUSTED.code());
        }
        continue;
      }
      var stationInputs =
          snapshot.stations().values().stream()
              .map(
                  view ->
                      new PlanningRequest.StationSnapshot(
                          view.station().code(),
                          view.station().nodeCode(),
                          view.station().area(),
                          view.stock().onHand(),
                          view.stock().reservedOut()
                              + addedReservedOut.getOrDefault(view.station().id(), 0),
                          view.stock().reservedIn()
                              + addedReservedIn.getOrDefault(view.station().id(), 0),
                          view.target(),
                          view.station().capacity()))
              .toList();
      var plan =
          planner.plan(
              new PlanningRequest(
                  cycle.simAt().toInstant(UTC),
                  stationInputs,
                  distances,
                  regularBatch,
                  availableTrucks.values().stream()
                      .map(
                          truck ->
                              new PlanningRequest.TruckSnapshot(
                                  truck.code(),
                                  truck.nodeCode(),
                                  truck.area(),
                                  truck.capacity(),
                                  truck.availableAt().toInstant(UTC)))
                      .toList(),
                  remainingQuota,
                  TRAVEL));
      for (var trip : plan.claimableTrips()) {
        PreparedTrip preparedTrip = prepare(snapshot, trip);
        prepared.add(preparedTrip);
        availableTrucks.remove(preparedTrip.truck().code());
        remainingQuota -= trip.quantity();
        addedReservedOut.merge(preparedTrip.pickup().station().id(), trip.quantity(), Integer::sum);
        for (StopView stop : preparedTrip.stops()) {
          addedReservedIn.merge(stop.station().station().id(), stop.quantity(), Integer::sum);
        }
      }
      for (var outcome : plan.taskOutcomes()) {
        if (outcome.reason() != null) {
          unmetReasons.put(Long.parseLong(outcome.taskId()), outcome.reason().code());
        }
      }
    }

    int code =
        unmetReasons.values().stream().findFirst().orElse(ErrorCode.INSUFFICIENT_CAPACITY.code());
    if (prepared.isEmpty()
        && prioritized.isEmpty()
        && snapshot.waiting().stream()
            .anyMatch(task -> task.deadline() != null && !task.deadline().isAfter(cycle.simAt()))) {
      code = ErrorCode.INSUFFICIENT_TIME.code();
    }
    return new Proposal(List.copyOf(prepared), eligible, Map.copyOf(unmetReasons), code);
  }

  private int planSingleCompensationTask(
      Cycle cycle,
      Snapshot snapshot,
      Map<Long, StationView> stationViews,
      DistanceMatrix distances,
      DispatchTaskEntity task,
      Map<String, DispatchTruckEntity> availableTrucks,
      Map<Long, Integer> addedReservedOut,
      Map<Long, Integer> addedReservedIn,
      int remainingQuota,
      List<PreparedTrip> prepared,
      Map<Long, Integer> unmetReasons) {
    Instant simNow = cycle.simAt().toInstant(UTC);
    StationView pickup = stationViews.get(task.pickupId());
    StationView dest = stationViews.get(task.stationId());
    if (pickup == null || dest == null || pickup.station().id() == dest.station().id()) {
      unmetReasons.put(task.id(), ErrorCode.INVALID_ARGUMENT.code());
      return remainingQuota;
    }
    if (remainingQuota <= 0) {
      unmetReasons.put(task.id(), ErrorCode.QUOTA_EXHAUSTED.code());
      return remainingQuota;
    }
    // 反向补偿受来源站有效目标保护：可供量 = max(0, onHand - reservedOut - effectiveTarget)。
    int currentReservedOut =
        pickup.stock().reservedOut() + addedReservedOut.getOrDefault(pickup.station().id(), 0);
    int currentReservedIn =
        dest.stock().reservedIn() + addedReservedIn.getOrDefault(dest.station().id(), 0);
    int supply =
        DemandRules.availableSupply(pickup.target(), pickup.stock().onHand(), currentReservedOut);
    int slots = Math.max(0, dest.station().capacity() - dest.stock().onHand() - currentReservedIn);
    int maxQty = Math.min(remaining(task), Math.min(remainingQuota, Math.min(supply, slots)));
    if (maxQty <= 0) {
      unmetReasons.put(task.id(), ErrorCode.INSUFFICIENT_CAPACITY.code());
      return remainingQuota;
    }
    ShortestPath loadedPath =
        distances.path(pickup.station().nodeCode(), dest.station().nodeCode()).orElse(null);
    if (loadedPath == null) {
      unmetReasons.put(task.id(), ErrorCode.ROUTE_UNAVAILABLE.code());
      return remainingQuota;
    }
    if (availableTrucks.isEmpty()) {
      unmetReasons.put(task.id(), ErrorCode.INSUFFICIENT_CAPACITY.code());
      return remainingQuota;
    }

    Instant deadline = task.deadline() == null ? null : task.deadline().toInstant(UTC);
    CompensationCandidate best = null;
    boolean sawTimeFailure = false;
    boolean sawRouteFailure = false;
    for (DispatchTruckEntity truck : availableTrucks.values()) {
      ShortestPath deadheadPath =
          distances.path(truck.nodeCode(), pickup.station().nodeCode()).orElse(null);
      if (deadheadPath == null) {
        sawRouteFailure = true;
        continue;
      }
      int candidateQty = Math.min(maxQty, truck.capacity());
      Instant truckReady = truck.availableAt().toInstant(UTC);
      TravelTimeCalculator.Fit fit =
          TRAVEL.fit(
              simNow,
              truckReady,
              distances,
              truck.nodeCode(),
              pickup.station().nodeCode(),
              dest.station().nodeCode(),
              candidateQty,
              deadline);
      if (fit.quantity() <= 0) {
        sawTimeFailure = true;
        continue;
      }
      Instant departAt = simNow.isAfter(truckReady) ? simNow : truckReady;
      Instant pickupArriveAt =
          departAt.plusSeconds(TRAVEL.drivingSeconds(deadheadPath.distanceM()));
      Instant loadFinishAt =
          pickupArriveAt.plusSeconds((long) TRAVEL.loadSecondsPerBike() * fit.quantity());
      Instant unloadArriveAt =
          loadFinishAt.plusSeconds(TRAVEL.drivingSeconds(loadedPath.distanceM()));
      long totalDistanceM = deadheadPath.distanceM() + loadedPath.distanceM();
      boolean sameArea = Objects.equals(truck.area(), dest.station().area());
      CompensationCandidate candidate =
          new CompensationCandidate(
              truck,
              deadheadPath,
              loadedPath,
              fit.quantity(),
              departAt,
              unloadArriveAt,
              fit.finishAt(),
              totalDistanceM,
              sameArea);
      if (best == null || compareCompensationCandidate(candidate, best) < 0) {
        best = candidate;
      }
    }

    if (best == null) {
      int reasonCode =
          sawTimeFailure
              ? ErrorCode.INSUFFICIENT_TIME.code()
              : sawRouteFailure
                  ? ErrorCode.ROUTE_UNAVAILABLE.code()
                  : ErrorCode.INSUFFICIENT_CAPACITY.code();
      unmetReasons.put(task.id(), reasonCode);
      return remainingQuota;
    }

    boolean manual = authorized(snapshot, task);
    DispatchPlan.Trip trip =
        new DispatchPlan.Trip(
            best.truck().code(),
            pickup.station().code(),
            (manual ? "MANUAL:" : "AUTO:") + cycle.modeEpoch(),
            best.departAt(),
            best.deadheadPath(),
            best.loadedPath(),
            List.of(
                new DispatchPlan.Stop(
                    taskKey(task.id()),
                    dest.station().code(),
                    best.quantity(),
                    best.unloadArriveAt(),
                    best.finishAt())));
    prepared.add(prepare(snapshot, trip));
    availableTrucks.remove(best.truck().code());
    addedReservedOut.merge(pickup.station().id(), best.quantity(), Integer::sum);
    addedReservedIn.merge(dest.station().id(), best.quantity(), Integer::sum);
    return remainingQuota - best.quantity();
  }

  private static int compareCompensationCandidate(
      CompensationCandidate a, CompensationCandidate b) {
    int cmp = a.finishAt().compareTo(b.finishAt());
    if (cmp != 0) {
      return cmp;
    }
    cmp = Long.compare(a.totalDistanceM(), b.totalDistanceM());
    if (cmp != 0) {
      return cmp;
    }
    cmp = Boolean.compare(!a.sameArea(), !b.sameArea());
    if (cmp != 0) {
      return cmp;
    }
    return a.truck().code().compareTo(b.truck().code());
  }

  private Result claim(Cycle cycle, Snapshot snapshot, Proposal proposal) {
    var run = runs.findActiveForUpdate();
    var previous = plans.findByRunIdAndCycleNo(cycle.runId(), cycle.number());
    if (previous != null) {
      return result(previous);
    }
    var invalid = validate(cycle, run);
    if (invalid != null) {
      return rejected(cycle, run, invalid);
    }
    var pending = pendingRequests(run.id());
    if (snapshot == null
        || run.configVersion() != snapshot.run().configVersion()
        || !run.mode().equals(snapshot.run().mode())
        || !pending.equals(snapshot.requests())
        || !fleet(run).equals(snapshot.trucks())
        || !tasks.findClaimCandidates(run.id()).equals(snapshot.waiting())) {
      throw new StaleClaim();
    }
    if (proposal.trips().isEmpty()) {
      var before =
          snapshot.stations().values().stream()
              .collect(toMap(view -> view.station().id(), StationView::stock));
      if (stocks.findByRunId(run.id()).stream()
          .anyMatch(stock -> !stock.equals(before.get(stock.stationId())))) {
        throw new StaleClaim();
      }
      int code =
          "MANUAL".equals(run.mode()) && pending.isEmpty() && proposal.tasks().isEmpty()
              ? ErrorCode.STATE_CONFLICT.code()
              : proposal.resultCode();
      recordUnmetReasons(proposal.unmetReasons(), proposal.tasks(), Map.of());
      var empty = new Result(null, 0, code);
      finishRequests(cycle, pending, Map.of(), proposal.unmetReasons(), empty);
      if (!snapshot.waiting().isEmpty() || !pending.isEmpty()) {
        auditCycle(cycle, run.id(), "PATROL", empty);
      }
      return empty;
    }

    var touched = new TreeMap<Long, StationView>();
    var activeTrucks = new TreeMap<Long, DispatchTruckEntity>();
    var activeTasks = new TreeMap<Long, DispatchTaskEntity>();
    int claimed = 0;
    for (var trip : proposal.trips()) {
      if (trip.trip().quantity() > trip.truck().capacity()) {
        throw new IllegalStateException("规划结果超出调度车载重");
      }
      touched.put(trip.pickup().station().id(), trip.pickup());
      activeTrucks.put(trip.truck().id(), trip.truck());
      claimed += trip.trip().quantity();
      for (var stop : trip.stops()) {
        touched.put(stop.station().station().id(), stop.station());
        for (var drop : stop.allocations()) {
          var task = proposal.tasks().get(Long.parseLong(drop.taskId()));
          activeTasks.put(task.id(), task);
        }
      }
    }
    if (claimed <= 0 || claimed > MAX_CYCLE_BIKES) {
      throw new IllegalStateException("规划结果超出派车周期额度");
    }
    lockResources(run, touched, activeTrucks, activeTasks);
    long afterMovementId = reporting.findMaxMovementIdByRunId(run.id());
    var baseline = baseline(cycle, snapshot.run(), touched, activeTasks, afterMovementId);
    boolean allCompensation =
        !activeTasks.isEmpty()
            && activeTasks.values().stream().allMatch(t -> "COMPENSATION".equals(t.source()));
    String source =
        allCompensation
            ? "COMPENSATION"
            : proposal.trips().stream().anyMatch(trip -> isManual(trip.trip()))
                ? "MANUAL"
                : proposal
                    .tasks()
                    .get(
                        Long.parseLong(
                            proposal.trips().getFirst().trip().stops().getFirst().taskId()))
                    .source();
    long planId =
        plans.insert(
            new DispatchPlanEntity(
                0,
                run.id(),
                cycle.key(),
                cycle.number(),
                cycle.modeEpoch(),
                source,
                "PENDING",
                claimed,
                0,
                cycle.simAt(),
                null,
                false,
                0,
                baseline.toString(),
                null,
                null,
                0));
    var claimedTasks = new HashMap<Long, DispatchTaskEntity>();
    int tripNo = 0;
    for (var trip : proposal.trips()) {
      persistTrip(cycle, planId, ++tripNo, trip, activeTasks, claimedTasks);
    }
    if (stocks.sumOnHandByRunId(run.id()) + trucks.sumCargoByRunId(run.id())
        != STANDARD_TOTAL_INITIAL_BIKES) {
      inventory.verifyConservation(run.id());
    }
    recordUnmetReasons(proposal.unmetReasons(), proposal.tasks(), claimedTasks);
    var result = new Result(planId, claimed, 0);
    finishRequests(cycle, pending, claimedTasks, proposal.unmetReasons(), result);
    auditCycle(cycle, run.id(), source, result);
    return result;
  }

  private void lockResources(
      SimulationRunEntity run,
      Map<Long, StationView> touched,
      Map<Long, DispatchTruckEntity> activeTrucks,
      Map<Long, DispatchTaskEntity> activeTasks) {
    var ids = List.copyOf(touched.keySet());
    var definitions = stations.findByIdsForUpdate(ids);
    var lockedStocks = stocks.findByRunIdAndStationIdsForUpdate(run.id(), ids);
    if (definitions.size() != ids.size() || lockedStocks.size() != ids.size()) {
      throw new StaleClaim();
    }
    var currentEvents = effectiveEvents(run.simAt());
    for (var station : definitions) {
      var expected = touched.get(station.id());
      var policy = policies.findByStationIdForUpdate(station.id());
      if (station.version() != expected.station().version()
          || policy == null
          || policy.version() != expected.policyVersion()
          || !Objects.equals(currentEvents.get(station.id()), expected.event())) {
        throw new StaleClaim();
      }
    }
    for (var stock : lockedStocks) {
      if (stock.version() != touched.get(stock.stationId()).stock().version()) {
        throw new StaleClaim();
      }
    }
    for (var before : activeTrucks.values()) {
      var truck = trucks.findByIdForUpdate(before.id());
      if (truck == null
          || truck.version() != before.version()
          || truck.runId() != run.id()
          || !truck.enabled()
          || !"IDLE".equals(truck.state())
          || truck.cargo() != 0
          || truck.availableAt().isAfter(run.simAt())
          || trips.findByActiveTruckId(truck.id()) != null) {
        throw new StaleClaim();
      }
    }
    for (var before : activeTasks.values()) {
      var task = tasks.findByIdForUpdate(before.id());
      if (!before.equals(task)
          || !"WAITING".equals(task.state())
          || task.cancelRequested()
          || task.truckId() != null
          || task.claimedPending() != 0
          || remaining(task) <= 0
          || allocations.findByTaskId(task.id()).stream()
              .anyMatch(row -> row.activeTaskId() != null)) {
        throw new StaleClaim();
      }
    }
  }

  private PreparedTrip prepare(Snapshot snapshot, DispatchPlan.Trip trip) {
    var pickup = snapshot.stations().get(trip.pickupStationCode());
    var groups = new LinkedHashMap<String, List<DispatchPlan.Stop>>();
    for (var stop : trip.stops()) {
      groups.computeIfAbsent(stop.destinationStationCode(), ignored -> new ArrayList<>()).add(stop);
    }
    var stops = new ArrayList<StopView>();
    for (var group : groups.entrySet()) {
      var drops = group.getValue();
      stops.add(
          new StopView(
              stops.size() + 1,
              snapshot.stations().get(group.getKey()),
              drops.stream().mapToInt(DispatchPlan.Stop::quantity).sum(),
              drops.getFirst().arriveAt(),
              drops.getFirst().finishAt(),
              List.copyOf(drops)));
    }
    return new PreparedTrip(
        trip,
        snapshot.trucks().get(trip.truckCode()),
        pickup,
        List.copyOf(stops),
        route(snapshot.run(), pickup, trip, stops));
  }

  private void persistTrip(
      Cycle cycle,
      long planId,
      int tripNo,
      PreparedTrip prepared,
      Map<Long, DispatchTaskEntity> lockedTasks,
      Map<Long, DispatchTaskEntity> claimedTasks) {
    var trip = prepared.trip();
    long pickupId = prepared.pickup().station().id();
    var truck = prepared.truck();
    var eta = utc(trip.finishAt());
    var dropoffs =
        prepared.stops().stream()
            .collect(toMap(stop -> stop.station().station().id(), StopView::quantity));
    inventory.reservePickupAndDropoff(
        cycle.runId(), pickupId, trip.quantity(), dropoffs, cycle.simAt());
    long tripId =
        trips.insert(
            new DispatchTripEntity(
                0,
                planId,
                tripNo,
                truck.id(),
                truck.id(),
                pickupId,
                "RESERVED",
                trip.quantity(),
                null,
                eta,
                null,
                Math.toIntExact(trip.totalDistanceM()),
                0,
                prepared.route().toString(),
                null,
                null,
                0));
    insertBatch(tripId, "LOAD", 0, pickupId, trip.quantity(), utc(loadFinish(trip)));
    for (var stop : prepared.stops()) {
      long stationId = stop.station().station().id();
      var dueAt = utc(stop.finishAt());
      insertBatch(tripId, "UNLOAD", stop.number(), stationId, stop.quantity(), dueAt);
      for (var drop : stop.allocations()) {
        var task = lockedTasks.get(Long.parseLong(drop.taskId()));
        if (drop.quantity() > remaining(task)
            || (task.deadline() != null && dueAt.isAfter(task.deadline()))) {
          throw new StaleClaim();
        }
        allocations.insert(
            new TripAllocationEntity(
                0,
                tripId,
                task.id(),
                task.id(),
                stationId,
                stop.number(),
                drop.quantity(),
                0,
                dueAt,
                null,
                null,
                0));
        changed(tasks.claim(task.id(), truck.id(), task.version()));
        changed(
            tasks.updateClaimedPending(
                task.id(), task.claimedPending() + drop.quantity(), task.version() + 1));
        long nextVersion = task.version() + 2;
        if (task.resultCode() != 0) {
          changed(
              jdbc.update(
                  "UPDATE dispatch_task SET result_code = 0, version = version + 1"
                      + " WHERE id = ? AND version = ?",
                  task.id(),
                  nextVersion));
          nextVersion++;
        }
        if (isManual(trip) && !hasManualAuthorization(task, cycle.modeEpoch())) {
          changed(
              jdbc.update(
                  """
              UPDATE dispatch_task
              SET snapshot = JSON_SET(snapshot, '$.modeEpoch', ?, '$.manualAuthorized', CAST('true' AS JSON)),
                  version = version + 1
              WHERE id = ? AND version = ?
              """,
                  cycle.modeEpoch(),
                  task.id(),
                  nextVersion));
        }
        claimedTasks.put(task.id(), task);
      }
    }
    changed(
        trucks.updateRuntime(truck.id(), "TO_PICKUP", truck.nodeCode(), 0, eta, truck.version()));
  }

  private void insertBatch(
      long tripId, String stage, int stopNo, long stationId, int quantity, LocalDateTime dueAt) {
    batches.insert(
        new ExecutionBatchEntity(
            0, tripId, stage, stopNo, stationId, quantity, dueAt, "PENDING", 0, null, 0, null, null,
            null, 0));
  }

  private ObjectNode baseline(
      Cycle cycle,
      SimulationRunEntity run,
      Map<Long, StationView> touched,
      Map<Long, DispatchTaskEntity> claimed,
      long afterMovementId) {
    var root =
        json.createObjectNode()
            .put("baselineAt", cycle.simAt().toInstant(UTC).toString())
            .put("afterMovementId", afterMovementId)
            .put("modeEpoch", run.modeEpoch())
            .put("configVersion", run.configVersion());
    var stationsNode = root.putArray("stations");
    var earliestDemand =
        claimed.values().stream()
            .collect(
                toMap(
                    DispatchTaskEntity::stationId,
                    Function.identity(),
                    (one, two) ->
                        Comparator.comparing(DispatchTaskEntity::simAt)
                                    .thenComparingLong(DispatchTaskEntity::id)
                                    .compare(one, two)
                                <= 0
                            ? one
                            : two));
    for (var station : touched.values()) {
      var demand = earliestDemand.get(station.station().id());
      var saved = demand == null ? json.createObjectNode() : readJson(demand.snapshot());
      int onHand = saved.path("onHand").asInt(station.stock().onHand());
      int target = saved.path("target").asInt(station.target());
      var baselineAt =
          saved.hasNonNull("simAt")
              ? LocalDateTime.parse(saved.required("simAt").asText()).toInstant(UTC)
              : cycle.simAt().toInstant(UTC);
      stationsNode
          .addObject()
          .put("stationId", station.station().id())
          .put("stationName", station.station().name())
          .put("baselineAt", baselineAt.toString())
          .put("afterMovementId", saved.path("movementId").asLong(afterMovementId))
          .put("onHand", onHand)
          .put("effectiveTarget", target)
          .put("gap", Math.max(0, target - onHand))
          .put("stationVersion", station.station().version())
          .put("stockVersion", station.stock().version())
          .put("policyVersion", station.policyVersion());
    }
    var versions = root.putObject("taskVersions");
    claimed.forEach((id, task) -> versions.put(Long.toString(id), task.version()));
    return root;
  }

  private ObjectNode route(
      SimulationRunEntity run, StationView pickup, DispatchPlan.Trip trip, List<StopView> stops) {
    var route =
        json.createObjectNode()
            .put("scenarioVersion", run.sceneVersion())
            .put("modeEpoch", run.modeEpoch())
            .put("manualAuthorized", isManual(trip))
            .put("pickupNodeCode", pickup.station().nodeCode())
            .put("pickupStationName", pickup.station().name())
            .put("pickupNodeIndex", trip.deadheadPath().nodeIds().size() - 1)
            .put("distanceM", trip.totalDistanceM())
            .put("departAt", trip.departAt().toString())
            .put("pickupArriveAt", pickupArrival(trip).toString())
            .put("loadFinishAt", loadFinish(trip).toString());
    var nodes = route.putArray("nodeIds");
    trip.deadheadPath().nodeIds().forEach(nodes::add);
    trip.loadedPath().nodeIds().stream().skip(1).forEach(nodes::add);
    var edges = route.putArray("edgeLengthsM");
    trip.deadheadPath().edgeLengthsM().forEach(edges::add);
    trip.loadedPath().edgeLengthsM().forEach(edges::add);
    var stopNodes = route.putArray("stops");
    int pickupNodeIndex = trip.deadheadPath().nodeIds().size() - 1;
    var loadedNodes = trip.loadedPath().nodeIds();
    int searchFrom = 0;
    for (var stop : stops) {
      var station = stop.station().station();
      int stopNodeIndex = pickupNodeIndex;
      for (int i = searchFrom; i < loadedNodes.size(); i++) {
        if (loadedNodes.get(i).equals(station.nodeCode())) {
          stopNodeIndex = pickupNodeIndex + i;
          searchFrom = i;
          break;
        }
      }
      stopNodes
          .addObject()
          .put("stopNo", stop.number())
          .put("stationId", station.id())
          .put("stationName", station.name())
          .put("nodeId", station.nodeCode())
          .put("nodeIndex", stopNodeIndex)
          .put("quantity", stop.quantity())
          .put("arriveAt", stop.arriveAt().toString())
          .put("unloadFinishAt", stop.finishAt().toString());
    }
    return route;
  }

  private Map<Long, EffectiveEvent> effectiveEvents(LocalDateTime simAt) {
    var windows = new HashMap<Long, EventWindow>();
    for (var event : events.findAllEnabled()) {
      EventWindow.active(event.id(), event.localTime(), event.weekdays(), simAt)
          .ifPresent(window -> windows.put(event.id(), window));
    }
    var byStation = new HashMap<Long, EffectiveEvent>();
    if (!windows.isEmpty()) {
      for (var target : eventTargets.findByEventIds(List.copyOf(windows.keySet()))) {
        var event = new EffectiveEvent(windows.get(target.eventId()), target);
        byStation.merge(
            target.stationId(),
            event,
            (first, second) -> EVENT_ORDER.compare(first, second) <= 0 ? first : second);
      }
    }
    return byStation;
  }

  private List<ManualRequest> pendingRequests(long runId) {
    return jdbc.query(
        """
        SELECT request_id, admin_id, detail FROM operation_log accepted
        WHERE run_id = ? AND action = ? AND state = 'ACCEPTED'
          AND NOT EXISTS (SELECT 1 FROM operation_log completed
            WHERE completed.request_id = accepted.request_id AND completed.action = ?)
        ORDER BY accepted.id
        """,
        (row, index) -> {
          var detail = readJson(row.getString("detail"));
          var ids = new TreeSet<Long>();
          detail.required("taskIds").forEach(id -> ids.add(id.longValue()));
          return new ManualRequest(
              row.getString("request_id"),
              row.getLong("admin_id"),
              detail.required("modeEpoch").longValue(),
              Set.copyOf(ids),
              detail.required("preDispatch").booleanValue(),
              detail.path("source").asText(null));
        },
        runId,
        MANUAL_REQUEST,
        MANUAL_RESULT);
  }

  private void recordUnmetReasons(
      Map<Long, Integer> unmetReasons,
      Map<Long, DispatchTaskEntity> eligibleTasks,
      Map<Long, DispatchTaskEntity> claimedTasks) {
    if (unmetReasons.isEmpty()) {
      return;
    }
    var ids = new TreeSet<Long>();
    for (var entry : unmetReasons.entrySet()) {
      long taskId = entry.getKey();
      if (!claimedTasks.containsKey(taskId)) {
        var before = eligibleTasks.get(taskId);
        if (before != null && before.resultCode() != entry.getValue()) {
          ids.add(taskId);
        }
      }
    }
    for (long taskId : ids) {
      int reasonCode = unmetReasons.get(taskId);
      var current = tasks.findByIdForUpdate(taskId);
      if (current != null
          && "WAITING".equals(current.state())
          && current.resultCode() != reasonCode) {
        jdbc.update(
            "UPDATE dispatch_task SET result_code = ?, version = version + 1"
                + " WHERE id = ? AND version = ?",
            reasonCode,
            taskId,
            current.version());
      }
    }
  }

  private void finishRequests(
      Cycle cycle,
      List<ManualRequest> pending,
      Map<Long, DispatchTaskEntity> claimed,
      Map<Long, Integer> unmetReasons,
      Result result) {
    for (var request : pending) {
      boolean matched =
          request.modeEpoch() == cycle.modeEpoch()
              && claimed.values().stream().anyMatch(request::matches);
      Integer specificReason =
          request.taskIds().stream()
              .map(unmetReasons::get)
              .filter(Objects::nonNull)
              .findFirst()
              .orElse(null);
      int code =
          matched
              ? 0
              : request.modeEpoch() != cycle.modeEpoch()
                  ? ErrorCode.STATE_CONFLICT.code()
                  : specificReason != null
                      ? specificReason
                      : result.claimed() == MAX_CYCLE_BIKES
                          ? ErrorCode.QUOTA_EXHAUSTED.code()
                          : result.resultCode() == 0
                              ? ErrorCode.INSUFFICIENT_CAPACITY.code()
                              : result.resultCode();
      audit(
          cycle.runId(),
          cycle.simAt(),
          request.adminId(),
          request.requestId(),
          MANUAL_RESULT,
          "MANUAL",
          matched ? "SUCCEEDED" : "REJECTED",
          code,
          matched ? result.planId() : null,
          json.createObjectNode()
              .put("cycleNo", cycle.number())
              .put("modeEpoch", cycle.modeEpoch()));
    }
  }

  private void auditCycle(Cycle cycle, Long runId, String source, Result result) {
    audit(
        runId,
        cycle.simAt(),
        null,
        cycle.key(),
        CYCLE_RESULT,
        source,
        result.resultCode() == 0 ? "SUCCEEDED" : "REJECTED",
        result.resultCode(),
        result.planId(),
        json.createObjectNode()
            .put("cycleNo", cycle.number())
            .put("modeEpoch", cycle.modeEpoch())
            .put("claimed", result.claimed()));
  }

  private void audit(
      Long runId,
      LocalDateTime simAt,
      Long adminId,
      String requestId,
      String action,
      String source,
      String state,
      int code,
      Long planId,
      ObjectNode detail) {
    detail.put("actorType", adminId == null ? "SYSTEM" : "ADMIN");
    logs.insert(
        new OperationLogEntity(
            0,
            adminId,
            requestId,
            action,
            state,
            code,
            simAt,
            detail.toString(),
            null,
            runId,
            null,
            null,
            source,
            null,
            null,
            null,
            planId,
            null));
  }

  private Result rejected(Cycle cycle, SimulationRunEntity active, ErrorCode cause) {
    var result = new Result(null, 0, cause.code());
    if (active != null && active.id() == cycle.runId()) {
      auditCycle(cycle, active.id(), "PATROL", result);
    }
    return result;
  }

  private static ErrorCode validate(Cycle cycle, SimulationRunEntity run) {
    if (run == null
        || run.id() != cycle.runId()
        || run.modeEpoch() != cycle.modeEpoch()
        || !run.simAt().equals(cycle.simAt())) {
      return ErrorCode.STATE_CONFLICT;
    }
    if ("FAULTED".equals(run.clock())) {
      return ErrorCode.INVARIANT_VIOLATION;
    }
    if (!("RUNNING".equals(run.clock())
        || ("PAUSED".equals(run.clock()) && run.stepTargetSimAt() != null))) {
      return ErrorCode.STATE_CONFLICT;
    }
    return null;
  }

  private boolean authorized(Snapshot snapshot, DispatchTaskEntity task) {
    return hasManualAuthorization(task, snapshot.run().modeEpoch())
        || snapshot.requests().stream()
            .anyMatch(
                request ->
                    request.modeEpoch() == snapshot.run().modeEpoch()
                        && request.matches(task)
                        && ("AUTO".equals(snapshot.run().mode())
                            || !request.taskIds().isEmpty()
                            || request.source() != null
                            || "MANUAL".equals(task.source())));
  }

  private boolean hasManualAuthorization(DispatchTaskEntity task, long modeEpoch) {
    var saved = readJson(task.snapshot());
    return saved.path("manualAuthorized").asBoolean()
        && saved.path("modeEpoch").asLong(-1) == modeEpoch;
  }

  private static boolean isManual(DispatchPlan.Trip trip) {
    return trip.authorizationKey().startsWith("MANUAL:");
  }

  private static boolean currentDemand(DispatchTaskEntity task, StationView station) {
    if ("PRE_DISPATCH".equals(task.taskType())) {
      return station.event() != null
          && "DEMAND".equals(station.event().target().direction())
          && station.event().window().instanceId().equals(task.eventInstanceId());
    }
    return station.event() == null;
  }

  private JsonNode readJson(String value) {
    try {
      return json.readTree(value);
    } catch (JsonProcessingException failure) {
      throw new IllegalStateException("无法读取调度快照", failure);
    }
  }

  private static int target(
      StationEntity station, StationPolicyEntity policy, EffectiveEvent event) {
    return event == null
        ? policy.baseTarget()
        : DemandRules.target(
            policy.baseTarget(),
            station.capacity(),
            event.target().targetMode(),
            event.target().targetValue());
  }

  private static DispatchTask.Kind kind(DispatchTaskEntity task) {
    if ("PRE_DISPATCH".equals(task.taskType()) || task.deadline() != null) {
      return DispatchTask.Kind.PRE_DISPATCH;
    }
    return "HIGH".equals(task.urgency()) ? DispatchTask.Kind.HIGH : DispatchTask.Kind.LOW;
  }

  private static int remaining(DispatchTaskEntity task) {
    return task.quantity() - task.delivered() - task.claimedPending();
  }

  private static String taskKey(long taskId) {
    return String.format(Locale.ROOT, "%020d", taskId);
  }

  private static Instant pickupArrival(DispatchPlan.Trip trip) {
    return trip.departAt().plusSeconds(TRAVEL.drivingSeconds(trip.deadheadPath().distanceM()));
  }

  private static Instant loadFinish(DispatchPlan.Trip trip) {
    return pickupArrival(trip).plusSeconds((long) TRAVEL.loadSecondsPerBike() * trip.quantity());
  }

  private static LocalDateTime utc(Instant at) {
    return LocalDateTime.ofInstant(at, UTC);
  }

  private static long cycleOf(LocalDateTime at) {
    return Math.floorDiv(at.toEpochSecond(UTC), SECONDS_PER_MINUTE);
  }

  private static void changed(int affected) {
    if (affected != 1) {
      throw new StaleClaim();
    }
  }

  private static Result result(DispatchPlanEntity plan) {
    return new Result(plan.id(), plan.claimed(), 0);
  }

  public enum TaskSource {
    EVENT,
    PATROL,
    REPORT,
    MANUAL,
    COMPENSATION
  }

  public record PlanningStarted(long runId, long cycleNo) {}

  public record Result(Long planId, int claimed, int resultCode) {}

  public record ManualResult(String requestId, String state, Long planId, int resultCode) {}

  private record Cycle(long runId, long number, LocalDateTime simAt, long modeEpoch) {
    String key() {
      return "dispatch-" + runId + "-" + number;
    }
  }

  private record Read(Result result, Snapshot snapshot) {}

  private record Snapshot(
      SimulationRunEntity run,
      List<ManualRequest> requests,
      List<DispatchTaskEntity> waiting,
      Map<String, DispatchTruckEntity> trucks,
      Map<String, StationView> stations) {}

  private record EffectiveEvent(EventWindow window, EventTargetEntity target) {}

  private record StationView(
      StationEntity station,
      StationInventoryEntity stock,
      long policyVersion,
      int target,
      EffectiveEvent event) {
    int gap() {
      return DemandRules.netGap(target, stock.onHand(), stock.reservedOut(), stock.reservedIn());
    }

    PlanningRequest.StationSnapshot plannerInput() {
      return new PlanningRequest.StationSnapshot(
          station.code(),
          station.nodeCode(),
          station.area(),
          stock.onHand(),
          stock.reservedOut(),
          stock.reservedIn(),
          target,
          station.capacity());
    }
  }

  private record ManualRequest(
      String requestId,
      long adminId,
      long modeEpoch,
      Set<Long> taskIds,
      boolean preDispatch,
      String source) {
    boolean matches(DispatchTaskEntity task) {
      return (taskIds.isEmpty() || taskIds.contains(task.id()))
          && (source == null || source.equals(task.source()))
          && (!preDispatch || "PRE_DISPATCH".equals(task.taskType()));
    }
  }

  private record Proposal(
      List<PreparedTrip> trips,
      Map<Long, DispatchTaskEntity> tasks,
      Map<Long, Integer> unmetReasons,
      int resultCode) {}

  private record PreparedTrip(
      DispatchPlan.Trip trip,
      DispatchTruckEntity truck,
      StationView pickup,
      List<StopView> stops,
      ObjectNode route) {}

  private record StopView(
      int number,
      StationView station,
      int quantity,
      Instant arriveAt,
      Instant finishAt,
      List<DispatchPlan.Stop> allocations) {}

  private record CompensationCandidate(
      DispatchTruckEntity truck,
      ShortestPath deadheadPath,
      ShortestPath loadedPath,
      int quantity,
      Instant departAt,
      Instant unloadArriveAt,
      Instant finishAt,
      long totalDistanceM,
      boolean sameArea) {}

  private static final class StaleClaim extends RuntimeException {}
}
