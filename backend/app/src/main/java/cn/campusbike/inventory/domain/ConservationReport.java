package cn.campusbike.inventory.domain;

import java.util.List;

/**
 * 全校车辆三元守恒报告：{@code atStation + riding + inTransit == expectedTotal}。
 *
 * <p>当前模型的学生骑行在同一分钟边界完成站间转移，因此 {@code riding} 恒为 0；保留该分量用于前端与后续扩展核对三元恒等式。
 */
public record ConservationReport(
    int stationCount,
    long totalCapacity,
    long atStation,
    long riding,
    long inTransit,
    long total,
    long expectedTotal,
    boolean conserved,
    List<Long> invalidStationIds) {
  public ConservationReport {
    invalidStationIds = List.copyOf(invalidStationIds);
  }

  /** 兼容旧签名的构造：学生骑行量按 0 计入三元守恒。 */
  public ConservationReport(
      int stationCount,
      long totalCapacity,
      long atStation,
      long inTransit,
      List<Long> invalidStationIds) {
    this(
        stationCount,
        totalCapacity,
        atStation,
        0,
        inTransit,
        atStation + inTransit,
        InventoryInvariantValidator.TOTAL_SCHOOL_BIKES,
        InventoryInvariantValidator.conserved(
                atStation, 0L, inTransit, InventoryInvariantValidator.TOTAL_SCHOOL_BIKES)
            && atStation + inTransit == InventoryInvariantValidator.TOTAL_SCHOOL_BIKES,
        invalidStationIds);
  }

  public boolean valid() {
    return invalidStationIds.isEmpty()
        && conserved
        && total == InventoryInvariantValidator.TOTAL_SCHOOL_BIKES
        && expectedTotal == InventoryInvariantValidator.TOTAL_SCHOOL_BIKES
        && atStation >= 0
        && riding >= 0
        && inTransit >= 0;
  }
}
