package cn.campusbike.inventory.domain;

public record LoadTransfer(StationStock station, int cargo, int truckCapacity, int quantity) {
  public boolean feasible() {
    return quantity > 0
        && station.reservedOut() >= quantity
        && station.onHand() >= quantity
        && truckCapacity - cargo >= quantity;
  }

  public StationStock stationAfter() {
    return station.change(-quantity, -quantity, 0);
  }

  public int cargoAfter() {
    return cargo + quantity;
  }
}
