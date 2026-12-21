package cn.campusbike.campus.persistence;

import java.time.LocalDateTime;

/** {@code station} 表持久化实体。 */
public record StationEntity(
    long id,
    String code,
    String name,
    String area,
    String nodeCode,
    int capacity,
    LocalDateTime createdAt,
    LocalDateTime updatedAt,
    long version) {}
