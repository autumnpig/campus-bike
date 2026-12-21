package cn.campusbike.http;

import java.util.Objects;

public record IdempotencyRecord(String dedupKey, String payloadHash, String responseReference) {
  public IdempotencyRecord {
    Objects.requireNonNull(dedupKey);
    Objects.requireNonNull(payloadHash);
    Objects.requireNonNull(responseReference);
  }
}
