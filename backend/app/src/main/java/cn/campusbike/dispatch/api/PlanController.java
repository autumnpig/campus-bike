package cn.campusbike.dispatch.api;

import cn.campusbike.dispatch.application.DemandIntakeService;
import cn.campusbike.dispatch.application.DispatchQueryService;
import cn.campusbike.dispatch.application.DispatchQueryService.PlanDetailView;
import cn.campusbike.dispatch.application.DispatchQueryService.PlanFilter;
import cn.campusbike.dispatch.application.DispatchQueryService.PlanProgressView;
import cn.campusbike.dispatch.application.DispatchQueryService.PlanSummaryView;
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
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 调度方案查询、预调度补跑与方案撤销 HTTP 接口。 */
@RestController
@RequestMapping("/api/v1/plans")
public class PlanController {
  private static final Pattern POSITIVE_ID = Pattern.compile("^[1-9][0-9]*$");
  private static final Set<String> SORT_FIELDS = Set.of("createdAt", "simAt", "finishAt", "id");
  private static final int MAX_REASON_LENGTH = 256;

  private final DispatchQueryService queries;
  private final DemandIntakeService intake;
  private final ReversalService reversals;

  public PlanController(
      DispatchQueryService queries, DemandIntakeService intake, ReversalService reversals) {
    this.queries = queries;
    this.intake = intake;
    this.reversals = reversals;
  }

  @GetMapping
  public ApiResponse<PageResult<PlanSummaryView>> list(
      @RequestParam(name = "state", required = false) String state,
      @RequestParam(name = "source", required = false) String source,
      @RequestParam(name = "from", required = false) String from,
      @RequestParam(name = "to", required = false) String to,
      @RequestParam(name = "roundId", required = false) String roundId,
      @RequestParam(name = "page", required = false) String page,
      @RequestParam(name = "size", required = false) String size,
      @RequestParam(name = "sort", required = false) String sort,
      @RequestAttribute(RequestIdFilter.REQUEST_ID) String requestId) {
    Long parsedRoundId = roundId == null ? null : parseId(roundId, "roundId");
    LocalDateTime parsedFrom = parseRealTime(from, "from");
    LocalDateTime parsedTo = parseRealTime(to, "to");
    PageRequest paging = PageRequest.parse(page, size, sort, SORT_FIELDS);
    return new ApiResponse<>(
        0,
        "已读取调度方案",
        requestId,
        queries.listPlans(
            new PlanFilter(state, source, parsedFrom, parsedTo), paging, parsedRoundId));
  }

  @GetMapping("/{id}")
  public ApiResponse<PlanDetailView> get(
      @PathVariable("id") String id,
      @RequestAttribute(RequestIdFilter.REQUEST_ID) String requestId) {
    return new ApiResponse<>(0, "已读取方案详情", requestId, queries.getPlan(parseId(id, "id")));
  }

  @GetMapping("/{id}/progress")
  public ApiResponse<PlanProgressView> progress(
      @PathVariable("id") String id,
      @RequestAttribute(RequestIdFilter.REQUEST_ID) String requestId) {
    return new ApiResponse<>(0, "已读取方案执行进度", requestId, queries.getPlanProgress(parseId(id, "id")));
  }

  @PostMapping("/pre-dispatch")
  public ApiResponse<PreDispatchResultView> preDispatch(
      @AuthenticationPrincipal AdminPrincipal admin,
      @RequestHeader(name = "Idempotency-Key", required = false) String idempotencyKey,
      @RequestBody(required = false) PreDispatchRequest body,
      @RequestAttribute(RequestIdFilter.REQUEST_ID) String requestId) {
    if (body == null) {
      throw new ApiException(ErrorCode.INVALID_ARGUMENT, "请求体不能为空");
    }
    long eventId = parseId(body.eventId(), "eventId");
    LocalDate localDate = parseLocalDate(body.localDate());
    DemandIntakeService.PreDispatchResult result =
        intake.rerunEvent(eventId, localDate, admin.id(), requestId, idempotencyKey);
    return new ApiResponse<>(
        0,
        "已受理预调度补跑",
        requestId,
        new PreDispatchResultView(
            Long.toString(result.eventId()),
            result.eventInstanceId(),
            result.items().stream()
                .map(
                    item ->
                        new PreDispatchItemView(
                            Long.toString(item.stationId()),
                            item.demandRound(),
                            item.taskId() == null ? null : Long.toString(item.taskId()),
                            item.resultCode()))
                .toList()));
  }

  @PostMapping("/{id}/revoke")
  public ApiResponse<ReversalSummaryResult> revoke(
      @AuthenticationPrincipal AdminPrincipal admin,
      @PathVariable("id") String id,
      @RequestHeader(name = "Idempotency-Key", required = false) String idempotencyKey,
      @RequestBody(required = false) ReversalRequest body,
      @RequestAttribute(RequestIdFilter.REQUEST_ID) String requestId) {
    long planId = parseId(id, "id");
    ReversalCommand command = command(body, admin.id(), requestId, idempotencyKey);
    return new ApiResponse<>(0, "已受理方案撤销", requestId, reversals.revokePlan(planId, command));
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

  private static LocalDate parseLocalDate(String value) {
    if (value == null || value.isBlank()) {
      throw new ApiException(ErrorCode.INVALID_ARGUMENT, "localDate 不能为空");
    }
    try {
      return LocalDate.parse(value);
    } catch (DateTimeParseException failure) {
      throw new ApiException(ErrorCode.INVALID_ARGUMENT, "localDate 必须为 ISO 日期");
    }
  }

  private static LocalDateTime parseRealTime(String value, String field) {
    if (value == null) {
      return null;
    }
    if (value.isBlank()) {
      throw new ApiException(ErrorCode.INVALID_ARGUMENT, field + " 不能为空");
    }
    try {
      return OffsetDateTime.parse(value, DateTimeFormatter.ISO_OFFSET_DATE_TIME)
          .withOffsetSameInstant(ZoneOffset.UTC)
          .toLocalDateTime();
    } catch (DateTimeParseException failure) {
      throw new ApiException(ErrorCode.INVALID_ARGUMENT, field + " 必须为带偏移的 ISO 8601 时刻");
    }
  }

  public record ReversalRequest(String reasonText, Boolean compensate) {}

  public record PreDispatchRequest(String eventId, String localDate) {}

  public record PreDispatchResultView(
      String eventId, String eventInstanceId, List<PreDispatchItemView> items) {}

  public record PreDispatchItemView(
      String stationId, int demandRound, String taskId, int resultCode) {}
}
