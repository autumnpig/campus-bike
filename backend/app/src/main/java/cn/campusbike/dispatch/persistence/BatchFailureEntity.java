package cn.campusbike.dispatch.persistence;

import java.time.LocalDateTime;

/** {@code batch_failure} 表持久化实体，只追加不修改。 */
public record BatchFailureEntity(
    long id,
    long batchId,
    int attemptNo,
    int errorCode,
    boolean retryable,
    String detail,
    String requestId,
    LocalDateTime createdAt) {}
