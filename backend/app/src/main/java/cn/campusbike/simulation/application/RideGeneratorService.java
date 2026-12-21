package cn.campusbike.simulation.application;

import static java.time.ZoneOffset.UTC;

import cn.campusbike.campus.domain.ScenarioCatalog;
import cn.campusbike.campus.persistence.StationMapper;
import cn.campusbike.http.ErrorCode;
import cn.campusbike.http.OperationLogEntity;
import cn.campusbike.http.OperationLogMapper;
import cn.campusbike.inventory.application.InventoryService;
import cn.campusbike.inventory.domain.MovementResult;
import cn.campusbike.simulation.domain.InventorySource;
import cn.campusbike.simulation.domain.StandardRideFlow;
import java.time.Instant;
import java.time.LocalDateTime;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class RideGeneratorService implements InventorySource {
  private final StandardRideFlow flow;
  private final StationMapper stations;
  private final InventoryService inventory;
  private final OperationLogMapper logs;

  public RideGeneratorService(
      ScenarioCatalog catalog,
      StationMapper stations,
      InventoryService inventory,
      OperationLogMapper logs) {
    this.flow = new StandardRideFlow(catalog);
    this.stations = stations;
    this.inventory = inventory;
    this.logs = logs;
  }

  @Override
  public Snapshot initialSnapshot(Instant startAt) {
    return flow.initialSnapshot(startAt);
  }

  @Override
  public Minute minute(long seed, Instant simAt, long cursorNo) {
    return flow.minute(seed, simAt, cursorNo);
  }

  @Transactional(propagation = Propagation.MANDATORY)
  public long applyMinute(long roundId, long seed, LocalDateTime simAt, long previousCursorNo) {
    var minute = minute(seed, simAt.toInstant(UTC), Math.incrementExact(previousCursorNo));
    for (int index = 0; index < minute.rides().size(); index++) {
      var ride = minute.rides().get(index);
      long from = stations.findByCode(ride.fromStationCode()).id();
      long to = stations.findByCode(ride.toStationCode()).id();
      String key = "RIDE:" + minute.cursorNo() + ":" + index;
      var result = inventory.applyRide(roundId, key, minute.cursorNo(), from, to, 1, simAt);
      if (result == MovementResult.INSUFFICIENT_RESOURCES) {
        logs.insert(
            new OperationLogEntity(
                0,
                null,
                roundId + ":" + key,
                "RIDE_UNFULFILLED",
                "REJECTED",
                ErrorCode.INSUFFICIENT_CAPACITY.code(),
                simAt,
                "{\"actorType\":\"SYSTEM\",\"fromStationId\":"
                    + from
                    + ",\"toStationId\":"
                    + to
                    + "}",
                null,
                roundId,
                null,
                null,
                null,
                null,
                from,
                null,
                null,
                null));
      }
    }
    return minute.cursorNo();
  }
}
