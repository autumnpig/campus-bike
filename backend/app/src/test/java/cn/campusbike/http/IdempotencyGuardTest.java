package cn.campusbike.http;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpMethod;

class IdempotencyGuardTest {
  private final ObjectMapper json = new ObjectMapper();
  private final IdempotencyGuard guard = new IdempotencyGuard(new InMemoryStore(), json);

  @Test
  void replaysOriginalReferenceForCanonicallyEquivalentJson() throws Exception {
    IdempotencyRecord first =
        guard.execute(
            1,
            "write:1",
            HttpMethod.POST,
            "/api/v1/example",
            6L,
            json.readTree("{\"flags\":[true,{\"b\":2,\"a\":1}],\"name\":\"南苑\"}"),
            () -> "operation-1");
    IdempotencyRecord replay =
        guard.execute(
            1,
            "write:1",
            HttpMethod.POST,
            "/api/v1/example",
            6L,
            json.readTree("{ \"name\": \"南苑\", \"flags\": [true, {\"a\":1, \"b\":2}]}"),
            IdempotencyGuardTest::unexpectedAcceptance);
    assertThat(replay).isSameAs(first);
    assertThat(replay.responseReference()).isEqualTo("operation-1");
    assertThat(replay.dedupKey()).isEqualTo("1:write:1");
    assertThat(replay.payloadHash()).matches("[0-9a-f]{64}");
  }

  @Test
  void rejectsAnyPayloadChangeWithinOneAdminAndSeparatesAdmins() throws Exception {
    JsonNode body = json.readTree("[1,2]");
    guard.execute(1, "shared", HttpMethod.POST, "/api/v1/example", null, body, () -> "first");
    assertConflict(HttpMethod.PUT, "/api/v1/example", null, body);
    assertConflict(HttpMethod.POST, "/api/v1/other", null, body);
    assertConflict(HttpMethod.POST, "/api/v1/example", 0L, body);
    assertConflict(HttpMethod.POST, "/api/v1/example", null, json.readTree("[2,1]"));
    var otherAdmin =
        guard.execute(2, "shared", HttpMethod.POST, "/api/v1/example", null, body, () -> "second");
    assertThat(otherAdmin.responseReference()).isEqualTo("second");
  }

  @ParameterizedTest
  @NullAndEmptySource
  @ValueSource(strings = {" ", " key", "key/", "key\n", "中文"})
  void rejectsInvalidKeys(String key) {
    assertInvalidKey(key);
  }

  @Test
  void enforcesMaximumKeyLength() {
    assertInvalidKey("k".repeat(129));
    var accepted =
        guard.execute(
            1, "k".repeat(128), HttpMethod.POST, "/api/v1/example", null, null, () -> "max-key");
    assertThat(accepted.responseReference()).isEqualTo("max-key");
  }

  @Test
  void permitsRetryAfterAnUncommittedFailure() {
    assertThatExceptionOfType(IllegalStateException.class)
        .isThrownBy(
            () ->
                guard.execute(
                    1,
                    "retry",
                    HttpMethod.POST,
                    "/api/v1/example",
                    null,
                    null,
                    () -> {
                      throw new IllegalStateException("操作未提交");
                    }));
    var retried =
        guard.execute(1, "retry", HttpMethod.POST, "/api/v1/example", null, null, () -> "retried");
    assertThat(retried.responseReference()).isEqualTo("retried");
  }

  private void assertConflict(HttpMethod method, String path, Long version, JsonNode body) {
    assertThatExceptionOfType(ApiException.class)
        .isThrownBy(
            () ->
                guard.execute(
                    1,
                    "shared",
                    method,
                    path,
                    version,
                    body,
                    IdempotencyGuardTest::unexpectedAcceptance))
        .satisfies(
            failure -> {
              assertThat(failure.code()).isEqualTo(2002);
              assertThat(failure.httpStatus()).isEqualTo(409);
            });
  }

  private void assertInvalidKey(String key) {
    assertThatExceptionOfType(ApiException.class)
        .isThrownBy(
            () ->
                guard.execute(
                    1,
                    key,
                    HttpMethod.POST,
                    "/api/v1/example",
                    null,
                    null,
                    IdempotencyGuardTest::unexpectedAcceptance))
        .satisfies(
            failure -> {
              assertThat(failure.code()).isEqualTo(1001);
              assertThat(failure.httpStatus()).isEqualTo(400);
            });
  }

  private static String unexpectedAcceptance() {
    throw new AssertionError("操作重复执行");
  }

  private static class InMemoryStore implements IdempotencyStore {
    private final Map<String, IdempotencyRecord> records = new ConcurrentHashMap<>();

    @Override
    public IdempotencyRecord getOrCreate(
        String dedupKey, String payloadHash, Supplier<String> accept) {
      return records.computeIfAbsent(
          dedupKey, key -> new IdempotencyRecord(key, payloadHash, accept.get()));
    }
  }
}
