package cn.campusbike.reporting.application;

import cn.campusbike.http.ApiException;
import cn.campusbike.http.ErrorCode;
import cn.campusbike.http.OperationLogEntity;
import cn.campusbike.http.OperationLogMapper;
import cn.campusbike.http.OperationLogMapper.OperationLogQuery;
import cn.campusbike.http.PageRequest;
import cn.campusbike.http.PageResult;
import cn.campusbike.simulation.persistence.SimulationRunEntity;
import cn.campusbike.simulation.persistence.SimulationRunMapper;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 脱敏审计分页与操作结果只读查询。
 *
 * <p>列表按真实 {@code created_at DESC, id DESC} 稳定排序，{@code from} 含、{@code to} 不含；返回 {@code detail}
 * 前递归清除密码、Cookie、令牌、CSRF 与会话类字段及凭据赋值文本，禁止向接口泄露任何敏感凭据。
 */
@Service
public class AuditQueryService {
  private static final DateTimeFormatter OFFSET_TIME = DateTimeFormatter.ISO_OFFSET_DATE_TIME;
  private static final String REDACTED = "[REDACTED]";
  private static final List<String> SENSITIVE_KEY_PARTS =
      List.of(
          "password",
          "passwd",
          "pwd",
          "cookie",
          "token",
          "secret",
          "authorization",
          "csrf",
          "session",
          "credential");
  private static final Pattern SENSITIVE_TEXT =
      Pattern.compile(
          "(?i)(jsessionid\\s*[=:]|x-csrf-token\\s*[=:]|set-cookie\\s*:)"
              + "|\\b(password|passwd|pwd|cookie|token|secret|csrf|authorization|credential|session_?id)\\s*[=:]"
              + "|\\b(bearer|basic|digest)\\s+\\S+"
              + "|\\beyJ[A-Za-z0-9_-]{8,}\\.[A-Za-z0-9_-]{8,}");
  private static final int MAX_REQUEST_ID_LENGTH = 64;
  private static final int MAX_ACTION_LENGTH = 64;

  private final OperationLogMapper logs;
  private final SimulationRunMapper runs;
  private final ObjectMapper json;

  public AuditQueryService(OperationLogMapper logs, SimulationRunMapper runs, ObjectMapper json) {
    this.logs = logs;
    this.runs = runs;
    this.json = json;
  }

  /** 按条件分页查询脱敏审计记录；省略 {@code roundId} 时默认限定当前活动轮次。 */
  @Transactional(readOnly = true)
  public PageResult<AuditLogItemView> auditLogs(
      Long roundId,
      Long planId,
      Long taskId,
      String requestId,
      String action,
      LocalDateTime from,
      LocalDateTime to,
      PageRequest page) {
    String normalizedRequestId = normalizeFilterText(requestId, "requestId", MAX_REQUEST_ID_LENGTH);
    String normalizedAction = normalizeFilterText(action, "action", MAX_ACTION_LENGTH);
    if (from != null && to != null && from.isAfter(to)) {
      throw new ApiException(ErrorCode.INVALID_ARGUMENT, "from 不能晚于 to");
    }
    Long effectiveRoundId = roundId;
    if (effectiveRoundId == null) {
      SimulationRunEntity active = runs.findActive();
      if (active != null) {
        effectiveRoundId = active.id();
      }
    }
    OperationLogQuery query =
        new OperationLogQuery(
            effectiveRoundId, planId, taskId, normalizedRequestId, normalizedAction, from, to);
    long total = logs.count(query);
    String sortField = page.sort() == null ? "createdAt" : page.sort().field();
    boolean ascending = page.sort() != null && page.sort().direction() == PageRequest.Direction.ASC;
    List<AuditLogItemView> items =
        total == 0
            ? List.of()
            : logs.findPageSorted(query, sortField, ascending, page.offset(), page.size()).stream()
                .map(entry -> toAuditItem(entry))
                .toList();
    return PageResult.of(page, total, items);
  }

  /** 按请求编号读取最近一次操作受理或最终结果，不存在返回 404/1004。 */
  @Transactional(readOnly = true)
  public OperationResultView operation(String requestId) {
    if (requestId == null || requestId.isBlank() || requestId.length() > MAX_REQUEST_ID_LENGTH) {
      throw new ApiException(ErrorCode.INVALID_ARGUMENT, "requestId 长度必须为 1 到 64");
    }
    List<OperationLogEntity> entries = logs.findAllByRequestId(requestId);
    if (entries.isEmpty()) {
      throw new ApiException(ErrorCode.NOT_FOUND, "操作记录不存在");
    }
    OperationLogEntity latest = entries.get(entries.size() - 1);
    return new OperationResultView(
        latest.requestId(),
        latest.action(),
        latest.state(),
        latest.resultCode(),
        toId(latest.runId()),
        toId(latest.taskId()),
        toId(latest.planId()),
        toId(latest.batchId()),
        formatTime(latest.simAt()),
        formatTime(latest.createdAt()),
        sanitizedDetail(latest.detail()));
  }

  private AuditLogItemView toAuditItem(OperationLogEntity entry) {
    return new AuditLogItemView(
        Long.toString(entry.id()),
        toId(entry.runId()),
        toId(entry.adminId()),
        entry.requestId(),
        entry.action(),
        entry.source(),
        entry.reason(),
        toId(entry.stationId()),
        toId(entry.taskId()),
        toId(entry.planId()),
        toId(entry.batchId()),
        entry.state(),
        entry.resultCode(),
        formatTime(entry.simAt()),
        formatTime(entry.createdAt()),
        sanitizedDetail(entry.detail()));
  }

  private JsonNode sanitizedDetail(String raw) {
    if (raw == null || raw.isBlank()) {
      return json.createObjectNode();
    }
    try {
      JsonNode parsed = json.readTree(raw);
      if (parsed == null || parsed.isNull()) {
        return json.createObjectNode();
      }
      JsonNode sanitized = sanitize(parsed);
      if (sanitized.isObject()) {
        return sanitized;
      }
      ObjectNode wrapper = json.createObjectNode();
      wrapper.set("value", sanitized);
      return wrapper;
    } catch (Exception failure) {
      return json.createObjectNode();
    }
  }

  private JsonNode sanitize(JsonNode node) {
    if (node == null || node.isNull()) {
      return node;
    }
    if (node.isObject()) {
      ObjectNode copy = json.createObjectNode();
      Iterator<Map.Entry<String, JsonNode>> fields = node.properties().iterator();
      while (fields.hasNext()) {
        Map.Entry<String, JsonNode> field = fields.next();
        if (isSensitiveKey(field.getKey())) {
          copy.put(field.getKey(), REDACTED);
        } else {
          copy.set(field.getKey(), sanitize(field.getValue()));
        }
      }
      return copy;
    }
    if (node.isArray()) {
      ArrayNode copy = json.createArrayNode();
      for (JsonNode item : node) {
        copy.add(sanitize(item));
      }
      return copy;
    }
    if (node.isTextual()) {
      String text = node.textValue();
      return isSensitiveText(text) ? json.getNodeFactory().textNode(REDACTED) : node;
    }
    return node;
  }

  private static boolean isSensitiveKey(String key) {
    String lower = key.toLowerCase(Locale.ROOT);
    for (String part : SENSITIVE_KEY_PARTS) {
      if (lower.contains(part)) {
        return true;
      }
    }
    return false;
  }

  private static boolean isSensitiveText(String text) {
    return text != null && SENSITIVE_TEXT.matcher(text).find();
  }

  private static String normalizeFilterText(String value, String field, int maxLength) {
    if (value == null) {
      return null;
    }
    if (value.isBlank() || value.length() > maxLength) {
      throw new ApiException(ErrorCode.INVALID_ARGUMENT, field + " 长度必须为 1 到 " + maxLength);
    }
    return value;
  }

  private static String toId(Long id) {
    return id == null ? null : Long.toString(id);
  }

  private static String formatTime(LocalDateTime value) {
    return value == null ? null : OFFSET_TIME.format(value.atOffset(ZoneOffset.UTC));
  }

  public record AuditLogItemView(
      String id,
      @JsonInclude(JsonInclude.Include.NON_NULL) String roundId,
      @JsonInclude(JsonInclude.Include.NON_NULL) String adminId,
      String requestId,
      String action,
      @JsonInclude(JsonInclude.Include.NON_NULL) String source,
      @JsonInclude(JsonInclude.Include.NON_NULL) String reason,
      @JsonInclude(JsonInclude.Include.NON_NULL) String stationId,
      @JsonInclude(JsonInclude.Include.NON_NULL) String taskId,
      @JsonInclude(JsonInclude.Include.NON_NULL) String planId,
      @JsonInclude(JsonInclude.Include.NON_NULL) String batchId,
      String state,
      int resultCode,
      @JsonInclude(JsonInclude.Include.NON_NULL) String simAt,
      String createdAt,
      JsonNode detail) {}

  public record OperationResultView(
      String requestId,
      String action,
      String state,
      int resultCode,
      @JsonInclude(JsonInclude.Include.NON_NULL) String roundId,
      @JsonInclude(JsonInclude.Include.NON_NULL) String taskId,
      @JsonInclude(JsonInclude.Include.NON_NULL) String planId,
      @JsonInclude(JsonInclude.Include.NON_NULL) String batchId,
      @JsonInclude(JsonInclude.Include.NON_NULL) String simAt,
      String createdAt,
      JsonNode detail) {}
}
