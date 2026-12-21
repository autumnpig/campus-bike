package cn.campusbike.simulation.domain;

import java.time.Instant;
import java.util.List;
import java.util.Map;

/** 同一轮次的外部库存输入。每个分钟边界消费一次游标，包括空输入。 */
public interface InventorySource {
  Snapshot initialSnapshot(Instant startAt);

  Minute minute(long seed, Instant simAt, long cursorNo);

  record Snapshot(Instant startAt, Map<String, Integer> onHandByStationCode) {
    public Snapshot {
      onHandByStationCode = Map.copyOf(onHandByStationCode);
    }
  }

  record Minute(Instant simAt, long cursorNo, List<Ride> rides) {
    public Minute {
      rides = List.copyOf(rides);
    }
  }

  record Ride(String fromStationCode, String toStationCode) {}
}
