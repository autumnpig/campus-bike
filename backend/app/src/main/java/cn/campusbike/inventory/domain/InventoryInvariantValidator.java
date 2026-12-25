package cn.campusbike.inventory.domain;

public final class InventoryInvariantValidator {
  public static final int TOTAL_SCHOOL_BIKES = 720;
  public static final int STANDARD_TOTAL_CAPACITY = 1440;

  private InventoryInvariantValidator() {}

  public static boolean validStation(StationStock stock) {
    return validStation(stock.capacity(), stock.onHand(), stock.reservedOut(), stock.reservedIn());
  }

  public static boolean validStation(
      long capacity, long onHand, long reservedOut, long reservedIn) {
    return onHand >= 0
        && onHand <= capacity
        && reservedOut >= 0
        && reservedOut <= onHand
        && reservedIn >= 0
        && reservedIn <= capacity - onHand;
  }

  public static boolean conserved(long atStation, long inTransit) {
    return atStation >= 0 && inTransit >= 0 && atStation + inTransit == TOTAL_SCHOOL_BIKES;
  }

  /** 三元守恒：站内 + 骑行中 + 调度在途 == 场景预期总量。 */
  public static boolean conserved(long atStation, long riding, long inTransit, long expectedTotal) {
    return atStation >= 0
        && riding >= 0
        && inTransit >= 0
        && expectedTotal == TOTAL_SCHOOL_BIKES
        && atStation + riding + inTransit == expectedTotal;
  }
}
