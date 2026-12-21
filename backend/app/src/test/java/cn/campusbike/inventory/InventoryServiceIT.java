package cn.campusbike.inventory;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cn.campusbike.campus.domain.ScenarioCatalog;
import cn.campusbike.campus.persistence.StationEntity;
import cn.campusbike.campus.persistence.StationMapper;
import cn.campusbike.http.ApiException;
import cn.campusbike.inventory.application.InventoryService;
import cn.campusbike.inventory.domain.MovementResult;
import cn.campusbike.inventory.persistence.DispatchTruckEntity;
import cn.campusbike.inventory.persistence.DispatchTruckMapper;
import cn.campusbike.inventory.persistence.InventoryMovementEntity;
import cn.campusbike.inventory.persistence.InventoryMovementMapper;
import cn.campusbike.inventory.persistence.StationInventoryMapper;
import cn.campusbike.simulation.persistence.SimulationRunEntity;
import cn.campusbike.simulation.persistence.SimulationRunMapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@SpringBootTest
@ActiveProfiles("integration")
class InventoryServiceIT {
  private static final LocalDateTime SIM_AT = LocalDateTime.of(2026, 12, 19, 8, 0);
  private static final ScenarioCatalog SCENARIO = ScenarioCatalog.loadStandard();

  @Autowired private InventoryService inventory;
  @Autowired private StationMapper stations;
  @Autowired private StationInventoryMapper stationInventory;
  @Autowired private DispatchTruckMapper trucks;
  @Autowired private SimulationRunMapper runs;
  @Autowired private InventoryMovementMapper movements;
  @Autowired private JdbcTemplate jdbc;
  @Autowired private ObjectMapper json;
  @Autowired private PlatformTransactionManager transactionManager;

  private long runId;
  private long pickupId;
  private long dropoffId;
  private long truckId;
  private Long previousActiveId;
  private Map<Long, Integer> initial;
  private String pickupCode;

  @BeforeEach
  void initializeFixture() {
    String tag = UUID.randomUUID().toString().substring(0, 8);
    new TransactionTemplate(transactionManager)
        .executeWithoutResult(
            status -> {
              var previousActive = runs.findActiveForUpdate();
              if (previousActive != null) {
                previousActiveId = previousActive.id();
                jdbc.update(
                    "UPDATE simulation_run SET active_slot = NULL WHERE id = ?", previousActiveId);
              }
              runId =
                  runs.insert(
                      new SimulationRunEntity(
                          0,
                          1,
                          "PAUSED",
                          "AUTO",
                          0,
                          SIM_AT,
                          BigDecimal.ONE,
                          60,
                          20261219L,
                          ScenarioCatalog.STANDARD_SCENARIO_VERSION,
                          SIM_AT,
                          "{}",
                          0,
                          "READY",
                          0,
                          null,
                          null,
                          0,
                          null,
                          null,
                          0));
              initial = new LinkedHashMap<>();
              for (var station : SCENARIO.stations()) {
                String code = station.code() + "-" + tag;
                long stationId =
                    stations.insert(
                        new StationEntity(
                            0,
                            code,
                            station.name(),
                            station.area(),
                            code,
                            station.capacity(),
                            null,
                            null,
                            0));
                if (initial.isEmpty()) {
                  pickupId = stationId;
                  pickupCode = code;
                } else if (initial.size() == 2) {
                  dropoffId = stationId;
                }
                initial.put(stationId, station.initialBikes());
              }
              truckId =
                  trucks.insert(
                      new DispatchTruckEntity(
                          0, runId, "T01", null, 20, true, "IDLE", "GARAGE", 0, SIM_AT, null, null,
                          0));
              inventory.initializeRoundInventory(runId, initial, SIM_AT);
            });
  }

  @AfterEach
  void removeFixture() {
    if (runId == 0) {
      return;
    }
    new TransactionTemplate(transactionManager)
        .executeWithoutResult(
            status -> {
              jdbc.update("DELETE FROM inventory_movement WHERE run_id = ?", runId);
              jdbc.update(
                  """
          DELETE b FROM execution_batch b JOIN dispatch_trip t ON t.id = b.trip_id
            JOIN dispatch_plan p ON p.id = t.plan_id WHERE p.run_id = ?
          """,
                  runId);
              jdbc.update(
                  "DELETE t FROM dispatch_trip t JOIN dispatch_plan p ON p.id = t.plan_id WHERE p.run_id = ?",
                  runId);
              jdbc.update("DELETE FROM dispatch_plan WHERE run_id = ?", runId);
              jdbc.update("DELETE FROM dispatch_truck WHERE run_id = ?", runId);
              jdbc.update("DELETE FROM station_inventory WHERE run_id = ?", runId);
              jdbc.update("DELETE FROM simulation_run WHERE id = ?", runId);
              initial.keySet().forEach(id -> jdbc.update("DELETE FROM station WHERE id = ?", id));
              if (previousActiveId != null) {
                jdbc.update(
                    "UPDATE simulation_run SET active_slot = 1 WHERE id = ?", previousActiveId);
              }
            });
  }

  @Test
  void initializesStandardInventoryAndDeduplicatesInitAndRide() throws Exception {
    var report = inventory.verifyConservation(runId);
    assertThat(report.stationCount()).isEqualTo(24);
    assertThat(report.totalCapacity()).isEqualTo(1440);
    assertTotals(720, 0);
    assertThat(movements.findByRunId(runId))
        .hasSize(24)
        .allSatisfy(movement -> assertThat(movement.kind()).isEqualTo("INIT"));
    assertThat(movements.findByRunIdAndMovementKey(runId, "INIT:" + pickupCode).quantity())
        .isEqualTo(initial.get(pickupId));

    assertThat(ride(3)).isEqualTo(MovementResult.APPLIED);
    assertThat(ride(3)).isEqualTo(MovementResult.ALREADY_APPLIED);
    assertThatThrownBy(() -> ride(4))
        .isInstanceOfSatisfying(
            ApiException.class, failure -> assertThat(failure.code()).isEqualTo(2002));
    inventory.initializeRoundInventory(runId, initial, SIM_AT);
    assertThat(stationInventory.findByRunIdAndStationId(runId, pickupId).onHand())
        .isEqualTo(initial.get(pickupId) - 3);
    assertThat(movements.findByRunId(runId))
        .hasSize(25)
        .extracting(InventoryMovementEntity::movementKey)
        .doesNotHaveDuplicates();
    var snapshot = json.readTree(movements.findByRunIdAndMovementKey(runId, "RIDE:1:1").balances());
    assertThat(snapshot.at("/stations/0/name").asText())
        .isEqualTo(SCENARIO.stations().getFirst().name());
    assertThat(snapshot.at("/stations/0/before/onHand").asInt()).isEqualTo(initial.get(pickupId));
    assertThat(snapshot.at("/stations/0/after/onHand").asInt())
        .isEqualTo(initial.get(pickupId) - 3);
    assertTotals(720, 0);
  }

  @Test
  void reservesLoadsAndUnloadsWithUniqueBatches() {
    long[] batchIds = insertExecutionBatches();
    inventory.reservePickupAndDropoff(runId, pickupId, 8, Map.of(dropoffId, 8), SIM_AT);
    assertTotals(720, 0);
    assertThat(inventory.commitLoad(runId, batchIds[0], pickupId, truckId, 8, SIM_AT))
        .isEqualTo(MovementResult.APPLIED);
    assertThat(
            inventory.commitLoad(runId, batchIds[0], pickupId, truckId, 8, SIM_AT.plusMinutes(1)))
        .isEqualTo(MovementResult.ALREADY_APPLIED);
    assertTotals(712, 8);
    assertThat(stationInventory.findByRunIdAndStationId(runId, pickupId).reservedOut()).isZero();
    assertThat(stationInventory.findByRunIdAndStationId(runId, dropoffId).reservedIn())
        .isEqualTo(8);
    assertThat(inventory.commitUnload(runId, batchIds[1], dropoffId, truckId, 8, SIM_AT))
        .isEqualTo(MovementResult.APPLIED);
    assertThat(inventory.commitUnload(runId, batchIds[1], dropoffId, truckId, 8, SIM_AT))
        .isEqualTo(MovementResult.ALREADY_APPLIED);
    assertTotals(720, 0);
    assertThat(stationInventory.findByRunIdAndStationId(runId, dropoffId).reservedIn()).isZero();
    assertThat(movements.findByRunId(runId)).hasSize(26);
    assertThat(movements.findByBatchId(batchIds[0]).kind()).isEqualTo("LOAD");
    assertThat(movements.findByBatchId(batchIds[1]).kind()).isEqualTo("UNLOAD");
  }

  @Test
  void respectsReservedBikesAndSpacesAndReleasesOnlyExistingReservations() {
    inventory.reservePickupAndDropoff(runId, pickupId, 8, Map.of(dropoffId, 8), SIM_AT);
    int availableBikes = initial.get(pickupId) - 8;
    int availableSpace = stations.findById(dropoffId).capacity() - initial.get(dropoffId) - 8;
    long other = initial.keySet().stream().skip(1).findFirst().orElseThrow();
    assertThat(
            inventory.applyRide(runId, "RIDE:1:1", 1, pickupId, other, availableBikes + 1, SIM_AT))
        .isEqualTo(MovementResult.INSUFFICIENT_RESOURCES);
    assertThat(
            inventory.applyRide(
                runId, "RIDE:1:2", 1, pickupId, dropoffId, availableSpace + 1, SIM_AT))
        .isEqualTo(MovementResult.INSUFFICIENT_RESOURCES);
    assertThatThrownBy(
            () -> inventory.releaseReservations(runId, pickupId, 9, Map.of(dropoffId, 8), SIM_AT))
        .isInstanceOfSatisfying(
            ApiException.class, failure -> assertThat(failure.code()).isEqualTo(2004));
    assertThat(stationInventory.findByRunIdAndStationId(runId, pickupId).reservedOut())
        .isEqualTo(8);
    assertThat(stationInventory.findByRunIdAndStationId(runId, dropoffId).reservedIn())
        .isEqualTo(8);
    assertThat(movements.findByRunId(runId)).hasSize(24);
    inventory.releaseReservations(runId, pickupId, 8, Map.of(dropoffId, 8), SIM_AT);
    assertThat(ride(3)).isEqualTo(MovementResult.APPLIED);
    assertTotals(720, 0);
  }

  @Test
  void rejectsOverbookingAndRollsBackReservationsAlreadyWrittenForEarlierStations() {
    long other = initial.keySet().stream().skip(1).findFirst().orElseThrow();
    int spaces = stations.findById(dropoffId).capacity() - initial.get(dropoffId);
    inventory.reservePickupAndDropoff(runId, pickupId, spaces, Map.of(dropoffId, spaces), SIM_AT);

    assertThatThrownBy(
            () ->
                inventory.reservePickupAndDropoff(
                    runId, pickupId, 8, Map.of(dropoffId, 4, other, 4), SIM_AT))
        .isInstanceOfSatisfying(
            ApiException.class, failure -> assertThat(failure.code()).isEqualTo(3001));

    assertThat(stationInventory.findByRunIdAndStationId(runId, pickupId).reservedOut())
        .isEqualTo(spaces);
    assertThat(stationInventory.findByRunIdAndStationId(runId, other).reservedIn()).isZero();
    assertThat(stationInventory.findByRunIdAndStationId(runId, dropoffId).reservedIn())
        .isEqualTo(spaces);
    assertTotals(720, 0);
  }

  @Test
  void serializesRideReplayEvenWhenOuterTransactionAlreadyReadAnOlderSnapshot() throws Exception {
    CountDownLatch snapshotRead = new CountDownLatch(1);
    CountDownLatch firstCommitted = new CountDownLatch(1);
    try (var executor = Executors.newSingleThreadExecutor()) {
      var second =
          executor.submit(
              () ->
                  new TransactionTemplate(transactionManager)
                      .execute(
                          status -> {
                            assertThat(movements.findByRunIdAndMovementKey(runId, "RIDE:1:1"))
                                .isNull();
                            snapshotRead.countDown();
                            try {
                              assertThat(firstCommitted.await(10, TimeUnit.SECONDS)).isTrue();
                            } catch (InterruptedException e) {
                              Thread.currentThread().interrupt();
                              throw new AssertionError(e);
                            }
                            return ride(3);
                          }));
      try {
        assertThat(snapshotRead.await(10, TimeUnit.SECONDS)).isTrue();
        assertThat(ride(3)).isEqualTo(MovementResult.APPLIED);
      } finally {
        firstCommitted.countDown();
      }
      assertThat(second.get(10, TimeUnit.SECONDS)).isEqualTo(MovementResult.ALREADY_APPLIED);
    }
    assertThat(movements.findByRunId(runId)).hasSize(25);
    assertTotals(720, 0);
  }

  @Test
  void freezesRoundAfterCallerRollsBackOnBrokenTotal() {
    jdbc.update(
        "UPDATE station_inventory SET on_hand = on_hand - 1 WHERE run_id = ? AND station_id = ?",
        runId,
        pickupId);
    assertFrozen(
        () ->
            new TransactionTemplate(transactionManager)
                .executeWithoutResult(
                    status -> {
                      jdbc.update("UPDATE simulation_run SET mode = 'MANUAL' WHERE id = ?", runId);
                      inventory.verifyConservation(runId);
                    }));
    assertThat(runs.findById(runId).mode()).isEqualTo("AUTO");
    assertFrozen(() -> ride(3));
  }

  @Test
  void freezesRoundForInvalidSpaceReservationEvenWhenPhysicalTotalIsCorrect() {
    jdbc.update(
        "UPDATE station_inventory SET reserved_in = ? WHERE run_id = ? AND station_id = ?",
        stations.findById(dropoffId).capacity(),
        runId,
        dropoffId);
    assertFrozen(() -> inventory.verifyConservation(runId));
  }

  @Test
  void rollsBackBothStationChangesAndLedgerWhenConservationFailsAfterRide() {
    int brokenPickupStock = initial.get(pickupId) - 1;
    jdbc.update(
        "UPDATE station_inventory SET on_hand = ? WHERE run_id = ? AND station_id = ?",
        brokenPickupStock,
        runId,
        pickupId);
    assertFrozen(() -> ride(3));
    assertThat(stationInventory.findByRunIdAndStationId(runId, pickupId).onHand())
        .isEqualTo(brokenPickupStock);
    assertThat(stationInventory.findByRunIdAndStationId(runId, dropoffId).onHand())
        .isEqualTo(initial.get(dropoffId));
    assertThat(movements.findByRunIdAndMovementKey(runId, "RIDE:1:1")).isNull();
  }

  private MovementResult ride(int quantity) {
    return inventory.applyRide(runId, "RIDE:1:1", 1, pickupId, dropoffId, quantity, SIM_AT);
  }

  private void assertTotals(long atStation, long inTransit) {
    var report = inventory.verifyConservation(runId);
    assertThat(report.atStation()).isEqualTo(atStation);
    assertThat(report.inTransit()).isEqualTo(inTransit);
    assertThat(report.total()).isEqualTo(720);
  }

  private void assertFrozen(Runnable operation) {
    assertThatThrownBy(operation::run)
        .isInstanceOfSatisfying(
            ApiException.class,
            failure -> {
              assertThat(failure.code()).isEqualTo(5002);
              assertThat(failure.httpStatus()).isEqualTo(503);
            });
    assertThat(runs.findById(runId).clock()).isEqualTo("FAULTED");
    assertThat(runs.findById(runId).lastCode()).isEqualTo(5002);
  }

  @Test
  void rejectsLoadAndUnloadForUnclaimedOrCancelledBatches() {
    inventory.reservePickupAndDropoff(runId, pickupId, 8, Map.of(dropoffId, 8), SIM_AT);
    long[] batches = insertExecutionBatches("PENDING");

    assertThatThrownBy(
            () ->
                inventory.commitLoad(
                    runId, batches[0], pickupId, truckId, 8, SIM_AT.plusMinutes(1)))
        .isInstanceOfSatisfying(
            ApiException.class,
            failure -> {
              assertThat(failure.code()).isEqualTo(2003);
              assertThat(failure.httpStatus()).isEqualTo(409);
            });

    jdbc.update("UPDATE execution_batch SET state = 'CANCELLED' WHERE id = ?", batches[0]);
    assertThatThrownBy(
            () ->
                inventory.commitLoad(
                    runId, batches[0], pickupId, truckId, 8, SIM_AT.plusMinutes(1)))
        .isInstanceOfSatisfying(
            ApiException.class,
            failure -> {
              assertThat(failure.code()).isEqualTo(2003);
              assertThat(failure.httpStatus()).isEqualTo(409);
            });
    assertThat(stationInventory.findByRunIdAndStationId(runId, pickupId).reservedOut())
        .isEqualTo(8);
    assertThat(trucks.findById(truckId).cargo()).isZero();

    jdbc.update("UPDATE execution_batch SET state = 'PROCESSING' WHERE id = ?", batches[0]);
    assertThat(inventory.commitLoad(runId, batches[0], pickupId, truckId, 8, SIM_AT.plusMinutes(1)))
        .isEqualTo(MovementResult.APPLIED);
    jdbc.update("UPDATE execution_batch SET state = 'SUCCESS' WHERE id = ?", batches[0]);
    assertThat(inventory.commitLoad(runId, batches[0], pickupId, truckId, 8, SIM_AT.plusMinutes(2)))
        .isEqualTo(MovementResult.ALREADY_APPLIED);

    jdbc.update("UPDATE execution_batch SET state = 'CANCELLED' WHERE id = ?", batches[1]);
    assertThatThrownBy(
            () ->
                inventory.commitUnload(
                    runId, batches[1], dropoffId, truckId, 8, SIM_AT.plusMinutes(3)))
        .isInstanceOfSatisfying(
            ApiException.class,
            failure -> {
              assertThat(failure.code()).isEqualTo(2003);
              assertThat(failure.httpStatus()).isEqualTo(409);
            });
    assertThat(trucks.findById(truckId).cargo()).isEqualTo(8);
  }

  private long[] insertExecutionBatches() {
    return insertExecutionBatches("PROCESSING");
  }

  private long[] insertExecutionBatches(String state) {
    return new TransactionTemplate(transactionManager)
        .execute(
            status -> {
              jdbc.update(
                  """
          INSERT INTO dispatch_plan (run_id, execution_key, cycle_no, mode_epoch, source, claimed,
            sim_at, snapshot) VALUES (?, 'inventory-test', 1, 0, 'PATROL', 8, ?, '{}')
          """,
                  runId,
                  SIM_AT);
              long planId = lastInsertId();
              jdbc.update(
                  """
          INSERT INTO dispatch_trip (plan_id, trip_no, truck_id, active_truck_id, pickup_id,
            state, quantity, eta, distance_m, route)
            VALUES (?, 1, ?, ?, ?, 'DEPARTED', 8, ?, 500, '{}')
          """,
                  planId,
                  truckId,
                  truckId,
                  pickupId,
                  SIM_AT);
              long tripId = lastInsertId();
              jdbc.update(
                  """
          INSERT INTO execution_batch (trip_id, stage, stop_no, station_id, quantity, due_at, state)
            VALUES (?, 'LOAD', 0, ?, 8, ?, ?)
          """,
                  tripId,
                  pickupId,
                  SIM_AT,
                  state);
              long loadId = lastInsertId();
              jdbc.update(
                  """
          INSERT INTO execution_batch (trip_id, stage, stop_no, station_id, quantity, due_at, state)
            VALUES (?, 'UNLOAD', 1, ?, 8, ?, ?)
          """,
                  tripId,
                  dropoffId,
                  SIM_AT,
                  state);
              return new long[] {loadId, lastInsertId()};
            });
  }

  private long lastInsertId() {
    return jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
  }
}
