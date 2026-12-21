package cn.campusbike.http;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Objects;
import java.util.function.Supplier;
import org.slf4j.MDC;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * 基于 {@code operation_log.dedup_key} 唯一索引的真实数据库幂等存储。
 *
 * <p>首次受理先插入 {@code ACCEPTED} 认领行占用去重键，再执行 {@code accept} 并回填可重放的
 * 响应引用；认领行与业务操作在调用方事务内一同提交。并发竞争同一去重键时精确捕获 {@link DuplicateKeyException}，并以当前读读回已提交记录，重放原始请求编号与摘要。
 *
 * <p>响应引用保存在 {@code detail.responseReference}，由 {@code docs/DATABASE.md} 4.17 “detail
 * 对写入保存可重放的资源引用”约定。
 */
@Component
public class DatabaseIdempotencyStore implements IdempotencyStore {

  static final String CLAIM_ACTION = "IDEMPOTENCY_CLAIM";
  static final String CLAIM_DETAIL = "{\"actorType\":\"IDEMPOTENCY\"}";
  private static final int MAX_REFERENCE_LENGTH = 64;

  private final OperationLogMapper operationLogs;
  private final ObjectMapper json;

  public DatabaseIdempotencyStore(OperationLogMapper operationLogs, ObjectMapper json) {
    this.operationLogs = Objects.requireNonNull(operationLogs);
    this.json = Objects.requireNonNull(json);
  }

  @Override
  @Transactional
  public IdempotencyRecord getOrCreate(
      String dedupKey, String payloadHash, Supplier<String> accept) {
    Objects.requireNonNull(dedupKey, "dedupKey");
    Objects.requireNonNull(payloadHash, "payloadHash");
    Objects.requireNonNull(accept, "accept");

    OperationLogEntity existing = operationLogs.findByDedupKey(dedupKey);
    if (existing != null) {
      return replay(existing);
    }

    String httpRequestId = currentHttpRequestId();
    String initialRequestId = httpRequestId != null ? httpRequestId : claimRequestId(dedupKey);
    Long adminId = parseAdminId(dedupKey);
    OperationLogEntity claim =
        new OperationLogEntity(
            0L,
            adminId,
            initialRequestId,
            CLAIM_ACTION,
            "ACCEPTED",
            0,
            null,
            CLAIM_DETAIL,
            null,
            null,
            dedupKey,
            payloadHash,
            null,
            null,
            null,
            null,
            null,
            null);
    try {
      operationLogs.insert(claim);
    } catch (DuplicateKeyException conflict) {
      OperationLogEntity claimed = operationLogs.findByDedupKeyForShare(dedupKey);
      if (claimed == null) {
        throw new IllegalStateException("幂等键冲突但无法读回已提交记录", conflict);
      }
      return replay(claimed);
    }

    String responseReference = accept.get();
    if (responseReference == null
        || responseReference.isBlank()
        || responseReference.length() > MAX_REFERENCE_LENGTH) {
      throw new IllegalArgumentException("幂等响应引用必须为 1 到 " + MAX_REFERENCE_LENGTH + " 个字符");
    }
    String storedRequestId = httpRequestId != null ? httpRequestId : responseReference;
    int updated =
        operationLogs.attachResponseReference(dedupKey, storedRequestId, responseReference);
    if (updated != 1) {
      throw new IllegalStateException("幂等认领行回填失败：dedupKey=" + dedupKey);
    }
    return new IdempotencyRecord(dedupKey, payloadHash, responseReference);
  }

  private IdempotencyRecord replay(OperationLogEntity entry) {
    if (entry.payloadHash() == null) {
      throw new IllegalStateException("幂等记录缺少请求摘要：dedupKey=" + entry.dedupKey());
    }
    return new IdempotencyRecord(entry.dedupKey(), entry.payloadHash(), responseReference(entry));
  }

  private String responseReference(OperationLogEntity entry) {
    try {
      JsonNode detail = json.readTree(entry.detail());
      JsonNode reference = detail.get("responseReference");
      if (reference == null || !reference.isTextual() || reference.asText().isBlank()) {
        throw new IllegalStateException("幂等记录缺少响应引用：dedupKey=" + entry.dedupKey());
      }
      return reference.asText();
    } catch (JsonProcessingException failure) {
      throw new IllegalStateException("幂等记录 detail 不是合法 JSON", failure);
    }
  }

  private static String currentHttpRequestId() {
    String requestId = MDC.get(RequestIdFilter.REQUEST_ID);
    if (requestId == null || requestId.isBlank() || requestId.length() > MAX_REFERENCE_LENGTH) {
      return null;
    }
    return requestId;
  }

  private static Long parseAdminId(String dedupKey) {
    int sep = dedupKey.indexOf(':');
    if (sep <= 0) {
      return null;
    }
    try {
      long id = Long.parseLong(dedupKey.substring(0, sep));
      return id > 0 ? id : null;
    } catch (NumberFormatException ignored) {
      return null;
    }
  }

  private static String claimRequestId(String dedupKey) {
    try {
      byte[] digest =
          MessageDigest.getInstance("SHA-256").digest(dedupKey.getBytes(StandardCharsets.UTF_8));
      String hex = HexFormat.of().formatHex(digest);
      return "idem-" + hex.substring(0, MAX_REFERENCE_LENGTH - "idem-".length());
    } catch (NoSuchAlgorithmException failure) {
      throw new IllegalStateException("无法计算幂等认领编号", failure);
    }
  }
}
