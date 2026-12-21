package cn.campusbike.dispatch.persistence;

import java.time.LocalDateTime;

/** {@code dispatch_task} 表持久化实体，{@code simAt} 与 {@code deadline} 为仿真时刻。 */
public record DispatchTaskEntity(
    long id,
    long runId,
    String demandKey,
    String eventInstanceId,
    int demandRound,
    String source,
    String taskType,
    String reason,
    long stationId,
    Long pickupId,
    Long eventId,
    int priority,
    LocalDateTime deadline,
    String urgency,
    String state,
    int quantity,
    int delivered,
    int claimedPending,
    Long truckId,
    boolean cancelRequested,
    LocalDateTime simAt,
    int resultCode,
    String snapshot,
    LocalDateTime createdAt,
    LocalDateTime updatedAt,
    long version) {}
