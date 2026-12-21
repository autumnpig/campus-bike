package cn.campusbike.dispatch.persistence;

import java.time.LocalDateTime;

/** {@code dispatch_trip} 表持久化实体，{@code departAt}、{@code eta} 与 {@code finishAt} 为仿真时刻。 */
public record DispatchTripEntity(
    long id,
    long planId,
    int tripNo,
    long truckId,
    Long activeTruckId,
    long pickupId,
    String state,
    int quantity,
    LocalDateTime departAt,
    LocalDateTime eta,
    LocalDateTime finishAt,
    int distanceM,
    int traveledM,
    String route,
    LocalDateTime createdAt,
    LocalDateTime updatedAt,
    long version) {}
