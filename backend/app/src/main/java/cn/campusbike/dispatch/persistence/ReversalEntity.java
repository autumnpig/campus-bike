package cn.campusbike.dispatch.persistence;

import java.time.LocalDateTime;

/** {@code reversal} 表持久化实体。 */
public record ReversalEntity(
    long id,
    long runId,
    String requestKey,
    int lineNo,
    long adminId,
    Long planId,
    Long taskId,
    Long allocationId,
    Long compensationTaskId,
    int quantity,
    int compensated,
    String state,
    String reasonText,
    int resultCode,
    LocalDateTime createdAt,
    LocalDateTime updatedAt,
    long version) {}
