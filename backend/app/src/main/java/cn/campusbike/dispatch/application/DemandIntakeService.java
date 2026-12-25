package cn.campusbike.dispatch.application;

import cn.campusbike.campus.persistence.CampusEventMapper;
import cn.campusbike.campus.persistence.EventTargetEntity;
import cn.campusbike.campus.persistence.EventTargetMapper;
import cn.campusbike.campus.persistence.StationEntity;
import cn.campusbike.campus.persistence.StationMapper;
import cn.campusbike.campus.persistence.StationPolicyEntity;
import cn.campusbike.campus.persistence.StationPolicyMapper;
import cn.campusbike.dispatch.domain.DemandRules;
import cn.campusbike.dispatch.domain.EventWindow;
import cn.campusbike.dispatch.domain.RealtimeAlert;
import cn.campusbike.dispatch.persistence.DispatchPlanMapper;
import cn.campusbike.dispatch.persistence.DispatchTaskEntity;
import cn.campusbike.dispatch.persistence.DispatchTaskMapper;
import cn.campusbike.dispatch.persistence.DispatchTripEntity;
import cn.campusbike.dispatch.persistence.DispatchTripMapper;
import cn.campusbike.dispatch.persistence.ExecutionBatchMapper;
import cn.campusbike.dispatch.persistence.TripAllocationMapper;
import cn.campusbike.http.ApiException;
import cn.campusbike.http.ErrorCode;
import cn.campusbike.http.IdempotencyGuard;
import cn.campusbike.http.OperationLogEntity;
import cn.campusbike.http.OperationLogMapper;
import cn.campusbike.inventory.application.InventoryService;
import cn.campusbike.inventory.persistence.DispatchTruckMapper;
import cn.campusbike.inventory.persistence.StationInventoryEntity;
import cn.campusbike.inventory.persistence.StationInventoryMapper;
import cn.campusbike.simulation.persistence.SimulationRunEntity;
import cn.campusbike.simulation.persistence.SimulationRunMapper;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.springframework.http.HttpMethod;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional(isolation = Isolation.READ_COMMITTED)
public class DemandIntakeService {
  private static final String WAITING = "WAITING";
  private static final String CANCELLED = "CANCELLED";
  private static final String COMPLETED = "COMPLETED";
  private static final String EXPIRED = "EXPIRED";
  private static final String PRE_DISPATCH = "PRE_DISPATCH";
  private static final String REPLENISH = "REPLENISH";
  private static final Set<String> ACTIVE = Set.of(WAITING, "CLAIMED", "EXECUTING");
  private static final int MAX_NOTE_LENGTH = 256;
  private static final int MAX_EVENT_KEY_LENGTH = 128;
  private static final int MAX_EXTRA_DEMAND = 720;
  private static final int MAX_DUE_MINUTES = 1440;

  private final SimulationRunMapper runs;
  private final StationMapper stations;
  private final StationPolicyMapper policies;
  private final StationInventoryMapper stocks;
  private final CampusEventMapper events;
  private final EventTargetMapper targets;
  private final DispatchTaskMapper tasks;
  private final TripAllocationMapper allocations;
  private final DispatchTripMapper trips;
  private final DispatchPlanMapper plans;
  private final ExecutionBatchMapper batches;
  private final DispatchTruckMapper trucks;
  private final InventoryService inventory;
  private final OperationLogMapper logs;
  private final IdempotencyGuard idempotency;
  private final ObjectMapper json;
  private final JdbcTemplate jdbc;
  private final ReservationEtaProvider reservationEtas;
  private final BorrowForecastService borrowForecast;

  public DemandIntakeService(
      SimulationRunMapper runs,
      StationMapper stations,
      StationPolicyMapper policies,
      StationInventoryMapper stocks,
      CampusEventMapper events,
      EventTargetMapper targets,
      DispatchTaskMapper tasks,
      TripAllocationMapper allocations,
      DispatchTripMapper trips,
      DispatchPlanMapper plans,
      ExecutionBatchMapper batches,
      DispatchTruckMapper trucks,
      InventoryService inventory,
      OperationLogMapper logs,
      IdempotencyGuard idempotency,
      ObjectMapper json,
      JdbcTemplate jdbc,
      ReservationEtaProvider reservationEtas,
      BorrowForecastService borrowForecast) {
    this.runs = runs;
    this.stations = stations;
    this.policies = policies;
    this.stocks = stocks;
    this.events = events;
    this.targets = targets;
    this.tasks = tasks;
    this.allocations = allocations;
    this.trips = trips;
    this.plans = plans;
    this.batches = batches;
    this.trucks = trucks;
    this.inventory = inventory;
    this.logs = logs;
    this.idempotency = idempotency;
    this.json = json;
    this.jdbc = jdbc;
    this.reservationEtas = reservationEtas;
    this.borrowForecast = borrowForecast;
  }

  /** 在 EVENT 阶段调用。每秒处理窗口到期，整分钟检查需求。 */
  public void evaluateCycle(long runId, LocalDateTime simAt) {
    var run = lockRun();
    if (run.id() != runId || !run.simAt().equals(simAt)) {
      throw new ApiException(ErrorCode.STATE_CONFLICT);
    }
    if (!"RUNNING".equals(run.clock())
        && !("PAUSED".equals(run.clock()) && run.stepTargetSimAt() != null)) {
      return;
    }
    var trigger = new Trigger(null, "intake-" + runId + "-" + simAt, "PATROL", "THRESHOLD", null);
    if (simAt.getSecond() == 0 && simAt.getNano() == 0) {
      inspect(load(run), null, trigger, true);
    } else if (hasExpiredEventWork(run)) {
      var context = load(run);
      for (var station : context.stations()) {
        expire(context, station, trigger);
      }
    }
  }

  public InspectionResult inspect(Long stationId, long adminId, String requestId) {
    var trigger = new Trigger(adminId, requestId, "MANUAL", "MANUAL_INSPECTION", null);
    return inspect(load(lockRun()), stationId, trigger, false);
  }

  public ReportResult submitReport(
      long stationId, ReportReason reason, String note, long adminId, String requestId) {
    return submitReport(stationId, reason, note, null, null, null, null, adminId, requestId);
  }

  /**
   * 提交缺车/积压上报，支持事件键与幂等键去重以及额外借车需求。
   *
   * <p>相同 {@code Idempotency-Key} 或相同 {@code eventKey} 重复提交时返回已有任务并标记 {@code
   * deduplicated=true}，不重复增加需求也不重复派车；不同 {@code eventKey} 的新增需求按最新剩余缺口重新核算，只补差额。
   */
  public ReportResult submitReport(
      long stationId,
      ReportReason reason,
      String note,
      String eventKey,
      Integer extraDemand,
      Integer dueMinutes,
      String idempotencyKey,
      long adminId,
      String requestId) {
    validateNote(note);
    validateReportOptions(reason, eventKey, extraDemand, dueMinutes);
    var trigger = new Trigger(adminId, requestId, "REPORT", reason.name(), note);
    if (idempotencyKey != null && !idempotencyKey.isBlank()) {
      var body = json.createObjectNode().put("stationId", Long.toString(stationId));
      body.put("reason", reason.name());
      body.put("note", note);
      body.put("eventKey", eventKey);
      body.put("extraDemand", extraDemand);
      body.put("dueMinutes", dueMinutes);
      var processed = new java.util.concurrent.atomic.AtomicReference<ReportResult>();
      var record =
          idempotency.execute(
              adminId,
              idempotencyKey,
              HttpMethod.POST,
              "/api/v1/reports",
              null,
              body,
              () -> {
                var result =
                    processReport(stationId, reason, eventKey, extraDemand, dueMinutes, trigger);
                processed.set(result);
                return result.taskId() == null ? "0" : Long.toString(result.taskId());
              });
      if (processed.get() != null) {
        return processed.get();
      }
      return deduplicatedResult(record.responseReference(), eventKey, trigger);
    }
    return processReport(stationId, reason, eventKey, extraDemand, dueMinutes, trigger);
  }

  private ReportResult processReport(
      long stationId,
      ReportReason reason,
      String eventKey,
      Integer extraDemand,
      Integer dueMinutes,
      Trigger trigger) {
    var context = load(lockRun());
    var station = requireStation(context, stationId);
    if (eventKey != null) {
      var existing = findTaskByEventKey(context.run().id(), eventKey);
      if (existing != null) {
        var stock = stock(context, stationId);
        var gap = gapDetail(context.run().id(), station, stock, existing.deadline());
        var result =
            new ReportResult(
                existing.id(),
                "DEDUPLICATED",
                0,
                "重复上报已去重，返回已有事件/任务",
                true,
                gap.remainingGap(),
                eventKey);
        auditResult(context.run(), trigger, stationId, existing.id(), result);
        return result;
      }
    }
    if (reason == ReportReason.SURPLUS_REPORT) {
      var stock = stock(context, stationId);
      int upcoming = upcomingBorrow(context.run(), station.id());
      int available =
          DemandRules.availableSupply(
              target(station), stock.onHand(), stock.reservedOut(), upcoming);
      var result = new ReportResult(null, "RECORDED_ONLY", 0, "已登记为候选来源", false, 0, eventKey);
      var detail =
          json.<ObjectNode>valueToTree(result)
              .put("candidateSource", true)
              .put("availableSupply", available)
              .put("donorReservedBorrow", upcoming)
              .put("donorAvailableSupply", available);
      audit(context.run(), trigger, "DEMAND_REPORT", stationId, null, 0, detail);
      return result;
    }

    boolean automatic = runsAutomatically(context.run());
    Outcome outcome =
        automatic
            ? evaluate(
                context, station, trigger, false, extraDemand == null ? 0 : extraDemand, dueMinutes)
            : Outcome.none(0);
    String disposition =
        !automatic
            ? "RECORDED_ONLY"
            : outcome.resultCode() != 0
                ? "SUPPRESSED"
                : station.event() != null
                    ? "LINKED_EVENT"
                    : outcome.taskId() == null
                        ? "RECORDED_ONLY"
                        : outcome.created() ? "CREATED_TASK" : "MERGED_TASK";
    String detail =
        switch (disposition) {
          case "LINKED_EVENT" -> "已关联活动作息事件";
          case "CREATED_TASK" -> "已登记补车需求";
          case "MERGED_TASK" -> "已归并补车需求";
          case "SUPPRESSED" -> "站点处于冷却或需求已取消";
          default -> "已登记缺车上报";
        };
    var stock = stock(context, stationId);
    LocalDateTime dueAt =
        outcome.taskId() == null
            ? (dueMinutes == null ? null : context.run().simAt().plusMinutes(dueMinutes))
            : tasks.findById(outcome.taskId()).deadline();
    var gap = gapDetail(context.run().id(), station, stock, dueAt);
    if (eventKey != null && outcome.taskId() != null) {
      attachEventKey(outcome.taskId(), eventKey, extraDemand, dueMinutes);
    }
    var result =
        new ReportResult(
            outcome.taskId(),
            disposition,
            outcome.resultCode(),
            detail,
            false,
            gap.remainingGap(),
            eventKey);
    auditResult(context.run(), trigger, stationId, outcome.taskId(), result);
    return result;
  }

  private ReportResult deduplicatedResult(String reference, String eventKey, Trigger trigger) {
    var context = load(lockRun());
    Long taskId = "0".equals(reference) ? null : Long.parseLong(reference);
    DispatchTaskEntity task = taskId == null ? null : tasks.findById(taskId);
    Long stationId = task == null ? null : task.stationId();
    int remainingGap = 0;
    if (task != null) {
      var station = requireStation(context, task.stationId());
      remainingGap =
          gapDetail(context.run().id(), station, stock(context, task.stationId()), task.deadline())
              .remainingGap();
    }
    var result =
        new ReportResult(
            taskId, "DEDUPLICATED", 0, "重复上报已去重，返回已有事件/任务", true, remainingGap, eventKey);
    auditResult(context.run(), trigger, stationId, taskId, result);
    return result;
  }

  private void auditResult(
      SimulationRunEntity run, Trigger trigger, Long stationId, Long taskId, ReportResult result) {
    var auditDetail = json.<ObjectNode>valueToTree(result);
    if (stationId != null) {
      var station = requireStation(load(run), stationId);
      if (station.event() != null) {
        auditDetail.put("eventInstanceId", station.event().window().instanceId());
      }
    }
    audit(run, trigger, "DEMAND_REPORT", stationId, taskId, result.resultCode(), auditDetail);
  }

  private DispatchTaskEntity findTaskByEventKey(long runId, String eventKey) {
    var ids =
        jdbc.queryForList(
            """
            SELECT id FROM dispatch_task
            WHERE run_id = ? AND JSON_UNQUOTE(JSON_EXTRACT(snapshot, '$.eventKey')) = ?
            ORDER BY id DESC
            """,
            Long.class,
            runId,
            eventKey);
    for (long id : ids) {
      var task = tasks.findById(id);
      if (task != null) {
        return task;
      }
    }
    return null;
  }

  private void attachEventKey(
      long taskId, String eventKey, Integer extraDemand, Integer dueMinutes) {
    var task = tasks.findByIdForUpdate(taskId);
    if (task == null) {
      return;
    }
    var snapshot = readObject(task.snapshot());
    snapshot.put("eventKey", eventKey);
    if (extraDemand != null && !snapshot.has("reportExtraDemand")) {
      snapshot.put("reportExtraDemand", extraDemand);
    }
    if (dueMinutes != null) {
      snapshot.put("reportDueMinutes", dueMinutes);
    }
    changed(
        jdbc.update(
            "UPDATE dispatch_task SET snapshot = ?, version = version + 1 WHERE id = ? AND version = ?",
            snapshot.toString(),
            taskId,
            task.version()));
  }

  private static void validateReportOptions(
      ReportReason reason, String eventKey, Integer extraDemand, Integer dueMinutes) {
    if (eventKey != null
        && (eventKey.isBlank()
            || eventKey.codePointCount(0, eventKey.length()) > MAX_EVENT_KEY_LENGTH)) {
      throw new ApiException(
          ErrorCode.INVALID_ARGUMENT, "eventKey 必须为 1 到 " + MAX_EVENT_KEY_LENGTH + " 个字符");
    }
    if (extraDemand != null && (extraDemand <= 0 || extraDemand > MAX_EXTRA_DEMAND)) {
      throw new ApiException(
          ErrorCode.INVALID_ARGUMENT, "extraDemand 必须为 1 到 " + MAX_EXTRA_DEMAND + " 的整数");
    }
    if (dueMinutes != null && (dueMinutes <= 0 || dueMinutes > MAX_DUE_MINUTES)) {
      throw new ApiException(
          ErrorCode.INVALID_ARGUMENT, "dueMinutes 必须为 1 到 " + MAX_DUE_MINUTES + " 的整数");
    }
    if (reason == ReportReason.SURPLUS_REPORT && (extraDemand != null || dueMinutes != null)) {
      throw new ApiException(ErrorCode.INVALID_ARGUMENT, "积压候选不支持 extraDemand 或 dueMinutes");
    }
  }

  private int upcomingBorrow(SimulationRunEntity run, long stationId) {
    return borrowForecast.upcomingBorrows(run.id(), stationId, run.simAt());
  }

  public long createManualTask(
      long stationId, String note, long adminId, String requestId, String idempotencyKey) {
    validateNote(note);
    var trigger = new Trigger(adminId, requestId, "MANUAL", "MANUAL_TASK", note);
    var body = json.createObjectNode().put("stationId", stationId).put("note", note);
    var entry =
        idempotency.execute(
            adminId,
            idempotencyKey,
            HttpMethod.POST,
            "/api/v1/tasks",
            null,
            body,
            () -> {
              var run = lockRun();
              requireRunning(run);
              var context = load(run);
              var station = requireStation(context, stationId);
              if (station.event() != null) {
                throw new ApiException(ErrorCode.COOLDOWN_OR_EVENT_OVERRIDE);
              }
              var outcome = evaluate(context, station, trigger, true);
              if (outcome.taskId() == null) {
                throw new ApiException(
                    outcome.resultCode() == 0
                        ? ErrorCode.INSUFFICIENT_CAPACITY
                        : ErrorCode.COOLDOWN_OR_EVENT_OVERRIDE);
              }
              audit(
                  run,
                  trigger,
                  "MANUAL_TASK",
                  stationId,
                  outcome.taskId(),
                  0,
                  json.createObjectNode().put("modeEpoch", run.modeEpoch()));
              return Long.toString(outcome.taskId());
            });
    return Long.parseLong(entry.responseReference());
  }

  public PreDispatchResult rerunEvent(
      long eventId, LocalDate localDate, long adminId, String requestId, String idempotencyKey) {
    var trigger = new Trigger(adminId, requestId, "MANUAL", "EVENT_RERUN", null);
    var body =
        json.createObjectNode().put("eventId", eventId).put("localDate", localDate.toString());
    var entry =
        idempotency.execute(
            adminId,
            idempotencyKey,
            HttpMethod.POST,
            "/api/v1/plans/pre-dispatch",
            null,
            body,
            () -> {
              var run = lockRun();
              requireRunning(run);
              var event = events.findById(eventId);
              if (event == null) {
                throw new ApiException(ErrorCode.NOT_FOUND);
              }
              var window =
                  EventWindow.onDate(eventId, event.localTime(), event.weekdays(), localDate)
                      .filter(value -> event.enabled() && value.contains(run.simAt()))
                      .orElseThrow(() -> new ApiException(ErrorCode.INSUFFICIENT_TIME));
              var context = load(run);
              var items = new ArrayList<PreDispatchItem>();
              for (var station : context.stations()) {
                if (station.event() != null && window.equals(station.event().window())) {
                  var outcome = evaluate(context, station, trigger, true);
                  items.add(
                      new PreDispatchItem(
                          station.id(),
                          outcome.demandRound(),
                          outcome.taskId(),
                          outcome.resultCode()));
                }
              }
              var result = new PreDispatchResult(eventId, window.instanceId(), List.copyOf(items));
              var detail = json.createObjectNode();
              detail.set("result", json.valueToTree(result));
              long logId = audit(run, trigger, "EVENT_RERUN", null, null, 0, detail);
              return Long.toString(logId);
            });
    String detail =
        jdbc.queryForObject(
            "SELECT detail FROM operation_log WHERE id = ?",
            String.class,
            Long.parseLong(entry.responseReference()));
    try {
      return json.treeToValue(readObject(detail).required("result"), PreDispatchResult.class);
    } catch (JsonProcessingException failure) {
      throw new IllegalStateException("无法读取已受理的事件补跑结果", failure);
    }
  }

  /** 供排程读取实时供给量与本轮积压上报的候选标记。 */
  public List<SupplyStation> supplySnapshot(long runId) {
    var run = lockRun();
    if (run.id() != runId) {
      throw new ApiException(ErrorCode.STATE_CONFLICT);
    }
    var context = load(run);
    var reported =
        Set.copyOf(
            jdbc.queryForList(
                """
        SELECT DISTINCT station_id FROM operation_log
        WHERE run_id = ? AND reason = 'SURPLUS_REPORT' AND station_id IS NOT NULL
        """,
                Long.class,
                runId));
    return context.stations().stream()
        .map(
            station -> {
              var stock = stock(context, station.id());
              int target = target(station);
              int upcomingBorrow = upcomingBorrow(run, station.id());
              int available =
                  DemandRules.availableSupply(
                      target, stock.onHand(), stock.reservedOut(), upcomingBorrow);
              return new SupplyStation(
                  station.id(),
                  target,
                  available,
                  reported.contains(station.id()),
                  upcomingBorrow,
                  available);
            })
        .toList();
  }

  private InspectionResult inspect(
      Context context, Long stationId, Trigger trigger, boolean cycle) {
    var selected =
        stationId == null ? context.stations() : List.of(requireStation(context, stationId));
    var taskIds = new ArrayList<Long>();
    int shortages = 0;
    for (var station : selected) {
      if (cycle || runsAutomatically(context.run())) {
        var source =
            trigger.adminId() == null && station.event() != null
                ? new Trigger(null, trigger.requestId(), "EVENT", "EVENT_WINDOW", null)
                : trigger;
        var outcome = evaluate(context, station, source, false);
        if (outcome.taskId() != null) {
          taskIds.add(outcome.taskId());
        }
      }
      if (gapDetail(context.run().id(), station, stock(context, station.id()), dueAt(station))
              .remainingGap()
          > 0) {
        shortages++;
      }
    }
    var result =
        new InspectionResult(
            selected.size(),
            shortages,
            context.run().simAt(),
            context.run().mode(),
            List.copyOf(taskIds));
    if (!cycle) {
      audit(
          context.run(),
          trigger,
          "DEMAND_INSPECTION",
          stationId,
          null,
          0,
          json.valueToTree(result));
    }
    return result;
  }

  private Outcome evaluate(
      Context context, StationDemand station, Trigger trigger, boolean explicit) {
    return evaluate(context, station, trigger, explicit, 0, null);
  }

  private Outcome evaluate(
      Context context,
      StationDemand station,
      Trigger trigger,
      boolean explicit,
      int extraDemand,
      Integer dueMinutes) {
    expire(context, station, trigger);
    boolean automatic = "AUTO".equals(context.run().mode());
    if (station.event() != null) {
      for (var task : activeTasks(context.run().id(), station.id(), REPLENISH)) {
        closeTask(
            context,
            task,
            trigger,
            CANCELLED,
            ErrorCode.COOLDOWN_OR_EVENT_OVERRIDE,
            "EVENT_TAKEOVER");
      }
      return evaluateEvent(
          context,
          station,
          stock(context, station.id()),
          trigger,
          automatic,
          explicit,
          extraDemand);
    }
    return evaluateRealtime(
        context,
        station,
        stock(context, station.id()),
        trigger,
        automatic,
        explicit,
        extraDemand,
        dueMinutes);
  }

  private Outcome evaluateEvent(
      Context context,
      StationDemand station,
      StationInventoryEntity stock,
      Trigger trigger,
      boolean automatic,
      boolean explicit,
      int extraDemand) {
    var run = context.run();
    var window = station.event().window();
    String instance = window.instanceId();
    Integer latestRound = tasks.findMaxDemandRound(run.id(), station.id(), instance);
    var latest =
        latestRound == null
            ? null
            : tasks.findByRunIdAndDemandKey(
                run.id(), eventKey(station.id(), instance, latestRound));
    int round = latestRound == null ? 1 : latestRound;
    if (!"DEMAND".equals(station.event().target().direction())) {
      return Outcome.none(round);
    }
    int existingExtra = latest == null ? 0 : extraOf(latest);
    int totalExtra = existingExtra + extraDemand;
    var detail = gapDetail(run.id(), station, stock, window.deadline(), totalExtra);
    int gap = detail.remainingGap();
    int priority = window.priority(run.simAt());
    if (isActive(latest) && !latest.cancelRequested()) {
      if (automatic || explicit || authorized(latest, run)) {
        return merge(
            context,
            station,
            latest,
            trigger,
            explicit,
            gap,
            priority,
            "NORMAL",
            totalExtra,
            detail);
      }
      return Outcome.none(round);
    }
    if (!(explicit || automatic)) {
      return Outcome.none(round);
    }
    if (latest != null) {
      var snapshot = readObject(latest.snapshot());
      if (isActive(latest)
          || gap > 0
              && CANCELLED.equals(latest.state())
              && cooling(stock.cooldownUntil(), run.simAt())) {
        return new Outcome(null, false, round, ErrorCode.COOLDOWN_OR_EVENT_OVERRIDE.code());
      }
      if (!"EVENT_SUPERSEDED".equals(snapshot.path("closedBy").asText())) {
        int previousGap =
            terminalEventGap(run, station, stock, latest, snapshot, trigger, gap, totalExtra);
        if (gap <= previousGap) {
          return gap == 0
              ? Outcome.none(round)
              : new Outcome(null, false, round, ErrorCode.COOLDOWN_OR_EVENT_OVERRIDE.code());
        }
      }
      round++;
    }
    if (gap == 0) {
      return Outcome.none(latestRound == null ? 1 : latestRound);
    }
    return create(
        context,
        station,
        stock,
        trigger,
        explicit,
        eventKey(station.id(), instance, round),
        round,
        gap,
        priority,
        "NORMAL",
        totalExtra,
        detail,
        null);
  }

  private int terminalEventGap(
      SimulationRunEntity run,
      StationDemand station,
      StationInventoryEntity stock,
      DispatchTaskEntity task,
      ObjectNode snapshot,
      Trigger trigger,
      int gap,
      int extraDemand) {
    int expected =
        Math.max(
            0,
            snapshot.path("lastGap").asInt(task.quantity())
                + snapshot.path("lastClaimed").asInt()
                + snapshot.path("lastDelivered").asInt()
                - task.delivered()
                - task.claimedPending());
    if (expected == 0) {
      return 0;
    }
    Integer observed =
        jdbc.queryForObject(
            """
        SELECT MIN(CAST(JSON_UNQUOTE(JSON_EXTRACT(detail, '$.gap')) AS UNSIGNED)) FROM operation_log
        WHERE task_id = ? AND action = 'EVENT_GAP_RECOVERED'
        """,
            Integer.class,
            task.id());
    int limit = observed == null ? expected : Math.min(observed, expected);
    if (gap < limit && Math.max(0, target(station, extraDemand) - stock.onHand()) <= gap) {
      audit(
          run,
          trigger,
          "EVENT_GAP_RECOVERED",
          station.id(),
          task.id(),
          0,
          json.createObjectNode().put("gap", gap));
      return gap;
    }
    return limit;
  }

  private Outcome evaluateRealtime(
      Context context,
      StationDemand station,
      StationInventoryEntity stock,
      Trigger trigger,
      boolean automatic,
      boolean explicit,
      int extraDemand,
      Integer dueMinutes) {
    var run = context.run();
    long cycle = stock.alertCycle();
    var latest =
        cycle == 0
            ? null
            : tasks.findByRunIdAndDemandKey(run.id(), realtimeKey(station.id(), cycle));
    boolean continuing = isActive(latest) && !latest.cancelRequested();
    if (!(automatic || explicit || continuing && authorized(latest, run))) {
      return Outcome.none(1);
    }
    var cfg = station.policy();
    var policy =
        DemandRules.Policy.fromPercentages(
            station.definition().capacity(),
            cfg.baseTarget(),
            cfg.urgentPct(),
            cfg.triggerPct(),
            cfg.clearPct());
    var simAt = run.simAt();
    var alert = new RealtimeAlert(stock.alertOpen(), cycle, stock.cooldownUntil());
    int existingExtra = latest == null ? 0 : extraOf(latest);
    int totalExtra = existingExtra + extraDemand;
    LocalDateTime dueAt =
        latest != null && latest.deadline() != null
            ? latest.deadline()
            : dueMinutes == null ? null : simAt.plusMinutes(dueMinutes);
    var detail = gapDetail(run.id(), station, stock, dueAt, totalExtra);
    int gap = detail.remainingGap();
    int priority = policy.priority(stock.onHand());
    String urgency = priority == 2 ? "HIGH" : "LOW";
    if (latest != null && !isActive(latest)) {
      alert = alert.afterTask(terminalSimAt(latest), simAt, cfg.cooldownMinutes());
    }
    alert = alert.observe(policy, stock.onHand(), simAt, cfg.cooldownMinutes());
    if (continuing) {
      var outcome =
          merge(
              context,
              station,
              latest,
              trigger,
              explicit,
              gap,
              priority,
              urgency,
              totalExtra,
              detail);
      if (outcome.taskId() == null) {
        alert = alert.afterTask(simAt, simAt, cfg.cooldownMinutes());
      }
      saveAlert(context, stock, alert);
      return outcome;
    }

    boolean reported = "SHORTAGE_REPORT".equals(trigger.reason());
    boolean eligible = policy.alertOpen(stock.alertOpen(), stock.onHand()) || explicit || reported;
    if (eligible && gap > 0 && (alert.coolingAt(simAt) || isActive(latest))) {
      saveAlert(
          context,
          stock,
          new RealtimeAlert(stock.alertOpen() && alert.open(), cycle, alert.cooldownUntil()));
      int code = ErrorCode.COOLDOWN_OR_EVENT_OVERRIDE.code();
      if (trigger.adminId() == null
          && logs.findAllByRequestId(trigger.requestId()).stream()
              .noneMatch(
                  row ->
                      "DEMAND_SUPPRESSED".equals(row.action())
                          && Objects.equals(row.stationId(), station.id()))) {
        audit(
            run,
            trigger,
            "DEMAND_SUPPRESSED",
            station.id(),
            null,
            code,
            json.createObjectNode().put("gap", gap));
      }
      return new Outcome(null, false, 1, code);
    }

    boolean newTask = eligible && gap > 0;
    if (alert.open() && !stock.alertOpen() || newTask && (cycle == 0 || latest != null)) {
      alert = alert.nextCycle();
    }
    saveAlert(context, stock, alert);
    if (!newTask) {
      return Outcome.none(1);
    }
    return create(
        context,
        station,
        stock,
        trigger,
        explicit,
        realtimeKey(station.id(), alert.cycle()),
        1,
        gap,
        priority,
        urgency,
        totalExtra,
        detail,
        dueMinutes);
  }

  private Outcome create(
      Context context,
      StationDemand station,
      StationInventoryEntity stock,
      Trigger trigger,
      boolean explicit,
      String key,
      int round,
      int gap,
      int priority,
      String urgency,
      int extraDemand,
      DemandRules.DeadlineGap detail,
      Integer dueMinutes) {
    var run = context.run();
    var window = station.event() == null ? null : station.event().window();
    var snapshot =
        json.createObjectNode()
            .put("simAt", run.simAt().toString())
            .put("stationId", station.id())
            .put("onHand", stock.onHand())
            .put("target", target(station, extraDemand))
            .put("configVersion", run.configVersion())
            .put("policyVersion", station.policy().version())
            .put("movementId", movementId(run.id()))
            .put("reservedOut", stock.reservedOut())
            .put("reservedIn", stock.reservedIn())
            .put("lastGap", gap)
            .put("lastClaimed", 0)
            .put("lastDelivered", 0)
            .put("modeEpoch", run.modeEpoch())
            .put("manualAuthorized", explicit)
            .put("onTimeReservedIn", detail.onTimeReservedIn())
            .put("lateReservedIn", detail.lateReservedIn())
            .put("remainingGap", detail.remainingGap())
            .put("postDeadlineOverflowRisk", detail.postDeadlineOverflowRisk())
            .put("projectedOverflow", detail.projectedOverflow());
    if (extraDemand != 0) {
      snapshot.put("reportExtraDemand", extraDemand);
    }
    LocalDateTime deadline = window == null ? null : window.deadline();
    if (deadline == null && dueMinutes != null) {
      deadline = run.simAt().plusMinutes(dueMinutes);
      snapshot.put("reportDueMinutes", dueMinutes);
    }
    long id =
        tasks.insert(
            new DispatchTaskEntity(
                0,
                run.id(),
                key,
                window == null ? null : window.instanceId(),
                round,
                trigger.source(),
                window == null ? REPLENISH : PRE_DISPATCH,
                trigger.reason(),
                station.id(),
                null,
                window == null ? null : window.eventId(),
                priority,
                deadline,
                urgency,
                WAITING,
                gap,
                0,
                0,
                null,
                false,
                run.simAt(),
                0,
                snapshot.toString(),
                null,
                null,
                0));
    audit(
        run,
        trigger,
        "DEMAND_CREATED",
        station.id(),
        id,
        0,
        json.createObjectNode().put("quantity", gap).put("priority", priority));
    return new Outcome(id, true, round, 0);
  }

  private Outcome merge(
      Context context,
      StationDemand station,
      DispatchTaskEntity task,
      Trigger trigger,
      boolean explicit,
      int gap,
      int priority,
      String urgency,
      int extraDemand,
      DemandRules.DeadlineGap detail) {
    var run = context.run();
    var snapshot = readObject(task.snapshot());
    int quantity = task.delivered() + task.claimedPending() + gap;
    String state = task.state();
    if (gap == 0 && WAITING.equals(state)) {
      state = COMPLETED;
      quantity = task.delivered() == 0 ? task.quantity() : task.delivered();
    }
    boolean authorize = explicit && !authorized(task, run);
    boolean extraChanged = extraDemand != snapshot.path("reportExtraDemand").asInt(0);
    if (quantity != task.quantity()
        || !state.equals(task.state())
        || task.priority() != priority
        || !urgency.equals(task.urgency())
        || authorize
        || extraChanged) {
      snapshot
          .put("lastGap", gap)
          .put("lastClaimed", task.claimedPending())
          .put("lastDelivered", task.delivered())
          .put("onTimeReservedIn", detail.onTimeReservedIn())
          .put("lateReservedIn", detail.lateReservedIn())
          .put("remainingGap", detail.remainingGap())
          .put("postDeadlineOverflowRisk", detail.postDeadlineOverflowRisk())
          .put("projectedOverflow", detail.projectedOverflow());
      if (extraDemand != 0) {
        snapshot.put("reportExtraDemand", extraDemand);
      }
      if (extraChanged) {
        snapshot.put("target", target(station, extraDemand));
      }
      if (COMPLETED.equals(state)) {
        snapshot.put("closedSimAt", run.simAt().toString());
      }
      if (authorize) {
        snapshot.put("modeEpoch", run.modeEpoch()).put("manualAuthorized", true);
      }
      changed(
          jdbc.update(
              """
          UPDATE dispatch_task
          SET quantity = ?, priority = ?, urgency = ?, state = ?, snapshot = ?, version = version + 1
          WHERE id = ? AND version = ?
          """,
              quantity,
              priority,
              urgency,
              state,
              snapshot.toString(),
              task.id(),
              task.version()));
      audit(
          run,
          trigger,
          "DEMAND_UPDATED",
          station.id(),
          task.id(),
          0,
          json.createObjectNode()
              .put("beforeQuantity", task.quantity())
              .put("quantity", quantity)
              .put("state", state)
              .put("priority", priority));
    }
    return new Outcome(COMPLETED.equals(state) ? null : task.id(), false, task.demandRound(), 0);
  }

  private void expire(Context context, StationDemand station, Trigger trigger) {
    for (var task : activeTasks(context.run().id(), station.id(), PRE_DISPATCH)) {
      if (!task.deadline().isAfter(context.run().simAt())) {
        closeTask(context, task, trigger, EXPIRED, ErrorCode.INSUFFICIENT_TIME, "EVENT_DEADLINE");
      } else if (station.event() == null
          || !"DEMAND".equals(station.event().target().direction())
          || !task.eventInstanceId().equals(station.event().window().instanceId())) {
        closeTask(
            context,
            task,
            trigger,
            CANCELLED,
            ErrorCode.COOLDOWN_OR_EVENT_OVERRIDE,
            "EVENT_SUPERSEDED");
      }
    }
  }

  private void closeTask(
      Context context,
      DispatchTaskEntity task,
      Trigger trigger,
      String state,
      ErrorCode code,
      String cause) {
    if (task.cancelRequested()) {
      return;
    }
    var run = context.run();
    var simAt = run.simAt();
    var allocation =
        allocations.findByTaskId(task.id()).stream()
            .filter(row -> row.activeTaskId() != null)
            .findFirst()
            .orElse(null);
    var trip = allocation == null ? null : trips.findByIdForUpdate(allocation.tripId());
    boolean departed =
        "EXECUTING".equals(task.state())
            || trip != null && (trip.departAt() != null || !"RESERVED".equals(trip.state()));
    if (departed) {
      int quantity = Math.max(1, task.delivered() + task.claimedPending());
      changed(
          jdbc.update(
              """
          UPDATE dispatch_task SET cancel_requested = 1, quantity = ?, version = version + 1
          WHERE id = ? AND version = ?
          """,
              quantity,
              task.id(),
              task.version()));
    } else {
      if (trip != null) {
        int quantity = allocation.quantity() - allocation.delivered();
        inventory.releaseReservations(
            run.id(), trip.pickupId(), quantity, Map.of(task.stationId(), quantity), simAt);
        changed(allocations.releaseActiveTask(allocation.id(), allocation.version()));
        cancelReservedStop(trip, allocation.stopNo(), quantity, simAt, code.code());
      } else if (task.claimedPending() != 0) {
        throw new IllegalStateException("已认领任务缺少活动分配 " + task.id());
      }
      var snapshot =
          readObject(task.snapshot()).put("closedBy", cause).put("closedSimAt", simAt.toString());
      changed(
          jdbc.update(
              """
          UPDATE dispatch_task SET state = ?, claimed_pending = 0, truck_id = NULL, result_code = ?,
            snapshot = ?, version = version + 1 WHERE id = ? AND version = ?
          """,
              state,
              code.code(),
              snapshot.toString(),
              task.id(),
              task.version()));
    }
    audit(
        run,
        trigger,
        "DEMAND_CLOSED",
        task.stationId(),
        task.id(),
        code.code(),
        json.createObjectNode()
            .put("cause", cause)
            .put("inTransit", departed)
            .put("beforeQuantity", task.quantity())
            .put("delivered", task.delivered()));
  }

  private void cancelReservedStop(
      DispatchTripEntity trip, int stopNo, int quantity, LocalDateTime simAt, int code) {
    int remaining = trip.quantity() - quantity;
    for (var batch : batches.findByTripId(trip.id())) {
      if (remaining == 0 || "UNLOAD".equals(batch.stage()) && batch.stopNo() == stopNo) {
        changed(batches.updateState(batch.id(), CANCELLED, code, simAt, batch.version()));
      } else if ("LOAD".equals(batch.stage())) {
        changed(
            jdbc.update(
                """
            UPDATE execution_batch SET quantity = ?, version = version + 1 WHERE id = ? AND version = ?
            """,
                remaining,
                batch.id(),
                batch.version()));
      }
    }
    if (remaining > 0) {
      changed(
          jdbc.update(
              "UPDATE dispatch_trip SET quantity = ?, version = version + 1 WHERE id = ? AND version = ?",
              remaining,
              trip.id(),
              trip.version()));
    } else {
      changed(trips.releaseActiveTruck(trip.id(), CANCELLED, simAt, trip.version()));
      var truck = trucks.findByIdForUpdate(trip.truckId());
      if (truck.cargo() != 0) {
        throw new IllegalStateException("未发车趟次已有载货 " + trip.id());
      }
      changed(
          trucks.updateRuntime(truck.id(), "IDLE", truck.nodeCode(), 0, simAt, truck.version()));
      finishPlanIfIdle(trip.planId(), simAt, code);
    }
  }

  private void finishPlanIfIdle(long planId, LocalDateTime simAt, int code) {
    if (trips.findByPlanId(planId).stream().anyMatch(row -> row.activeTruckId() != null)) {
      return;
    }
    var plan = plans.findByIdForUpdate(planId);
    long version = plan.version();
    if ("PENDING".equals(plan.state())) {
      changed(plans.updateState(planId, "EXECUTING", 0, version++));
    }
    if ("PENDING".equals(plan.state()) || "EXECUTING".equals(plan.state())) {
      String state = plan.delivered() == 0 ? "FAILED" : "PARTIAL_SUCCESS";
      changed(plans.updateProgress(planId, state, plan.delivered(), simAt, code, version));
    }
  }

  private boolean hasExpiredEventWork(SimulationRunEntity run) {
    return Boolean.TRUE.equals(
        jdbc.queryForObject(
            """
        SELECT EXISTS(SELECT 1 FROM dispatch_task WHERE run_id = ? AND task_type = 'PRE_DISPATCH'
          AND state IN ('WAITING', 'CLAIMED', 'EXECUTING') AND cancel_requested = 0 AND deadline <= ?)
        """,
            Boolean.class,
            run.id(),
            run.simAt()));
  }

  private List<DispatchTaskEntity> activeTasks(long runId, long stationId, String type) {
    return jdbc
        .queryForList(
            """
        SELECT id FROM dispatch_task WHERE run_id = ? AND station_id = ? AND task_type = ?
          AND state IN ('WAITING', 'CLAIMED', 'EXECUTING') ORDER BY id ASC
        """,
            Long.class,
            runId,
            stationId,
            type)
        .stream()
        .map(tasks::findByIdForUpdate)
        .toList();
  }

  private Context load(SimulationRunEntity run) {
    var ids = stocks.findByRunId(run.id()).stream().map(StationInventoryEntity::stationId).toList();
    var definitions = ids.isEmpty() ? List.<StationEntity>of() : stations.findByIdsForUpdate(ids);
    stocks.findByRunIdAndStationIdsForUpdate(run.id(), ids);
    var activeEvents = new HashMap<Long, EventWindow>();
    for (var event : events.findAllEnabled()) {
      EventWindow.active(event.id(), event.localTime(), event.weekdays(), run.simAt())
          .ifPresent(window -> activeEvents.put(event.id(), window));
    }
    Map<Long, EventAtStation> effective = new HashMap<>();
    if (!activeEvents.isEmpty()) {
      var order =
          Comparator.comparing((EventAtStation event) -> event.window().deadline())
              .thenComparingLong(event -> event.window().eventId());
      for (var target : targets.findByEventIds(List.copyOf(activeEvents.keySet()))) {
        var event = new EventAtStation(activeEvents.get(target.eventId()), target);
        effective.merge(
            target.stationId(),
            event,
            (first, second) -> order.compare(first, second) <= 0 ? first : second);
      }
    }
    var policyById = new HashMap<Long, StationPolicyEntity>();
    policies.findAll().forEach(policy -> policyById.put(policy.stationId(), policy));
    var demand =
        definitions.stream()
            .map(
                station ->
                    new StationDemand(
                        station,
                        Objects.requireNonNull(
                            policyById.get(station.id()), "站点缺少调度策略 " + station.id()),
                        effective.get(station.id())))
            .toList();
    return new Context(run, demand);
  }

  private void saveAlert(Context context, StationInventoryEntity stock, RealtimeAlert alert) {
    if (alert.open() != stock.alertOpen()
        || alert.cycle() != stock.alertCycle()
        || !Objects.equals(alert.cooldownUntil(), stock.cooldownUntil())) {
      changed(
          stocks.updateState(
              stock.runId(),
              stock.stationId(),
              stock.onHand(),
              stock.reservedOut(),
              stock.reservedIn(),
              alert.open(),
              alert.cycle(),
              alert.cooldownUntil(),
              context.run().simAt(),
              stock.version()));
    }
  }

  private StationInventoryEntity stock(Context context, long stationId) {
    return stocks.findByRunIdAndStationId(context.run().id(), stationId);
  }

  private int gap(StationDemand station, StationInventoryEntity stock) {
    return gapDetail(null, station, stock, dueAt(station), 0).remainingGap();
  }

  private LocalDateTime dueAt(StationDemand station) {
    return station.event() == null ? null : station.event().window().deadline();
  }

  private DemandRules.DeadlineGap gapDetail(
      Long runId, StationDemand station, StationInventoryEntity stock, LocalDateTime dueAt) {
    return gapDetail(runId, station, stock, dueAt, 0);
  }

  private DemandRules.DeadlineGap gapDetail(
      Long runId,
      StationDemand station,
      StationInventoryEntity stock,
      LocalDateTime dueAt,
      int extraDemand) {
    if (station.event() != null && "SUPPLY".equals(station.event().target().direction())) {
      return DemandRules.deadlineGap(
          target(station, extraDemand),
          stock.onHand(),
          stock.reservedOut(),
          station.definition().capacity(),
          stock.reservedIn(),
          0);
    }
    var split =
        runId == null
            ? new DemandRules.ReservationSplit(stock.reservedIn(), 0)
            : DemandRules.splitReservations(
                dueAt, reservationEtas.pendingUnloads(runId, station.id()));
    int reservedIn = stock.reservedIn();
    int late = Math.min(split.lateReservedIn(), reservedIn);
    int onTime = Math.min(split.onTimeReservedIn(), reservedIn - late);
    // 未登记预计到达时间的预约（或夹具未同步库存预留）按按时处理，且不超过库存 reservedIn 合计。
    onTime += reservedIn - late - onTime;
    return DemandRules.deadlineGap(
        target(station, extraDemand),
        stock.onHand(),
        stock.reservedOut(),
        station.definition().capacity(),
        onTime,
        late);
  }

  private int extraOf(DispatchTaskEntity task) {
    return readObject(task.snapshot()).path("reportExtraDemand").asInt(0);
  }

  private int target(StationDemand station) {
    return target(station, 0);
  }

  private int target(StationDemand station, int extraDemand) {
    int base = station.policy().baseTarget();
    int value;
    if (station.event() == null) {
      value = base;
    } else {
      var target = station.event().target();
      value =
          DemandRules.target(
              base, station.definition().capacity(), target.targetMode(), target.targetValue());
    }
    return Math.min(station.definition().capacity(), value + Math.max(0, extraDemand));
  }

  private LocalDateTime terminalSimAt(DispatchTaskEntity task) {
    var saved = readObject(task.snapshot()).get("closedSimAt");
    if (saved != null) {
      return LocalDateTime.parse(saved.asText());
    }
    return jdbc.queryForObject(
        """
        SELECT MAX(t.finish_at) FROM trip_allocation a JOIN dispatch_trip t ON t.id = a.trip_id
        WHERE a.task_id = ?
        """,
        LocalDateTime.class,
        task.id());
  }

  private long movementId(long runId) {
    return Objects.requireNonNull(
        jdbc.queryForObject(
            "SELECT COALESCE(MAX(id), 0) FROM inventory_movement WHERE run_id = ?",
            Long.class,
            runId));
  }

  private long audit(
      SimulationRunEntity run,
      Trigger trigger,
      String action,
      Long stationId,
      Long taskId,
      int resultCode,
      ObjectNode detail) {
    detail.put("actorType", trigger.adminId() == null ? "SYSTEM" : "ADMIN");
    if (trigger.note() != null) {
      detail.put("note", trigger.note());
    }
    return logs.insert(
        new OperationLogEntity(
            0,
            trigger.adminId(),
            trigger.requestId(),
            action,
            resultCode == 0 ? "SUCCEEDED" : "REJECTED",
            resultCode,
            run.simAt(),
            detail.toString(),
            null,
            run.id(),
            null,
            null,
            trigger.source(),
            trigger.reason(),
            stationId,
            taskId,
            null,
            null));
  }

  private ObjectNode readObject(String value) {
    try {
      return (ObjectNode) json.readTree(value);
    } catch (JsonProcessingException failure) {
      throw new IllegalStateException("需求快照 JSON 无法读取", failure);
    }
  }

  private boolean authorized(DispatchTaskEntity task, SimulationRunEntity run) {
    var snapshot = readObject(task.snapshot());
    return snapshot.path("manualAuthorized").asBoolean()
        && snapshot.path("modeEpoch").asLong(-1) == run.modeEpoch();
  }

  private SimulationRunEntity lockRun() {
    var run = runs.findActiveForUpdate();
    if (run == null) {
      throw new ApiException(ErrorCode.SERVICE_NOT_READY);
    }
    return run;
  }

  private static StationDemand requireStation(Context context, long stationId) {
    return context.stations().stream()
        .filter(station -> station.id() == stationId)
        .findFirst()
        .orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND));
  }

  private static void requireRunning(SimulationRunEntity run) {
    if (!"RUNNING".equals(run.clock())) {
      throw new ApiException(ErrorCode.STATE_CONFLICT);
    }
  }

  private static boolean runsAutomatically(SimulationRunEntity run) {
    return "RUNNING".equals(run.clock()) && "AUTO".equals(run.mode());
  }

  private static boolean isActive(DispatchTaskEntity task) {
    return task != null && ACTIVE.contains(task.state());
  }

  private static boolean cooling(LocalDateTime until, LocalDateTime simAt) {
    return until != null && simAt.isBefore(until);
  }

  private static String eventKey(long stationId, String instanceId, int round) {
    return "event:" + stationId + ":" + instanceId + ":" + round;
  }

  private static String realtimeKey(long stationId, long cycle) {
    return "realtime:" + stationId + ":" + cycle;
  }

  private static void changed(int rows) {
    if (rows != 1) {
      throw new ApiException(ErrorCode.RESOURCE_CONFLICT);
    }
  }

  private static void validateNote(String note) {
    if (note != null && note.codePointCount(0, note.length()) > MAX_NOTE_LENGTH) {
      throw new ApiException(ErrorCode.INVALID_ARGUMENT);
    }
  }

  public enum ReportReason {
    SHORTAGE_REPORT,
    SURPLUS_REPORT
  }

  public record ReportResult(
      Long taskId,
      String disposition,
      int resultCode,
      String detail,
      boolean deduplicated,
      int remainingGap,
      String eventKey) {}

  public record InspectionResult(
      int checked, int shortages, LocalDateTime simAt, String mode, List<Long> taskIds) {}

  public record PreDispatchResult(
      long eventId, String eventInstanceId, List<PreDispatchItem> items) {}

  public record PreDispatchItem(long stationId, int demandRound, Long taskId, int resultCode) {}

  public record SupplyStation(
      long stationId,
      int target,
      int available,
      boolean reportedCandidate,
      int donorReservedBorrow,
      int donorAvailableSupply) {}

  private record Context(SimulationRunEntity run, List<StationDemand> stations) {}

  private record StationDemand(
      StationEntity definition, StationPolicyEntity policy, EventAtStation event) {
    long id() {
      return definition.id();
    }
  }

  private record EventAtStation(EventWindow window, EventTargetEntity target) {}

  private record Trigger(
      Long adminId, String requestId, String source, String reason, String note) {}

  private record Outcome(Long taskId, boolean created, int demandRound, int resultCode) {
    static Outcome none(int round) {
      return new Outcome(null, false, round, 0);
    }
  }
}
