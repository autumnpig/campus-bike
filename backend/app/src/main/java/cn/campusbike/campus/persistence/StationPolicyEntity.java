package cn.campusbike.campus.persistence;

import java.time.LocalDateTime;

/** {@code station_policy} 表持久化实体。 */
public record StationPolicyEntity(
    long id,
    long stationId,
    int baseTarget,
    int urgentPct,
    int triggerPct,
    int clearPct,
    int cooldownMinutes,
    LocalDateTime createdAt,
    LocalDateTime updatedAt,
    long version) {}
