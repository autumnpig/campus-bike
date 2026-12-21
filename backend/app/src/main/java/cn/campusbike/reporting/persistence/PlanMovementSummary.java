package cn.campusbike.reporting.persistence;

/**
 * 方案效果统计窗口内单站的移动归因汇总。
 *
 * <p>本方案 LOAD/UNLOAD 经 {@code execution_batch → dispatch_trip.plan_id} 归因；其他方案与 RIDE
 * 分别列示。数量均为有符号净变化：离站（LOAD、RIDE 出发）为负，到站（UNLOAD、RIDE 到达）为正，与 {@code docs/openapi.yaml} 的 {@code
 * PlanStationEffect} 语义一致。
 *
 * @param stationId 站点编号
 * @param planLoadDelta 本方案装车导致的本站净变化，恒小于等于 0
 * @param planUnloadDelta 本方案卸车导致的本站净变化，恒大于等于 0
 * @param planNetDelta 本方案在本站的净变化，等于前两项之和
 * @param otherPlansNetDelta 同期其他方案在本站的净变化
 * @param rideNetDelta 同期自然骑行在本站的净变化
 */
public record PlanMovementSummary(
    long stationId,
    long planLoadDelta,
    long planUnloadDelta,
    long planNetDelta,
    long otherPlansNetDelta,
    long rideNetDelta) {}
