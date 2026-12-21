package cn.campusbike.dispatch.application;

import static java.time.ZoneOffset.UTC;

import cn.campusbike.campus.persistence.CampusEventMapper;
import cn.campusbike.campus.persistence.EventTargetEntity;
import cn.campusbike.campus.persistence.EventTargetMapper;
import cn.campusbike.campus.persistence.StationEntity;
import cn.campusbike.campus.persistence.StationMapper;
import cn.campusbike.campus.persistence.StationPolicyEntity;
import cn.campusbike.campus.persistence.StationPolicyMapper;
import cn.campusbike.dispatch.domain.DemandRules;
import cn.campusbike.dispatch.domain.EventWindow;
import cn.campusbike.dispatch.persistence.BatchFailureEntity;
import cn.campusbike.dispatch.persistence.BatchFailureMapper;
import cn.campusbike.dispatch.persistence.DispatchPlanEntity;
import cn.campusbike.dispatch.persistence.DispatchPlanMapper;
import cn.campusbike.dispatch.persistence.DispatchTaskEntity;
import cn.campusbike.dispatch.persistence.DispatchTaskMapper;
import cn.campusbike.dispatch.persistence.DispatchTripEntity;
import cn.campusbike.dispatch.persistence.DispatchTripMapper;
import cn.campusbike.dispatch.persistence.ExecutionBatchEntity;
import cn.campusbike.dispatch.persistence.ExecutionBatchMapper;
import cn.campusbike.dispatch.persistence.ReversalMapper;
import cn.campusbike.dispatch.persistence.TripAllocationEntity;
import cn.campusbike.dispatch.persistence.TripAllocationMapper;
import cn.campusbike.http.ApiException;
import cn.campusbike.http.ErrorCode;
import cn.campusbike.http.OperationLogEntity;
import cn.campusbike.http.OperationLogMapper;
import cn.campusbike.inventory.application.InventoryService;
import cn.campusbike.inventory.persistence.DispatchTruckEntity;
import cn.campusbike.inventory.persistence.DispatchTruckMapper;
import cn.campusbike.inventory.persistence.InventoryMovementEntity;
import cn.campusbike.inventory.persistence.InventoryMovementMapper;
import cn.campusbike.inventory.persistence.StationInventoryEntity;
import cn.campusbike.inventory.persistence.StationInventoryMapper;
import cn.campusbike.reporting.persistence.ReportingQueryMapper;
import cn.campusbike.simulation.persistence.SimulationRunEntity;
import cn.campusbike.simulation.persistence.SimulationRunMapper;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.dao.TransientDataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 分阶段批次执行与故障恢复服务。
 *
 * <p>严格遵循“装车与每站卸车分别独立短事务提交”的红线：认领、实际装卸与失败登记各自使用独立短事务，运输等待期不持有数据库事务。 发生未知结果或进程重启恢复时，先查 {@code
 * inventory_movement} 唯一批次流水再决定补齐或退避重试，绝不重复扣减或重放已提交批次。
 */
@Service
public class BatchExecutionService {
  private static final Logger LOGGER = LoggerFactory.getLogger(BatchExecutionService.class);
  private static final int MAX_RETRIES_AFTER_INITIAL = 3;
  private static final int[] DEFAULT_BACKOFF_SECONDS = {5, 15, 30};
  private static final Set<String> TERMINAL_TRIP_STATES =
      Set.of("COMPLETED", "CANCELLED", "BLOCKED");
  private static final Set<String> TERMINAL_BATCH_STATES = Set.of("SUCCESS", "CANCELLED");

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
  private final BatchFailureMapper failures;
  private final ReversalMapper reversals;
  private final InventoryMovementMapper movements;
  private final ReportingQueryMapper reporting;
  private final OperationLogMapper logs;
  private final InventoryService inventory;
  private final ObjectMapper json;
  private final JdbcTemplate jdbc;
  private final TransactionTemplate shortTx;
  private final TransactionTemplate requiresNewTx;
  private volatile int sessionLockWaitTimeoutSeconds;

  public BatchExecutionService(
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
      BatchFailureMapper failures,
      ReversalMapper reversals,
      InventoryMovementMapper movements,
      ReportingQueryMapper reporting,
      OperationLogMapper logs,
      InventoryService inventory,
      ObjectMapper json,
      JdbcTemplate jdbc,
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
    this.failures = failures;
    this.reversals = reversals;
    this.movements = movements;
    this.reporting = reporting;
    this.logs = logs;
    this.inventory = inventory;
    this.json = json;
    this.jdbc = jdbc;
    shortTx = new TransactionTemplate(transactions);
    shortTx.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    requiresNewTx = new TransactionTemplate(transactions);
    requiresNewTx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    requiresNewTx.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
  }

  /** 仅限集成测试注入会话级 InnoDB 锁等待秒数，免除 SUPER 权限依赖。 */
  public void setSessionLockWaitTimeoutSeconds(int seconds) {
    this.sessionLockWaitTimeoutSeconds = Math.max(0, seconds);
  }

  /**
   * 在 TRANSPORT 阶段推进到期装卸批次与在途车辆状态。
   *
   * <p>每个批次在独立短事务内提交，不跨批次或跨运输等待持有事务。
   */
  public void executeDueBatches(long runId, LocalDateTime simAt, Instant realAt) {
    ensureOutsideTransaction();
    updateInFlightTruckStates(runId, simAt);

    List<ExecutionBatchEntity> due = batches.findDue(simAt);
    for (ExecutionBatchEntity candidate : due) {
      DispatchTripEntity trip = trips.findById(candidate.tripId());
      if (trip == null || isTerminalTrip(trip)) {
        continue;
      }
      DispatchPlanEntity plan = plans.findById(trip.planId());
      if (plan == null || plan.runId() != runId) {
        continue;
      }
      if (!precedingBatchesSucceeded(trip.id(), candidate.stopNo())) {
        continue;
      }
      ClaimedBatch claimed = claimInitialBatch(runId, candidate.id(), candidate.version());
      if (claimed == null) {
        continue;
      }
      executeClaimedBatch(
          claimed, simAt, realAt, null, "batch-" + candidate.id() + "-a" + claimed.attemptNo());
    }
  }

  /** 启动或恢复时处理遗留的 {@code PROCESSING} 批次：若流水已提交则补齐状态，否则退回待重试。 */
  public void recoverProcessingBatches(long runId, LocalDateTime simAt, Instant realAt) {
    ensureOutsideTransaction();
    List<ExecutionBatchEntity> stuck = batches.findProcessingByRunId(runId);
    for (ExecutionBatchEntity batch : stuck) {
      InventoryMovementEntity committed = movements.findByBatchId(batch.id());
      if (committed != null) {
        reconcileCommittedBatch(
            runId,
            batch.id(),
            committed.simAt(),
            null,
            "recover-" + batch.id() + "-" + UUID.randomUUID().toString().substring(0, 8));
      } else {
        resetUncommittedProcessing(runId, batch.id(), realAt);
      }
    }
  }

  /** 暂停期间仅核实已提交的流水，绝不发起新的业务写入。 */
  public void verifyPausedProcessingBatches(long runId) {
    ensureOutsideTransaction();
    List<ExecutionBatchEntity> stuck = batches.findProcessingByRunId(runId);
    for (ExecutionBatchEntity batch : stuck) {
      InventoryMovementEntity committed = movements.findByBatchId(batch.id());
      if (committed != null) {
        reconcileCommittedBatch(
            runId,
            batch.id(),
            committed.simAt(),
            null,
            "paused-verify-" + batch.id() + "-" + UUID.randomUUID().toString().substring(0, 8));
      }
    }
  }

  /** 执行已成功领取为 {@code PROCESSING} 的批次（供初始执行、自动重试与人工重试统一调用）。 */
  public ExecutionOutcome executeClaimedBatch(
      ClaimedBatch claimed, LocalDateTime simAt, Instant realAt, Long adminId, String requestId) {
    ensureOutsideTransaction();
    try {
      return shortTx.execute(
          status -> commitBatchInTransaction(claimed, simAt, adminId, requestId));
    } catch (RuntimeException failure) {
      return handleBatchFailure(claimed, simAt, realAt, adminId, requestId, failure);
    }
  }

  /** 供外部服务在已知批次已进入终态或取消所有趟次后尝试结算方案。 */
  public void settlePlanIfComplete(
      long runId, long planId, LocalDateTime simAt, Long adminId, String requestId) {
    shortTx.executeWithoutResult(
        status -> {
          SimulationRunEntity run = runs.findActiveForUpdate();
          if (run == null || run.id() != runId) {
            return;
          }
          DispatchPlanEntity plan = plans.findByIdForUpdate(planId);
          if (plan == null || isTerminalPlan(plan)) {
            return;
          }
          settlePlanInLockedTx(run, plan, simAt, adminId, requestId);
        });
  }

  ClaimedBatch claimInitialBatch(long runId, long batchId, long expectedVersion) {
    return shortTx.execute(
        status -> {
          SimulationRunEntity run = runs.findActiveForUpdate();
          if (run == null
              || run.id() != runId
              || "FAULTED".equals(run.clock())
              || !("RUNNING".equals(run.clock())
                  || ("PAUSED".equals(run.clock()) && run.stepTargetSimAt() != null))) {
            return null;
          }
          ExecutionBatchEntity current = batches.findByIdForUpdate(batchId);
          if (current == null
              || !"PENDING".equals(current.state())
              || current.version() != expectedVersion) {
            return null;
          }
          DispatchTripEntity trip = trips.findByIdForUpdate(current.tripId());
          if (trip == null || isTerminalTrip(trip)) {
            return null;
          }
          DispatchPlanEntity plan = plans.findByIdForUpdate(trip.planId());
          if (plan == null || plan.runId() != runId) {
            return null;
          }
          if (!precedingBatchesSucceeded(trip.id(), current.stopNo())) {
            return null;
          }
          if (batches.claim(batchId, expectedVersion) != 1) {
            return null;
          }
          if ("PENDING".equals(plan.state())) {
            requireUpdated(
                plans.updateState(plan.id(), "EXECUTING", plan.resultCode(), plan.version()));
          }
          return new ClaimedBatch(
              runId,
              plan.id(),
              trip.id(),
              batchId,
              current.stage(),
              current.stopNo(),
              current.stationId(),
              trip.truckId(),
              current.quantity(),
              0,
              0);
        });
  }

  private void updateInFlightTruckStates(long runId, LocalDateTime simAt) {
    List<DispatchTripEntity> activeTrips = trips.findActiveByRunId(runId);
    if (activeTrips.isEmpty()) {
      return;
    }
    Instant simInstant = simAt.toInstant(UTC);
    for (DispatchTripEntity candidate : activeTrips) {
      if ("BLOCKED".equals(candidate.state())) {
        continue;
      }
      shortTx.executeWithoutResult(
          status -> {
            SimulationRunEntity run = runs.findActiveForUpdate();
            if (run == null
                || run.id() != runId
                || "FAULTED".equals(run.clock())
                || !("RUNNING".equals(run.clock())
                    || ("PAUSED".equals(run.clock()) && run.stepTargetSimAt() != null))) {
              return;
            }
            DispatchTripEntity trip = trips.findByIdForUpdate(candidate.id());
            if (trip == null || isTerminalTrip(trip)) {
              return;
            }
            JsonNode route = readJson(trip.route());
            if (route == null || route.isEmpty()) {
              return;
            }
            String expectedTruckState = null;
            String targetTruckState = null;
            if ("RESERVED".equals(trip.state())) {
              String pickupArriveText = route.path("pickupArriveAt").asText(null);
              if (pickupArriveText != null
                  && !simInstant.isBefore(Instant.parse(pickupArriveText))) {
                expectedTruckState = "TO_PICKUP";
                targetTruckState = "LOADING";
              }
            } else if ("DEPARTED".equals(trip.state())) {
              ExecutionBatchEntity nextUnload =
                  batches.findByTripId(trip.id()).stream()
                      .filter(
                          b ->
                              "UNLOAD".equals(b.stage())
                                  && !TERMINAL_BATCH_STATES.contains(b.state()))
                      .findFirst()
                      .orElse(null);
              if (nextUnload != null && "PENDING".equals(nextUnload.state())) {
                JsonNode stopNode = findStopNode(route, nextUnload.stopNo());
                String arriveText =
                    stopNode == null ? null : stopNode.path("arriveAt").asText(null);
                if (arriveText != null && !simInstant.isBefore(Instant.parse(arriveText))) {
                  expectedTruckState = "IN_TRANSIT";
                  targetTruckState = "UNLOADING";
                }
              }
            }
            if (targetTruckState != null) {
              DispatchTruckEntity truck = trucks.findByIdForUpdate(trip.truckId());
              if (truck != null && expectedTruckState.equals(truck.state())) {
                requireUpdated(
                    trucks.updateRuntime(
                        truck.id(),
                        targetTruckState,
                        truck.nodeCode(),
                        truck.cargo(),
                        truck.availableAt(),
                        truck.version()));
              }
            }
          });
    }
  }

  private ExecutionOutcome commitBatchInTransaction(
      ClaimedBatch claimed, LocalDateTime simAt, Long adminId, String requestId) {
    int timeoutSeconds = sessionLockWaitTimeoutSeconds;
    if (timeoutSeconds > 0) {
      jdbc.execute("SET SESSION innodb_lock_wait_timeout = " + timeoutSeconds);
    }
    try {
      SimulationRunEntity run = runs.findActiveForUpdate();
      if (run == null || run.id() != claimed.runId()) {
        throw new ApiException(ErrorCode.STATE_CONFLICT, "批次所属轮次已非活动轮次");
      }
      if ("FAULTED".equals(run.clock())) {
        throw new ApiException(ErrorCode.INVARIANT_VIOLATION);
      }

      DispatchPlanEntity plan = plans.findByIdForUpdate(claimed.planId());
      DispatchTripEntity trip = trips.findByIdForUpdate(claimed.tripId());
      ExecutionBatchEntity batch = batches.findByIdForUpdate(claimed.batchId());
      if (plan == null || trip == null || batch == null) {
        throw new ApiException(ErrorCode.NOT_FOUND, "批次、趟次或方案不存在");
      }
      if ("SUCCESS".equals(batch.state())) {
        return new ExecutionOutcome(batch.id(), "SUCCESS", batch.retryCount(), 0, plan.state());
      }
      if (!"PROCESSING".equals(batch.state())) {
        throw new ApiException(ErrorCode.STATE_CONFLICT, "批次不处于处理中状态");
      }

      if ("PENDING".equals(plan.state())) {
        requireUpdated(
            plans.updateState(plan.id(), "EXECUTING", plan.resultCode(), plan.version()));
        plan = plans.findByIdForUpdate(plan.id());
      }

      if ("LOAD".equals(batch.stage())) {
        inventory.commitLoad(
            claimed.runId(),
            batch.id(),
            batch.stationId(),
            trip.truckId(),
            batch.quantity(),
            simAt);
        return finalizeLoadInLockedTx(run, plan, trip, batch, simAt, adminId, requestId);
      }
      inventory.commitUnload(
          claimed.runId(), batch.id(), batch.stationId(), trip.truckId(), batch.quantity(), simAt);
      return finalizeUnloadInLockedTx(run, plan, trip, batch, simAt, adminId, requestId);
    } finally {
      if (timeoutSeconds > 0) {
        try {
          jdbc.execute("SET SESSION innodb_lock_wait_timeout = DEFAULT");
        } catch (RuntimeException ignored) {
          // 连接可能已失效，避免覆盖原始业务/锁异常。
        }
      }
    }
  }

  private ExecutionOutcome finalizeLoadInLockedTx(
      SimulationRunEntity run,
      DispatchPlanEntity plan,
      DispatchTripEntity trip,
      ExecutionBatchEntity batch,
      LocalDateTime simAt,
      Long adminId,
      String requestId) {
    requireUpdated(batches.updateState(batch.id(), "SUCCESS", 0, simAt, batch.version()));

    if ("RESERVED".equals(trip.state())) {
      requireUpdated(trips.markDeparted(trip.id(), simAt, trip.version()));
      trip = trips.findByIdForUpdate(trip.id());
    }
    int deadheadDistance = deadheadDistanceM(trip.route());
    if (deadheadDistance > trip.traveledM()) {
      requireUpdated(trips.updateTraveled(trip.id(), deadheadDistance, trip.version()));
      trip = trips.findByIdForUpdate(trip.id());
    }

    StationEntity pickupStation = stations.findById(batch.stationId());
    DispatchTruckEntity truck = trucks.findByIdForUpdate(trip.truckId());
    String nextNode = pickupStation != null ? pickupStation.nodeCode() : truck.nodeCode();
    requireUpdated(
        trucks.updateRuntime(
            truck.id(),
            "IN_TRANSIT",
            nextNode,
            truck.cargo(),
            truck.availableAt(),
            truck.version()));

    List<Long> taskIds =
        allocations.findByTripId(trip.id()).stream()
            .map(TripAllocationEntity::taskId)
            .distinct()
            .sorted()
            .toList();
    for (long taskId : taskIds) {
      DispatchTaskEntity task = tasks.findByIdForUpdate(taskId);
      if (task != null && "CLAIMED".equals(task.state())) {
        requireUpdated(tasks.updateState(task.id(), "EXECUTING", 0, task.version()));
      }
    }

    audit(
        run.id(),
        simAt,
        adminId,
        requestId,
        "BATCH_LOAD_SUCCESS",
        plan.source(),
        "SUCCEEDED",
        0,
        batch.stationId(),
        null,
        plan.id(),
        batch.id(),
        json.createObjectNode()
            .put("tripId", trip.id())
            .put("truckId", trip.truckId())
            .put("quantity", batch.quantity()));
    return new ExecutionOutcome(batch.id(), "SUCCESS", batch.retryCount(), 0, plan.state());
  }

  private ExecutionOutcome finalizeUnloadInLockedTx(
      SimulationRunEntity run,
      DispatchPlanEntity plan,
      DispatchTripEntity trip,
      ExecutionBatchEntity batch,
      LocalDateTime simAt,
      Long adminId,
      String requestId) {
    requireUpdated(batches.updateState(batch.id(), "SUCCESS", 0, simAt, batch.version()));

    List<TripAllocationEntity> stopAllocations =
        allocations.findByTripId(trip.id()).stream()
            .filter(a -> a.stopNo() == batch.stopNo() && a.activeTaskId() != null)
            .sorted(Comparator.comparingLong(TripAllocationEntity::taskId))
            .toList();
    for (TripAllocationEntity allocation : stopAllocations) {
      TripAllocationEntity lockedAlloc = allocations.findByIdForUpdate(allocation.id());
      int newlyDelivered = lockedAlloc.quantity() - lockedAlloc.delivered();
      if (newlyDelivered > 0) {
        requireUpdated(
            allocations.updateDelivered(
                lockedAlloc.id(), lockedAlloc.quantity(), lockedAlloc.version()));
        lockedAlloc = allocations.findByIdForUpdate(lockedAlloc.id());
      }
      if (lockedAlloc.activeTaskId() != null) {
        requireUpdated(allocations.releaseActiveTask(lockedAlloc.id(), lockedAlloc.version()));
      }

      if (newlyDelivered > 0) {
        DispatchTaskEntity task = tasks.findByIdForUpdate(lockedAlloc.taskId());
        if (task != null) {
          int nextDelivered = task.delivered() + newlyDelivered;
          int nextPending = Math.max(0, task.claimedPending() - newlyDelivered);
          // 先扣减 claimed_pending 再增加 delivered，满足 V6 约束 ck_dispatch_task_claimed (delivered +
          // claimed_pending <= quantity)。
          requireUpdated(tasks.updateClaimedPending(task.id(), nextPending, task.version()));
          requireUpdated(tasks.updateDelivered(task.id(), nextDelivered, task.version() + 1));
          String nextTaskState;
          if (nextDelivered >= task.quantity()) {
            nextTaskState = "COMPLETED";
          } else if (task.cancelRequested()) {
            nextTaskState = "CANCELLED";
          } else {
            nextTaskState = "WAITING";
          }
          requireUpdated(tasks.releaseClaim(task.id(), nextTaskState, task.version() + 2));
          if ("COMPLETED".equals(nextTaskState) || "CANCELLED".equals(nextTaskState)) {
            requireUpdated(
                jdbc.update(
                    "UPDATE dispatch_task SET snapshot = JSON_SET(snapshot, '$.closedSimAt', ?),"
                        + " version = version + 1 WHERE id = ? AND version = ?",
                    simAt.toString(),
                    task.id(),
                    task.version() + 3));
          }
          if ("COMPENSATION".equals(task.source())) {
            advanceReversalProgress(task.id(), newlyDelivered, "CANCELLED".equals(nextTaskState));
          }
        }
      }
    }

    int stopDistance = cumulativeDistanceThroughStop(trip.route(), batch.stopNo());
    if (stopDistance > trip.traveledM()) {
      requireUpdated(trips.updateTraveled(trip.id(), stopDistance, trip.version()));
      trip = trips.findByIdForUpdate(trip.id());
    }

    int nextDelivered =
        trips.findByPlanId(plan.id()).stream()
            .flatMap(t -> allocations.findByTripId(t.id()).stream())
            .mapToInt(TripAllocationEntity::delivered)
            .sum();
    requireUpdated(
        plans.updateProgress(
            plan.id(),
            plan.state(),
            nextDelivered,
            plan.finishAt(),
            plan.resultCode(),
            plan.version()));
    plan = plans.findByIdForUpdate(plan.id());

    StationEntity dropStation = stations.findById(batch.stationId());
    DispatchTruckEntity truck = trucks.findByIdForUpdate(trip.truckId());
    String stopNodeCode = dropStation != null ? dropStation.nodeCode() : truck.nodeCode();

    List<ExecutionBatchEntity> tripBatches = batches.findByTripId(trip.id());
    boolean tripDone =
        tripBatches.stream().allMatch(b -> TERMINAL_BATCH_STATES.contains(b.state()));
    if (tripDone) {
      if (trip.distanceM() > trip.traveledM()) {
        requireUpdated(trips.updateTraveled(trip.id(), trip.distanceM(), trip.version()));
        trip = trips.findByIdForUpdate(trip.id());
      }
      requireUpdated(trips.releaseActiveTruck(trip.id(), "COMPLETED", simAt, trip.version()));
      requireUpdated(
          trucks.updateRuntime(
              truck.id(), "IDLE", stopNodeCode, truck.cargo(), simAt, truck.version()));
      plan = settlePlanInLockedTx(run, plan, simAt, adminId, requestId);
    } else {
      requireUpdated(
          trucks.updateRuntime(
              truck.id(),
              "IN_TRANSIT",
              stopNodeCode,
              truck.cargo(),
              truck.availableAt(),
              truck.version()));
    }

    audit(
        run.id(),
        simAt,
        adminId,
        requestId,
        "BATCH_UNLOAD_SUCCESS",
        plan.source(),
        "SUCCEEDED",
        0,
        batch.stationId(),
        null,
        plan.id(),
        batch.id(),
        json.createObjectNode()
            .put("tripId", trip.id())
            .put("stopNo", batch.stopNo())
            .put("truckId", trip.truckId())
            .put("quantity", batch.quantity())
            .put("planDelivered", plan.delivered())
            .put("planState", plan.state()));
    return new ExecutionOutcome(batch.id(), "SUCCESS", batch.retryCount(), 0, plan.state());
  }

  private void advanceReversalProgress(
      long compensationTaskId, int deliveredDelta, boolean taskStopped) {
    var reversal = reversals.findByCompensationTaskId(compensationTaskId);
    if (reversal == null) {
      return;
    }
    var locked = reversals.findByIdForUpdate(reversal.id());
    if (locked == null) {
      return;
    }
    int nextCompensated = Math.min(locked.quantity(), locked.compensated() + deliveredDelta);
    String nextState;
    if (nextCompensated >= locked.quantity()) {
      nextState = "COMPENSATED";
    } else if (taskStopped) {
      nextState = nextCompensated > 0 ? "PARTIAL" : "CANCELLED";
    } else {
      nextState = "COMPENSATING";
    }
    requireUpdated(
        reversals.updateCompensated(locked.id(), nextCompensated, nextState, 0, locked.version()));
  }

  private ExecutionOutcome handleBatchFailure(
      ClaimedBatch claimed,
      LocalDateTime simAt,
      Instant realAt,
      Long adminId,
      String requestId,
      RuntimeException failure) {
    if (failure instanceof ApiException api && api.code() == ErrorCode.INVARIANT_VIOLATION.code()) {
      throw failure;
    }
    // 结果未知先查唯一流水：若事务实际上已提交，直接补齐批次状态而不重放。
    InventoryMovementEntity committed = movements.findByBatchId(claimed.batchId());
    if (committed != null) {
      return reconcileCommittedBatch(
          claimed.runId(), claimed.batchId(), committed.simAt(), adminId, requestId);
    }

    boolean retryable = isTransientFailure(failure);
    int errorCode = resolveErrorCode(failure);
    String sanitizedDetail = sanitizeFailureMessage(failure);
    LOGGER.warn(
        "批次执行失败 batchId={} tripId={} attemptNo={} retryable={} code={} detail={}",
        claimed.batchId(),
        claimed.tripId(),
        claimed.attemptNo(),
        retryable,
        errorCode,
        sanitizedDetail);

    return requiresNewTx.execute(
        status -> {
          SimulationRunEntity run = runs.findActiveForUpdate();
          if (run == null || run.id() != claimed.runId()) {
            return new ExecutionOutcome(
                claimed.batchId(), "FAILED", claimed.retryCountAfterClaim(), errorCode, "FAILED");
          }
          DispatchPlanEntity plan = plans.findByIdForUpdate(claimed.planId());
          DispatchTripEntity trip = trips.findByIdForUpdate(claimed.tripId());
          ExecutionBatchEntity batch = batches.findByIdForUpdate(claimed.batchId());
          if (batch == null || plan == null || trip == null) {
            return new ExecutionOutcome(
                claimed.batchId(), "FAILED", claimed.retryCountAfterClaim(), errorCode, "FAILED");
          }
          InventoryMovementEntity committedInLock = movements.findByBatchId(batch.id());
          if (committedInLock != null) {
            if ("SUCCESS".equals(batch.state())) {
              return new ExecutionOutcome(
                  batch.id(), "SUCCESS", batch.retryCount(), 0, plan.state());
            }
            if ("PENDING".equals(plan.state())) {
              requireUpdated(
                  plans.updateState(plan.id(), "EXECUTING", plan.resultCode(), plan.version()));
              plan = plans.findByIdForUpdate(plan.id());
            }
            return "LOAD".equals(batch.stage())
                ? finalizeLoadInLockedTx(
                    run, plan, trip, batch, committedInLock.simAt(), adminId, requestId)
                : finalizeUnloadInLockedTx(
                    run, plan, trip, batch, committedInLock.simAt(), adminId, requestId);
          }
          if (!"PROCESSING".equals(batch.state())) {
            return new ExecutionOutcome(
                batch.id(), batch.state(), batch.retryCount(), batch.resultCode(), plan.state());
          }

          recordFailureAttempt(
              batch.id(), claimed.attemptNo(), errorCode, retryable, sanitizedDetail, requestId);

          if (retryable && batch.retryCount() < MAX_RETRIES_AFTER_INITIAL) {
            int backoffSeconds = backoffSeconds(batch.retryCount());
            LocalDateTime retryAt =
                LocalDateTime.ofInstant(realAt.plusSeconds(backoffSeconds), UTC);
            requireUpdated(
                batches.updateRetryWait(batch.id(), errorCode, retryAt, batch.version()));
            audit(
                run.id(),
                simAt,
                adminId,
                requestId,
                "BATCH_RETRY_WAIT",
                plan.source(),
                "FAILED",
                errorCode,
                batch.stationId(),
                null,
                plan.id(),
                batch.id(),
                json.createObjectNode()
                    .put("attemptNo", claimed.attemptNo())
                    .put("retryCount", batch.retryCount())
                    .put("retryAt", retryAt.toInstant(UTC).toString())
                    .put("detail", sanitizedDetail));
            return new ExecutionOutcome(
                batch.id(), "RETRY_WAIT", batch.retryCount(), errorCode, plan.state());
          }

          // 重试耗尽或不可重试故障：冻结故障车、趟次进入 BLOCKED，保留载货与预留，并结算方案。
          requireUpdated(
              batches.updateState(batch.id(), "FAILED", errorCode, simAt, batch.version()));
          requireUpdated(trips.updateFinish(trip.id(), "BLOCKED", simAt, trip.version()));
          DispatchTruckEntity truck = trucks.findByIdForUpdate(trip.truckId());
          if (truck != null && !"BLOCKED".equals(truck.state())) {
            requireUpdated(
                trucks.updateRuntime(
                    truck.id(),
                    "BLOCKED",
                    truck.nodeCode(),
                    truck.cargo(),
                    truck.availableAt(),
                    truck.version()));
          }
          plan = settlePlanInLockedTx(run, plan, simAt, adminId, requestId);
          audit(
              run.id(),
              simAt,
              adminId,
              requestId,
              "BATCH_FAILED",
              plan.source(),
              "FAILED",
              errorCode,
              batch.stationId(),
              null,
              plan.id(),
              batch.id(),
              json.createObjectNode()
                  .put("attemptNo", claimed.attemptNo())
                  .put("retryCount", batch.retryCount())
                  .put("truckId", trip.truckId())
                  .put("truckCargo", truck == null ? 0 : truck.cargo())
                  .put("planState", plan.state())
                  .put("detail", sanitizedDetail));
          return new ExecutionOutcome(
              batch.id(), "FAILED", batch.retryCount(), errorCode, plan.state());
        });
  }

  private ExecutionOutcome reconcileCommittedBatch(
      long runId, long batchId, LocalDateTime movementSimAt, Long adminId, String requestId) {
    return requiresNewTx.execute(
        status -> {
          SimulationRunEntity run = runs.findActiveForUpdate();
          if (run == null || run.id() != runId) {
            throw new ApiException(ErrorCode.STATE_CONFLICT);
          }
          ExecutionBatchEntity batch = batches.findByIdForUpdate(batchId);
          DispatchTripEntity trip = trips.findByIdForUpdate(batch.tripId());
          DispatchPlanEntity plan = plans.findByIdForUpdate(trip.planId());
          if ("SUCCESS".equals(batch.state())) {
            return new ExecutionOutcome(batch.id(), "SUCCESS", batch.retryCount(), 0, plan.state());
          }
          if ("PENDING".equals(plan.state())) {
            requireUpdated(
                plans.updateState(plan.id(), "EXECUTING", plan.resultCode(), plan.version()));
            plan = plans.findByIdForUpdate(plan.id());
          }
          if ("LOAD".equals(batch.stage())) {
            return finalizeLoadInLockedTx(
                run, plan, trip, batch, movementSimAt, adminId, requestId);
          }
          return finalizeUnloadInLockedTx(
              run, plan, trip, batch, movementSimAt, adminId, requestId);
        });
  }

  private void resetUncommittedProcessing(long runId, long batchId, Instant realAt) {
    requiresNewTx.executeWithoutResult(
        status -> {
          SimulationRunEntity run = runs.findActiveForUpdate();
          if (run == null || run.id() != runId) {
            return;
          }
          ExecutionBatchEntity batch = batches.findByIdForUpdate(batchId);
          if (batch == null || !"PROCESSING".equals(batch.state())) {
            return;
          }
          DispatchTripEntity trip = trips.findByIdForUpdate(batch.tripId());
          DispatchPlanEntity plan = plans.findByIdForUpdate(trip.planId());
          String recoverReqId = "recover-" + batch.id() + "-a" + batch.retryCount();
          InventoryMovementEntity committed = movements.findByBatchId(batch.id());
          if (committed != null) {
            if ("PENDING".equals(plan.state())) {
              requireUpdated(
                  plans.updateState(plan.id(), "EXECUTING", plan.resultCode(), plan.version()));
              plan = plans.findByIdForUpdate(plan.id());
            }
            if ("LOAD".equals(batch.stage())) {
              finalizeLoadInLockedTx(run, plan, trip, batch, committed.simAt(), null, recoverReqId);
            } else {
              finalizeUnloadInLockedTx(
                  run, plan, trip, batch, committed.simAt(), null, recoverReqId);
            }
            return;
          }
          String detail = "进程中断导致未完成批次恢复";
          if (batch.retryCount() < MAX_RETRIES_AFTER_INITIAL) {
            recordFailureAttempt(
                batch.id(),
                batch.retryCount(),
                ErrorCode.INTERNAL_ERROR.code(),
                true,
                detail,
                recoverReqId);
            LocalDateTime retryAt = LocalDateTime.ofInstant(realAt, UTC);
            requireUpdated(
                batches.updateRetryWait(
                    batch.id(), ErrorCode.INTERNAL_ERROR.code(), retryAt, batch.version()));
            audit(
                run.id(),
                run.simAt(),
                null,
                recoverReqId,
                "BATCH_RETRY_WAIT",
                plan.source(),
                "FAILED",
                ErrorCode.INTERNAL_ERROR.code(),
                batch.stationId(),
                null,
                plan.id(),
                batch.id(),
                json.createObjectNode()
                    .put("attemptNo", batch.retryCount())
                    .put("retryCount", batch.retryCount())
                    .put("retryAt", retryAt.toInstant(UTC).toString())
                    .put("detail", detail));
          } else {
            recordFailureAttempt(
                batch.id(),
                batch.retryCount(),
                ErrorCode.BATCH_NOT_RETRYABLE.code(),
                false,
                detail,
                recoverReqId);
            requireUpdated(
                batches.updateState(
                    batch.id(),
                    "FAILED",
                    ErrorCode.BATCH_NOT_RETRYABLE.code(),
                    run.simAt(),
                    batch.version()));
            requireUpdated(trips.updateFinish(trip.id(), "BLOCKED", run.simAt(), trip.version()));
            DispatchTruckEntity truck = trucks.findByIdForUpdate(trip.truckId());
            if (truck != null && !"BLOCKED".equals(truck.state())) {
              requireUpdated(
                  trucks.updateRuntime(
                      truck.id(),
                      "BLOCKED",
                      truck.nodeCode(),
                      truck.cargo(),
                      truck.availableAt(),
                      truck.version()));
            }
            plan = settlePlanInLockedTx(run, plan, run.simAt(), null, recoverReqId);
            audit(
                run.id(),
                run.simAt(),
                null,
                recoverReqId,
                "BATCH_FAILED",
                plan.source(),
                "FAILED",
                ErrorCode.BATCH_NOT_RETRYABLE.code(),
                batch.stationId(),
                null,
                plan.id(),
                batch.id(),
                json.createObjectNode()
                    .put("attemptNo", batch.retryCount())
                    .put("retryCount", batch.retryCount())
                    .put("planState", plan.state())
                    .put("detail", detail));
          }
        });
  }

  private DispatchPlanEntity settlePlanInLockedTx(
      SimulationRunEntity run,
      DispatchPlanEntity plan,
      LocalDateTime simAt,
      Long adminId,
      String requestId) {
    if (isTerminalPlan(plan)) {
      return plan;
    }
    List<DispatchTripEntity> allTrips = trips.findByPlanId(plan.id());
    boolean allTerminal =
        !allTrips.isEmpty()
            && allTrips.stream().allMatch(t -> TERMINAL_TRIP_STATES.contains(t.state()));
    if (!allTerminal) {
      return plan;
    }

    if ("PENDING".equals(plan.state())) {
      requireUpdated(plans.updateState(plan.id(), "EXECUTING", plan.resultCode(), plan.version()));
      plan = plans.findByIdForUpdate(plan.id());
    }

    String finalState;
    int resultCode = 0;
    if (plan.delivered() >= plan.claimed()) {
      finalState = "SUCCESS";
    } else if (plan.delivered() > 0) {
      finalState = "PARTIAL_SUCCESS";
      resultCode = firstPlanFailureCode(allTrips);
    } else {
      finalState = "FAILED";
      resultCode = firstPlanFailureCode(allTrips);
    }

    requireUpdated(
        plans.updateProgress(
            plan.id(), finalState, plan.delivered(), simAt, resultCode, plan.version()));
    DispatchPlanEntity settled = plans.findByIdForUpdate(plan.id());

    long throughMovementId = reporting.findMaxMovementIdByRunId(run.id());
    String updatedSnapshot = mergeSettlementSnapshot(run, settled, simAt, throughMovementId);
    requireUpdated(
        jdbc.update(
            "UPDATE dispatch_plan SET snapshot = ?, version = version + 1"
                + " WHERE id = ? AND version = ?",
            updatedSnapshot,
            settled.id(),
            settled.version()));
    settled = plans.findByIdForUpdate(plan.id());

    audit(
        run.id(),
        simAt,
        adminId,
        requestId,
        "PLAN_SETTLED",
        settled.source(),
        "SUCCESS".equals(finalState) ? "SUCCEEDED" : "FAILED",
        resultCode,
        null,
        null,
        settled.id(),
        null,
        json.createObjectNode()
            .put("planState", finalState)
            .put("claimed", settled.claimed())
            .put("delivered", settled.delivered())
            .put("throughMovementId", throughMovementId));
    return settled;
  }

  private String mergeSettlementSnapshot(
      SimulationRunEntity run,
      DispatchPlanEntity plan,
      LocalDateTime simAt,
      long throughMovementId) {
    ObjectNode root = readObjectNode(plan.snapshot());
    root.put("finalAt", simAt.toInstant(UTC).toString());
    root.put("throughMovementId", throughMovementId);

    Map<Long, StationInventoryEntity> stockByStation = new HashMap<>();
    for (StationInventoryEntity stock : stocks.findByRunId(run.id())) {
      stockByStation.put(stock.stationId(), stock);
    }
    Map<Long, StationPolicyEntity> policyByStation = new HashMap<>();
    for (StationPolicyEntity policy : policies.findAll()) {
      policyByStation.put(policy.stationId(), policy);
    }
    Map<Long, EventTargetEntity> activeEventTarget = activeEventTargets(simAt);

    var finalStations = root.putArray("finalStations");
    JsonNode baselineStations = root.path("stations");
    if (baselineStations.isArray()) {
      for (JsonNode base : baselineStations) {
        long stationId = base.path("stationId").asLong();
        StationEntity station = stations.findById(stationId);
        StationInventoryEntity stock = stockByStation.get(stationId);
        StationPolicyEntity policy = policyByStation.get(stationId);
        int onHand = stock == null ? 0 : stock.onHand();
        int baseTarget = policy == null ? 0 : policy.baseTarget();
        EventTargetEntity eventTarget = activeEventTarget.get(stationId);
        int effectiveTarget =
            eventTarget == null || station == null
                ? baseTarget
                : DemandRules.target(
                    baseTarget,
                    station.capacity(),
                    eventTarget.targetMode(),
                    eventTarget.targetValue());
        finalStations
            .addObject()
            .put("stationId", stationId)
            .put(
                "stationName", station != null ? station.name() : base.path("stationName").asText())
            .put("onHand", onHand)
            .put("effectiveTarget", effectiveTarget)
            .put("gap", Math.max(0, effectiveTarget - onHand));
      }
    }
    return root.toString();
  }

  private Map<Long, EventTargetEntity> activeEventTargets(LocalDateTime simAt) {
    var windows = new HashMap<Long, EventWindow>();
    for (var event : events.findAllEnabled()) {
      EventWindow.active(event.id(), event.localTime(), event.weekdays(), simAt)
          .ifPresent(window -> windows.put(event.id(), window));
    }
    if (windows.isEmpty()) {
      return Map.of();
    }
    var byStation = new HashMap<Long, EventTargetEntity>();
    var windowByStation = new HashMap<Long, EventWindow>();
    for (EventTargetEntity target : eventTargets.findByEventIds(List.copyOf(windows.keySet()))) {
      EventWindow candidate = windows.get(target.eventId());
      EventWindow existing = windowByStation.get(target.stationId());
      if (existing == null
          || candidate.deadline().isBefore(existing.deadline())
          || (candidate.deadline().equals(existing.deadline())
              && candidate.eventId() < existing.eventId())) {
        windowByStation.put(target.stationId(), candidate);
        byStation.put(target.stationId(), target);
      }
    }
    return byStation;
  }

  private int firstPlanFailureCode(List<DispatchTripEntity> allTrips) {
    for (DispatchTripEntity trip : allTrips) {
      for (ExecutionBatchEntity batch : batches.findByTripId(trip.id())) {
        if ("FAILED".equals(batch.state()) && batch.resultCode() != 0) {
          return batch.resultCode();
        }
      }
    }
    for (DispatchTripEntity trip : allTrips) {
      for (ExecutionBatchEntity batch : batches.findByTripId(trip.id())) {
        if ("CANCELLED".equals(batch.state()) && batch.resultCode() != 0) {
          return batch.resultCode();
        }
      }
    }
    return allTrips.stream().anyMatch(t -> "BLOCKED".equals(t.state()))
        ? ErrorCode.INTERNAL_ERROR.code()
        : 0;
  }

  private void recordFailureAttempt(
      long batchId,
      int attemptNo,
      int errorCode,
      boolean retryable,
      String detail,
      String requestId) {
    boolean exists =
        failures.findByBatchId(batchId).stream().anyMatch(f -> f.attemptNo() == attemptNo);
    if (exists) {
      return;
    }
    String safeRequestId =
        requestId == null || requestId.isBlank()
            ? "batch-" + batchId + "-a" + attemptNo
            : requestId.length() <= 64 ? requestId : requestId.substring(0, 64);
    failures.insert(
        new BatchFailureEntity(
            0L, batchId, attemptNo, errorCode, retryable, detail, safeRequestId, null));
  }

  boolean precedingBatchesSucceeded(long tripId, int stopNo) {
    if (stopNo <= 0) {
      return true;
    }
    for (ExecutionBatchEntity batch : batches.findByTripId(tripId)) {
      if (batch.stopNo() < stopNo && !TERMINAL_BATCH_STATES.contains(batch.state())) {
        return false;
      }
    }
    return true;
  }

  static boolean isTransientFailure(Throwable failure) {
    for (Throwable cursor = failure; cursor != null; cursor = cursor.getCause()) {
      if (cursor instanceof TransientDataAccessException
          || cursor instanceof CannotAcquireLockException
          || cursor instanceof PessimisticLockingFailureException
          || cursor instanceof QueryTimeoutException) {
        return true;
      }
      if (cursor instanceof SQLException sql) {
        int code = sql.getErrorCode();
        String state = sql.getSQLState();
        if (code == 1205
            || code == 1213
            || code == 3572
            || "40001".equals(state)
            || "41000".equals(state)) {
          return true;
        }
      }
    }
    return false;
  }

  private static int resolveErrorCode(Throwable failure) {
    if (failure instanceof ApiException api) {
      return api.code();
    }
    return ErrorCode.INTERNAL_ERROR.code();
  }

  private static void requireUpdated(int rows) {
    if (rows != 1) {
      throw new IllegalStateException("乐观锁条件更新失败，影响行数=" + rows);
    }
  }

  private static String sanitizeFailureMessage(Throwable failure) {
    if (failure instanceof ApiException api) {
      return truncate(api.getMessage(), 256);
    }
    for (Throwable cursor = failure; cursor != null; cursor = cursor.getCause()) {
      if (cursor instanceof SQLException sql) {
        int code = sql.getErrorCode();
        if (code == 1205) {
          return "数据库锁等待超时，待退避重试";
        }
        if (code == 1213) {
          return "数据库并发死锁回滚，待退避重试";
        }
        if (code == 3572) {
          return "行锁被占用，待退避重试";
        }
      }
    }
    if (isTransientFailure(failure)) {
      return "数据库暂时性并发锁失败，待退避重试";
    }
    return truncate("批次执行异常: " + failure.getClass().getSimpleName(), 256);
  }

  private static int backoffSeconds(int retryCount) {
    int index = Math.clamp(retryCount, 0, DEFAULT_BACKOFF_SECONDS.length - 1);
    return DEFAULT_BACKOFF_SECONDS[index];
  }

  private int deadheadDistanceM(String routeJson) {
    JsonNode route = readJson(routeJson);
    if (route == null) {
      return 0;
    }
    int pickupNodeIndex = route.path("pickupNodeIndex").asInt(0);
    return sumEdges(route.path("edgeLengthsM"), pickupNodeIndex);
  }

  private int cumulativeDistanceThroughStop(String routeJson, int stopNo) {
    JsonNode route = readJson(routeJson);
    if (route == null) {
      return 0;
    }
    JsonNode stopNode = findStopNode(route, stopNo);
    if (stopNode == null) {
      return 0;
    }
    int nodeIndex = stopNode.path("nodeIndex").asInt(-1);
    if (nodeIndex >= 0) {
      return sumEdges(route.path("edgeLengthsM"), nodeIndex);
    }
    // 兜底：若旧路线快照缺少 nodeIndex，在 pickupNodeIndex 之后按 nodeId 定位。
    String targetNodeId = stopNode.path("nodeId").asText("");
    int pickupIndex = route.path("pickupNodeIndex").asInt(0);
    JsonNode nodeIds = route.path("nodeIds");
    for (int i = pickupIndex; i < nodeIds.size(); i++) {
      if (targetNodeId.equals(nodeIds.get(i).asText())) {
        return sumEdges(route.path("edgeLengthsM"), i);
      }
    }
    return 0;
  }

  private static int sumEdges(JsonNode edgeLengths, int edgeCount) {
    if (!edgeLengths.isArray() || edgeCount <= 0) {
      return 0;
    }
    int limit = Math.min(edgeCount, edgeLengths.size());
    int total = 0;
    for (int i = 0; i < limit; i++) {
      total += edgeLengths.get(i).asInt(0);
    }
    return total;
  }

  private static JsonNode findStopNode(JsonNode route, int stopNo) {
    JsonNode stops = route.path("stops");
    if (!stops.isArray()) {
      return null;
    }
    for (JsonNode stop : stops) {
      if (stop.path("stopNo").asInt(-1) == stopNo) {
        return stop;
      }
    }
    return null;
  }

  private JsonNode readJson(String value) {
    if (value == null || value.isBlank()) {
      return null;
    }
    try {
      return json.readTree(value);
    } catch (JsonProcessingException ignored) {
      return null;
    }
  }

  private ObjectNode readObjectNode(String value) {
    JsonNode node = readJson(value);
    return node instanceof ObjectNode object ? object : json.createObjectNode();
  }

  private void audit(
      long runId,
      LocalDateTime simAt,
      Long adminId,
      String requestId,
      String action,
      String source,
      String state,
      int resultCode,
      Long stationId,
      Long taskId,
      Long planId,
      Long batchId,
      ObjectNode detail) {
    detail.put("actorType", adminId == null ? "SYSTEM" : "ADMIN");
    String safeRequestId =
        requestId == null || requestId.isBlank()
            ? "exec-" + UUID.randomUUID()
            : requestId.length() <= 64 ? requestId : requestId.substring(0, 64);
    logs.insert(
        new OperationLogEntity(
            0L,
            adminId,
            safeRequestId,
            action,
            state,
            resultCode,
            simAt,
            detail.toString(),
            null,
            runId,
            null,
            null,
            source,
            null,
            stationId,
            taskId,
            planId,
            batchId));
  }

  private static boolean isTerminalTrip(DispatchTripEntity trip) {
    return TERMINAL_TRIP_STATES.contains(trip.state());
  }

  private static boolean isTerminalPlan(DispatchPlanEntity plan) {
    return "SUCCESS".equals(plan.state())
        || "PARTIAL_SUCCESS".equals(plan.state())
        || "FAILED".equals(plan.state());
  }

  private static void ensureOutsideTransaction() {
    if (TransactionSynchronizationManager.isActualTransactionActive()) {
      throw new IllegalStateException("批次执行必须在调用方事务之外运行，确保每个批次独立短事务提交");
    }
  }

  private static String truncate(String value, int maxLength) {
    if (value == null || value.isBlank()) {
      return "未知异常";
    }
    return value.length() <= maxLength ? value : value.substring(0, maxLength);
  }

  public record ClaimedBatch(
      long runId,
      long planId,
      long tripId,
      long batchId,
      String stage,
      int stopNo,
      long stationId,
      long truckId,
      int quantity,
      int retryCountAfterClaim,
      int attemptNo) {}

  public record ExecutionOutcome(
      long batchId, String batchState, int retryCount, int resultCode, String planState) {}
}
