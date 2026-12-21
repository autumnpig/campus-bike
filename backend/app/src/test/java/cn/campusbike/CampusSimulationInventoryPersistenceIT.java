package cn.campusbike;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cn.campusbike.campus.persistence.CampusEventEntity;
import cn.campusbike.campus.persistence.CampusEventMapper;
import cn.campusbike.campus.persistence.CampusEventQuery;
import cn.campusbike.campus.persistence.EventTargetEntity;
import cn.campusbike.campus.persistence.EventTargetMapper;
import cn.campusbike.campus.persistence.StationEntity;
import cn.campusbike.campus.persistence.StationMapper;
import cn.campusbike.campus.persistence.StationPolicyEntity;
import cn.campusbike.campus.persistence.StationPolicyMapper;
import cn.campusbike.campus.persistence.StationQuery;
import cn.campusbike.campus.persistence.StationSortColumn;
import cn.campusbike.inventory.persistence.DispatchTruckEntity;
import cn.campusbike.inventory.persistence.DispatchTruckMapper;
import cn.campusbike.inventory.persistence.DispatchTruckQuery;
import cn.campusbike.inventory.persistence.InventoryMovementEntity;
import cn.campusbike.inventory.persistence.InventoryMovementMapper;
import cn.campusbike.inventory.persistence.StationInventoryEntity;
import cn.campusbike.inventory.persistence.StationInventoryMapper;
import cn.campusbike.simulation.persistence.SimulationRunEntity;
import cn.campusbike.simulation.persistence.SimulationRunMapper;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

@SpringBootTest
@ActiveProfiles("integration")
class CampusSimulationInventoryPersistenceIT {

  private static final LocalDateTime SIM_AT = LocalDateTime.of(2026, 12, 19, 8, 0);
  private static final String TAG = Long.toString(System.nanoTime(), 36);

  @Autowired private StationMapper stationMapper;
  @Autowired private StationPolicyMapper stationPolicyMapper;
  @Autowired private CampusEventMapper campusEventMapper;
  @Autowired private EventTargetMapper eventTargetMapper;
  @Autowired private SimulationRunMapper simulationRunMapper;
  @Autowired private StationInventoryMapper stationInventoryMapper;
  @Autowired private DispatchTruckMapper dispatchTruckMapper;
  @Autowired private InventoryMovementMapper inventoryMovementMapper;
  @Autowired private JdbcTemplate jdbc;
  @Autowired private DataSource dataSource;
  @Autowired private PlatformTransactionManager transactionManager;

  @Test
  @Transactional
  void stationsSupportCrudPaginationAndOptimisticLock() {
    String area = "AR" + TAG;
    String keyword = "K" + TAG;
    long firstId = createStation("SA" + TAG, "站点" + keyword + "A", area, "NA" + TAG, 40);
    long secondId = createStation("SB" + TAG, "站点" + keyword + "B", area, "NB" + TAG, 80);
    long thirdId = createStation("SC" + TAG, "站点" + keyword + "C", area, "NC" + TAG, 20);

    StationEntity byCode = stationMapper.findByCode("SB" + TAG);
    assertThat(byCode.id()).isEqualTo(secondId);
    assertThat(byCode.name()).contains(keyword);
    assertThat(byCode.capacity()).isEqualTo(80);
    assertThat(byCode.version()).isZero();
    assertThat(stationMapper.findById(firstId).code()).isEqualTo("SA" + TAG);

    StationQuery keywordQuery =
        new StationQuery(keyword, null, StationSortColumn.CODE, true, 0, 20);
    assertThat(stationMapper.count(keywordQuery)).isEqualTo(3);
    assertThat(stationMapper.findPage(keywordQuery))
        .extracting(StationEntity::id)
        .containsExactly(firstId, secondId, thirdId);

    StationQuery capacityQuery =
        new StationQuery(null, area, StationSortColumn.CAPACITY, false, 0, 2);
    assertThat(stationMapper.count(capacityQuery)).isEqualTo(3);
    assertThat(stationMapper.findPage(capacityQuery))
        .extracting(StationEntity::capacity)
        .containsExactly(80, 40);

    long fourthId = createStation("SD" + TAG, "站点" + keyword + "D", "OT" + TAG, "ND" + TAG, 30);
    stationMapper.insertBatch(
        List.of(
            station("SE" + TAG, "批量甲" + keyword, "BX" + TAG, "NE" + TAG, 30),
            station("SF" + TAG, "批量乙" + keyword, "BX" + TAG, "NF" + TAG, 30)));
    assertThat(stationMapper.count(new StationQuery(keyword, null, null, true, 0, 20)))
        .isEqualTo(6);
    assertThat(stationMapper.findById(fourthId).area()).isEqualTo("OT" + TAG);

    assertThat(stationMapper.updateDetails(firstId, "改名" + keyword, null, 0)).isEqualTo(1);
    StationEntity renamed = stationMapper.findById(firstId);
    assertThat(renamed.name()).isEqualTo("改名" + keyword);
    assertThat(renamed.capacity()).isEqualTo(40);
    assertThat(renamed.version()).isEqualTo(1);
    assertThat(stationMapper.updateDetails(firstId, null, 99, 0)).isZero();
    assertThat(stationMapper.updateDetails(firstId, null, 99, 1)).isEqualTo(1);
    StationEntity resized = stationMapper.findById(firstId);
    assertThat(resized.capacity()).isEqualTo(99);
    assertThat(resized.version()).isEqualTo(2);

    List<StationEntity> locked =
        stationMapper.findByIdsForUpdate(List.of(thirdId, firstId, secondId));
    assertThat(locked).extracting(StationEntity::id).containsExactly(firstId, secondId, thirdId);
  }

  @Test
  @Transactional
  void stationPoliciesSupportCrudAndOptimisticLock() {
    long firstStation = createStation("PA" + TAG, "策略站甲", "PR" + TAG, "NPA" + TAG, 100);
    long secondStation = createStation("PB" + TAG, "策略站乙", "PR" + TAG, "NPB" + TAG, 100);

    assertThat(stationPolicyMapper.insert(policy(firstStation, 50))).isEqualTo(1);
    StationPolicyEntity stored = stationPolicyMapper.findByStationId(firstStation);
    assertThat(stored.stationId()).isEqualTo(firstStation);
    assertThat(stored.baseTarget()).isEqualTo(50);
    assertThat(stored.urgentPct()).isEqualTo(10);
    assertThat(stored.version()).isZero();

    stationPolicyMapper.insertBatch(List.of(policy(secondStation, 60)));
    assertThat(stationPolicyMapper.findAll())
        .extracting(StationPolicyEntity::stationId)
        .contains(firstStation, secondStation);
    assertThat(stationPolicyMapper.findByStationIdForUpdate(firstStation).baseTarget())
        .isEqualTo(50);

    assertThat(stationPolicyMapper.updatePolicy(firstStation, 70, 15, 25, 45, 12, 0)).isEqualTo(1);
    StationPolicyEntity updated = stationPolicyMapper.findByStationId(firstStation);
    assertThat(updated.baseTarget()).isEqualTo(70);
    assertThat(updated.urgentPct()).isEqualTo(15);
    assertThat(updated.clearPct()).isEqualTo(45);
    assertThat(updated.cooldownMinutes()).isEqualTo(12);
    assertThat(updated.version()).isEqualTo(1);
    assertThat(stationPolicyMapper.updatePolicy(firstStation, 80, 15, 25, 45, 12, 0)).isZero();
  }

  @Test
  @Transactional
  void campusEventsAndTargetsSupportCrudFiltersAndConflicts() {
    long stationA = createStation("EA" + TAG, "事件站甲", "ER" + TAG, "NEA" + TAG, 100);
    long stationB = createStation("EB" + TAG, "事件站乙", "ER" + TAG, "NEB" + TAG, 100);

    long morningEvent =
        campusEventMapper.insert(event("早课" + TAG, "CLASS_START", "08:00", 31, true));
    long noonEvent = campusEventMapper.insert(event("午饭" + TAG, "MEAL", "09:00", 31, true));
    assertThat(morningEvent).isPositive();
    assertThat(campusEventMapper.findById(morningEvent).kind()).isEqualTo("CLASS_START");

    assertThat(eventTargetMapper.findByEventId(morningEvent)).isEmpty();
    eventTargetMapper.insertBatch(
        List.of(
            target(morningEvent, stationB, "DELTA", -20, "SUPPLY", "上课调出"),
            target(morningEvent, stationA, "ABSOLUTE", 60, "DEMAND", "上课保有")));
    eventTargetMapper.insert(target(noonEvent, stationA, "DELTA", 10, "SUPPLY", "饭点调入"));
    assertThat(eventTargetMapper.findByEventId(morningEvent))
        .extracting(EventTargetEntity::stationId)
        .containsExactly(stationA, stationB);
    assertThat(eventTargetMapper.findByEventIds(List.of(morningEvent, noonEvent))).hasSize(3);

    CampusEventQuery stationQuery = new CampusEventQuery(null, null, stationA, 0, 20);
    assertThat(campusEventMapper.count(stationQuery)).isEqualTo(2);
    assertThat(campusEventMapper.findPage(stationQuery))
        .extracting(CampusEventEntity::id)
        .containsExactly(morningEvent, noonEvent);
    assertThat(campusEventMapper.count(new CampusEventQuery("MEAL", null, stationA, 0, 20)))
        .isEqualTo(1);
    assertThat(campusEventMapper.findPage(new CampusEventQuery(null, false, null, 0, 20)))
        .isEmpty();

    assertThat(campusEventMapper.findAllEnabled())
        .extracting(CampusEventEntity::id)
        .contains(morningEvent, noonEvent);

    LocalTime eight = LocalTime.of(8, 0);
    assertThat(campusEventMapper.countConflicts(stationA, eight, 31, null)).isEqualTo(1);
    assertThat(campusEventMapper.countConflicts(stationA, eight, 31, morningEvent)).isZero();
    assertThat(campusEventMapper.countConflicts(stationA, eight, 32, null)).isZero();
    assertThat(campusEventMapper.countConflicts(stationA, LocalTime.of(9, 0), 31, null))
        .isEqualTo(1);

    assertThat(campusEventMapper.updateEvent(morningEvent, "早课改名" + TAG, null, null, null, null, 0))
        .isEqualTo(1);
    CampusEventEntity renamed = campusEventMapper.findById(morningEvent);
    assertThat(renamed.name()).isEqualTo("早课改名" + TAG);
    assertThat(renamed.version()).isEqualTo(1);
    assertThat(campusEventMapper.updateEvent(morningEvent, "过期版本" + TAG, null, null, null, null, 0))
        .isZero();
    assertThat(campusEventMapper.updateEvent(morningEvent, null, null, null, null, false, 1))
        .isEqualTo(1);
    assertThat(campusEventMapper.findAllEnabled())
        .extracting(CampusEventEntity::id)
        .doesNotContain(morningEvent);

    assertThat(eventTargetMapper.deleteByEventId(noonEvent)).isEqualTo(1);
    assertThat(eventTargetMapper.findByEventId(noonEvent)).isEmpty();
    eventTargetMapper.insertBatch(
        List.of(target(noonEvent, stationB, "DELTA", 5, "DEMAND", "饭点保有")));
    assertThat(eventTargetMapper.findByEventId(noonEvent))
        .extracting(EventTargetEntity::stationId)
        .containsExactly(stationB);
  }

  @Test
  @Transactional
  void simulationRunControlsProgressAndEnforcesActiveSlotUnique() {
    jdbc.update("UPDATE simulation_run SET active_slot = NULL");

    long runId = createRun(null);
    SimulationRunEntity created = simulationRunMapper.findById(runId);
    assertThat(created.activeSlot()).isNull();
    assertThat(created.clock()).isEqualTo("PAUSED");
    assertThat(created.configVersion()).isZero();
    assertThat(created.stepTargetSimAt()).isNull();
    assertThat(created.stepRequestId()).isNull();
    assertThat(simulationRunMapper.listRounds(0, 100))
        .extracting(SimulationRunEntity::id)
        .contains(runId);
    assertThat(simulationRunMapper.countRounds()).isPositive();

    jdbc.update("UPDATE simulation_run SET active_slot = 1 WHERE id = ?", runId);
    assertThat(simulationRunMapper.findActive().id()).isEqualTo(runId);
    assertThat(simulationRunMapper.findActiveForUpdate().id()).isEqualTo(runId);

    assertThat(
            simulationRunMapper.updateControl(
                runId,
                "RUNNING",
                "MANUAL",
                3,
                new BigDecimal("2.00"),
                SIM_AT.plusMinutes(1),
                "req-" + TAG,
                0))
        .isEqualTo(1);
    SimulationRunEntity controlled = simulationRunMapper.findById(runId);
    assertThat(controlled.clock()).isEqualTo("RUNNING");
    assertThat(controlled.mode()).isEqualTo("MANUAL");
    assertThat(controlled.modeEpoch()).isEqualTo(3);
    assertThat(controlled.speed()).isEqualByComparingTo("2.00");
    assertThat(controlled.stepTargetSimAt()).isEqualTo(SIM_AT.plusMinutes(1));
    assertThat(controlled.stepRequestId()).isEqualTo("req-" + TAG);
    assertThat(controlled.configVersion()).isEqualTo(1);
    assertThat(controlled.version()).isEqualTo(1);
    assertThat(
            simulationRunMapper.updateControl(
                runId, "PAUSED", "AUTO", 4, BigDecimal.ONE, null, null, 0))
        .isZero();

    assertThat(
            simulationRunMapper.updateProgress(
                runId, SIM_AT.plusMinutes(2), 7, "RIDE", null, null, 3005, 1))
        .isEqualTo(1);
    SimulationRunEntity progressed = simulationRunMapper.findById(runId);
    assertThat(progressed.simAt()).isEqualTo(SIM_AT.plusMinutes(2));
    assertThat(progressed.cursorNo()).isEqualTo(7);
    assertThat(progressed.phase()).isEqualTo("RIDE");
    assertThat(progressed.stepTargetSimAt()).isNull();
    assertThat(progressed.stepRequestId()).isNull();
    assertThat(progressed.lastCode()).isEqualTo(3005);
    assertThat(progressed.version()).isEqualTo(2);
    assertThat(simulationRunMapper.updateProgress(runId, SIM_AT, 8, "READY", null, null, 0, 1))
        .isZero();

    assertThat(simulationRunMapper.archiveActive(runId, "{\"archived\":true}", 1)).isZero();
    assertThat(simulationRunMapper.archiveActive(runId, "{\"archived\":true}", 2)).isEqualTo(1);
    assertThat(simulationRunMapper.findActive()).isNull();
    SimulationRunEntity archived = simulationRunMapper.findById(runId);
    assertThat(archived.activeSlot()).isNull();
    assertThat(archived.version()).isEqualTo(3);
    assertThat(archived.sceneSnapshot()).isEqualTo("{\"archived\": true}");
    assertThat(simulationRunMapper.archiveActive(runId, "{}", 3)).isZero();

    createRun(1);
    assertThatThrownBy(() -> createRun(1)).isInstanceOf(DataAccessException.class);
  }

  @Test
  @Transactional
  void stationInventoriesSupportCrudAggregatesAndOptimisticLock() {
    long runId = createRun(null);
    long stationA = createStation("IA" + TAG, "库存站甲", "IR" + TAG, "NIA" + TAG, 100);
    long stationB = createStation("IB" + TAG, "库存站乙", "IR" + TAG, "NIB" + TAG, 100);
    long stationC = createStation("IC" + TAG, "库存站丙", "IR" + TAG, "NIC" + TAG, 100);

    stationInventoryMapper.insertBatch(
        List.of(
            inventory(runId, stationC, 5),
            inventory(runId, stationA, 10),
            inventory(runId, stationB, 20)));

    assertThat(stationInventoryMapper.findByRunId(runId))
        .extracting(StationInventoryEntity::stationId)
        .containsExactly(stationA, stationB, stationC);
    StationInventoryEntity single = stationInventoryMapper.findByRunIdAndStationId(runId, stationB);
    assertThat(single.onHand()).isEqualTo(20);
    assertThat(single.reservedOut()).isZero();
    assertThat(single.alertOpen()).isFalse();
    assertThat(stationInventoryMapper.sumOnHandByRunId(runId)).isEqualTo(35);

    assertThat(
            stationInventoryMapper.findByRunIdAndStationIdsForUpdate(
                runId, List.of(stationC, stationB, stationA)))
        .extracting(StationInventoryEntity::stationId)
        .containsExactly(stationA, stationB, stationC);
    assertThat(stationInventoryMapper.findByRunIdAndStationIdsForUpdate(runId, List.of()))
        .isEmpty();

    assertThat(
            stationInventoryMapper.updateState(
                runId,
                stationA,
                8,
                2,
                1,
                true,
                4,
                SIM_AT.plusMinutes(10),
                SIM_AT.plusMinutes(1),
                0))
        .isEqualTo(1);
    StationInventoryEntity updated =
        stationInventoryMapper.findByRunIdAndStationId(runId, stationA);
    assertThat(updated.onHand()).isEqualTo(8);
    assertThat(updated.reservedOut()).isEqualTo(2);
    assertThat(updated.reservedIn()).isEqualTo(1);
    assertThat(updated.alertOpen()).isTrue();
    assertThat(updated.alertCycle()).isEqualTo(4);
    assertThat(updated.cooldownUntil()).isEqualTo(SIM_AT.plusMinutes(10));
    assertThat(updated.version()).isEqualTo(1);
    assertThat(
            stationInventoryMapper.updateState(runId, stationA, 6, 0, 0, false, 0, null, SIM_AT, 0))
        .isZero();
  }

  @Test
  @Transactional
  void dispatchTrucksSupportCrudFiltersAggregatesAndOptimisticLock() {
    long runId = createRun(null);
    String area = "TR" + TAG;

    long truckId = dispatchTruckMapper.insert(truck(runId, "TA" + TAG, area, true, "IDLE", 0));
    DispatchTruckEntity truck = dispatchTruckMapper.findById(truckId);
    assertThat(truck.code()).isEqualTo("TA" + TAG);
    assertThat(truck.area()).isEqualTo(area);
    assertThat(truck.capacity()).isEqualTo(20);
    assertThat(truck.state()).isEqualTo("IDLE");
    assertThat(truck.version()).isZero();
    assertThat(dispatchTruckMapper.findByIdForUpdate(truckId).id()).isEqualTo(truckId);

    long disabledId =
        dispatchTruckMapper.insert(truck(runId, "TB" + TAG, area, false, "IN_TRANSIT", 5));
    long universalId = dispatchTruckMapper.insert(truck(runId, "TC" + TAG, null, true, "IDLE", 0));
    dispatchTruckMapper.insertBatch(List.of(truck(runId, "TD" + TAG, area, true, "UNLOADING", 2)));

    assertThat(dispatchTruckMapper.count(new DispatchTruckQuery(runId, area, null, null, 0, 20)))
        .isEqualTo(3);
    assertThat(dispatchTruckMapper.findById(disabledId).enabled()).isFalse();
    assertThat(dispatchTruckMapper.findPage(new DispatchTruckQuery(runId, area, true, null, 0, 20)))
        .extracting(DispatchTruckEntity::code)
        .containsExactly("TA" + TAG, "TD" + TAG);
    assertThat(dispatchTruckMapper.count(new DispatchTruckQuery(runId, area, false, null, 0, 20)))
        .isEqualTo(1);
    assertThat(
            dispatchTruckMapper.count(
                new DispatchTruckQuery(runId, null, null, "IN_TRANSIT", 0, 20)))
        .isEqualTo(1);
    assertThat(dispatchTruckMapper.findIdleAvailable(runId))
        .extracting(DispatchTruckEntity::id)
        .containsExactly(truckId, universalId);
    assertThat(dispatchTruckMapper.sumCargoByRunId(runId)).isEqualTo(7);
    assertThat(dispatchTruckMapper.countEnabledByRunId(runId)).isEqualTo(3);

    assertThat(dispatchTruckMapper.updateConfig(truckId, null, 25, false, 0)).isEqualTo(1);
    DispatchTruckEntity configured = dispatchTruckMapper.findById(truckId);
    assertThat(configured.area()).isNull();
    assertThat(configured.capacity()).isEqualTo(25);
    assertThat(configured.enabled()).isFalse();
    assertThat(configured.version()).isEqualTo(1);
    assertThat(dispatchTruckMapper.updateConfig(truckId, area, 20, true, 0)).isZero();

    assertThat(
            dispatchTruckMapper.updateRuntime(
                truckId, "IN_TRANSIT", "ND" + TAG, 6, SIM_AT.plusMinutes(20), 1))
        .isEqualTo(1);
    DispatchTruckEntity running = dispatchTruckMapper.findById(truckId);
    assertThat(running.state()).isEqualTo("IN_TRANSIT");
    assertThat(running.nodeCode()).isEqualTo("ND" + TAG);
    assertThat(running.cargo()).isEqualTo(6);
    assertThat(running.availableAt()).isEqualTo(SIM_AT.plusMinutes(20));
    assertThat(running.version()).isEqualTo(2);
    assertThat(dispatchTruckMapper.updateRuntime(truckId, "IDLE", "ND" + TAG, 0, SIM_AT, 1))
        .isZero();
  }

  @Test
  @Transactional
  void inventoryMovementsSupportAppendLookupsAndDedup() {
    long runId = createRun(null);
    long stationA = createStation("MA" + TAG, "流水站甲", "MR" + TAG, "NMA" + TAG, 100);
    long stationB = createStation("MB" + TAG, "流水站乙", "MR" + TAG, "NMB" + TAG, 100);
    long truckId =
        dispatchTruckMapper.insert(truck(runId, "MT" + TAG, "MR" + TAG, true, "IDLE", 0));

    long initId =
        inventoryMovementMapper.insert(
            movement(runId, "INIT:" + TAG, "INIT", null, null, null, stationA, null, 10, "{}"));
    assertThat(initId).isPositive();
    InventoryMovementEntity init =
        inventoryMovementMapper.findByRunIdAndMovementKey(runId, "INIT:" + TAG);
    assertThat(init.toStationId()).isEqualTo(stationA);
    assertThat(init.fromStationId()).isNull();
    assertThat(init.cursorNo()).isNull();
    assertThat(init.batchId()).isNull();

    inventoryMovementMapper.insert(
        movement(runId, "RIDE:" + TAG, "RIDE", 3L, null, stationA, stationB, null, 4, "{}"));
    jdbc.update(
        "INSERT INTO dispatch_plan (run_id, execution_key, cycle_no, mode_epoch, source, claimed,"
            + " sim_at, snapshot) VALUES (?, ?, 1, 0, 'PATROL', 2, ?, '{}')",
        runId,
        "exec-" + TAG,
        SIM_AT);
    long planId = jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
    jdbc.update(
        "INSERT INTO dispatch_trip (plan_id, trip_no, truck_id, active_truck_id, pickup_id,"
            + " state, quantity, eta, distance_m, route) VALUES (?, 1, ?, ?, ?, 'DEPARTED', 2, ?,"
            + " 500, '{}')",
        planId,
        truckId,
        truckId,
        stationA,
        SIM_AT.plusMinutes(5));
    long tripId = jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
    jdbc.update(
        "INSERT INTO execution_batch (trip_id, stage, stop_no, station_id, quantity, due_at)"
            + " VALUES (?, 'LOAD', 0, ?, 2, ?)",
        tripId,
        stationA,
        SIM_AT);
    long batchId = jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
    inventoryMovementMapper.insert(
        movement(runId, "LOAD:" + TAG, "LOAD", null, batchId, stationA, null, truckId, 2, "{}"));

    assertThat(inventoryMovementMapper.findByRunId(runId))
        .extracting(InventoryMovementEntity::kind)
        .containsExactly("INIT", "RIDE", "LOAD");
    InventoryMovementEntity ride =
        inventoryMovementMapper.findByRunIdAndMovementKey(runId, "RIDE:" + TAG);
    assertThat(ride.fromStationId()).isEqualTo(stationA);
    assertThat(ride.toStationId()).isEqualTo(stationB);
    assertThat(ride.cursorNo()).isEqualTo(3);
    assertThat(inventoryMovementMapper.findByBatchId(batchId).truckId()).isEqualTo(truckId);

    assertThatThrownBy(
            () ->
                inventoryMovementMapper.insert(
                    movement(
                        runId, "INIT:" + TAG, "INIT", null, null, null, stationB, null, 1, "{}")))
        .isInstanceOf(DataAccessException.class);
  }

  @Test
  void locksInventoryRowsInStationIdOrder() throws Exception {
    long createdRunId = createRun(null);
    List<Long> createdStations = new ArrayList<>();
    ExecutorService pool = Executors.newCachedThreadPool();
    CountDownLatch release = new CountDownLatch(1);
    try {
      long first = createStation("LA" + TAG, "锁站甲", "LR" + TAG, "NLA" + TAG, 100);
      long second = createStation("LB" + TAG, "锁站乙", "LR" + TAG, "NLB" + TAG, 100);
      long third = createStation("LC" + TAG, "锁站丙", "LR" + TAG, "NLC" + TAG, 100);
      createdStations.addAll(List.of(first, second, third));
      stationInventoryMapper.insertBatch(
          List.of(
              inventory(createdRunId, third, 3),
              inventory(createdRunId, first, 1),
              inventory(createdRunId, second, 2)));

      final long runId = createdRunId;
      final List<Long> shuffled = List.of(third, first, second);
      CountDownLatch locked = new CountDownLatch(1);
      Future<List<StationInventoryEntity>> holder =
          pool.submit(
              () -> {
                TransactionTemplate transaction = new TransactionTemplate(transactionManager);
                return transaction.execute(
                    status -> {
                      List<StationInventoryEntity> rows =
                          stationInventoryMapper.findByRunIdAndStationIdsForUpdate(runId, shuffled);
                      locked.countDown();
                      try {
                        release.await(10, TimeUnit.SECONDS);
                      } catch (InterruptedException exception) {
                        Thread.currentThread().interrupt();
                      }
                      return rows;
                    });
              });

      assertThat(locked.await(10, TimeUnit.SECONDS)).isTrue();
      Future<SQLException> contender = pool.submit(() -> tryLock(runId, first));
      SQLException lockFailure = contender.get(10, TimeUnit.SECONDS);
      assertThat((Object) lockFailure).isNotNull();
      assertThat(lockFailure.getErrorCode()).isEqualTo(3572);

      release.countDown();
      List<StationInventoryEntity> rows = holder.get(10, TimeUnit.SECONDS);
      assertThat(rows)
          .extracting(StationInventoryEntity::stationId)
          .containsExactly(first, second, third);
      assertThat((Object) tryLock(runId, first)).isNull();
    } finally {
      release.countDown();
      pool.shutdownNow();
      cleanupRun(createdRunId, createdStations);
    }
  }

  private long createStation(String code, String name, String area, String nodeCode, int capacity) {
    return stationMapper.insert(
        new StationEntity(0, code, name, area, nodeCode, capacity, null, null, 0));
  }

  private StationEntity station(
      String code, String name, String area, String nodeCode, int capacity) {
    return new StationEntity(0, code, name, area, nodeCode, capacity, null, null, 0);
  }

  private StationPolicyEntity policy(long stationId, int baseTarget) {
    return new StationPolicyEntity(0, stationId, baseTarget, 10, 20, 40, 10, null, null, 0);
  }

  private CampusEventEntity event(
      String name, String kind, String time, int weekdays, boolean enabled) {
    return new CampusEventEntity(
        0, name, kind, LocalTime.parse(time), weekdays, enabled, null, null, 0);
  }

  private EventTargetEntity target(
      long eventId,
      long stationId,
      String targetMode,
      int targetValue,
      String direction,
      String rationale) {
    return new EventTargetEntity(
        0, eventId, stationId, targetMode, targetValue, direction, rationale, null);
  }

  private long createRun(Integer activeSlot) {
    return simulationRunMapper.insert(
        new SimulationRunEntity(
            0,
            activeSlot,
            "PAUSED",
            "AUTO",
            0,
            SIM_AT,
            new BigDecimal("1.00"),
            60,
            20261219L,
            "nuist-pukou-v1",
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
  }

  private StationInventoryEntity inventory(long runId, long stationId, int onHand) {
    return new StationInventoryEntity(
        0, runId, stationId, onHand, 0, 0, false, 0, null, SIM_AT, null, null, 0);
  }

  private DispatchTruckEntity truck(
      long runId, String code, String area, boolean enabled, String state, int cargo) {
    return new DispatchTruckEntity(
        0, runId, code, area, 20, enabled, state, "NODE" + TAG, cargo, SIM_AT, null, null, 0);
  }

  private InventoryMovementEntity movement(
      long runId,
      String movementKey,
      String kind,
      Long cursorNo,
      Long batchId,
      Long fromStationId,
      Long toStationId,
      Long truckId,
      int quantity,
      String balances) {
    return new InventoryMovementEntity(
        0,
        runId,
        movementKey,
        kind,
        cursorNo,
        batchId,
        fromStationId,
        toStationId,
        truckId,
        quantity,
        SIM_AT,
        balances,
        null);
  }

  private SQLException tryLock(long runId, long stationId) throws SQLException {
    try (Connection connection = dataSource.getConnection()) {
      connection.setAutoCommit(false);
      try {
        try (PreparedStatement statement =
            connection.prepareStatement(
                "SELECT id FROM station_inventory"
                    + " WHERE run_id = ? AND station_id = ? FOR UPDATE NOWAIT")) {
          statement.setLong(1, runId);
          statement.setLong(2, stationId);
          statement.executeQuery();
        }
        connection.commit();
        return null;
      } catch (SQLException exception) {
        connection.rollback();
        return exception;
      }
    }
  }

  private void cleanupRun(long runId, List<Long> stationIds) {
    jdbc.update("DELETE FROM station_inventory WHERE run_id = ?", runId);
    jdbc.update("DELETE FROM simulation_run WHERE id = ?", runId);
    for (Long stationId : stationIds) {
      jdbc.update("DELETE FROM station WHERE id = ?", stationId);
    }
  }
}
