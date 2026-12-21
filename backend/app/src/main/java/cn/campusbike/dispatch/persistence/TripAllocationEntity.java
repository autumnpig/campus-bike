package cn.campusbike.dispatch.persistence;

import java.time.LocalDateTime;

/** {@code trip_allocation} 表持久化实体，{@code eta} 为仿真时刻。 */
public record TripAllocationEntity(
    long id,
    long tripId,
    long taskId,
    Long activeTaskId,
    long stationId,
    int stopNo,
    int quantity,
    int delivered,
    LocalDateTime eta,
    LocalDateTime createdAt,
    LocalDateTime updatedAt,
    long version) {}
