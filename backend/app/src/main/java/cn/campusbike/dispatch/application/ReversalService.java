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
import cn.campusbike.dispatch.persistence.DispatchPlanEntity;
import cn.campusbike.dispatch.persistence.DispatchPlanMapper;
import cn.campusbike.dispatch.persistence.DispatchTaskEntity;
import cn.campusbike.dispatch.persistence.DispatchTaskMapper;
import cn.campusbike.dispatch.persistence.DispatchTripEntity;
import cn.campusbike.dispatch.persistence.DispatchTripMapper;
import cn.campusbike.dispatch.persistence.ExecutionBatchEntity;
import cn.campusbike.dispatch.persistence.ExecutionBatchMapper;
import cn.campusbike.dispatch.persistence.ReversalEntity;
import cn.campusbike.dispatch.persistence.ReversalMapper;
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
import cn.campusbike.inventory.persistence.InventoryMovementMapper;
import cn.campusbike.inventory.persistence.StationInventoryEntity;
import cn.campusbike.inventory.persistence.StationInventoryMapper;
import cn.campusbike.planner.graph.DistanceMatrix;
import cn.campusbike.planner.graph.ShortestPath;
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
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import org.springframework.http.HttpMethod;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 任务/方案撤销、反向补偿与模式切换授权失效服务。
 *
 * <p>核心不变量：
 *
 * <ul>
 *   <li>未发车（{@code RESERVED} 且装车批次未进入 {@code PROCESSING}/{@code
 *       SUCCESS}）可取消并精确释放预留；合趟仅取消其中一项任务时，同步缩减装载与该站卸车批次并复核剩余路线。
 *   <li>已发车（{@code DEPARTED} 或装车进行中）不可中断，仅设置 {@code cancel_requested = true} 停止后续余量。
 *   <li>已送达分配的反向补偿必须锁定原 {@code trip_allocation} 后核对已补量与在办承诺，严禁超额（{@code 409/4002}）与覆写历史流水。
 * </ul>
 */
@Service
public class ReversalService {
  private static final int MAX_REASON_LENGTH = 256;
  private static final int MAX_REQUEST_KEY_LENGTH = 128;
  private static final Set<String> ACTIVE_TASK_STATES = Set.of("WAITING", "CLAIMED", "EXECUTING");
  private static final Set<String> TERMINAL_PLAN_STATES =
      Set.of("SUCCESS", "PARTIAL_SUCCESS", "FAILED");
  private static final Set<String> TERMINAL_TRIP_STATES =
      Set.of("COMPLETED", "CANCELLED", "BLOCKED");
  private static final TravelTimeCalculator TRAVEL = TravelTimeCalculator.defaults();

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
  private final ReversalMapper reversals;
  private final InventoryMovementMapper movements;
  private final ReportingQueryMapper reporting;
  private final OperationLogMapper logs;
  private final InventoryService inventory;
  private final CampusRoadMatrixProvider roads;
  private final BatchExecutionService batchExecution;
  private final IdempotencyGuard idempotency;
  private final ObjectMapper json;
  private final JdbcTemplate jdbc;
  private final TransactionTemplate shortTx;

  public ReversalService(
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
      ReversalMapper reversals,
      InventoryMovementMapper movements,
      ReportingQueryMapper reporting,
      OperationLogMapper logs,
      InventoryService inventory,
      CampusRoadMatrixProvider roads,
      BatchExecutionService batchExecution,
      IdempotencyGuard idempotency,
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
    this.reversals = reversals;
    this.movements = movements;
    this.reporting = reporting;
    this.logs = logs;
    this.inventory = inventory;
    this.roads = roads;
    this.batchExecution = batchExecution;
    this.idempotency = idempotency;
    this.json = json;
    this.jdbc = jdbc;
    this.shortTx = new TransactionTemplate(transactions);
    this.shortTx.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
  }

  /** 取消任务余量并按需为该任务已送达分配发起反向补偿。 */
  public ReversalSummaryResult cancelTask(long taskId, ReversalCommand command) {
    validateCommand(command);
    ObjectNode payload =
        json.createObjectNode()
            .put("reasonText", command.reasonText().trim())
            .put("compensate", command.compensate());

    return shortTx.execute(
        status -> {
          var idempResult =
              idempotency.execute(
                  command.adminId(),
                  command.idempotencyKey(),
                  HttpMethod.POST,
                  "/api/v1/tasks/" + taskId + "/cancel",
                  null,
                  payload,
                  () -> executeCancelTaskInTx(taskId, command));
          return loadSummaryByRequestKey(idempResult.responseReference());
        });
  }

  /** 撤销调度方案（停止未出发分配、在途完成后停止余量，并按需为已送达分配发起反向补偿）。 */
  public ReversalSummaryResult revokePlan(long planId, ReversalCommand command) {
    validateCommand(command);
    ObjectNode payload =
        json.createObjectNode()
            .put("reasonText", command.reasonText().trim())
            .put("compensate", command.compensate());

    return shortTx.execute(
        status -> {
          var idempResult =
              idempotency.execute(
                  command.adminId(),
                  command.idempotencyKey(),
                  HttpMethod.POST,
                  "/api/v1/plans/" + planId + "/revoke",
                  null,
                  payload,
                  () -> executeRevokePlanInTx(planId, command));
          return loadSummaryByRequestKey(idempResult.responseReference());
        });
  }

  /** 按撤销请求键查询逐条分配的撤销与反向补偿状态（支持活动轮次与历史归档轮次）。 */
  public ReversalDetailResult getReversal(String requestKey) {
    if (requestKey == null
        || requestKey.isBlank()
        || requestKey.length() > MAX_REQUEST_KEY_LENGTH) {
      throw new ApiException(ErrorCode.INVALID_ARGUMENT, "撤销请求键无效");
    }
    List<ReversalEntity> lines = findLinesByRequestKey(requestKey);
    if (lines.isEmpty()) {
      throw new ApiException(ErrorCode.NOT_FOUND, "未找到对应的撤销或补偿记录");
    }
    ReversalEntity first = lines.getFirst();
    return new ReversalDetailResult(
        first.requestKey(),
        first.planId(),
        first.taskId(),
        first.reasonText(),
        lines.stream()
            .map(
                row ->
                    new ReversalLineView(
                        row.lineNo(),
                        row.allocationId(),
                        row.compensationTaskId(),
                        row.state(),
                        row.quantity(),
                        row.compensated(),
                        row.resultCode()))
            .toList());
  }

  /**
   * 模式切换时使旧 {@code modeEpoch} 下的未发车趟次失效：释放预留与活动车/任务认领，保留在途趟次，任务退回 {@code WAITING} 等待后续模式复核。
   *
   * <p>由 {@link cn.campusbike.simulation.application.SimulationClockCoordinator} 在同事务持有轮次锁时触发。
   */
  public void invalidateUnDepartedOnModeChange(
      long runId, long newModeEpoch, LocalDateTime simAt, Long adminId, String requestId) {
    List<DispatchTripEntity> activeTrips = trips.findActiveByRunId(runId);
    if (activeTrips.isEmpty()) {
      return;
    }
    List<Long> affectedPlanIds = new ArrayList<>();
    for (DispatchTripEntity candidate : activeTrips) {
      DispatchTripEntity trip = trips.findByIdForUpdate(candidate.id());
      if (trip == null || isTripDepartedOrLoading(trip)) {
        continue;
      }
      DispatchPlanEntity plan = plans.findByIdForUpdate(trip.planId());
      if (plan == null || plan.runId() != runId || plan.modeEpoch() >= newModeEpoch) {
        continue;
      }
      List<TripAllocationEntity> tripAllocs =
          allocations.findByTripId(trip.id()).stream()
              .sorted(Comparator.comparingLong(TripAllocationEntity::id))
              .toList();
      Map<Long, Integer> dropoffs = new TreeMap<>();
      for (TripAllocationEntity alloc : tripAllocs) {
        if (alloc.activeTaskId() != null) {
          int pendingQty = alloc.quantity() - alloc.delivered();
          if (pendingQty > 0) {
            dropoffs.merge(alloc.stationId(), pendingQty, Integer::sum);
          }
        }
      }
      int totalRelease = dropoffs.values().stream().mapToInt(Integer::intValue).sum();
      if (totalRelease > 0) {
        inventory.releaseReservations(runId, trip.pickupId(), totalRelease, dropoffs, simAt);
      }
      for (ExecutionBatchEntity batch : batches.findByTripId(trip.id())) {
        if (isCancellableBatchState(batch.state())) {
          requireUpdated(
              batches.updateState(
                  batch.id(),
                  "CANCELLED",
                  ErrorCode.STATE_CONFLICT.code(),
                  simAt,
                  batch.version()));
        }
      }
      requireUpdated(trips.releaseActiveTruck(trip.id(), "CANCELLED", simAt, trip.version()));
      DispatchTruckEntity truck = trucks.findByIdForUpdate(trip.truckId());
      if (truck != null && !"BLOCKED".equals(truck.state())) {
        if (truck.cargo() != 0) {
          throw new IllegalStateException("未发车趟次存在非零车载量: tripId=" + trip.id());
        }
        requireUpdated(
            trucks.updateRuntime(truck.id(), "IDLE", truck.nodeCode(), 0, simAt, truck.version()));
      }
      for (TripAllocationEntity alloc : tripAllocs) {
        TripAllocationEntity lockedAlloc = allocations.findByIdForUpdate(alloc.id());
        if (lockedAlloc.activeTaskId() == null) {
          continue;
        }
        requireUpdated(allocations.releaseActiveTask(lockedAlloc.id(), lockedAlloc.version()));
        DispatchTaskEntity task = tasks.findByIdForUpdate(lockedAlloc.taskId());
        if (task != null) {
          int nextPending =
              Math.max(
                  0, task.claimedPending() - (lockedAlloc.quantity() - lockedAlloc.delivered()));
          requireUpdated(tasks.updateClaimedPending(task.id(), nextPending, task.version()));
          String nextState =
              task.delivered() >= task.quantity()
                  ? "COMPLETED"
                  : task.cancelRequested() ? "CANCELLED" : "WAITING";
          requireUpdated(tasks.releaseClaim(task.id(), nextState, task.version() + 1));
        }
      }
      if (!affectedPlanIds.contains(plan.id())) {
        affectedPlanIds.add(plan.id());
      }
      audit(
          runId,
          simAt,
          adminId,
          requestId,
          "MODE_EPOCH_INVALIDATE",
          "MANUAL",
          "SUCCEEDED",
          0,
          trip.pickupId(),
          null,
          plan.id(),
          json.createObjectNode()
              .put("tripId", trip.id())
              .put("oldModeEpoch", plan.modeEpoch())
              .put("newModeEpoch", newModeEpoch)
              .put("releasedQuantity", totalRelease));
    }
    for (long planId : affectedPlanIds) {
      settlePlanIfAllTripsTerminal(runId, planId, simAt, adminId, requestId);
    }
  }

  private String executeCancelTaskInTx(long taskId, ReversalCommand command) {
    SimulationRunEntity run = requireWritableActiveRun();
    LocalDateTime simAt = run.simAt();
    String requestKey = command.idempotencyKey();
    String reasonText = command.reasonText().trim();

    DispatchTaskEntity task = tasks.findByIdForUpdate(taskId);
    if (task == null) {
      throw new ApiException(ErrorCode.NOT_FOUND, "任务不存在");
    }
    if (task.runId() != run.id()) {
      throw new ApiException(ErrorCode.STATE_CONFLICT, "历史归档轮次的任务为只读，禁止撤销");
    }

    boolean stoppedActiveWork = stopActiveTaskWork(run, task, requestKey, command);

    List<TripAllocationEntity> deliveredAllocs =
        allocations.findByTaskId(task.id()).stream()
            .filter(a -> a.delivered() > 0)
            .sorted(Comparator.comparingLong(TripAllocationEntity::id))
            .toList();

    List<ReversalEntity> createdLines = new ArrayList<>();
    if (command.compensate()) {
      int lineNo = 0;
      for (TripAllocationEntity candidate : deliveredAllocs) {
        TripAllocationEntity lockedAlloc = allocations.findByIdForUpdate(candidate.id());
        int available = remainingCompensatable(lockedAlloc);
        if (available <= 0) {
          continue;
        }
        lineNo++;
        ReversalEntity line =
            createCompensationLine(
                run,
                requestKey,
                lineNo,
                command.adminId(),
                command.requestId(),
                null,
                task.id(),
                lockedAlloc,
                available,
                reasonText);
        createdLines.add(line);
      }
      if (createdLines.isEmpty()) {
        if (!deliveredAllocs.isEmpty() || !stoppedActiveWork) {
          throw new ApiException(ErrorCode.COMPENSATION_EXCEEDS_LIMIT, "可补偿的已送达数量已耗尽或为零");
        }
        createdLines.add(
            insertCancelOnlyLine(
                run.id(), requestKey, 1, command.adminId(), null, task.id(), reasonText));
      }
    } else {
      if (!stoppedActiveWork) {
        throw new ApiException(ErrorCode.STATE_CONFLICT, "任务已处于终态或已登记撤销");
      }
      createdLines.add(
          insertCancelOnlyLine(
              run.id(), requestKey, 1, command.adminId(), null, task.id(), reasonText));
    }

    audit(
        run.id(),
        simAt,
        command.adminId(),
        command.requestId(),
        "TASK_CANCEL",
        "MANUAL",
        "SUCCEEDED",
        0,
        task.stationId(),
        task.id(),
        null,
        json.createObjectNode()
            .put("requestKey", requestKey)
            .put("compensate", command.compensate())
            .put("stoppedActiveWork", stoppedActiveWork)
            .put("lineCount", createdLines.size()));
    return requestKey;
  }

  private String executeRevokePlanInTx(long planId, ReversalCommand command) {
    SimulationRunEntity run = requireWritableActiveRun();
    LocalDateTime simAt = run.simAt();
    String requestKey = command.idempotencyKey();
    String reasonText = command.reasonText().trim();

    DispatchPlanEntity plan = plans.findByIdForUpdate(planId);
    if (plan == null) {
      throw new ApiException(ErrorCode.NOT_FOUND, "调度方案不存在");
    }
    if (plan.runId() != run.id()) {
      throw new ApiException(ErrorCode.STATE_CONFLICT, "历史归档轮次的方案为只读，禁止撤销");
    }

    boolean changedAny = false;
    if (!plan.cancelRequested() && !TERMINAL_PLAN_STATES.contains(plan.state())) {
      requireUpdated(plans.updateCancelRequested(plan.id(), true, plan.version()));
      plan = plans.findByIdForUpdate(plan.id());
      changedAny = true;
    }

    List<DispatchTripEntity> planTrips =
        trips.findByPlanId(plan.id()).stream()
            .sorted(Comparator.comparingLong(DispatchTripEntity::id))
            .toList();
    List<TripAllocationEntity> allPlanAllocations = new ArrayList<>();

    for (DispatchTripEntity tripRef : planTrips) {
      DispatchTripEntity trip = trips.findByIdForUpdate(tripRef.id());
      List<TripAllocationEntity> tripAllocs =
          allocations.findByTripId(trip.id()).stream()
              .sorted(Comparator.comparingLong(TripAllocationEntity::id))
              .toList();
      allPlanAllocations.addAll(tripAllocs);

      if (TERMINAL_TRIP_STATES.contains(trip.state())) {
        continue;
      }

      if (!isTripDepartedOrLoading(trip)) {
        // 未发车趟次：整趟取消、释放全部取送预留、释放车辆并取消未送达任务份额。
        cancelEntireReservedTrip(run, trip, tripAllocs, requestKey, command, "PLAN_REVOKE");
        changedAny = true;
      } else {
        // 已发车趟次不可中断：仅对仍由本趟次活动认领的任务标记 cancel_requested，不影响已释放并被新方案认领的任务。
        for (TripAllocationEntity alloc : tripAllocs) {
          if (alloc.activeTaskId() == null) {
            continue;
          }
          DispatchTaskEntity task = tasks.findByIdForUpdate(alloc.taskId());
          if (task != null
              && ACTIVE_TASK_STATES.contains(task.state())
              && !task.cancelRequested()) {
            requireUpdated(tasks.updateCancelRequested(task.id(), true, task.version()));
            changedAny = true;
          }
        }
      }
    }

    settlePlanIfAllTripsTerminal(
        run.id(), plan.id(), simAt, command.adminId(), command.requestId());

    List<TripAllocationEntity> deliveredAllocs =
        allPlanAllocations.stream()
            .filter(a -> a.delivered() > 0)
            .sorted(Comparator.comparingLong(TripAllocationEntity::id))
            .toList();

    List<ReversalEntity> createdLines = new ArrayList<>();
    if (command.compensate()) {
      int lineNo = 0;
      for (TripAllocationEntity candidate : deliveredAllocs) {
        TripAllocationEntity lockedAlloc = allocations.findByIdForUpdate(candidate.id());
        int available = remainingCompensatable(lockedAlloc);
        if (available <= 0) {
          continue;
        }
        lineNo++;
        ReversalEntity line =
            createCompensationLine(
                run,
                requestKey,
                lineNo,
                command.adminId(),
                command.requestId(),
                plan.id(),
                null,
                lockedAlloc,
                available,
                reasonText);
        createdLines.add(line);
      }
      if (createdLines.isEmpty()) {
        if (!deliveredAllocs.isEmpty() || !changedAny) {
          throw new ApiException(ErrorCode.COMPENSATION_EXCEEDS_LIMIT, "方案内已送达分配的可补偿额度已耗尽或为零");
        }
        createdLines.add(
            insertCancelOnlyLine(
                run.id(), requestKey, 1, command.adminId(), plan.id(), null, reasonText));
      }
    } else {
      if (!changedAny) {
        throw new ApiException(ErrorCode.STATE_CONFLICT, "方案已终态且未申请反向补偿");
      }
      createdLines.add(
          insertCancelOnlyLine(
              run.id(), requestKey, 1, command.adminId(), plan.id(), null, reasonText));
    }

    audit(
        run.id(),
        simAt,
        command.adminId(),
        command.requestId(),
        "PLAN_REVOKE",
        "MANUAL",
        "SUCCEEDED",
        0,
        null,
        null,
        plan.id(),
        json.createObjectNode()
            .put("requestKey", requestKey)
            .put("compensate", command.compensate())
            .put("changedActiveWork", changedAny)
            .put("lineCount", createdLines.size()));
    return requestKey;
  }

  private boolean stopActiveTaskWork(
      SimulationRunEntity run,
      DispatchTaskEntity task,
      String requestKey,
      ReversalCommand command) {
    if (!ACTIVE_TASK_STATES.contains(task.state())) {
      return false;
    }
    LocalDateTime simAt = run.simAt();
    TripAllocationEntity activeAlloc =
        allocations.findByTaskId(task.id()).stream()
            .filter(a -> a.activeTaskId() != null)
            .findFirst()
            .orElse(null);

    if (activeAlloc == null) {
      if (task.claimedPending() != 0) {
        throw new IllegalStateException("任务存在未结算认领量但缺少活动分配: taskId=" + task.id());
      }
      closeTaskImmediate(run, task, simAt, requestKey, "ADMIN_CANCEL");
      releaseParentReversalIfCompensationTask(task);
      return true;
    }

    TripAllocationEntity lockedAlloc = allocations.findByIdForUpdate(activeAlloc.id());
    DispatchTripEntity trip = trips.findByIdForUpdate(lockedAlloc.tripId());
    if (trip == null) {
      throw new IllegalStateException("活动分配指向不存在的趟次: tripId=" + lockedAlloc.tripId());
    }

    if (isTripDepartedOrLoading(trip)) {
      if (task.cancelRequested()) {
        return false;
      }
      requireUpdated(tasks.updateCancelRequested(task.id(), true, task.version()));
      return true;
    }

    // 未发车趟次上的单任务撤销（覆盖单站与合趟单任务撤销 SAFE-07）。
    int releaseQty = lockedAlloc.quantity() - lockedAlloc.delivered();
    if (releaseQty > 0) {
      inventory.releaseReservations(
          run.id(),
          trip.pickupId(),
          releaseQty,
          Map.of(lockedAlloc.stationId(), releaseQty),
          simAt);
    }
    requireUpdated(allocations.releaseActiveTask(lockedAlloc.id(), lockedAlloc.version()));

    int remainingTripQty = trip.quantity() - releaseQty;
    if (remainingTripQty <= 0) {
      for (ExecutionBatchEntity batch : batches.findByTripId(trip.id())) {
        if (isCancellableBatchState(batch.state())) {
          requireUpdated(batches.updateState(batch.id(), "CANCELLED", 0, simAt, batch.version()));
        }
      }
      requireUpdated(trips.releaseActiveTruck(trip.id(), "CANCELLED", simAt, trip.version()));
      DispatchTruckEntity truck = trucks.findByIdForUpdate(trip.truckId());
      if (truck != null && !"BLOCKED".equals(truck.state())) {
        if (truck.cargo() != 0) {
          throw new IllegalStateException("未发车趟次存在非零载货: tripId=" + trip.id());
        }
        requireUpdated(
            trucks.updateRuntime(truck.id(), "IDLE", truck.nodeCode(), 0, simAt, truck.version()));
      }
      settlePlanIfAllTripsTerminal(
          run.id(), trip.planId(), simAt, command.adminId(), command.requestId());
    } else {
      shrinkMergedReservedTrip(run, trip, lockedAlloc, releaseQty, remainingTripQty, simAt);
    }

    int nextPending = Math.max(0, task.claimedPending() - releaseQty);
    requireUpdated(tasks.updateClaimedPending(task.id(), nextPending, task.version()));
    DispatchTaskEntity refreshed = tasks.findByIdForUpdate(task.id());
    closeTaskImmediate(run, refreshed, simAt, requestKey, "ADMIN_CANCEL");
    releaseParentReversalIfCompensationTask(refreshed);
    return true;
  }

  /** 撤销合趟中某一项未发车任务后，精确缩减装载/对应卸车批次，并在整站取消时按路网最短路复核剩余路线与预计到达时间（SAFE-07）。 */
  private void shrinkMergedReservedTrip(
      SimulationRunEntity run,
      DispatchTripEntity trip,
      TripAllocationEntity cancelledAlloc,
      int releaseQty,
      int remainingTripQty,
      LocalDateTime simAt) {
    List<ExecutionBatchEntity> tripBatches = batches.findByTripId(trip.id());
    ExecutionBatchEntity loadBatch = null;
    ExecutionBatchEntity targetUnloadBatch = null;
    for (ExecutionBatchEntity batch : tripBatches) {
      if ("LOAD".equals(batch.stage())) {
        loadBatch = batch;
      } else if ("UNLOAD".equals(batch.stage()) && batch.stopNo() == cancelledAlloc.stopNo()) {
        targetUnloadBatch = batch;
      }
    }
    if (loadBatch == null || targetUnloadBatch == null) {
      throw new IllegalStateException("合趟缺少装车或对应卸车批次: tripId=" + trip.id());
    }

    boolean removeWholeStop = targetUnloadBatch.quantity() <= releaseQty;
    if (removeWholeStop) {
      requireUpdated(
          batches.updateState(
              targetUnloadBatch.id(), "CANCELLED", 0, simAt, targetUnloadBatch.version()));
    } else {
      int nextUnloadQty = targetUnloadBatch.quantity() - releaseQty;
      requireUpdated(
          jdbc.update(
              "UPDATE execution_batch SET quantity = ?, version = version + 1"
                  + " WHERE id = ? AND version = ?",
              nextUnloadQty,
              targetUnloadBatch.id(),
              targetUnloadBatch.version()));
    }

    // 汇总该趟剩余有效停靠站（按 stop_no 升序），重新按路网复核路径与时间窗。
    Map<Integer, StopPlan> remainingStops = new TreeMap<>();
    for (TripAllocationEntity alloc : allocations.findByTripId(trip.id())) {
      if (alloc.id() == cancelledAlloc.id() || alloc.activeTaskId() == null) {
        continue;
      }
      int pending = alloc.quantity() - alloc.delivered();
      if (pending <= 0) {
        continue;
      }
      remainingStops.merge(
          alloc.stopNo(),
          new StopPlan(alloc.stopNo(), alloc.stationId(), pending),
          (a, b) -> new StopPlan(a.stopNo(), a.stationId(), a.quantity() + b.quantity()));
    }

    DispatchTruckEntity truck = trucks.findByIdForUpdate(trip.truckId());
    StationEntity pickupStation = stations.findById(trip.pickupId());
    DistanceMatrix matrix = roads.distances(run.sceneVersion());
    ObjectNode oldRoute = readObject(trip.route());
    Instant departAt =
        oldRoute.hasNonNull("departAt")
            ? Instant.parse(oldRoute.get("departAt").asText())
            : simAt.toInstant(UTC);

    String startNode =
        oldRoute.path("nodeIds").isArray() && !oldRoute.path("nodeIds").isEmpty()
            ? oldRoute.path("nodeIds").get(0).asText()
            : truck.nodeCode();
    ShortestPath deadhead = matrix.path(startNode, pickupStation.nodeCode()).orElse(null);
    if (deadhead == null) {
      throw new ApiException(ErrorCode.ROUTE_UNAVAILABLE, "复核剩余合趟路线时取车路径不可达");
    }

    Instant pickupArriveAt = departAt.plusSeconds(TRAVEL.drivingSeconds(deadhead.distanceM()));
    Instant loadFinishAt =
        pickupArriveAt.plusSeconds((long) TRAVEL.loadSecondsPerBike() * remainingTripQty);
    LocalDateTime loadDueUtc = LocalDateTime.ofInstant(loadFinishAt, UTC);

    requireUpdated(
        jdbc.update(
            "UPDATE execution_batch SET quantity = ?, due_at = ?, state = 'PENDING',"
                + " retry_at = NULL, result_code = 0, version = version + 1"
                + " WHERE id = ? AND version = ?",
            remainingTripQty,
            loadDueUtc,
            loadBatch.id(),
            loadBatch.version()));

    List<String> nodeIds = new ArrayList<>(deadhead.nodeIds());
    List<Integer> edgeLengths = new ArrayList<>(deadhead.edgeLengthsM());
    int pickupNodeIndex = deadhead.nodeIds().size() - 1;
    long totalDistanceM = deadhead.distanceM();

    ObjectNode updatedRoute =
        json.createObjectNode()
            .put("scenarioVersion", run.sceneVersion())
            .put("modeEpoch", oldRoute.path("modeEpoch").asLong(run.modeEpoch()))
            .put("manualAuthorized", oldRoute.path("manualAuthorized").asBoolean(false))
            .put("pickupNodeCode", pickupStation.nodeCode())
            .put("pickupStationName", pickupStation.name())
            .put("pickupNodeIndex", pickupNodeIndex)
            .put("departAt", departAt.toString())
            .put("pickupArriveAt", pickupArriveAt.toString())
            .put("loadFinishAt", loadFinishAt.toString());

    var stopNodes = updatedRoute.putArray("stops");
    String prevNode = pickupStation.nodeCode();
    Instant cursor = loadFinishAt;
    for (StopPlan stop : remainingStops.values()) {
      StationEntity dest = stations.findById(stop.stationId());
      ShortestPath leg = matrix.path(prevNode, dest.nodeCode()).orElse(null);
      if (leg == null) {
        throw new ApiException(ErrorCode.ROUTE_UNAVAILABLE, "复核剩余合趟路线时卸车路段不可达");
      }
      for (int i = 1; i < leg.nodeIds().size(); i++) {
        nodeIds.add(leg.nodeIds().get(i));
      }
      edgeLengths.addAll(leg.edgeLengthsM());
      totalDistanceM += leg.distanceM();
      Instant arriveAt = cursor.plusSeconds(TRAVEL.drivingSeconds(leg.distanceM()));
      Instant finishAt =
          arriveAt.plusSeconds((long) TRAVEL.unloadSecondsPerBike() * stop.quantity());
      LocalDateTime stopDueUtc = LocalDateTime.ofInstant(finishAt, UTC);
      int stopNodeIndex = nodeIds.size() - 1;

      stopNodes
          .addObject()
          .put("stopNo", stop.stopNo())
          .put("stationId", dest.id())
          .put("stationName", dest.name())
          .put("nodeId", dest.nodeCode())
          .put("nodeIndex", stopNodeIndex)
          .put("quantity", stop.quantity())
          .put("arriveAt", arriveAt.toString())
          .put("unloadFinishAt", finishAt.toString());

      ExecutionBatchEntity unloadBatch =
          batches.findByTripId(trip.id()).stream()
              .filter(b -> "UNLOAD".equals(b.stage()) && b.stopNo() == stop.stopNo())
              .findFirst()
              .orElse(null);
      if (unloadBatch != null && isCancellableBatchState(unloadBatch.state())) {
        requireUpdated(
            jdbc.update(
                "UPDATE execution_batch SET due_at = ?, state = 'PENDING', retry_at = NULL,"
                    + " result_code = 0, version = version + 1"
                    + " WHERE id = ? AND version = ?",
                stopDueUtc,
                unloadBatch.id(),
                unloadBatch.version()));
      }
      for (TripAllocationEntity alloc : allocations.findByTripId(trip.id())) {
        if (alloc.stopNo() == stop.stopNo() && alloc.activeTaskId() != null) {
          requireUpdated(
              jdbc.update(
                  "UPDATE trip_allocation SET eta = ?, version = version + 1"
                      + " WHERE id = ? AND version = ?",
                  stopDueUtc,
                  alloc.id(),
                  alloc.version()));
        }
      }
      prevNode = dest.nodeCode();
      cursor = finishAt;
    }

    updatedRoute.put("distanceM", totalDistanceM);
    var nodesArray = updatedRoute.putArray("nodeIds");
    nodeIds.forEach(nodesArray::add);
    var edgesArray = updatedRoute.putArray("edgeLengthsM");
    edgeLengths.forEach(edgesArray::add);

    LocalDateTime newEta = LocalDateTime.ofInstant(cursor, UTC);
    requireUpdated(
        jdbc.update(
            "UPDATE dispatch_trip SET quantity = ?, eta = ?, distance_m = ?, route = ?,"
                + " version = version + 1 WHERE id = ? AND version = ?",
            remainingTripQty,
            newEta,
            Math.toIntExact(totalDistanceM),
            updatedRoute.toString(),
            trip.id(),
            trip.version()));
    requireUpdated(
        trucks.updateRuntime(
            truck.id(), truck.state(), truck.nodeCode(), truck.cargo(), newEta, truck.version()));
  }

  private void cancelEntireReservedTrip(
      SimulationRunEntity run,
      DispatchTripEntity trip,
      List<TripAllocationEntity> tripAllocs,
      String requestKey,
      ReversalCommand command,
      String closedBy) {
    LocalDateTime simAt = run.simAt();
    Map<Long, Integer> dropoffs = new TreeMap<>();
    for (TripAllocationEntity alloc : tripAllocs) {
      if (alloc.activeTaskId() != null) {
        int pendingQty = alloc.quantity() - alloc.delivered();
        if (pendingQty > 0) {
          dropoffs.merge(alloc.stationId(), pendingQty, Integer::sum);
        }
      }
    }
    int totalRelease = dropoffs.values().stream().mapToInt(Integer::intValue).sum();
    if (totalRelease > 0) {
      inventory.releaseReservations(run.id(), trip.pickupId(), totalRelease, dropoffs, simAt);
    }
    for (ExecutionBatchEntity batch : batches.findByTripId(trip.id())) {
      if (isCancellableBatchState(batch.state())) {
        requireUpdated(batches.updateState(batch.id(), "CANCELLED", 0, simAt, batch.version()));
      }
    }
    requireUpdated(trips.releaseActiveTruck(trip.id(), "CANCELLED", simAt, trip.version()));
    DispatchTruckEntity truck = trucks.findByIdForUpdate(trip.truckId());
    if (truck != null && !"BLOCKED".equals(truck.state())) {
      if (truck.cargo() != 0) {
        throw new IllegalStateException("未发车趟次存在非零载货: tripId=" + trip.id());
      }
      requireUpdated(
          trucks.updateRuntime(truck.id(), "IDLE", truck.nodeCode(), 0, simAt, truck.version()));
    }
    for (TripAllocationEntity alloc : tripAllocs) {
      TripAllocationEntity lockedAlloc = allocations.findByIdForUpdate(alloc.id());
      if (lockedAlloc.activeTaskId() == null) {
        continue;
      }
      requireUpdated(allocations.releaseActiveTask(lockedAlloc.id(), lockedAlloc.version()));
      DispatchTaskEntity task = tasks.findByIdForUpdate(lockedAlloc.taskId());
      if (task != null) {
        int releaseQty = lockedAlloc.quantity() - lockedAlloc.delivered();
        int nextPending = Math.max(0, task.claimedPending() - releaseQty);
        requireUpdated(tasks.updateClaimedPending(task.id(), nextPending, task.version()));
        DispatchTaskEntity refreshed = tasks.findByIdForUpdate(task.id());
        closeTaskImmediate(run, refreshed, simAt, requestKey, closedBy);
        releaseParentReversalIfCompensationTask(refreshed);
      }
    }
  }

  private void closeTaskImmediate(
      SimulationRunEntity run,
      DispatchTaskEntity task,
      LocalDateTime simAt,
      String requestKey,
      String closedBy) {
    String nextState = task.delivered() >= task.quantity() ? "COMPLETED" : "CANCELLED";
    ObjectNode snapshot = readObject(task.snapshot());
    snapshot
        .put("closedBy", closedBy)
        .put("closedSimAt", simAt.toString())
        .put("cancelledRequestKey", requestKey);
    requireUpdated(
        jdbc.update(
            """
            UPDATE dispatch_task
            SET state = ?,
                truck_id = NULL,
                cancel_requested = 1,
                snapshot = ?,
                version = version + 1
            WHERE id = ? AND version = ?
            """,
            nextState,
            snapshot.toString(),
            task.id(),
            task.version()));

    if ("CANCELLED".equals(nextState) && !"COMPENSATE".equals(task.taskType())) {
      StationPolicyEntity policy = policies.findByStationId(task.stationId());
      int cooldownMinutes = policy == null ? 10 : policy.cooldownMinutes();
      List<StationInventoryEntity> lockedRows =
          stocks.findByRunIdAndStationIdsForUpdate(run.id(), List.of(task.stationId()));
      if (!lockedRows.isEmpty()) {
        StationInventoryEntity stock = lockedRows.getFirst();
        LocalDateTime until = simAt.plusMinutes(cooldownMinutes);
        LocalDateTime nextCooldown =
            stock.cooldownUntil() != null && stock.cooldownUntil().isAfter(until)
                ? stock.cooldownUntil()
                : until;
        requireUpdated(
            stocks.updateState(
                stock.runId(),
                stock.stationId(),
                stock.onHand(),
                stock.reservedOut(),
                stock.reservedIn(),
                stock.alertOpen(),
                stock.alertCycle(),
                nextCooldown,
                simAt,
                stock.version()));
      }
    }
  }

  private void releaseParentReversalIfCompensationTask(DispatchTaskEntity compTask) {
    if (!"COMPENSATION".equals(compTask.source())) {
      return;
    }
    ReversalEntity parent = reversals.findByCompensationTaskId(compTask.id());
    if (parent == null) {
      return;
    }
    ReversalEntity locked = reversals.findByIdForUpdate(parent.id());
    if (locked == null || !"COMPENSATING".equals(locked.state())) {
      return;
    }
    String nextState = locked.compensated() > 0 ? "PARTIAL" : "CANCELLED";
    requireUpdated(
        reversals.updateCompensated(
            locked.id(), locked.compensated(), nextState, 0, locked.version()));
  }

  private ReversalEntity createCompensationLine(
      SimulationRunEntity run,
      String requestKey,
      int lineNo,
      long adminId,
      String requestId,
      Long planId,
      Long taskId,
      TripAllocationEntity originalAlloc,
      int quantity,
      String reasonText) {
    DispatchTripEntity originalTrip = trips.findById(originalAlloc.tripId());
    if (originalTrip == null) {
      throw new IllegalStateException("原分配对应的趟次不存在: tripId=" + originalAlloc.tripId());
    }
    long reversePickupId = originalAlloc.stationId();
    long reverseDestId = originalTrip.pickupId();
    LocalDateTime simAt = run.simAt();

    PriorityInfo priorityInfo = computeCompensationPriority(run.id(), reverseDestId, simAt);
    Integer maxRound = tasks.findMaxDemandRound(run.id(), reverseDestId, null);
    int demandRound = maxRound == null ? 1 : maxRound + 1;
    String demandKey = "COMP:" + requestKey + ":" + lineNo + ":" + originalAlloc.id();
    long maxMovementId = reporting.findMaxMovementIdByRunId(run.id());

    StationInventoryEntity destStock = stocks.findByRunIdAndStationId(run.id(), reverseDestId);
    ObjectNode compSnapshot =
        json.createObjectNode()
            .put("simAt", simAt.toString())
            .put("stationId", reverseDestId)
            .put("pickupId", reversePickupId)
            .put("onHand", destStock == null ? 0 : destStock.onHand())
            .put("target", priorityInfo.effectiveTarget())
            .put("configVersion", run.configVersion())
            .put("movementId", maxMovementId)
            .put("modeEpoch", run.modeEpoch())
            .put("manualAuthorized", true)
            .put("originalAllocationId", originalAlloc.id())
            .put("originalTripId", originalTrip.id())
            .put("originalPlanId", originalTrip.planId())
            .put("originalTaskId", originalAlloc.taskId())
            .put("requestKey", requestKey);

    long compTaskId =
        tasks.insert(
            new DispatchTaskEntity(
                0L,
                run.id(),
                demandKey,
                null,
                demandRound,
                "COMPENSATION",
                "COMPENSATE",
                "REVERSAL",
                reverseDestId,
                reversePickupId,
                null,
                priorityInfo.priority(),
                priorityInfo.deadline(),
                priorityInfo.urgency(),
                "WAITING",
                quantity,
                0,
                0,
                null,
                false,
                simAt,
                0,
                compSnapshot.toString(),
                null,
                null,
                0L));

    long reversalId =
        reversals.insert(
            new ReversalEntity(
                0L,
                run.id(),
                requestKey,
                lineNo,
                adminId,
                planId,
                taskId,
                originalAlloc.id(),
                compTaskId,
                quantity,
                0,
                "COMPENSATING",
                reasonText,
                0,
                null,
                null,
                0L));

    audit(
        run.id(),
        simAt,
        adminId,
        requestId,
        "COMPENSATION_CREATE",
        "COMPENSATION",
        "SUCCEEDED",
        0,
        reverseDestId,
        compTaskId,
        planId,
        json.createObjectNode()
            .put("requestKey", requestKey)
            .put("lineNo", lineNo)
            .put("originalAllocationId", originalAlloc.id())
            .put("originalTripId", originalTrip.id())
            .put("reversePickupId", reversePickupId)
            .put("reverseDestinationId", reverseDestId)
            .put("quantity", quantity));

    return reversals.findById(reversalId);
  }

  private ReversalEntity insertCancelOnlyLine(
      long runId,
      String requestKey,
      int lineNo,
      long adminId,
      Long planId,
      Long taskId,
      String reasonText) {
    long id =
        reversals.insert(
            new ReversalEntity(
                0L,
                runId,
                requestKey,
                lineNo,
                adminId,
                planId,
                taskId,
                null,
                null,
                0,
                0,
                "CANCELLED",
                reasonText,
                0,
                null,
                null,
                0L));
    return reversals.findById(id);
  }

  /**
   * 计算原分配的剩余可补偿数量。
   *
   * <p>在锁定原 {@code trip_allocation} 后通过 {@code FOR SHARE} 当前读统计：仍在办理中的 {@code REQUESTED}/{@code
   * COMPENSATING} 按其承诺量 {@code quantity} 计入，已完结的 {@code COMPENSATED}/{@code PARTIAL}/{@code
   * CANCELLED}/{@code FAILED} 按实际已完成量 {@code compensated} 计入，杜绝并发超额或已补完成后的重复补偿。
   */
  private int remainingCompensatable(TripAllocationEntity lockedAlloc) {
    Long used =
        jdbc.queryForObject(
            """
            SELECT COALESCE(
              SUM(
                CASE
                  WHEN state IN ('REQUESTED', 'COMPENSATING') THEN CAST(quantity AS SIGNED)
                  ELSE CAST(compensated AS SIGNED)
                END
              ), 0
            )
            FROM reversal
            WHERE allocation_id = ?
            FOR SHARE
            """,
            Long.class,
            lockedAlloc.id());
    long consumed = used == null ? 0L : used;
    return (int) Math.max(0L, lockedAlloc.delivered() - consumed);
  }

  private PriorityInfo computeCompensationPriority(
      long runId, long destinationStationId, LocalDateTime simAt) {
    StationEntity dest = stations.findById(destinationStationId);
    StationPolicyEntity policy = policies.findByStationId(destinationStationId);
    StationInventoryEntity stock = stocks.findByRunIdAndStationId(runId, destinationStationId);
    int baseTarget = policy == null ? 0 : policy.baseTarget();

    // 优先检查目的站是否处于活动事件需求窗口，沿用事件顺位与截止时刻（架构 11.4）。
    EventWindow bestWindow = null;
    EventTargetEntity bestTarget = null;
    Map<Long, EventWindow> activeWindows = new HashMap<>();
    for (var event : events.findAllEnabled()) {
      EventWindow.active(event.id(), event.localTime(), event.weekdays(), simAt)
          .ifPresent(window -> activeWindows.put(event.id(), window));
    }
    if (!activeWindows.isEmpty()) {
      for (EventTargetEntity target :
          eventTargets.findByEventIds(List.copyOf(activeWindows.keySet()))) {
        if (target.stationId() != destinationStationId) {
          continue;
        }
        EventWindow window = activeWindows.get(target.eventId());
        if (bestWindow == null
            || window.deadline().isBefore(bestWindow.deadline())
            || (window.deadline().equals(bestWindow.deadline())
                && window.eventId() < bestWindow.eventId())) {
          bestWindow = window;
          bestTarget = target;
        }
      }
    }
    if (bestWindow != null && bestTarget != null && dest != null) {
      int effectiveTarget =
          DemandRules.target(
              baseTarget, dest.capacity(), bestTarget.targetMode(), bestTarget.targetValue());
      if ("DEMAND".equals(bestTarget.direction())) {
        return new PriorityInfo(
            bestWindow.priority(simAt), "NORMAL", bestWindow.deadline(), effectiveTarget);
      }
      return new PriorityInfo(4, "LOW", null, effectiveTarget);
    }

    if (dest != null && policy != null && stock != null) {
      DemandRules.Policy rules =
          DemandRules.Policy.fromPercentages(
              dest.capacity(),
              policy.baseTarget(),
              policy.urgentPct(),
              policy.triggerPct(),
              policy.clearPct());
      int priority = rules.priority(stock.onHand());
      return new PriorityInfo(priority, priority == 2 ? "HIGH" : "LOW", null, baseTarget);
    }
    return new PriorityInfo(4, "LOW", null, baseTarget);
  }

  private void settlePlanIfAllTripsTerminal(
      long runId, long planId, LocalDateTime simAt, Long adminId, String requestId) {
    batchExecution.settlePlanIfComplete(runId, planId, simAt, adminId, requestId);
  }

  private boolean isTripDepartedOrLoading(DispatchTripEntity trip) {
    if (!"RESERVED".equals(trip.state()) || trip.departAt() != null) {
      return true;
    }
    for (ExecutionBatchEntity batch : batches.findByTripId(trip.id())) {
      if ("PROCESSING".equals(batch.state())
          || "SUCCESS".equals(batch.state())
          || movements.findByBatchId(batch.id()) != null) {
        return true;
      }
    }
    return false;
  }

  private static boolean isCancellableBatchState(String state) {
    return "PENDING".equals(state) || "RETRY_WAIT".equals(state);
  }

  private SimulationRunEntity requireWritableActiveRun() {
    SimulationRunEntity run = runs.findActiveForUpdate();
    if (run == null) {
      throw new ApiException(ErrorCode.SERVICE_NOT_READY, "当前无活动仿真轮次");
    }
    if ("FAULTED".equals(run.clock())) {
      throw new ApiException(ErrorCode.INVARIANT_VIOLATION);
    }
    return run;
  }

  private ReversalSummaryResult loadSummaryByRequestKey(String requestKey) {
    List<ReversalEntity> lines = findLinesByRequestKey(requestKey);
    if (lines.isEmpty()) {
      throw new ApiException(ErrorCode.NOT_FOUND, "未找到撤销受理结果");
    }
    return new ReversalSummaryResult(requestKey, aggregateState(lines), lines.size());
  }

  private List<ReversalEntity> findLinesByRequestKey(String requestKey) {
    SimulationRunEntity active = runs.findActive();
    if (active != null) {
      List<ReversalEntity> inActive = reversals.findByRunIdAndRequestKey(active.id(), requestKey);
      if (!inActive.isEmpty()) {
        return inActive;
      }
    }
    Long latestRunId =
        jdbc
            .query(
                "SELECT run_id FROM reversal WHERE request_key = ? ORDER BY run_id DESC LIMIT 1",
                (rs, rowNum) -> rs.getLong("run_id"),
                requestKey)
            .stream()
            .findFirst()
            .orElse(null);
    if (latestRunId == null) {
      return List.of();
    }
    return reversals.findByRunIdAndRequestKey(latestRunId, requestKey);
  }

  private static String aggregateState(List<ReversalEntity> lines) {
    boolean anyCompensating = false;
    boolean anyCompensated = false;
    boolean anyPartial = false;
    boolean anyCancelled = false;
    boolean anyFailed = false;
    for (ReversalEntity line : lines) {
      switch (line.state()) {
        case "COMPENSATING" -> anyCompensating = true;
        case "COMPENSATED" -> anyCompensated = true;
        case "PARTIAL" -> anyPartial = true;
        case "CANCELLED" -> anyCancelled = true;
        case "FAILED" -> anyFailed = true;
        default -> {
          // REQUESTED
        }
      }
    }
    if (anyCompensating) {
      return "COMPENSATING";
    }
    if (anyPartial || (anyCompensated && (anyCancelled || anyFailed))) {
      return "PARTIAL";
    }
    if (anyCompensated) {
      return "COMPENSATED";
    }
    if (anyCancelled && !anyFailed) {
      return "CANCELLED";
    }
    if (anyFailed && !anyCancelled) {
      return "FAILED";
    }
    return "REQUESTED";
  }

  private void validateCommand(ReversalCommand command) {
    if (command == null
        || command.reasonText() == null
        || command.reasonText().isBlank()
        || command.reasonText().trim().length() > MAX_REASON_LENGTH
        || command.requestId() == null
        || command.requestId().isBlank()
        || command.requestId().length() > 64
        || command.idempotencyKey() == null
        || command.idempotencyKey().isBlank()
        || command.idempotencyKey().length() > MAX_REQUEST_KEY_LENGTH) {
      throw new ApiException(ErrorCode.INVALID_ARGUMENT, "撤销或补偿参数无效");
    }
  }

  private ObjectNode readObject(String raw) {
    if (raw == null || raw.isBlank()) {
      return json.createObjectNode();
    }
    try {
      JsonNode node = json.readTree(raw);
      return node instanceof ObjectNode obj ? obj : json.createObjectNode();
    } catch (JsonProcessingException ignored) {
      return json.createObjectNode();
    }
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
      ObjectNode detail) {
    detail.put("actorType", adminId == null ? "SYSTEM" : "ADMIN");
    logs.insert(
        new OperationLogEntity(
            0L,
            adminId,
            requestId,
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
            "REVERSAL",
            stationId,
            taskId,
            planId,
            null));
  }

  private static void requireUpdated(int rows) {
    if (rows != 1) {
      throw new ApiException(ErrorCode.VERSION_CONFLICT, "并发状态更新冲突，请重试");
    }
  }

  private record StopPlan(int stopNo, long stationId, int quantity) {}

  private record PriorityInfo(
      int priority, String urgency, LocalDateTime deadline, int effectiveTarget) {}

  public record ReversalCommand(
      String reasonText,
      boolean compensate,
      long adminId,
      String requestId,
      String idempotencyKey) {}

  public record ReversalSummaryResult(String requestKey, String state, int lineCount) {}

  public record ReversalLineView(
      int lineNo,
      Long allocationId,
      Long compensationTaskId,
      String state,
      int quantity,
      int compensated,
      int resultCode) {}

  public record ReversalDetailResult(
      String requestKey,
      Long planId,
      Long taskId,
      String reasonText,
      List<ReversalLineView> lines) {}
}
