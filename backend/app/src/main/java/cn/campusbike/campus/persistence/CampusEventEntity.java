package cn.campusbike.campus.persistence;

import java.time.LocalDateTime;
import java.time.LocalTime;

/** {@code campus_event} 表持久化实体，{@code weekdays} 使用周一最低位的 1–127 位掩码。 */
public record CampusEventEntity(
    long id,
    String name,
    String kind,
    LocalTime localTime,
    int weekdays,
    boolean enabled,
    LocalDateTime createdAt,
    LocalDateTime updatedAt,
    long version) {}
