package cn.campusbike.inventory.application;

import static cn.campusbike.inventory.domain.InventoryInvariantValidator.STANDARD_TOTAL_CAPACITY;
import static cn.campusbike.inventory.domain.InventoryInvariantValidator.TOTAL_SCHOOL_BIKES;
import static cn.campusbike.inventory.domain.InventoryInvariantValidator.validStation;

import cn.campusbike.campus.domain.ScenarioCatalog;
import cn.campusbike.campus.persistence.StationEntity;
import cn.campusbike.campus.persistence.StationMapper;
import cn.campusbike.http.ApiException;
import cn.campusbike.http.ErrorCode;
import cn.campusbike.inventory.domain.ConservationReport;
import cn.campusbike.inventory.domain.InventoryInvariantValidator;
import cn.campusbike.inventory.domain.LoadTransfer;
import cn.campusbike.inventory.domain.MovementResult;
import cn.campusbike.inventory.domain.ReservationChange;
import cn.campusbike.inventory.domain.RideTransfer;
import cn.campusbike.inventory.domain.StationStock;
import cn.campusbike.inventory.domain.UnloadTransfer;
import cn.campusbike.inventory.persistence.DispatchTruckEntity;
import cn.campusbike.inventory.persistence.DispatchTruckMapper;
import cn.campusbike.inventory.persistence.InventoryMovementEntity;
import cn.campusbike.inventory.persistence.InventoryMovementMapper;
import cn.campusbike.inventory.persistence.StationInventoryEntity;
import cn.campusbike.inventory.persistence.StationInventoryMapper;
import cn.campusbike.simulation.persistence.SimulationRunEntity;
import cn.campusbike.simulation.persistence.SimulationRunMapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeSet;
import org.springframework.jdbc.core.DataClassRowMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class InventoryService {
  private static final String FAULTED = "FAULTED";
  private static final String INIT_PREFIX = "INIT:";
  private static final String BATCH_PREFIX = "BATCH:";
  private static final int MAX_MOVEMENT_KEY_LENGTH = 160;
  private static final String MOVEMENT_SELECT =
      "SELECT " + InventoryMovementMapper.COLUMNS + " FROM inventory_movement ";
  private static final DataClassRowMapper<InventoryMovementEntity> MOVEMENT_ROW =
      new DataClassRowMapper<>(InventoryMovementEntity.class);

  private final SimulationRunMapper runs;
  private final StationMapper stations;
  private final StationInventoryMapper inventories;
  private final DispatchTruckMapper trucks;
  private final InventoryMovementMapper movements;
  private final JdbcTemplate jdbc;
  private final ObjectMapper json;
  private final TransactionTemplate faultTransaction;

  public InventoryService(
      SimulationRunMapper runs,
      StationMapper stations,
      StationInventoryMapper inventories,
      DispatchTruckMapper trucks,
      InventoryMovementMapper movements,
      JdbcTemplate jdbc,
      ObjectMapper json,
      PlatformTransactionManager transactionManager) {
    this.runs = runs;
    this.stations = stations;
    this.inventories = inventories;
    this.trucks = trucks;
    this.movements = movements;
    this.jdbc = jdbc;
    this.json = json;
    faultTransaction = new TransactionTemplate(transactionManager);
    faultTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
  }

  @Transactional
  public void initializeRoundInventory(
      long runId, Map<Long, Integer> initialByStationId, LocalDateTime simAt) {
    var initial = Map.copyOf(initialByStationId);
    var movementAt = ledgerTime(simAt);
    require(
        initial.size() == ScenarioCatalog.STANDARD_STATION_COUNT
            && initial.values().stream().allMatch(quantity -> quantity >= 0)
            && initial.values().stream().mapToLong(Integer::longValue).sum() == TOTAL_SCHOOL_BIKES,
        ErrorCode.INVALID_ARGUMENT,
        "初始库存必须覆盖标准场景站点，每站非负且合计为 720 辆");
    var run = lockActiveRun(runId);
    // 加锁读取可见调用方建立一致快照之后提交的流水。
    var previous =
        jdbc.query(
            MOVEMENT_SELECT + "WHERE run_id = ? AND kind = 'INIT' FOR SHARE", MOVEMENT_ROW, runId);
    long positiveStations = initial.values().stream().filter(quantity -> quantity > 0).count();
    if (!previous.isEmpty()) {
      require(
          previous.size() == positiveStations
              && previous.stream()
                  .allMatch(
                      movement ->
                          Objects.equals(initial.get(movement.toStationId()), movement.quantity())
                              && movementAt.equals(movement.simAt())),
          ErrorCode.IDEMPOTENCY_CONFLICT,
          "轮次已使用不同的初始库存或仿真时间");
      return;
    }
    requireWritable(run);
    var stationIds = initial.keySet().stream().sorted().toList();
    var definitions = stations.findByIdsForUpdate(stationIds);
    require(definitions.size() == initial.size(), ErrorCode.NOT_FOUND, "初始库存包含不存在的站点");
    require(
        definitions.stream().mapToLong(StationEntity::capacity).sum() == STANDARD_TOTAL_CAPACITY,
        ErrorCode.INVALID_ARGUMENT,
        "标准场景初始车位合计必须为 1440");
    var rows = new ArrayList<StationInventoryEntity>();
    for (var station : definitions) {
      int quantity = initial.get(station.id());
      require(
          validStation(new StationStock(station.capacity(), quantity, 0, 0)),
          ErrorCode.INVALID_ARGUMENT,
          "站点初始库存超过容量");
      rows.add(
          new StationInventoryEntity(
              0, runId, station.id(), quantity, 0, 0, false, 0, null, movementAt, null, null, 0));
    }
    inventories.insertBatch(rows);
    for (var station : definitions) {
      int quantity = initial.get(station.id());
      if (quantity <= 0) {
        continue;
      }
      var before = new StationStock(station.capacity(), 0, 0, 0);
      var balance = new StationBalance(station, before, before.change(quantity, 0, 0));
      append(
          movement(
              runId,
              INIT_PREFIX + station.code(),
              "INIT",
              null,
              null,
              null,
              station.id(),
              null,
              quantity,
              movementAt),
          List.of(balance),
          null);
    }
    requireConservation(runId);
  }

  @Transactional
  public MovementResult applyRide(
      long runId,
      String movementKey,
      long cursorNo,
      long fromStationId,
      long toStationId,
      int quantity,
      LocalDateTime simAt) {
    var movementAt = ledgerTime(simAt);
    require(
        movementKey != null
            && !movementKey.isBlank()
            && movementKey.length() <= MAX_MOVEMENT_KEY_LENGTH
            && movementKey.chars().allMatch(character -> character >= 33 && character <= 126)
            && !movementKey.startsWith(INIT_PREFIX)
            && !movementKey.startsWith(BATCH_PREFIX),
        ErrorCode.INVALID_ARGUMENT,
        "骑行流水键无效");
    require(
        cursorNo >= 0 && quantity > 0 && fromStationId != toStationId,
        ErrorCode.INVALID_ARGUMENT,
        "骑行游标、数量或起终站无效");
    var run = lockActiveRun(runId);
    var expected =
        movement(
            runId,
            movementKey,
            "RIDE",
            cursorNo,
            null,
            fromStationId,
            toStationId,
            null,
            quantity,
            movementAt);
    var previous =
        jdbc.query(
            MOVEMENT_SELECT + "WHERE run_id = ? AND movement_key = ? FOR SHARE",
            MOVEMENT_ROW,
            runId,
            movementKey);
    if (isReplay(previous, expected)) {
      return MovementResult.ALREADY_APPLIED;
    }
    requireWritable(run);
    var locked = lockStations(runId, List.of(fromStationId, toStationId));
    var from = locked.get(fromStationId);
    var to = locked.get(toStationId);
    var transfer = new RideTransfer(from.stock(), to.stock(), quantity);
    if (!transfer.feasible()) {
      return MovementResult.INSUFFICIENT_RESOURCES;
    }
    writeStock(from, transfer.fromAfter(), movementAt);
    writeStock(to, transfer.toAfter(), movementAt);
    append(
        expected,
        List.of(from.balance(transfer.fromAfter()), to.balance(transfer.toAfter())),
        null);
    requireConservation(runId);
    return MovementResult.APPLIED;
  }

  @Transactional
  public void reservePickupAndDropoff(
      long runId,
      long pickupStationId,
      int pickupQty,
      Map<Long, Integer> dropoffsByStationId,
      LocalDateTime simAt) {
    var dropoffs = Map.copyOf(dropoffsByStationId);
    require(
        pickupQty > 0
            && dropoffs.values().stream().mapToLong(Integer::longValue).sum() == pickupQty,
        ErrorCode.INVALID_ARGUMENT,
        "取车预留与送车预留的合计数量必须相同且为正");
    updateReservations(runId, pickupStationId, pickupQty, dropoffs, ledgerTime(simAt), true);
  }

  @Transactional
  public void releaseReservations(
      long runId,
      long pickupStationId,
      int pickupQty,
      Map<Long, Integer> dropoffsByStationId,
      LocalDateTime simAt) {
    updateReservations(
        runId,
        pickupStationId,
        pickupQty,
        Map.copyOf(dropoffsByStationId),
        ledgerTime(simAt),
        false);
  }

  @Transactional
  public MovementResult commitLoad(
      long runId,
      long batchId,
      long pickupStationId,
      long truckId,
      int quantity,
      LocalDateTime simAt) {
    return commitBatch(runId, batchId, pickupStationId, truckId, quantity, ledgerTime(simAt), true);
  }

  @Transactional
  public MovementResult commitUnload(
      long runId,
      long batchId,
      long dropoffStationId,
      long truckId,
      int quantity,
      LocalDateTime simAt) {
    return commitBatch(
        runId, batchId, dropoffStationId, truckId, quantity, ledgerTime(simAt), false);
  }

  @Transactional
  public ConservationReport verifyConservation(long runId) {
    lockActiveRun(runId);
    return requireConservation(runId);
  }

  private void updateReservations(
      long runId,
      long pickupStationId,
      int pickupQty,
      Map<Long, Integer> dropoffs,
      LocalDateTime simAt,
      boolean reserve) {
    require(
        pickupQty >= 0 && dropoffs.values().stream().allMatch(quantity -> quantity > 0),
        ErrorCode.INVALID_ARGUMENT,
        "预留变更数量无效");
    requireWritable(lockActiveRun(runId));
    var stationIds = new TreeSet<>(dropoffs.keySet());
    if (pickupQty > 0) {
      stationIds.add(pickupStationId);
    }
    var locked = lockStations(runId, List.copyOf(stationIds));
    for (long stationId : stationIds) {
      var row = locked.get(stationId);
      var stock = row.stock();
      var change =
          new ReservationChange(
              stationId == pickupStationId ? pickupQty : 0, dropoffs.getOrDefault(stationId, 0));
      if (reserve) {
        require(change.canReserve(stock), ErrorCode.INSUFFICIENT_CAPACITY, "站点可取车辆或空位不足");
        writeStock(row, change.reserve(stock), simAt);
      } else {
        require(change.canRelease(stock), ErrorCode.RESOURCE_CONFLICT, "释放数量超过站点已有预留");
        writeStock(row, change.release(stock), simAt);
      }
    }
  }

  private MovementResult commitBatch(
      long runId,
      long batchId,
      long stationId,
      long truckId,
      int quantity,
      LocalDateTime simAt,
      boolean loading) {
    require(batchId > 0 && quantity > 0, ErrorCode.INVALID_ARGUMENT, "装卸批次编号或数量无效");
    var run = lockActiveRun(runId);
    String kind = loading ? "LOAD" : "UNLOAD";
    var expected =
        movement(
            runId,
            BATCH_PREFIX + batchId,
            kind,
            null,
            batchId,
            loading ? stationId : null,
            loading ? null : stationId,
            truckId,
            quantity,
            simAt);
    var previous =
        jdbc.query(MOVEMENT_SELECT + "WHERE batch_id = ? FOR SHARE", MOVEMENT_ROW, batchId);
    if (isReplay(previous, expected)) {
      return MovementResult.ALREADY_APPLIED;
    }
    requireWritable(run);
    var truck = trucks.findByIdForUpdate(truckId);
    require(truck != null && truck.runId() == runId, ErrorCode.NOT_FOUND, "当前轮次中不存在该调度车");
    requireMatchingBatch(expected, stationId);
    var station = lockStations(runId, List.of(stationId)).get(stationId);
    StationStock after;
    int cargoAfter;
    if (loading) {
      var transfer = new LoadTransfer(station.stock(), truck.cargo(), truck.capacity(), quantity);
      require(transfer.feasible(), ErrorCode.INSUFFICIENT_CAPACITY, "取车预留、站内车辆或调度车空位不足");
      after = transfer.stationAfter();
      cargoAfter = transfer.cargoAfter();
    } else {
      var transfer = new UnloadTransfer(station.stock(), truck.cargo(), quantity);
      require(transfer.feasible(), ErrorCode.INSUFFICIENT_CAPACITY, "调度车载货、送车预留或站内空位不足");
      after = transfer.stationAfter();
      cargoAfter = transfer.cargoAfter();
    }
    writeStock(station, after, simAt);
    require(
        trucks.updateRuntime(
                truckId,
                truck.state(),
                truck.nodeCode(),
                cargoAfter,
                truck.availableAt(),
                truck.version())
            == 1,
        ErrorCode.VERSION_CONFLICT,
        "调度车版本已更新");
    append(expected, List.of(station.balance(after)), new TruckBalance(truck, cargoAfter));
    requireConservation(runId);
    return MovementResult.APPLIED;
  }

  private void requireMatchingBatch(InventoryMovementEntity movement, long stationId) {
    var states =
        jdbc.queryForList(
            """
        SELECT b.state FROM execution_batch b
        JOIN dispatch_trip t ON t.id = b.trip_id
        JOIN dispatch_plan p ON p.id = t.plan_id
        WHERE b.id = ? AND p.run_id = ? AND t.truck_id = ?
          AND b.stage = ? AND b.station_id = ? AND b.quantity = ?
        FOR SHARE OF b
        """,
            String.class,
            movement.batchId(),
            movement.runId(),
            movement.truckId(),
            movement.kind(),
            stationId,
            movement.quantity());
    require(!states.isEmpty(), ErrorCode.RESOURCE_CONFLICT, "装卸参数与执行批次不一致");
    require("PROCESSING".equals(states.getFirst()), ErrorCode.STATE_CONFLICT, "仅处理中的执行批次允许写入实物流水");
  }

  private SimulationRunEntity lockActiveRun(long runId) {
    var run = runs.findActiveForUpdate();
    require(run != null && run.id() == runId, ErrorCode.STATE_CONFLICT, "库存操作只能使用当前轮次");
    return run;
  }

  private void requireWritable(SimulationRunEntity run) {
    if (FAULTED.equals(run.clock())) {
      throw new ApiException(ErrorCode.INVARIANT_VIOLATION);
    }
  }

  private Map<Long, LockedStation> lockStations(long runId, List<Long> stationIds) {
    if (stationIds.isEmpty()) {
      return Map.of();
    }
    var sortedIds = stationIds.stream().sorted().toList();
    var definitions = new HashMap<Long, StationEntity>();
    stations
        .findByIdsForUpdate(sortedIds)
        .forEach(station -> definitions.put(station.id(), station));
    var rows = inventories.findByRunIdAndStationIdsForUpdate(runId, sortedIds);
    require(rows.size() == sortedIds.size(), ErrorCode.NOT_FOUND, "当前轮次中不存在该站点库存");
    var locked = new HashMap<Long, LockedStation>();
    for (var row : rows) {
      var station = new LockedStation(definitions.get(row.stationId()), row);
      if (!validStation(station.stock())) {
        requireConservation(runId);
        throw new IllegalStateException("库存审计与已锁定的站点库存不一致");
      }
      locked.put(row.stationId(), station);
    }
    return locked;
  }

  private void writeStock(LockedStation station, StationStock after, LocalDateTime simAt) {
    if (!validStation(after)) {
      throw new IllegalStateException("库存变更超出站点数量边界");
    }
    var row = station.row();
    require(
        inventories.updateState(
                row.runId(),
                row.stationId(),
                after.onHand(),
                after.reservedOut(),
                after.reservedIn(),
                row.alertOpen(),
                row.alertCycle(),
                row.cooldownUntil(),
                simAt,
                row.version())
            == 1,
        ErrorCode.VERSION_CONFLICT,
        "站点库存版本已更新");
  }

  private ConservationReport requireConservation(long runId) {
    var rows =
        jdbc.query(
            """
        SELECT i.station_id, i.on_hand, i.reserved_out, i.reserved_in, s.capacity
        FROM station_inventory i JOIN station s ON s.id = i.station_id
        WHERE i.run_id = ? ORDER BY i.station_id FOR SHARE
        """,
            (rs, row) ->
                new StockAuditRow(
                    rs.getLong("station_id"),
                    rs.getLong("capacity"),
                    rs.getLong("on_hand"),
                    rs.getLong("reserved_out"),
                    rs.getLong("reserved_in")),
            runId);
    long cargo =
        jdbc.queryForObject(
            """
        SELECT COALESCE(SUM(cargo), 0) FROM dispatch_truck WHERE run_id = ? FOR SHARE
        """,
            Long.class,
            runId);
    long atStation = rows.stream().mapToLong(StockAuditRow::onHand).sum();
    long riding = 0;
    long total = atStation + riding + cargo;
    boolean conserved =
        InventoryInvariantValidator.conserved(
            atStation, riding, cargo, InventoryInvariantValidator.TOTAL_SCHOOL_BIKES);
    var report =
        new ConservationReport(
            rows.size(),
            rows.stream().mapToLong(StockAuditRow::capacity).sum(),
            atStation,
            riding,
            cargo,
            total,
            InventoryInvariantValidator.TOTAL_SCHOOL_BIKES,
            conserved,
            rows.stream()
                .filter(
                    row ->
                        !validStation(
                            row.capacity(), row.onHand(), row.reservedOut(), row.reservedIn()))
                .map(StockAuditRow::stationId)
                .toList());
    if (!report.valid()) {
      freezeAfterTransaction(runId);
      throw new ApiException(ErrorCode.INVARIANT_VIOLATION, "库存总量或站点预留越界，仿真已冻结", report);
    }
    return report;
  }

  /** 启动与恢复前校验全校守恒、车载货物与装卸流水一致，以及预留与未提交批次一致。 */
  @Transactional
  public ConservationReport verifyRecoveryConsistency(long runId) {
    lockActiveRun(runId);
    var report = requireConservation(runId);
    Long mismatchedTrucks =
        jdbc.queryForObject(
            """
        SELECT COUNT(*) FROM (
          SELECT t.id, t.run_id, t.cargo, t.state,
            COALESCE(SUM(CASE WHEN m.kind = 'LOAD' THEN m.quantity
                              WHEN m.kind = 'UNLOAD' THEN -m.quantity
                              ELSE 0 END), 0) AS ledger_cargo
          FROM dispatch_truck t
          LEFT JOIN inventory_movement m
            ON m.run_id = t.run_id AND m.truck_id = t.id AND m.kind IN ('LOAD', 'UNLOAD')
          WHERE t.run_id = ?
          GROUP BY t.id, t.run_id, t.cargo, t.state
          HAVING t.cargo <> ledger_cargo
             OR (t.cargo > 0 AND t.state <> 'BLOCKED' AND NOT EXISTS (
                 SELECT 1 FROM dispatch_trip tr
                 JOIN dispatch_plan p ON p.id = tr.plan_id
                 WHERE p.run_id = t.run_id AND tr.active_truck_id = t.id))
        ) mismatched_trucks
        """,
            Long.class,
            runId);
    Long mismatchedReservedOut =
        jdbc.queryForObject(
            """
        SELECT COUNT(*) FROM (
          SELECT i.station_id, i.reserved_out, COALESCE(b.expected_out, 0) AS expected_out
          FROM station_inventory i
          LEFT JOIN (
            SELECT eb.station_id, SUM(eb.quantity) AS expected_out
            FROM execution_batch eb
            JOIN dispatch_trip tr ON tr.id = eb.trip_id
            JOIN dispatch_plan p ON p.id = tr.plan_id
            WHERE p.run_id = ?
              AND tr.state IN ('RESERVED', 'DEPARTED', 'BLOCKED')
              AND eb.stage = 'LOAD'
              AND eb.state <> 'CANCELLED'
              AND NOT EXISTS (SELECT 1 FROM inventory_movement m WHERE m.batch_id = eb.id)
            GROUP BY eb.station_id
          ) b ON b.station_id = i.station_id
          WHERE i.run_id = ? AND i.reserved_out <> COALESCE(b.expected_out, 0)
        ) mismatched_out
        """,
            Long.class,
            runId,
            runId);
    Long mismatchedReservedIn =
        jdbc.queryForObject(
            """
        SELECT COUNT(*) FROM (
          SELECT i.station_id, i.reserved_in, COALESCE(b.expected_in, 0) AS expected_in
          FROM station_inventory i
          LEFT JOIN (
            SELECT eb.station_id, SUM(eb.quantity) AS expected_in
            FROM execution_batch eb
            JOIN dispatch_trip tr ON tr.id = eb.trip_id
            JOIN dispatch_plan p ON p.id = tr.plan_id
            WHERE p.run_id = ?
              AND tr.state IN ('RESERVED', 'DEPARTED', 'BLOCKED')
              AND eb.stage = 'UNLOAD'
              AND eb.state <> 'CANCELLED'
              AND NOT EXISTS (SELECT 1 FROM inventory_movement m WHERE m.batch_id = eb.id)
            GROUP BY eb.station_id
          ) b ON b.station_id = i.station_id
          WHERE i.run_id = ? AND i.reserved_in <> COALESCE(b.expected_in, 0)
        ) mismatched_in
        """,
            Long.class,
            runId,
            runId);
    if ((mismatchedTrucks != null && mismatchedTrucks > 0)
        || (mismatchedReservedOut != null && mismatchedReservedOut > 0)
        || (mismatchedReservedIn != null && mismatchedReservedIn > 0)) {
      freezeAfterTransaction(runId);
      throw new ApiException(ErrorCode.INVARIANT_VIOLATION, "车载货物或站点预留与批次流水不一致，仿真已冻结", report);
    }
    return report;
  }

  private void freezeAfterTransaction(long runId) {
    // 外层可能已持有轮次写锁，必须等事务结束后再用独立事务写入故障。
    TransactionSynchronizationManager.registerSynchronization(
        new TransactionSynchronization() {
          @Override
          public void afterCompletion(int status) {
            faultTransaction.executeWithoutResult(
                transaction ->
                    jdbc.update(
                        """
            UPDATE simulation_run SET clock = 'FAULTED', last_code = ?,
              config_version = config_version + 1, version = version + 1
            WHERE id = ? AND active_slot = 1 AND (clock <> 'FAULTED' OR last_code <> ?)
            """,
                        ErrorCode.INVARIANT_VIOLATION.code(),
                        runId,
                        ErrorCode.INVARIANT_VIOLATION.code()));
          }
        });
  }

  private void append(
      InventoryMovementEntity movement,
      List<StationBalance> stationBalances,
      TruckBalance truckBalance) {
    var balances = json.createObjectNode();
    var stationNodes = balances.putArray("stations");
    for (var balance : stationBalances) {
      var node = stationNodes.addObject();
      node.put("stationId", balance.station().id())
          .put("name", balance.station().name())
          .put("stationVersion", balance.station().version());
      node.set("before", json.valueToTree(balance.before()));
      node.set("after", json.valueToTree(balance.after()));
    }
    if (truckBalance != null) {
      var truck = truckBalance.truck();
      balances
          .putObject("truck")
          .put("truckId", truck.id())
          .put("code", truck.code())
          .put("version", truck.version())
          .put("cargoBefore", truck.cargo())
          .put("cargoAfter", truckBalance.cargoAfter());
    }
    movements.insert(
        new InventoryMovementEntity(
            0,
            movement.runId(),
            movement.movementKey(),
            movement.kind(),
            movement.cursorNo(),
            movement.batchId(),
            movement.fromStationId(),
            movement.toStationId(),
            movement.truckId(),
            movement.quantity(),
            movement.simAt(),
            balances.toString(),
            null));
  }

  private static InventoryMovementEntity movement(
      long runId,
      String key,
      String kind,
      Long cursorNo,
      Long batchId,
      Long from,
      Long to,
      Long truckId,
      int quantity,
      LocalDateTime simAt) {
    return new InventoryMovementEntity(
        0, runId, key, kind, cursorNo, batchId, from, to, truckId, quantity, simAt, null, null);
  }

  private static boolean isReplay(
      List<InventoryMovementEntity> previous, InventoryMovementEntity expected) {
    if (previous.isEmpty()) {
      return false;
    }
    var recorded = previous.getFirst();
    require(
        recorded.runId() == expected.runId()
            && recorded.kind().equals(expected.kind())
            && Objects.equals(recorded.cursorNo(), expected.cursorNo())
            && Objects.equals(recorded.fromStationId(), expected.fromStationId())
            && Objects.equals(recorded.toStationId(), expected.toStationId())
            && Objects.equals(recorded.truckId(), expected.truckId())
            && recorded.quantity() == expected.quantity()
            && (expected.batchId() != null || recorded.simAt().equals(expected.simAt())),
        ErrorCode.IDEMPOTENCY_CONFLICT,
        "流水或批次已使用不同的转移参数");
    return true;
  }

  private static LocalDateTime ledgerTime(LocalDateTime simAt) {
    return Objects.requireNonNull(simAt, "缺少仿真时间").truncatedTo(ChronoUnit.MILLIS);
  }

  private static void require(boolean condition, ErrorCode code, String message) {
    if (!condition) {
      throw new ApiException(code, message);
    }
  }

  private record LockedStation(StationEntity station, StationInventoryEntity row) {
    StationStock stock() {
      return new StationStock(
          station.capacity(), row.onHand(), row.reservedOut(), row.reservedIn());
    }

    StationBalance balance(StationStock after) {
      return new StationBalance(station, stock(), after);
    }
  }

  private record StockAuditRow(
      long stationId, long capacity, long onHand, long reservedOut, long reservedIn) {}

  private record StationBalance(StationEntity station, StationStock before, StationStock after) {}

  private record TruckBalance(DispatchTruckEntity truck, int cargoAfter) {}
}
