package cn.campusbike.dispatch.application;

import cn.campusbike.campus.persistence.StationEntity;
import cn.campusbike.campus.persistence.StationMapper;
import cn.campusbike.dispatch.application.ReversalService.ReversalDetailResult;
import cn.campusbike.dispatch.persistence.BatchFailureEntity;
import cn.campusbike.dispatch.persistence.BatchFailureMapper;
import cn.campusbike.dispatch.persistence.DispatchPlanEntity;
import cn.campusbike.dispatch.persistence.DispatchPlanMapper;
import cn.campusbike.dispatch.persistence.DispatchPlanQuery;
import cn.campusbike.dispatch.persistence.DispatchPlanSortColumn;
import cn.campusbike.dispatch.persistence.DispatchTaskEntity;
import cn.campusbike.dispatch.persistence.DispatchTaskMapper;
import cn.campusbike.dispatch.persistence.DispatchTaskQuery;
import cn.campusbike.dispatch.persistence.DispatchTaskSortColumn;
import cn.campusbike.dispatch.persistence.DispatchTripEntity;
import cn.campusbike.dispatch.persistence.DispatchTripMapper;
import cn.campusbike.dispatch.persistence.ExecutionBatchEntity;
import cn.campusbike.dispatch.persistence.ExecutionBatchMapper;
import cn.campusbike.dispatch.persistence.TripAllocationMapper;
import cn.campusbike.http.ApiException;
import cn.campusbike.http.ErrorCode;
import cn.campusbike.http.PageRequest;
import cn.campusbike.http.PageResult;
import cn.campusbike.inventory.persistence.DispatchTruckEntity;
import cn.campusbike.inventory.persistence.DispatchTruckMapper;
import cn.campusbike.simulation.persistence.SimulationRunEntity;
import cn.campusbike.simulation.persistence.SimulationRunMapper;
import com.fasterxml.jackson.annotation.JsonInclude;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 统一任务池、调度方案、执行批次与撤销补偿的只读查询服务。
 *
 * <p>所有标识对外统一输出十进制正整数字符串，时间统一按 UTC 偏移的 ISO-8601 输出；拆分 {@code delivered} 与在途待卸量，避免把受理或认领误当送达。
 */
@Service
public class DispatchQueryService {
  private static final DateTimeFormatter OFFSET_TIME = DateTimeFormatter.ISO_OFFSET_DATE_TIME;
  private static final Set<String> TASK_STATES =
      Set.of("WAITING", "CLAIMED", "EXECUTING", "COMPLETED", "CANCELLED", "EXPIRED", "FAILED");
  private static final Set<String> PLAN_STATES =
      Set.of("PENDING", "EXECUTING", "SUCCESS", "PARTIAL_SUCCESS", "FAILED");
  private static final Set<String> SOURCES =
      Set.of("EVENT", "PATROL", "REPORT", "MANUAL", "COMPENSATION");
  private static final Set<String> TASK_TYPES = Set.of("PRE_DISPATCH", "REPLENISH", "COMPENSATE");
  private static final Set<String> TERMINAL_TASK_STATES =
      Set.of("COMPLETED", "CANCELLED", "EXPIRED", "FAILED");
  private static final Set<String> ACTIVE_TRIP_STATES = Set.of("RESERVED", "DEPARTED", "BLOCKED");
  private static final Pattern SENSITIVE_DETAIL =
      Pattern.compile(
          "(?i)\\b(password|passwd|pwd|cookie|token|secret|csrf|authorization|credential|session_?id)\\s*[=:]\\s*\\S+"
              + "|\\b(bearer|basic|digest)\\s+\\S+");

  private final SimulationRunMapper runs;
  private final StationMapper stations;
  private final DispatchTruckMapper trucks;
  private final DispatchTaskMapper tasks;
  private final DispatchPlanMapper plans;
  private final DispatchTripMapper trips;
  private final TripAllocationMapper allocations;
  private final ExecutionBatchMapper batches;
  private final BatchFailureMapper failures;
  private final ReversalService reversals;

  public DispatchQueryService(
      SimulationRunMapper runs,
      StationMapper stations,
      DispatchTruckMapper trucks,
      DispatchTaskMapper tasks,
      DispatchPlanMapper plans,
      DispatchTripMapper trips,
      TripAllocationMapper allocations,
      ExecutionBatchMapper batches,
      BatchFailureMapper failures,
      ReversalService reversals) {
    this.runs = runs;
    this.stations = stations;
    this.trucks = trucks;
    this.tasks = tasks;
    this.plans = plans;
    this.trips = trips;
    this.allocations = allocations;
    this.batches = batches;
    this.failures = failures;
    this.reversals = reversals;
  }

  /** 分页查询统一任务池，默认按调度优先级升序稳定排序。 */
  @Transactional(readOnly = true)
  public PageResult<TaskItemView> listTasks(TaskFilter filter, PageRequest page, Long roundId) {
    SimulationRunEntity run = resolveRun(roundId);
    String state = normalizeEnum(filter.state(), TASK_STATES, "state");
    String source = normalizeEnum(filter.source(), SOURCES, "source");
    String taskType = normalizeEnum(filter.taskType(), TASK_TYPES, "taskType");
    Integer priority = filter.priority();
    if (priority != null && (priority < 1 || priority > 4)) {
      throw new ApiException(ErrorCode.INVALID_ARGUMENT, "priority 必须为 1 到 4 的整数");
    }
    DispatchTaskSortColumn sortColumn = DispatchTaskSortColumn.PRIORITY;
    boolean ascending = true;
    if (page.sort() != null) {
      sortColumn = taskSortColumn(page.sort().field());
      ascending = page.sort().direction() == PageRequest.Direction.ASC;
    }
    DispatchTaskQuery query =
        new DispatchTaskQuery(
            run.id(),
            state,
            source,
            taskType,
            priority,
            filter.stationId(),
            filter.truckId(),
            sortColumn,
            ascending,
            offsetOf(page),
            page.size());
    long total = tasks.count(query);
    List<TaskItemView> items =
        total == 0
            ? List.of()
            : tasks.findPage(query).stream().map(DispatchQueryService::taskItem).toList();
    return PageResult.of(page, total, items);
  }

  /** 查询任务池单条摘要（创建任务 201 响应按契约返回 TaskItem）。 */
  @Transactional(readOnly = true)
  public TaskItemView getTaskItem(long taskId) {
    DispatchTaskEntity task = tasks.findById(taskId);
    if (task == null) {
      throw new ApiException(ErrorCode.NOT_FOUND, "任务不存在");
    }
    return taskItem(task);
  }

  /** 查询任务详情与全部历史分配明细。 */
  @Transactional(readOnly = true)
  public TaskDetailView getTask(long taskId) {
    DispatchTaskEntity task = tasks.findById(taskId);
    if (task == null) {
      throw new ApiException(ErrorCode.NOT_FOUND, "任务不存在");
    }
    List<TaskAllocationView> allocationViews =
        allocations.findByTaskId(taskId).stream()
            .map(
                allocation -> {
                  DispatchTripEntity trip = trips.findById(allocation.tripId());
                  if (trip == null) {
                    throw new ApiException(ErrorCode.INTERNAL_ERROR, "任务分配关联的趟次不存在");
                  }
                  return new TaskAllocationView(
                      Long.toString(allocation.id()),
                      Long.toString(allocation.tripId()),
                      Long.toString(trip.planId()),
                      Long.toString(allocation.taskId()),
                      Long.toString(allocation.stationId()),
                      allocation.stopNo(),
                      allocation.quantity(),
                      allocation.delivered(),
                      formatTime(allocation.eta()));
                })
            .toList();
    return new TaskDetailView(
        Long.toString(task.id()),
        Long.toString(task.runId()),
        task.source(),
        task.taskType(),
        task.eventId() == null ? null : Long.toString(task.eventId()),
        task.eventInstanceId(),
        task.demandRound(),
        task.reason(),
        Long.toString(task.stationId()),
        task.pickupId() == null ? null : Long.toString(task.pickupId()),
        task.priority(),
        task.urgency(),
        formatTime(task.deadline()),
        formatTime(task.simAt()),
        formatTime(task.createdAt()),
        task.state(),
        task.quantity(),
        task.claimedPending(),
        task.delivered(),
        claimable(task),
        task.truckId() == null ? null : Long.toString(task.truckId()),
        task.cancelRequested(),
        task.resultCode(),
        allocationViews);
  }

  /** 分页查询调度方案列表，创建真实时间窗左闭右开。 */
  @Transactional(readOnly = true)
  public PageResult<PlanSummaryView> listPlans(PlanFilter filter, PageRequest page, Long roundId) {
    SimulationRunEntity run = resolveRun(roundId);
    String state = normalizeEnum(filter.state(), PLAN_STATES, "state");
    String source = normalizeEnum(filter.source(), SOURCES, "source");
    if (filter.from() != null && filter.to() != null && filter.from().isAfter(filter.to())) {
      throw new ApiException(ErrorCode.INVALID_ARGUMENT, "from 不能晚于 to");
    }
    DispatchPlanSortColumn sortColumn = DispatchPlanSortColumn.CREATED_AT;
    boolean ascending = false;
    if (page.sort() != null) {
      sortColumn = planSortColumn(page.sort().field());
      ascending = page.sort().direction() == PageRequest.Direction.ASC;
    }
    DispatchPlanQuery query =
        new DispatchPlanQuery(
            run.id(),
            state,
            source,
            filter.from(),
            filter.to(),
            sortColumn,
            ascending,
            offsetOf(page),
            page.size());
    long total = plans.count(query);
    List<PlanSummaryView> items =
        total == 0
            ? List.of()
            : plans.findPage(query).stream().map(DispatchQueryService::planSummary).toList();
    return PageResult.of(page, total, items);
  }

  /** 查询方案详情、趟次及分配路由快照。 */
  @Transactional(readOnly = true)
  public PlanDetailView getPlan(long planId) {
    DispatchPlanEntity plan = plans.findById(planId);
    if (plan == null) {
      throw new ApiException(ErrorCode.NOT_FOUND, "调度方案不存在");
    }
    Map<Long, String> stationNames = new HashMap<>();
    Map<Long, String> truckCodes = new HashMap<>();
    List<TripDetailView> tripViews =
        trips.findByPlanId(planId).stream()
            .map(
                trip -> {
                  String truckCode = truckCode(trucks, truckCodes, trip.truckId());
                  String pickupName = stationName(stations, stationNames, trip.pickupId());
                  List<TripAllocationSummaryView> tripAllocations =
                      allocations.findByTripId(trip.id()).stream()
                          .map(
                              allocation ->
                                  new TripAllocationSummaryView(
                                      Long.toString(allocation.id()),
                                      Long.toString(allocation.taskId()),
                                      allocation.stopNo(),
                                      Long.toString(allocation.stationId()),
                                      stationName(stations, stationNames, allocation.stationId()),
                                      allocation.quantity(),
                                      allocation.delivered(),
                                      formatTime(allocation.eta())))
                          .toList();
                  return new TripDetailView(
                      Long.toString(trip.id()),
                      trip.tripNo(),
                      Long.toString(trip.truckId()),
                      truckCode,
                      Long.toString(trip.pickupId()),
                      pickupName,
                      trip.state(),
                      trip.quantity(),
                      formatTime(trip.departAt()),
                      formatTime(trip.eta()),
                      formatTime(trip.finishAt()),
                      trip.distanceM(),
                      trip.traveledM(),
                      tripAllocations);
                })
            .toList();
    return new PlanDetailView(
        Long.toString(plan.id()),
        Long.toString(plan.runId()),
        plan.executionKey(),
        plan.cycleNo(),
        plan.source(),
        plan.state(),
        plan.claimed(),
        plan.delivered(),
        formatTime(plan.simAt()),
        formatTime(plan.finishAt()),
        plan.cancelRequested(),
        plan.resultCode(),
        formatTime(plan.createdAt()),
        tripViews);
  }

  /** 查询方案进度：仅统计已装车且尚未卸车的实际车载在途量，不把未装车预留计入在途。 */
  @Transactional(readOnly = true)
  public PlanProgressView getPlanProgress(long planId) {
    DispatchPlanEntity plan = plans.findById(planId);
    if (plan == null) {
      throw new ApiException(ErrorCode.NOT_FOUND, "调度方案不存在");
    }
    int inTransit = 0;
    List<TripProgressView> tripViews = new java.util.ArrayList<>();
    for (DispatchTripEntity trip : trips.findByPlanId(planId)) {
      List<ExecutionBatchEntity> tripBatches = batches.findByTripId(trip.id());
      int loadedOnTrip = 0;
      int unloadedOnTrip = 0;
      for (ExecutionBatchEntity batch : tripBatches) {
        if ("SUCCESS".equals(batch.state())) {
          if ("LOAD".equals(batch.stage())) {
            loadedOnTrip += batch.quantity();
          } else if ("UNLOAD".equals(batch.stage())) {
            unloadedOnTrip += batch.quantity();
          }
        }
      }
      inTransit += Math.max(0, loadedOnTrip - unloadedOnTrip);
      List<BatchSummaryView> batchViews =
          tripBatches.stream().map(DispatchQueryService::batchSummary).toList();
      tripViews.add(
          new TripProgressView(
              Long.toString(trip.id()), trip.state(), Long.toString(trip.truckId()), batchViews));
    }
    int remaining = Math.max(0, plan.claimed() - plan.delivered());
    return new PlanProgressView(
        Long.toString(plan.id()),
        plan.state(),
        plan.claimed(),
        plan.delivered(),
        inTransit,
        remaining,
        plan.cancelRequested(),
        plan.resultCode(),
        tripViews);
  }

  /** 查询执行批次与脱敏后的失败尝试历史。 */
  @Transactional(readOnly = true)
  public BatchDetailView getBatch(long batchId) {
    ExecutionBatchEntity batch = batches.findById(batchId);
    if (batch == null) {
      throw new ApiException(ErrorCode.NOT_FOUND, "执行批次不存在");
    }
    List<BatchFailureView> failureViews =
        failures.findByBatchId(batchId).stream()
            .map(
                failure ->
                    new BatchFailureView(
                        failure.attemptNo(),
                        failure.errorCode(),
                        failure.retryable(),
                        redact(failure),
                        failure.requestId(),
                        formatTime(failure.createdAt())))
            .toList();
    return new BatchDetailView(
        Long.toString(batch.id()),
        Long.toString(batch.tripId()),
        batch.stage(),
        batch.stopNo(),
        Long.toString(batch.stationId()),
        batch.quantity(),
        formatTime(batch.dueAt()),
        batch.state(),
        batch.retryCount(),
        formatTime(batch.retryAt()),
        batch.resultCode(),
        formatTime(batch.finishAt()),
        failureViews);
  }

  /** 按撤销请求键读取逐条分配的撤销与补偿状态。 */
  @Transactional(readOnly = true)
  public ReversalDetailView getReversal(String requestKey) {
    ReversalDetailResult detail = reversals.getReversal(requestKey);
    return new ReversalDetailView(
        detail.requestKey(),
        detail.planId() == null ? null : Long.toString(detail.planId()),
        detail.taskId() == null ? null : Long.toString(detail.taskId()),
        detail.reasonText(),
        detail.lines().stream()
            .map(
                line ->
                    new ReversalLineView(
                        line.lineNo(),
                        line.allocationId() == null ? null : Long.toString(line.allocationId()),
                        line.compensationTaskId() == null
                            ? null
                            : Long.toString(line.compensationTaskId()),
                        line.state(),
                        line.quantity(),
                        line.compensated(),
                        line.resultCode()))
            .toList());
  }

  private SimulationRunEntity resolveRun(Long roundId) {
    if (roundId == null) {
      SimulationRunEntity active = runs.findActive();
      if (active == null) {
        throw new ApiException(ErrorCode.INVALID_ARGUMENT, "当前没有活动的仿真轮次");
      }
      return active;
    }
    SimulationRunEntity run = runs.findById(roundId);
    if (run == null) {
      throw new ApiException(ErrorCode.INVALID_ARGUMENT, "仿真轮次不存在");
    }
    return run;
  }

  private static TaskItemView taskItem(DispatchTaskEntity task) {
    return new TaskItemView(
        Long.toString(task.id()),
        Long.toString(task.runId()),
        task.source(),
        task.taskType(),
        task.eventId() == null ? null : Long.toString(task.eventId()),
        task.eventInstanceId(),
        task.demandRound(),
        task.reason(),
        Long.toString(task.stationId()),
        task.pickupId() == null ? null : Long.toString(task.pickupId()),
        task.priority(),
        task.urgency(),
        formatTime(task.deadline()),
        formatTime(task.simAt()),
        formatTime(task.createdAt()),
        task.state(),
        task.quantity(),
        task.claimedPending(),
        task.delivered(),
        claimable(task),
        task.truckId() == null ? null : Long.toString(task.truckId()),
        task.cancelRequested(),
        task.resultCode());
  }

  private static int claimable(DispatchTaskEntity task) {
    if (TERMINAL_TASK_STATES.contains(task.state())) {
      return 0;
    }
    return Math.max(0, task.quantity() - task.claimedPending() - task.delivered());
  }

  private static PlanSummaryView planSummary(DispatchPlanEntity plan) {
    return new PlanSummaryView(
        Long.toString(plan.id()),
        Long.toString(plan.runId()),
        plan.executionKey(),
        plan.cycleNo(),
        plan.source(),
        plan.state(),
        plan.claimed(),
        plan.delivered(),
        formatTime(plan.simAt()),
        formatTime(plan.finishAt()),
        plan.cancelRequested(),
        plan.resultCode(),
        formatTime(plan.createdAt()));
  }

  private static BatchSummaryView batchSummary(ExecutionBatchEntity batch) {
    return new BatchSummaryView(
        Long.toString(batch.id()),
        Long.toString(batch.tripId()),
        batch.stage(),
        batch.stopNo(),
        Long.toString(batch.stationId()),
        batch.quantity(),
        formatTime(batch.dueAt()),
        batch.state(),
        batch.retryCount(),
        formatTime(batch.retryAt()),
        batch.resultCode(),
        formatTime(batch.finishAt()));
  }

  private static DispatchTaskSortColumn taskSortColumn(String field) {
    return switch (field) {
      case "priority" -> DispatchTaskSortColumn.PRIORITY;
      case "deadline" -> DispatchTaskSortColumn.DEADLINE;
      case "createdAt" -> DispatchTaskSortColumn.CREATED_AT;
      case "updatedAt" -> DispatchTaskSortColumn.UPDATED_AT;
      case "id" -> DispatchTaskSortColumn.ID;
      default -> throw new ApiException(ErrorCode.INVALID_ARGUMENT, "sort 使用了不支持的排序字段");
    };
  }

  private static DispatchPlanSortColumn planSortColumn(String field) {
    return switch (field) {
      case "createdAt" -> DispatchPlanSortColumn.CREATED_AT;
      case "simAt" -> DispatchPlanSortColumn.SIM_AT;
      case "finishAt" -> DispatchPlanSortColumn.FINISH_AT;
      case "id" -> DispatchPlanSortColumn.ID;
      default -> throw new ApiException(ErrorCode.INVALID_ARGUMENT, "sort 使用了不支持的排序字段");
    };
  }

  private static String normalizeEnum(String value, Set<String> allowed, String field) {
    if (value == null) {
      return null;
    }
    if (!allowed.contains(value)) {
      throw new ApiException(ErrorCode.INVALID_ARGUMENT, field + " 取值无效");
    }
    return value;
  }

  private static int offsetOf(PageRequest page) {
    long offset = page.offset();
    if (offset > Integer.MAX_VALUE) {
      throw new ApiException(ErrorCode.INVALID_ARGUMENT, "page 超出范围");
    }
    return (int) offset;
  }

  private static String stationName(
      StationMapper stations, Map<Long, String> cache, long stationId) {
    return cache.computeIfAbsent(
        stationId,
        id -> {
          StationEntity station = stations.findById(id);
          return station == null ? null : station.name();
        });
  }

  private static String truckCode(
      DispatchTruckMapper trucks, Map<Long, String> cache, long truckId) {
    return cache.computeIfAbsent(
        truckId,
        id -> {
          DispatchTruckEntity truck = trucks.findById(id);
          return truck == null ? null : truck.code();
        });
  }

  private static String redact(BatchFailureEntity failure) {
    String detail = failure.detail();
    if (detail == null) {
      return "";
    }
    return SENSITIVE_DETAIL.matcher(detail).replaceAll("[REDACTED]");
  }

  private static String formatTime(LocalDateTime value) {
    return value == null ? null : OFFSET_TIME.format(value.atOffset(ZoneOffset.UTC));
  }

  public record TaskFilter(
      String state,
      String source,
      String taskType,
      Integer priority,
      Long stationId,
      Long truckId) {}

  public record PlanFilter(String state, String source, LocalDateTime from, LocalDateTime to) {}

  public record TaskItemView(
      String id,
      String roundId,
      String source,
      String taskType,
      String eventId,
      String eventInstanceId,
      int demandRound,
      String reason,
      String stationId,
      String pickupId,
      int priority,
      String urgency,
      String deadline,
      String simAt,
      String createdAt,
      String state,
      int quantity,
      int claimedPending,
      int delivered,
      int claimable,
      String truckId,
      boolean cancelRequested,
      int resultCode) {}

  public record TaskDetailView(
      String id,
      String roundId,
      String source,
      String taskType,
      String eventId,
      String eventInstanceId,
      int demandRound,
      String reason,
      String stationId,
      String pickupId,
      int priority,
      String urgency,
      String deadline,
      String simAt,
      String createdAt,
      String state,
      int quantity,
      int claimedPending,
      int delivered,
      int claimable,
      String truckId,
      boolean cancelRequested,
      int resultCode,
      List<TaskAllocationView> allocations) {}

  public record TaskAllocationView(
      String id,
      String tripId,
      String planId,
      String taskId,
      String stationId,
      int stopNo,
      int quantity,
      int delivered,
      String eta) {}

  public record PlanSummaryView(
      String id,
      String roundId,
      String executionKey,
      long cycleNo,
      String source,
      String state,
      int claimed,
      int delivered,
      String simAt,
      String finishAt,
      boolean cancelRequested,
      int resultCode,
      String createdAt) {}

  public record PlanDetailView(
      String id,
      String roundId,
      String executionKey,
      long cycleNo,
      String source,
      String state,
      int claimed,
      int delivered,
      String simAt,
      String finishAt,
      boolean cancelRequested,
      int resultCode,
      String createdAt,
      List<TripDetailView> trips) {}

  public record TripDetailView(
      String id,
      int tripNo,
      String truckId,
      @JsonInclude(JsonInclude.Include.NON_NULL) String truckCode,
      String pickupId,
      @JsonInclude(JsonInclude.Include.NON_NULL) String pickupName,
      String state,
      int quantity,
      String departAt,
      String eta,
      String finishAt,
      int distanceM,
      int traveledM,
      List<TripAllocationSummaryView> allocations) {}

  public record TripAllocationSummaryView(
      String id,
      String taskId,
      int stopNo,
      String stationId,
      @JsonInclude(JsonInclude.Include.NON_NULL) String stationName,
      int quantity,
      int delivered,
      String eta) {}

  public record PlanProgressView(
      String id,
      String state,
      int claimed,
      int delivered,
      int inTransit,
      int remaining,
      boolean cancelRequested,
      int resultCode,
      List<TripProgressView> trips) {}

  public record TripProgressView(
      String id, String state, String truckId, List<BatchSummaryView> batches) {}

  public record BatchSummaryView(
      String id,
      String tripId,
      String stage,
      int stopNo,
      String stationId,
      int quantity,
      String dueAt,
      String state,
      int retryCount,
      String retryAt,
      int resultCode,
      String finishAt) {}

  public record BatchDetailView(
      String id,
      String tripId,
      String stage,
      int stopNo,
      String stationId,
      int quantity,
      String dueAt,
      String state,
      int retryCount,
      String retryAt,
      int resultCode,
      String finishAt,
      List<BatchFailureView> failures) {}

  public record BatchFailureView(
      int attemptNo,
      int errorCode,
      boolean retryable,
      String detail,
      String requestId,
      String createdAt) {}

  public record ReversalDetailView(
      String requestKey,
      String planId,
      String taskId,
      String reasonText,
      List<ReversalLineView> lines) {}

  public record ReversalLineView(
      int lineNo,
      String allocationId,
      String compensationTaskId,
      String state,
      int quantity,
      int compensated,
      int resultCode) {}
}
