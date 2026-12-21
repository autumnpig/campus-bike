package cn.campusbike.inventory.persistence;

import java.time.LocalDateTime;

/** {@code inventory_movement} 表持久化实体，只追加不修改。 */
public record InventoryMovementEntity(
    long id,
    long runId,
    String movementKey,
    String kind,
    Long cursorNo,
    Long batchId,
    Long fromStationId,
    Long toStationId,
    Long truckId,
    int quantity,
    LocalDateTime simAt,
    String balances,
    LocalDateTime createdAt) {}
