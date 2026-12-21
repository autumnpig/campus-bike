package cn.campusbike.simulation.application;

import static cn.campusbike.simulation.domain.StandardRideFlow.SECONDS_PER_MINUTE;
import static java.time.ZoneOffset.UTC;

import cn.campusbike.campus.domain.ScenarioCatalog;
import cn.campusbike.campus.persistence.CampusEventEntity;
import cn.campusbike.campus.persistence.CampusEventMapper;
import cn.campusbike.campus.persistence.EventTargetEntity;
import cn.campusbike.campus.persistence.EventTargetMapper;
import cn.campusbike.campus.persistence.StationEntity;
import cn.campusbike.campus.persistence.StationMapper;
import cn.campusbike.campus.persistence.StationPolicyEntity;
import cn.campusbike.campus.persistence.StationPolicyMapper;
import cn.campusbike.http.ApiException;
import cn.campusbike.http.ErrorCode;
import cn.campusbike.inventory.application.InventoryService;
import cn.campusbike.inventory.persistence.DispatchTruckEntity;
import cn.campusbike.inventory.persistence.DispatchTruckMapper;
import cn.campusbike.simulation.domain.InventorySource.Snapshot;
import cn.campusbike.simulation.persistence.SimulationRunEntity;
import cn.campusbike.simulation.persistence.SimulationRunMapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.util.HashMap;
import java.util.Map;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class ScenarioBootstrapService {
  private static final int URGENT_PERCENT = 10;
  private static final int TRIGGER_PERCENT = 20;
  private static final int CLEAR_PERCENT = 40;
  private static final int COOLDOWN_MINUTES = 10;
  private static final BigDecimal DEFAULT_SPEED = new BigDecimal("1.00");

  private final ScenarioCatalog catalog;
  private final RideGeneratorService rides;
  private final SimulationRunMapper runs;
  private final StationMapper stations;
  private final StationPolicyMapper policies;
  private final CampusEventMapper events;
  private final EventTargetMapper targets;
  private final DispatchTruckMapper trucks;
  private final InventoryService inventory;
  private final ObjectMapper json;
  private final TransactionTemplate transaction;

  public ScenarioBootstrapService(
      ScenarioCatalog catalog,
      RideGeneratorService rides,
      SimulationRunMapper runs,
      StationMapper stations,
      StationPolicyMapper policies,
      CampusEventMapper events,
      EventTargetMapper targets,
      DispatchTruckMapper trucks,
      InventoryService inventory,
      ObjectMapper json,
      PlatformTransactionManager transactions) {
    this.catalog = catalog;
    this.rides = rides;
    this.runs = runs;
    this.stations = stations;
    this.policies = policies;
    this.events = events;
    this.targets = targets;
    this.trucks = trucks;
    this.inventory = inventory;
    this.json = json;
    this.transaction = new TransactionTemplate(transactions);
  }

  public synchronized long bootstrapIfEmpty() {
    var initial = prepareStandardRound(OffsetDateTime.parse(catalog.defaultStartAt()).toInstant());
    return transaction.execute(
        status -> {
          var active = runs.findActiveForUpdate();
          if (active != null) {
            return active.id();
          }
          if (runs.countRounds() > 0) {
            throw new IllegalStateException("已有仿真轮次，但缺少当前轮次");
          }
          seedCampusConfiguration();
          return insertRound(initial);
        });
  }

  /** 在重建事务外计算起点快照。 */
  public Snapshot prepareStandardRound(Instant startAt) {
    return rides.initialSnapshot(startAt);
  }

  /** 初始化新轮次。重建调用方在同一事务内负责归档原轮次并恢复共享站点和作息配置。 */
  public long initializeStandardRound(Snapshot initial) {
    return transaction.execute(
        status -> {
          if (runs.findActiveForUpdate() != null) {
            throw new ApiException(ErrorCode.STATE_CONFLICT, "初始化前须归档当前轮次");
          }
          return insertRound(initial);
        });
  }

  private long insertRound(Snapshot initial) {
    var at = LocalDateTime.ofInstant(initial.startAt(), UTC);
    var snapshot = json.createObjectNode();
    snapshot.set("catalog", json.valueToTree(catalog));
    snapshot.set("initialOnHandByStationCode", json.valueToTree(initial.onHandByStationCode()));
    var byStationId = new HashMap<Long, Integer>();
    for (var station : catalog.stations()) {
      byStationId.put(
          stations.findByCode(station.code()).id(),
          initial.onHandByStationCode().get(station.code()));
    }
    long roundId =
        runs.insert(
            new SimulationRunEntity(
                0,
                1,
                "PAUSED",
                "AUTO",
                0,
                at,
                DEFAULT_SPEED,
                SECONDS_PER_MINUTE,
                catalog.seed(),
                catalog.scenarioVersion(),
                at,
                snapshot.toString(),
                0,
                "CLOCK",
                0,
                null,
                null,
                0,
                null,
                null,
                0));
    trucks.insertBatch(
        catalog.trucks().stream()
            .map(
                truck ->
                    new DispatchTruckEntity(
                        0,
                        roundId,
                        truck.code().replaceFirst("^T0", "T"),
                        truck.area(),
                        truck.capacity(),
                        true,
                        "IDLE",
                        truck.depotCode(),
                        0,
                        at,
                        null,
                        null,
                        0))
            .toList());
    inventory.initializeRoundInventory(roundId, byStationId, at);
    return roundId;
  }

  private void seedCampusConfiguration() {
    var ids = new HashMap<String, Long>();
    for (var station : catalog.stations()) {
      long id =
          stations.insert(
              new StationEntity(
                  0,
                  station.code(),
                  station.name(),
                  station.area(),
                  station.code(),
                  station.capacity(),
                  null,
                  null,
                  0));
      ids.put(station.code(), id);
      policies.insert(
          new StationPolicyEntity(
              0,
              id,
              station.baseTarget(),
              URGENT_PERCENT,
              TRIGGER_PERCENT,
              CLEAR_PERCENT,
              COOLDOWN_MINUTES,
              null,
              null,
              0));
    }
    for (var event : catalog.events()) {
      insertEvent(event, ids);
    }
  }

  private void insertEvent(ScenarioCatalog.CampusEvent event, Map<String, Long> stationIds) {
    int weekdays =
        event.weekdays().stream().mapToInt(day -> 1 << (day - 1)).reduce(0, (a, b) -> a | b);
    long eventId =
        events.insert(
            new CampusEventEntity(
                0,
                event.name(),
                event.kind(),
                LocalTime.parse(event.deadlineLocalTime()),
                weekdays,
                true,
                null,
                null,
                0));
    targets.insertBatch(
        event.targets().stream()
            .map(
                target ->
                    new EventTargetEntity(
                        0,
                        eventId,
                        stationIds.get(target.stationCode()),
                        target.targetMode(),
                        target.targetValue(),
                        target.direction(),
                        target.rationale(),
                        null))
            .toList());
  }
}
