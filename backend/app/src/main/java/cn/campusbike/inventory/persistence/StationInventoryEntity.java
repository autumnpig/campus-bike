package cn.campusbike.inventory.persistence;

import java.time.LocalDateTime;

/** {@code station_inventory} 表持久化实体。 */
public record StationInventoryEntity(
    long id,
    long runId,
    long stationId,
    int onHand,
    int reservedOut,
    int reservedIn,
    boolean alertOpen,
    long alertCycle,
    LocalDateTime cooldownUntil,
    LocalDateTime simAt,
    LocalDateTime createdAt,
    LocalDateTime updatedAt,
    long version) {}
