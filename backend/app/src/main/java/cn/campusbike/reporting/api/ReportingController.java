package cn.campusbike.reporting.api;

import cn.campusbike.http.ApiException;
import cn.campusbike.http.ApiResponse;
import cn.campusbike.http.ErrorCode;
import cn.campusbike.http.PageRequest;
import cn.campusbike.http.PageResult;
import cn.campusbike.http.RequestIdFilter;
import cn.campusbike.reporting.application.AuditQueryService;
import cn.campusbike.reporting.application.AuditQueryService.AuditLogItemView;
import cn.campusbike.reporting.application.AuditQueryService.OperationResultView;
import cn.campusbike.reporting.application.PlanEffectsService;
import cn.campusbike.reporting.application.PlanEffectsService.PlanEffectsView;
import cn.campusbike.reporting.application.TripRouteService;
import cn.campusbike.reporting.application.TripRouteService.TripRouteView;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.Set;
import java.util.regex.Pattern;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 趟次路线、方案效果、脱敏审计与操作结果只读 HTTP 接口。 */
@RestController
@RequestMapping("/api/v1")
public class ReportingController {
  private static final Pattern POSITIVE_ID = Pattern.compile("^[1-9][0-9]*$");
  private static final Set<String> AUDIT_SORT_FIELDS = Set.of("createdAt", "id");

  private final TripRouteService tripRoutes;
  private final PlanEffectsService planEffects;
  private final AuditQueryService audit;

  public ReportingController(
      TripRouteService tripRoutes, PlanEffectsService planEffects, AuditQueryService audit) {
    this.tripRoutes = tripRoutes;
    this.planEffects = planEffects;
    this.audit = audit;
  }

  @GetMapping("/trips/{id}/route")
  public ApiResponse<TripRouteView> tripRoute(
      @PathVariable("id") String id,
      @RequestAttribute(RequestIdFilter.REQUEST_ID) String requestId) {
    return new ApiResponse<>(0, "已读取趟次路线", requestId, tripRoutes.route(parseId(id, "id")));
  }

  @GetMapping("/plans/{id}/effects")
  public ApiResponse<PlanEffectsView> planEffects(
      @PathVariable("id") String id,
      @RequestAttribute(RequestIdFilter.REQUEST_ID) String requestId) {
    return new ApiResponse<>(0, "已读取方案效果", requestId, planEffects.effects(parseId(id, "id")));
  }

  @GetMapping("/audit-logs")
  public ApiResponse<PageResult<AuditLogItemView>> auditLogs(
      @RequestParam(name = "planId", required = false) String planId,
      @RequestParam(name = "taskId", required = false) String taskId,
      @RequestParam(name = "requestId", required = false) String logRequestId,
      @RequestParam(name = "action", required = false) String action,
      @RequestParam(name = "from", required = false) String from,
      @RequestParam(name = "to", required = false) String to,
      @RequestParam(name = "roundId", required = false) String roundId,
      @RequestParam(name = "page", required = false) String page,
      @RequestParam(name = "size", required = false) String size,
      @RequestParam(name = "sort", required = false) String sort,
      @RequestAttribute(RequestIdFilter.REQUEST_ID) String requestId) {
    Long parsedPlanId = planId == null ? null : parseId(planId, "planId");
    Long parsedTaskId = taskId == null ? null : parseId(taskId, "taskId");
    Long parsedRoundId = roundId == null ? null : parseId(roundId, "roundId");
    LocalDateTime parsedFrom = parseRealTime(from, "from");
    LocalDateTime parsedTo = parseRealTime(to, "to");
    PageRequest paging = PageRequest.parse(page, size, sort, AUDIT_SORT_FIELDS);
    return new ApiResponse<>(
        0,
        "已读取脱敏审计",
        requestId,
        audit.auditLogs(
            parsedRoundId,
            parsedPlanId,
            parsedTaskId,
            logRequestId,
            action,
            parsedFrom,
            parsedTo,
            paging));
  }

  @GetMapping("/operations/{requestId}")
  public ApiResponse<OperationResultView> operation(
      @PathVariable("requestId") String requestId,
      @RequestAttribute(RequestIdFilter.REQUEST_ID) String traceId) {
    return new ApiResponse<>(0, "已读取操作结果", traceId, audit.operation(requestId));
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
}
