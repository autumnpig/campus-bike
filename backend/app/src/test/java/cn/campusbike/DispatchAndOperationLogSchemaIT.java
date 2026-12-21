package cn.campusbike;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationVersion;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

@SpringBootTest
@ActiveProfiles("integration")
class DispatchAndOperationLogSchemaIT {
  private static final List<String> BUSINESS_TABLES =
      List.of(
          "admin_account",
          "operation_log",
          "station",
          "station_policy",
          "campus_event",
          "event_target",
          "simulation_run",
          "station_inventory",
          "dispatch_truck",
          "inventory_movement",
          "dispatch_task",
          "dispatch_plan",
          "dispatch_trip",
          "trip_allocation",
          "execution_batch",
          "batch_failure",
          "reversal");

  private static final String INT_UNSIGNED = "^int(\\(\\d+\\))? unsigned$";
  private static final String BIGINT_UNSIGNED = "^bigint(\\(\\d+\\))? unsigned$";
  private static final String TINYINT_UNSIGNED = "^tinyint(\\(\\d+\\))? unsigned$";

  @Autowired private Flyway flyway;
  @Autowired private JdbcTemplate jdbc;

  @Test
  void appliesDispatchAndOperationLogMigrations() {
    assertThat(flyway.info().applied())
        .extracting(migration -> migration.getVersion())
        .contains(MigrationVersion.fromVersion("6"), MigrationVersion.fromVersion("7"));

    String placeholders = String.join(", ", Collections.nCopies(BUSINESS_TABLES.size(), "?"));
    assertThat(
            jdbc.queryForList(
                "SELECT TABLE_NAME FROM information_schema.TABLES"
                    + " WHERE TABLE_SCHEMA = DATABASE() AND ENGINE = 'InnoDB'"
                    + " AND TABLE_COLLATION = 'utf8mb4_0900_ai_ci'"
                    + " AND TABLE_NAME IN ("
                    + placeholders
                    + ")",
                String.class,
                BUSINESS_TABLES.toArray()))
        .containsExactlyInAnyOrderElementsOf(BUSINESS_TABLES);
  }

  @Test
  void declaresDispatchKeysAndOperationLogExtension() {
    assertThat(indexColumns("dispatch_trip", "uq_dispatch_trip_active_truck"))
        .containsExactly("active_truck_id");
    assertThat(indexColumns("trip_allocation", "uq_trip_allocation_active_task"))
        .containsExactly("active_task_id");
    assertThat(indexColumns("dispatch_plan", "uq_dispatch_plan_run_cycle"))
        .containsExactly("run_id", "cycle_no");
    assertThat(indexColumns("dispatch_plan", "uq_dispatch_plan_run_execution"))
        .containsExactly("run_id", "execution_key");
    assertThat(indexColumns("dispatch_task", "uq_dispatch_task_run_demand"))
        .containsExactly("run_id", "demand_key");
    assertThat(indexColumns("dispatch_task", "uq_dispatch_task_run_station_event_round"))
        .containsExactly("run_id", "station_id", "event_instance_id", "demand_round");
    assertThat(indexColumns("dispatch_trip", "uq_dispatch_trip_plan_trip_no"))
        .containsExactly("plan_id", "trip_no");
    assertThat(indexColumns("trip_allocation", "uq_trip_allocation_trip_task"))
        .containsExactly("trip_id", "task_id");
    assertThat(indexColumns("execution_batch", "uq_execution_batch_trip_stage_stop"))
        .containsExactly("trip_id", "stage", "stop_no");
    assertThat(indexColumns("batch_failure", "uq_batch_failure_batch_attempt"))
        .containsExactly("batch_id", "attempt_no");
    assertThat(indexColumns("reversal", "uq_reversal_run_request_line"))
        .containsExactly("run_id", "request_key", "line_no");
    assertThat(indexColumns("reversal", "uq_reversal_compensation_task"))
        .containsExactly("compensation_task_id");
    assertThat(indexColumns("operation_log", "uq_operation_log_dedup_key"))
        .containsExactly("dedup_key");
    assertThat(indexColumns("operation_log", "ix_operation_log_plan_created"))
        .containsExactly("plan_id", "created_at");
    assertThat(indexColumns("operation_log", "ix_operation_log_run_station_reason"))
        .containsExactly("run_id", "station_id", "reason", "sim_at");

    assertThat(String.valueOf(column("dispatch_task", "run_id").get("COLUMN_TYPE")))
        .matches(BIGINT_UNSIGNED);
    assertThat(String.valueOf(column("dispatch_task", "demand_round").get("COLUMN_TYPE")))
        .matches(INT_UNSIGNED);
    assertThat(String.valueOf(column("dispatch_task", "priority").get("COLUMN_TYPE")))
        .matches(TINYINT_UNSIGNED);
    assertThat(String.valueOf(column("dispatch_plan", "claimed").get("COLUMN_TYPE")))
        .matches(INT_UNSIGNED);
    assertThat(String.valueOf(column("execution_batch", "retry_count").get("COLUMN_TYPE")))
        .matches(INT_UNSIGNED);
    assertThat(String.valueOf(column("batch_failure", "attempt_no").get("COLUMN_TYPE")))
        .matches(INT_UNSIGNED);
    assertThat(column("dispatch_task", "demand_key"))
        .containsEntry("CHARACTER_SET_NAME", "ascii")
        .containsEntry("COLLATION_NAME", "ascii_bin");
    assertThat(column("operation_log", "dedup_key"))
        .containsEntry("IS_NULLABLE", "YES")
        .containsEntry("CHARACTER_SET_NAME", "ascii")
        .containsEntry("COLLATION_NAME", "ascii_bin");
    assertThat(column("operation_log", "payload_hash"))
        .containsEntry("IS_NULLABLE", "YES")
        .containsEntry("COLUMN_TYPE", "char(64)")
        .containsEntry("CHARACTER_SET_NAME", "ascii")
        .containsEntry("COLLATION_NAME", "ascii_bin");
    assertThat(String.valueOf(column("operation_log", "run_id").get("COLUMN_TYPE")))
        .matches(BIGINT_UNSIGNED);
    assertThat(column("operation_log", "run_id")).containsEntry("IS_NULLABLE", "YES");
    assertThat(column("operation_log", "source"))
        .containsEntry("IS_NULLABLE", "YES")
        .containsEntry("CHARACTER_SET_NAME", "ascii");
  }

  @Test
  @Transactional
  void constrainsDispatchTaskAndPlan() {
    Seed seed = seed();
    assertRejected(
        "INSERT INTO dispatch_task"
            + " (run_id, demand_key, event_instance_id, source, task_type, reason, station_id,"
            + " priority, deadline, urgency, quantity, sim_at, snapshot)"
            + " VALUES (?, 'DT-DEMAND-1', 'instance-dup', 'EVENT', 'PRE_DISPATCH',"
            + " 'EVENT_WINDOW', ?, 1, '2026-12-19 09:00:00', 'NORMAL', 5,"
            + " '2026-12-19 08:00:00', JSON_OBJECT())",
        seed.runId(),
        seed.stationId());
    assertRejected(
        "INSERT INTO dispatch_task"
            + " (run_id, demand_key, event_instance_id, demand_round, source, task_type, reason,"
            + " station_id, priority, deadline, urgency, quantity, sim_at, snapshot)"
            + " VALUES (?, 'DT-DUP-ROUND', 'instance-1', 1, 'EVENT', 'PRE_DISPATCH',"
            + " 'EVENT_WINDOW', ?, 1, '2026-12-19 09:00:00', 'NORMAL', 5,"
            + " '2026-12-19 08:00:00', JSON_OBJECT())",
        seed.runId(),
        seed.stationId());
    assertRejected(
        "INSERT INTO dispatch_task"
            + " (run_id, demand_key, event_instance_id, source, task_type, reason, station_id,"
            + " priority, deadline, urgency, quantity, sim_at, snapshot)"
            + " VALUES (?, 'DT-BAD-PRIORITY', 'instance-priority', 'EVENT', 'PRE_DISPATCH',"
            + " 'EVENT_WINDOW', ?, 5, '2026-12-19 09:00:00', 'NORMAL', 5,"
            + " '2026-12-19 08:00:00', JSON_OBJECT())",
        seed.runId(),
        seed.stationId());
    assertRejected(
        "INSERT INTO dispatch_task"
            + " (run_id, demand_key, event_instance_id, source, task_type, reason, station_id,"
            + " priority, deadline, urgency, quantity, sim_at, snapshot)"
            + " VALUES (?, 'DT-ZERO-QUANTITY', 'instance-zero', 'EVENT', 'PRE_DISPATCH',"
            + " 'EVENT_WINDOW', ?, 1, '2026-12-19 09:00:00', 'NORMAL', 0,"
            + " '2026-12-19 08:00:00', JSON_OBJECT())",
        seed.runId(),
        seed.stationId());
    assertRejected(
        "UPDATE dispatch_task SET delivered = 4, claimed_pending = 4 WHERE id = ?", seed.taskId());
    assertRejected(
        "INSERT INTO dispatch_task"
            + " (run_id, demand_key, source, task_type, reason, station_id, priority, urgency,"
            + " quantity, sim_at, snapshot)"
            + " VALUES (?, 'DT-MISSING-EVENT', 'EVENT', 'PRE_DISPATCH', 'EVENT_WINDOW', ?, 1,"
            + " 'NORMAL', 5, '2026-12-19 08:00:00', JSON_OBJECT())",
        seed.runId(),
        seed.stationId());

    assertRejected(
        "INSERT INTO dispatch_plan"
            + " (run_id, execution_key, cycle_no, mode_epoch, source, claimed, sim_at, snapshot)"
            + " VALUES (?, 'EXEC-DUP-CYCLE', ?, 0, 'EVENT', 5,"
            + " '2026-12-19 08:00:00', JSON_OBJECT())",
        seed.runId(),
        seed.cycleNo());
    assertRejected(
        "INSERT INTO dispatch_plan"
            + " (run_id, execution_key, cycle_no, mode_epoch, source, claimed, sim_at, snapshot)"
            + " VALUES (?, 'EXEC-ZERO-CLAIMED', 7201, 0, 'EVENT', 0,"
            + " '2026-12-19 08:00:00', JSON_OBJECT())",
        seed.runId());
    assertRejected(
        "INSERT INTO dispatch_plan"
            + " (run_id, execution_key, cycle_no, mode_epoch, source, claimed, sim_at, snapshot)"
            + " VALUES (?, 'EXEC-OVER-CLAIMED', 7202, 0, 'EVENT', 121,"
            + " '2026-12-19 08:00:00', JSON_OBJECT())",
        seed.runId());
  }

  @Test
  @Transactional
  void constrainsTripAllocationAndExecutionBatch() {
    Seed seed = seed();
    assertRejected(
        "INSERT INTO dispatch_trip"
            + " (plan_id, trip_no, truck_id, active_truck_id, pickup_id, quantity, eta,"
            + " distance_m, route)"
            + " VALUES (?, 2, ?, ?, ?, 5, '2026-12-19 09:00:00', 1000, JSON_OBJECT())",
        seed.planId(),
        seed.truckId(),
        seed.truckId(),
        seed.pickupId());
    assertRejected(
        "INSERT INTO dispatch_trip"
            + " (plan_id, trip_no, truck_id, pickup_id, state, quantity, eta, distance_m, route)"
            + " VALUES (?, 3, ?, ?, 'CANCELLED', 31, '2026-12-19 09:00:00', 1000,"
            + " JSON_OBJECT())",
        seed.planId(),
        seed.truckId(),
        seed.pickupId());
    long secondTripId =
        insert(
            "INSERT INTO dispatch_trip"
                + " (plan_id, trip_no, truck_id, active_truck_id, pickup_id, quantity, eta,"
                + " distance_m, route)"
                + " VALUES (?, 2, ?, ?, ?, 5, '2026-12-19 09:00:00', 1000, JSON_OBJECT())",
            seed.planId(),
            seed.secondTruckId(),
            seed.secondTruckId(),
            seed.pickupId());
    assertRejected(
        "INSERT INTO trip_allocation"
            + " (trip_id, task_id, active_task_id, station_id, stop_no, quantity, eta)"
            + " VALUES (?, ?, ?, ?, 1, 5, '2026-12-19 09:00:00')",
        secondTripId,
        seed.taskId(),
        seed.taskId(),
        seed.stationId());
    assertRejected(
        "INSERT INTO execution_batch"
            + " (trip_id, stage, stop_no, station_id, quantity, due_at)"
            + " VALUES (?, 'LOAD', 1, ?, 5, '2026-12-19 08:00:00')",
        seed.tripId(),
        seed.stationId());
    assertRejected(
        "INSERT INTO execution_batch"
            + " (trip_id, stage, stop_no, station_id, quantity, due_at, retry_count)"
            + " VALUES (?, 'LOAD', 0, ?, 5, '2026-12-19 08:00:00', 4)",
        secondTripId,
        seed.stationId());
    assertRejected(
        "INSERT INTO batch_failure"
            + " (batch_id, attempt_no, error_code, retryable, detail, request_id)"
            + " VALUES (?, 4, 5003, 1, '重试越界', 'req-dt-attempt')",
        seed.batchId());
    assertRejected(
        "INSERT INTO batch_failure"
            + " (batch_id, attempt_no, error_code, retryable, detail, request_id)"
            + " VALUES (?, 1, 0, 1, '结果码为零', 'req-dt-code')",
        seed.batchId());
  }

  @Test
  @Transactional
  void constrainsReversalAndInventoryBatch() {
    Seed seed = seed();
    assertRejected(
        "INSERT INTO reversal"
            + " (run_id, request_key, line_no, admin_id, plan_id, task_id, quantity, reason_text)"
            + " VALUES (?, 'REV-DT-BOTH', 1, ?, ?, ?, 5, '主体二选一')",
        seed.runId(),
        seed.adminId(),
        seed.planId(),
        seed.taskId());
    assertRejected(
        "INSERT INTO reversal"
            + " (run_id, request_key, line_no, admin_id, quantity, reason_text)"
            + " VALUES (?, 'REV-DT-NONE', 1, ?, 5, '缺少主体')",
        seed.runId(),
        seed.adminId());
    assertRejected(
        "INSERT INTO reversal"
            + " (run_id, request_key, line_no, admin_id, plan_id, allocation_id, quantity,"
            + " reason_text, state)"
            + " VALUES (?, 'REV-DT-STATE', 1, ?, ?, ?, 5, '补偿缺少任务', 'COMPENSATING')",
        seed.runId(),
        seed.adminId(),
        seed.planId(),
        seed.allocationId());
    assertRejected(
        "INSERT INTO reversal"
            + " (run_id, request_key, line_no, admin_id, plan_id, quantity, reason_text)"
            + " VALUES (?, 'REV-DT-1', 1, ?, ?, 5, '重复行')",
        seed.runId(),
        seed.adminId(),
        seed.planId());

    jdbc.update(
        "INSERT INTO inventory_movement"
            + " (run_id, movement_key, kind, batch_id, from_station_id, truck_id, quantity,"
            + " sim_at, balances)"
            + " VALUES (?, 'LOAD-DT-BATCH', 'LOAD', ?, ?, ?, 5,"
            + " '2026-12-19 08:00:00', JSON_OBJECT())",
        seed.runId(),
        seed.batchId(),
        seed.pickupId(),
        seed.truckId());
    assertRejected(
        "INSERT INTO inventory_movement"
            + " (run_id, movement_key, kind, batch_id, from_station_id, truck_id, quantity,"
            + " sim_at, balances)"
            + " VALUES (?, 'LOAD-DT-MISSING-BATCH', 'LOAD', 999999999, ?, ?, 5,"
            + " '2026-12-19 08:00:00', JSON_OBJECT())",
        seed.runId(),
        seed.pickupId(),
        seed.truckId());
  }

  @Test
  @Transactional
  void keepsOperationLogCompatibleAndDeduplicating() {
    Seed seed = seed();
    jdbc.update(
        "INSERT INTO operation_log (admin_id, request_id, action, state, result_code, detail)"
            + " VALUES (?, 'req-dt-legacy', 'AUTH_LOGIN', 'SUCCEEDED', 0,"
            + " JSON_OBJECT('actorType', 'ADMIN'))",
        seed.adminId());
    Map<String, Object> legacy =
        jdbc.queryForMap(
            "SELECT run_id, dedup_key, payload_hash, source, reason, station_id, task_id,"
                + " plan_id, batch_id FROM operation_log WHERE request_id = 'req-dt-legacy'");
    assertThat(legacy.values()).allMatch(Objects::isNull);

    jdbc.update(
        "INSERT INTO operation_log"
            + " (run_id, admin_id, request_id, dedup_key, payload_hash, action, source, reason,"
            + " station_id, task_id, plan_id, batch_id, state, result_code, detail)"
            + " VALUES (?, ?, 'req-dt-dedup', 'dedup-dt-1', REPEAT('a', 64), 'REPORT_CREATE',"
            + " 'REPORT', 'SHORTAGE_REPORT', ?, ?, ?, ?, 'ACCEPTED', 0, JSON_OBJECT())",
        seed.runId(),
        seed.adminId(),
        seed.stationId(),
        seed.taskId(),
        seed.planId(),
        seed.batchId());
    assertRejected(
        "INSERT INTO operation_log"
            + " (admin_id, request_id, dedup_key, action, state, detail)"
            + " VALUES (?, 'req-dt-dedup-dup', 'dedup-dt-1', 'REPORT_CREATE', 'ACCEPTED',"
            + " JSON_OBJECT())",
        seed.adminId());
    assertRejected(
        "INSERT INTO operation_log"
            + " (admin_id, request_id, payload_hash, action, state, detail)"
            + " VALUES (?, 'req-dt-hash', REPEAT('b', 63), 'REPORT_CREATE', 'ACCEPTED',"
            + " JSON_OBJECT())",
        seed.adminId());
    assertRejected(
        "INSERT INTO operation_log"
            + " (admin_id, request_id, source, action, state, detail)"
            + " VALUES (?, 'req-dt-source', 'SIDEWAYS', 'REPORT_CREATE', 'ACCEPTED',"
            + " JSON_OBJECT())",
        seed.adminId());
    assertRejected(
        "INSERT INTO operation_log"
            + " (admin_id, request_id, reason, action, state, detail)"
            + " VALUES (?, 'req-dt-reason', 'BECAUSE', 'REPORT_CREATE', 'ACCEPTED',"
            + " JSON_OBJECT())",
        seed.adminId());
  }

  private Seed seed() {
    long stationId = insertStation("DT01", "调度测试站");
    long pickupId = insertStation("DT02", "调度取车站");
    jdbc.update(
        "INSERT INTO campus_event (name, kind, local_time, weekdays)"
            + " VALUES ('调度测试事件', 'MEAL', '12:00:00', 1)");
    long eventId = id("SELECT id FROM campus_event WHERE name = '调度测试事件'");
    jdbc.update(
        "INSERT INTO simulation_run"
            + " (sim_at, seed, scene_version, start_at, scene_snapshot)"
            + " VALUES ('2026-12-19 08:00:00', 2026121907, 'nuist-pukou-v1',"
            + " '2026-12-19 08:00:00', JSON_OBJECT())");
    long runId = id("SELECT id FROM simulation_run WHERE seed = 2026121907");
    long truckId = insertTruck(runId, "T-DT1", "N-DT01");
    long secondTruckId = insertTruck(runId, "T-DT2", "N-DT01");
    long taskId =
        insert(
            "INSERT INTO dispatch_task"
                + " (run_id, demand_key, event_instance_id, source, task_type, reason, station_id,"
                + " pickup_id, event_id, priority, deadline, urgency, quantity, sim_at, snapshot)"
                + " VALUES (?, 'DT-DEMAND-1', 'instance-1', 'EVENT', 'PRE_DISPATCH', 'EVENT_WINDOW',"
                + " ?, ?, ?, 1, '2026-12-19 09:00:00', 'NORMAL', 5,"
                + " '2026-12-19 08:00:00', JSON_OBJECT())",
            runId,
            stationId,
            pickupId,
            eventId);
    long cycleNo = 7200;
    long planId =
        insert(
            "INSERT INTO dispatch_plan"
                + " (run_id, execution_key, cycle_no, mode_epoch, source, claimed, sim_at,"
                + " snapshot)"
                + " VALUES (?, 'EXEC-DT-1', ?, 0, 'EVENT', 5, '2026-12-19 08:00:00',"
                + " JSON_OBJECT())",
            runId,
            cycleNo);
    long tripId =
        insert(
            "INSERT INTO dispatch_trip"
                + " (plan_id, trip_no, truck_id, active_truck_id, pickup_id, quantity, eta,"
                + " distance_m, route)"
                + " VALUES (?, 1, ?, ?, ?, 5, '2026-12-19 09:00:00', 1000, JSON_OBJECT())",
            planId,
            truckId,
            truckId,
            pickupId);
    long allocationId =
        insert(
            "INSERT INTO trip_allocation"
                + " (trip_id, task_id, active_task_id, station_id, stop_no, quantity, eta)"
                + " VALUES (?, ?, ?, ?, 1, 5, '2026-12-19 09:00:00')",
            tripId,
            taskId,
            taskId,
            stationId);
    long batchId =
        insert(
            "INSERT INTO execution_batch"
                + " (trip_id, stage, stop_no, station_id, quantity, due_at)"
                + " VALUES (?, 'LOAD', 0, ?, 5, '2026-12-19 08:00:00')",
            tripId,
            pickupId);
    jdbc.update(
        "INSERT INTO batch_failure"
            + " (batch_id, attempt_no, error_code, retryable, detail, request_id)"
            + " VALUES (?, 0, 5003, 1, '模拟暂时故障', 'req-dt-seed')",
        batchId);
    long adminId = id("SELECT id FROM admin_account WHERE username = 'admin'");
    jdbc.update(
        "INSERT INTO reversal"
            + " (run_id, request_key, line_no, admin_id, plan_id, allocation_id, quantity,"
            + " reason_text)"
            + " VALUES (?, 'REV-DT-1', 1, ?, ?, ?, 5, '测试撤销')",
        runId,
        adminId,
        planId,
        allocationId);
    return new Seed(
        runId,
        stationId,
        pickupId,
        truckId,
        secondTruckId,
        taskId,
        planId,
        cycleNo,
        tripId,
        allocationId,
        batchId,
        adminId);
  }

  private long insertStation(String code, String name) {
    jdbc.update(
        "INSERT INTO station (code, name, area, node_code, capacity)"
            + " VALUES (?, ?, 'SOUTH', ?, 100)",
        code,
        name,
        "N-" + code);
    return id("SELECT id FROM station WHERE code = ?", code);
  }

  private long insertTruck(long runId, String code, String nodeCode) {
    return insert(
        "INSERT INTO dispatch_truck (run_id, code, node_code, available_at)"
            + " VALUES (?, ?, ?, '2026-12-19 08:00:00')",
        runId,
        code,
        nodeCode);
  }

  private long insert(String sql, Object... args) {
    jdbc.update(sql, args);
    return jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
  }

  private long id(String sql, Object... args) {
    return Objects.requireNonNull(jdbc.queryForObject(sql, Long.class, args));
  }

  private List<String> indexColumns(String table, String index) {
    return jdbc.queryForList(
        "SELECT COLUMN_NAME FROM information_schema.STATISTICS"
            + " WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = ? AND INDEX_NAME = ?"
            + " ORDER BY SEQ_IN_INDEX",
        String.class,
        table,
        index);
  }

  private Map<String, Object> column(String table, String column) {
    return jdbc.queryForMap(
        "SELECT COLUMN_TYPE, IS_NULLABLE, COLUMN_DEFAULT, CHARACTER_SET_NAME, COLLATION_NAME"
            + " FROM information_schema.COLUMNS"
            + " WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = ? AND COLUMN_NAME = ?",
        table,
        column);
  }

  private void assertRejected(String sql, Object... args) {
    assertThatThrownBy(() -> jdbc.update(sql, args)).isInstanceOf(DataAccessException.class);
  }

  private record Seed(
      long runId,
      long stationId,
      long pickupId,
      long truckId,
      long secondTruckId,
      long taskId,
      long planId,
      long cycleNo,
      long tripId,
      long allocationId,
      long batchId,
      long adminId) {}
}
