package cn.campusbike.dispatch.persistence;

import java.time.LocalDateTime;

/** {@code execution_batch} 表持久化实体，{@code dueAt} 为仿真时刻，{@code retryAt} 为真实时刻。 */
public record ExecutionBatchEntity(
    long id,
    long tripId,
    String stage,
    int stopNo,
    long stationId,
    int quantity,
    LocalDateTime dueAt,
    String state,
    int retryCount,
    LocalDateTime retryAt,
    int resultCode,
    LocalDateTime finishAt,
    LocalDateTime createdAt,
    LocalDateTime updatedAt,
    long version) {}
