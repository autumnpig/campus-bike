package cn.campusbike.dispatch.api;

import cn.campusbike.dispatch.application.DemandIntakeService;
import cn.campusbike.dispatch.application.DispatchQueryService;
import cn.campusbike.dispatch.application.DispatchQueryService.TaskDetailView;
import cn.campusbike.dispatch.application.DispatchQueryService.TaskFilter;
import cn.campusbike.dispatch.application.DispatchQueryService.TaskItemView;
import cn.campusbike.dispatch.application.ReversalService;
import cn.campusbike.dispatch.application.ReversalService.ReversalCommand;
import cn.campusbike.dispatch.application.ReversalService.ReversalSummaryResult;
import cn.campusbike.http.ApiException;
import cn.campusbike.http.ApiResponse;
import cn.campusbike.http.ErrorCode;
import cn.campusbike.http.PageRequest;
import cn.campusbike.http.PageResult;
import cn.campusbike.http.RequestIdFilter;
import cn.campusbike.identity.application.AdminPrincipal;
import java.util.Set;
import java.util.regex.Pattern;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** 统一任务池查询、主动发起与撤销 HTTP 接口。 */
@RestController
@RequestMapping("/api/v1/tasks")
public class TaskController {
  private static final Pattern POSITIVE_ID = Pattern.compile("^[1-9][0-9]*$");
  private static final Set<String> SORT_FIELDS =
      Set.of("priority", "deadline", "createdAt", "updatedAt", "id");
  private static final int MAX_NOTE_LENGTH = 256;
  private static final int MAX_REASON_LENGTH = 256;

  private final DispatchQueryService queries;
  private final DemandIntakeService intake;
  private final ReversalService reversals;

  public TaskController(
      DispatchQueryService queries, DemandIntakeService intake, ReversalService reversals) {
    this.queries = queries;
    this.intake = intake;
    this.reversals = reversals;
  }

  @GetMapping
  public ApiResponse<PageResult<TaskItemView>> list(
      @RequestParam(name = "state", required = false) String state,
      @RequestParam(name = "source", required = false) String source,
      @RequestParam(name = "taskType", required = false) String taskType,
      @RequestParam(name = "priority", required = false) String priority,
      @RequestParam(name = "stationId", required = false) String stationId,
      @RequestParam(name = "truckId", required = false) String truckId,
      @RequestParam(name = "roundId", required = false) String roundId,
      @RequestParam(name = "page", required = false) String page,
      @RequestParam(name = "size", required = false) String size,
      @RequestParam(name = "sort", required = false) String sort,
      @RequestAttribute(RequestIdFilter.REQUEST_ID) String requestId) {
    Long parsedStationId = stationId == null ? null : parseId(stationId, "stationId");
    Long parsedTruckId = truckId == null ? null : parseId(truckId, "truckId");
    Long parsedRoundId = roundId == null ? null : parseId(roundId, "roundId");
    Integer parsedPriority = priority == null ? null : parsePriority(priority);
    PageRequest paging = PageRequest.parse(page, size, sort, SORT_FIELDS);
    return new ApiResponse<>(
        0,
        "已读取统一任务池",
        requestId,
        queries.listTasks(
            new TaskFilter(state, source, taskType, parsedPriority, parsedStationId, parsedTruckId),
            paging,
            parsedRoundId));
  }

  @GetMapping("/{id}")
  public ApiResponse<TaskDetailView> get(
      @PathVariable("id") String id,
      @RequestAttribute(RequestIdFilter.REQUEST_ID) String requestId) {
    return new ApiResponse<>(0, "已读取任务详情", requestId, queries.getTask(parseId(id, "id")));
  }

  @PostMapping
  @ResponseStatus(HttpStatus.CREATED)
  public ApiResponse<TaskItemView> create(
      @AuthenticationPrincipal AdminPrincipal admin,
      @RequestHeader(name = "Idempotency-Key", required = false) String idempotencyKey,
      @RequestBody(required = false) CreateTaskRequest body,
      @RequestAttribute(RequestIdFilter.REQUEST_ID) String requestId) {
    if (body == null) {
      throw new ApiException(ErrorCode.INVALID_ARGUMENT, "请求体不能为空");
    }
    long stationId = parseId(body.stationId(), "stationId");
    if (body.note() != null
        && body.note().codePointCount(0, body.note().length()) > MAX_NOTE_LENGTH) {
      throw new ApiException(ErrorCode.INVALID_ARGUMENT, "note 长度不能超过 256");
    }
    long taskId =
        intake.createManualTask(stationId, body.note(), admin.id(), requestId, idempotencyKey);
    return new ApiResponse<>(0, "已创建单站补车任务", requestId, queries.getTaskItem(taskId));
  }

  @PostMapping("/{id}/cancel")
  public ApiResponse<ReversalSummaryResult> cancel(
      @AuthenticationPrincipal AdminPrincipal admin,
      @PathVariable("id") String id,
      @RequestHeader(name = "Idempotency-Key", required = false) String idempotencyKey,
      @RequestBody(required = false) ReversalRequest body,
      @RequestAttribute(RequestIdFilter.REQUEST_ID) String requestId) {
    long taskId = parseId(id, "id");
    ReversalCommand command = command(body, admin.id(), requestId, idempotencyKey);
    return new ApiResponse<>(0, "已受理任务撤销", requestId, reversals.cancelTask(taskId, command));
  }

  private static ReversalCommand command(
      ReversalRequest body, long adminId, String requestId, String idempotencyKey) {
    if (body == null || body.compensate() == null) {
      throw new ApiException(ErrorCode.INVALID_ARGUMENT, "撤销请求必须包含 reasonText 与 compensate");
    }
    if (body.reasonText() == null
        || body.reasonText().isBlank()
        || body.reasonText().length() > MAX_REASON_LENGTH) {
      throw new ApiException(ErrorCode.INVALID_ARGUMENT, "reasonText 长度必须为 1 到 256");
    }
    return new ReversalCommand(
        body.reasonText(), body.compensate(), adminId, requestId, idempotencyKey);
  }

  private static long parseId(String value, String field) {
    if (value == null || !POSITIVE_ID.matcher(value).matches()) {
      throw new ApiException(ErrorCode.INVALID_ARGUMENT, field + " 必须为正整数字符串");
    }
    try {
      return Long.parseLong(value);
    } catch (NumberFormatException failure) {
      throw new ApiException(ErrorCode.INVALID_ARGUMENT, field + " 超出范围");
    }
  }

  private static int parsePriority(String value) {
    if (!POSITIVE_ID.matcher(value).matches() || value.length() > 1) {
      throw new ApiException(ErrorCode.INVALID_ARGUMENT, "priority 必须为 1 到 4 的整数");
    }
    int priority = Integer.parseInt(value);
    if (priority < 1 || priority > 4) {
      throw new ApiException(ErrorCode.INVALID_ARGUMENT, "priority 必须为 1 到 4 的整数");
    }
    return priority;
  }

  public record CreateTaskRequest(String stationId, String note) {}

  public record ReversalRequest(String reasonText, Boolean compensate) {}
}
