package cn.campusbike.inventory.domain;

import java.util.List;

public record ConservationReport(
    int stationCount,
    long totalCapacity,
    long atStation,
    long inTransit,
    List<Long> invalidStationIds) {
  public ConservationReport {
    invalidStationIds = List.copyOf(invalidStationIds);
  }

  public long total() {
    return atStation + inTransit;
  }

  public boolean valid() {
    return invalidStationIds.isEmpty()
        && InventoryInvariantValidator.conserved(atStation, inTransit);
  }
}
