package cn.campusbike.http;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.ObjectWriter;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.cfg.JsonNodeFeature;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Objects;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import org.springframework.http.HttpMethod;

public final class IdempotencyGuard {
  private static final int MAX_KEY_LENGTH = 128;
  private static final Pattern KEY = Pattern.compile("[A-Za-z0-9._:-]+");

  private final IdempotencyStore store;
  private final ObjectWriter canonicalJson;

  public IdempotencyGuard(IdempotencyStore store, ObjectMapper json) {
    this.store = Objects.requireNonNull(store);
    this.canonicalJson =
        json.writer()
            .with(JsonNodeFeature.WRITE_PROPERTIES_SORTED)
            .without(SerializationFeature.INDENT_OUTPUT);
  }

  /**
   * 受理操作并返回可持久化的响应引用，例如原请求编号。
   *
   * @param path 实际资源路径
   * @param ifMatchVersion 已解析的请求版本号，省略时传入 null
   * @param body 已校验的 JSON 正文，省略时传入 null
   */
  public IdempotencyRecord execute(
      long adminId,
      String key,
      HttpMethod method,
      String path,
      Long ifMatchVersion,
      JsonNode body,
      Supplier<String> accept) {
    if (key == null || key.length() > MAX_KEY_LENGTH || !KEY.matcher(key).matches()) {
      throw new ApiException(ErrorCode.INVALID_ARGUMENT, "Idempotency-Key 缺失或格式无效");
    }
    if (adminId <= 0) {
      throw new IllegalArgumentException("管理员编号必须为正整数");
    }
    String dedupKey = adminId + ":" + key;
    String payloadHash = hash(method, path, ifMatchVersion, body);
    IdempotencyRecord record = store.getOrCreate(dedupKey, payloadHash, accept);
    if (!record.payloadHash().equals(payloadHash)) {
      throw new ApiException(ErrorCode.IDEMPOTENCY_CONFLICT);
    }
    return record;
  }

  private String hash(HttpMethod method, String path, Long ifMatchVersion, JsonNode body) {
    var input =
        JsonNodeFactory.instance
            .arrayNode()
            .add(method.name())
            .add(Objects.requireNonNull(path))
            .add(ifMatchVersion);
    if (body != null) {
      input.add(body);
    }
    try {
      byte[] bytes = canonicalJson.writeValueAsBytes(input);
      return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    } catch (JsonProcessingException | NoSuchAlgorithmException failure) {
      throw new IllegalStateException("无法计算幂等请求摘要", failure);
    }
  }
}
