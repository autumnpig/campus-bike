package cn.campusbike.dispatch.api;

import cn.campusbike.dispatch.application.DemandIntakeService;
import cn.campusbike.dispatch.application.DemandIntakeService.InspectionResult;
import cn.campusbike.dispatch.application.DemandIntakeService.ReportReason;
import cn.campusbike.dispatch.application.DemandIntakeService.ReportResult;
import cn.campusbike.http.ApiException;
import cn.campusbike.http.ApiResponse;
import cn.campusbike.http.ErrorCode;
import cn.campusbike.http.RequestIdFilter;
import cn.campusbike.identity.application.AdminPrincipal;
import com.fasterxml.jackson.databind.JsonNode;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Iterator;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 实时上报与主动巡检 HTTP 接口。 */
@RestController
@RequestMapping("/api/v1")
public class IntakeController {
  private static final Set<String> REPORT_FIELDS = Set.of("stationId", "reason", "note");
  private static final Set<String> INSPECTION_FIELDS = Set.of("stationId");
  private static final Pattern POSITIVE_ID = Pattern.compile("^[1-9][0-9]*$");
  private static final int MAX_NOTE_LENGTH = 256;
  private static final DateTimeFormatter OFFSET_TIME = DateTimeFormatter.ISO_OFFSET_DATE_TIME;

  private final DemandIntakeService intake;

  public IntakeController(DemandIntakeService intake) {
    this.intake = intake;
  }

  @PostMapping("/reports")
  public ApiResponse<ReportResultView> submitReport(
      @AuthenticationPrincipal AdminPrincipal admin,
      @RequestBody JsonNode body,
      @RequestAttribute(RequestIdFilter.REQUEST_ID) String requestId) {
    if (body == null || !body.isObject()) {
      throw new ApiException(ErrorCode.INVALID_ARGUMENT, "请求体必须为 JSON 对象");
    }
    requireOnlyFields(body, REPORT_FIELDS);
    long stationId = parseId(body.get("stationId"), "stationId");
    ReportReason reason = parseReason(body.get("reason"));
    String note = parseNote(body.get("note"));
    ReportResult result = intake.submitReport(stationId, reason, note, admin.id(), requestId);
    return new ApiResponse<>(
        0,
        "已处理上报",
        requestId,
        new ReportResultView(
            result.taskId() == null ? null : Long.toString(result.taskId()),
            result.disposition(),
            result.resultCode(),
            result.detail()));
  }

  @PostMapping("/inspections")
  public ApiResponse<InspectionResultView> runInspection(
      @AuthenticationPrincipal AdminPrincipal admin,
      @RequestBody(required = false) JsonNode body,
      @RequestAttribute(RequestIdFilter.REQUEST_ID) String requestId) {
    Long stationId = null;
    if (body != null && !body.isNull()) {
      if (!body.isObject()) {
        throw new ApiException(ErrorCode.INVALID_ARGUMENT, "请求体必须为 JSON 对象");
      }
      requireOnlyFields(body, INSPECTION_FIELDS);
      JsonNode stationNode = body.get("stationId");
      if (stationNode != null && !stationNode.isNull()) {
        stationId = parseId(stationNode, "stationId");
      }
    }
    InspectionResult result = intake.inspect(stationId, admin.id(), requestId);
    return new ApiResponse<>(
        0,
        "已完成巡检",
        requestId,
        new InspectionResultView(
            result.checked(),
            result.shortages(),
            formatTime(result.simAt()),
            result.mode(),
            result.taskIds().stream().map(String::valueOf).toList()));
  }

  private static void requireOnlyFields(JsonNode body, Set<String> allowed) {
    Iterator<String> names = body.fieldNames();
    while (names.hasNext()) {
      if (!allowed.contains(names.next())) {
        throw new ApiException(ErrorCode.INVALID_ARGUMENT, "请求体包含未知字段");
      }
    }
  }

  private static long parseId(JsonNode node, String field) {
    if (node == null || !node.isTextual() || !POSITIVE_ID.matcher(node.asText()).matches()) {
      throw new ApiException(ErrorCode.INVALID_ARGUMENT, field + " 必须为正整数字符串");
    }
    try {
      return Long.parseLong(node.asText());
    } catch (NumberFormatException failure) {
      throw new ApiException(ErrorCode.INVALID_ARGUMENT, field + " 超出范围");
    }
  }

  private static ReportReason parseReason(JsonNode node) {
    if (node == null || !node.isTextual()) {
      throw new ApiException(
          ErrorCode.INVALID_ARGUMENT, "reason 必须为 SHORTAGE_REPORT 或 SURPLUS_REPORT");
    }
    String value = node.asText();
    if (!ReportReason.SHORTAGE_REPORT.name().equals(value)
        && !ReportReason.SURPLUS_REPORT.name().equals(value)) {
      throw new ApiException(
          ErrorCode.INVALID_ARGUMENT, "reason 必须为 SHORTAGE_REPORT 或 SURPLUS_REPORT");
    }
    return ReportReason.valueOf(value);
  }

  private static String parseNote(JsonNode node) {
    if (node == null || node.isNull()) {
      return null;
    }
    if (!node.isTextual()) {
      throw new ApiException(ErrorCode.INVALID_ARGUMENT, "note 必须为字符串");
    }
    String note = node.asText();
    if (note.codePointCount(0, note.length()) > MAX_NOTE_LENGTH) {
      throw new ApiException(ErrorCode.INVALID_ARGUMENT, "note 长度不能超过 " + MAX_NOTE_LENGTH);
    }
    return note;
  }

  private static String formatTime(LocalDateTime value) {
    return value == null ? null : OFFSET_TIME.format(value.atOffset(ZoneOffset.UTC));
  }

  public record ReportResultView(
      String taskId, String disposition, int resultCode, String detail) {}

  public record InspectionResultView(
      int checked, int shortages, String simAt, String mode, List<String> taskIds) {}
}
