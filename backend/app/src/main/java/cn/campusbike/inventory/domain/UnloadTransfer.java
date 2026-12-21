package cn.campusbike.inventory.domain;

public record UnloadTransfer(StationStock station, int cargo, int quantity) {
  public boolean feasible() {
    return quantity > 0
        && cargo >= quantity
        && station.reservedIn() >= quantity
        && station.capacity() - station.onHand() >= quantity;
  }

  public StationStock stationAfter() {
    return station.change(quantity, 0, -quantity);
  }

  public int cargoAfter() {
    return cargo - quantity;
  }
}
