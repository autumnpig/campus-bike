package cn.campusbike.campus.persistence;

import java.time.LocalDateTime;

/** {@code event_target} 表持久化实体。 */
public record EventTargetEntity(
    long id,
    long eventId,
    long stationId,
    String targetMode,
    int targetValue,
    String direction,
    String rationale,
    LocalDateTime createdAt) {}
