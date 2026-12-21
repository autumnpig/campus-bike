package cn.campusbike.reporting.persistence;

import java.time.LocalDateTime;

/**
 * 单站单仿真分钟的自然骑行聚合。
 *
 * <p>{@code simAt} 为仿真时刻；{@code outCount} 为离开该站的 RIDE 数量，{@code inCount} 为到达该站的 RIDE
 * 数量。INIT、LOAD、UNLOAD 不计入。
 */
public record StationRideAggregate(LocalDateTime simAt, long outCount, long inCount) {}
