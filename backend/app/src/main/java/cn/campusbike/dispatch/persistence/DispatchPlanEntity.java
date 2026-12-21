package cn.campusbike.dispatch.persistence;

import java.time.LocalDateTime;

/** {@code dispatch_plan} 表持久化实体，{@code simAt} 与 {@code finishAt} 为仿真时刻。 */
public record DispatchPlanEntity(
    long id,
    long runId,
    String executionKey,
    long cycleNo,
    long modeEpoch,
    String source,
    String state,
    int claimed,
    int delivered,
    LocalDateTime simAt,
    LocalDateTime finishAt,
    boolean cancelRequested,
    int resultCode,
    String snapshot,
    LocalDateTime createdAt,
    LocalDateTime updatedAt,
    long version) {}
