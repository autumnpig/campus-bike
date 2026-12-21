package cn.campusbike.inventory.domain;

public record StationStock(int capacity, int onHand, int reservedOut, int reservedIn) {
  public int netAvailable() {
    return onHand - reservedOut + reservedIn;
  }

  public int freeBikes() {
    return onHand - reservedOut;
  }

  public int freeSpaces() {
    return capacity - onHand - reservedIn;
  }

  public StationStock change(int onHandDelta, int reservedOutDelta, int reservedInDelta) {
    return new StationStock(
        capacity,
        onHand + onHandDelta,
        reservedOut + reservedOutDelta,
        reservedIn + reservedInDelta);
  }
}
