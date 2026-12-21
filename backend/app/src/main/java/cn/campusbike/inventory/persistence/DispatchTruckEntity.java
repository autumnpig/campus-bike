package cn.campusbike.inventory.persistence;

import java.time.LocalDateTime;

/** {@code dispatch_truck} 表持久化实体。 */
public record DispatchTruckEntity(
    long id,
    long runId,
    String code,
    String area,
    int capacity,
    boolean enabled,
    String state,
    String nodeCode,
    int cargo,
    LocalDateTime availableAt,
    LocalDateTime createdAt,
    LocalDateTime updatedAt,
    long version) {}
