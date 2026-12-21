package cn.campusbike.inventory.domain;

public record RideTransfer(StationStock from, StationStock to, int quantity) {
  public boolean feasible() {
    return quantity > 0 && from.freeBikes() >= quantity && to.freeSpaces() >= quantity;
  }

  public StationStock fromAfter() {
    return from.change(-quantity, 0, 0);
  }

  public StationStock toAfter() {
    return to.change(quantity, 0, 0);
  }
}
