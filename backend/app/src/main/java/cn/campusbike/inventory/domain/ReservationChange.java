package cn.campusbike.inventory.domain;

public record ReservationChange(int pickup, int dropoff) {
  public ReservationChange {
    if (pickup < 0 || dropoff < 0) {
      throw new IllegalArgumentException("预留变更数量必须为非负数");
    }
  }

  public boolean canReserve(StationStock stock) {
    return stock.freeBikes() >= pickup && stock.freeSpaces() >= dropoff;
  }

  public boolean canRelease(StationStock stock) {
    return stock.reservedOut() >= pickup && stock.reservedIn() >= dropoff;
  }

  public StationStock reserve(StationStock stock) {
    return stock.change(0, pickup, dropoff);
  }

  public StationStock release(StationStock stock) {
    return stock.change(0, -pickup, -dropoff);
  }
}
