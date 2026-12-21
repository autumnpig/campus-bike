package cn.campusbike;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Map;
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
class CampusAndInventorySchemaIT {
  @Autowired private Flyway flyway;
  @Autowired private JdbcTemplate jdbc;

  @Test
  void appliesCampusAndSimulationMigrations() {
    assertThat(flyway.info().applied())
        .extracting(migration -> migration.getVersion())
        .contains(MigrationVersion.fromVersion("4"), MigrationVersion.fromVersion("5"));

    assertThat(
            jdbc.queryForList(
                "SELECT TABLE_NAME FROM information_schema.TABLES"
                    + " WHERE TABLE_SCHEMA = DATABASE() AND ENGINE = 'InnoDB'"
                    + " AND TABLE_COLLATION = 'utf8mb4_0900_ai_ci'",
                String.class))
        .contains(
            "station",
            "station_policy",
            "campus_event",
            "event_target",
            "simulation_run",
            "station_inventory",
            "dispatch_truck",
            "inventory_movement");
  }

  @Test
  void constrainsSimulationRunColumns() {
    var activeSlot = column("simulation_run", "active_slot");
    assertThat(activeSlot).containsEntry("IS_NULLABLE", "YES");
    assertThat(String.valueOf(activeSlot.get("COLUMN_TYPE")))
        .matches("^tinyint(\\(\\d+\\))? unsigned$");
    assertThat(column("simulation_run", "clock"))
        .containsEntry("COLUMN_DEFAULT", "STOPPED")
        .containsEntry("IS_NULLABLE", "NO");
    assertThat(column("simulation_run", "mode")).containsEntry("COLUMN_DEFAULT", "AUTO");
    assertThat(column("simulation_run", "speed")).containsEntry("COLUMN_DEFAULT", "1.00");
    assertThat(column("simulation_run", "tick_seconds")).containsEntry("COLUMN_DEFAULT", "60");
    assertThat(column("simulation_run", "phase")).containsEntry("COLUMN_DEFAULT", "READY");
    assertThat(column("simulation_run", "step_target_sim_at"))
        .containsEntry("IS_NULLABLE", "YES")
        .containsEntry("COLUMN_TYPE", "datetime(3)");
    assertThat(column("simulation_run", "step_request_id"))
        .containsEntry("IS_NULLABLE", "YES")
        .containsEntry("CHARACTER_SET_NAME", "ascii")
        .containsEntry("COLLATION_NAME", "ascii_bin");
    var batchId = column("inventory_movement", "batch_id");
    assertThat(batchId).containsEntry("IS_NULLABLE", "YES");
    assertThat(String.valueOf(batchId.get("COLUMN_TYPE")))
        .matches("^bigint(\\(\\d+\\))? unsigned$");
  }

  @Test
  void declaresUniqueIndexesAndForeignKeys() {
    assertThat(
            jdbc.queryForList(
                "SELECT COLUMN_NAME FROM information_schema.STATISTICS"
                    + " WHERE TABLE_SCHEMA = DATABASE()"
                    + " AND TABLE_NAME = 'simulation_run'"
                    + " AND INDEX_NAME = 'uq_simulation_run_active_slot'"
                    + " AND NON_UNIQUE = 0",
                String.class))
        .containsExactly("active_slot");
    assertThat(
            jdbc.queryForList(
                "SELECT COLUMN_NAME FROM information_schema.STATISTICS"
                    + " WHERE TABLE_SCHEMA = DATABASE()"
                    + " AND TABLE_NAME = 'inventory_movement'"
                    + " AND INDEX_NAME = 'uq_inventory_movement_batch'"
                    + " AND NON_UNIQUE = 0",
                String.class))
        .containsExactly("batch_id");
    assertThat(
            jdbc.queryForObject(
                "SELECT REFERENCED_TABLE_NAME FROM information_schema.KEY_COLUMN_USAGE"
                    + " WHERE TABLE_SCHEMA = DATABASE()"
                    + " AND TABLE_NAME = 'inventory_movement'"
                    + " AND COLUMN_NAME = 'batch_id'"
                    + " AND REFERENCED_TABLE_NAME IS NOT NULL",
                String.class))
        .isEqualTo("execution_batch");
    assertThat(
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM information_schema.REFERENTIAL_CONSTRAINTS"
                    + " WHERE CONSTRAINT_SCHEMA = DATABASE()"
                    + " AND DELETE_RULE = 'RESTRICT'"
                    + " AND TABLE_NAME IN ('station','station_policy','campus_event','event_target',"
                    + "'simulation_run','station_inventory','dispatch_truck','inventory_movement')",
                Integer.class))
        .isEqualTo(11);
  }

  @Test
  @Transactional
  void enforcesCampusConstraints() {
    jdbc.update(
        "INSERT INTO station (code, name, area, node_code, capacity)"
            + " VALUES ('IT01', '测试站', 'EAST', 'N-IT01', 100)");
    long stationId = jdbc.queryForObject("SELECT id FROM station WHERE code = 'IT01'", Long.class);
    jdbc.update(
        "INSERT INTO station_policy (station_id, base_target)" + " VALUES (?, 50)", stationId);
    jdbc.update(
        "INSERT INTO campus_event (name, kind, local_time, weekdays)"
            + " VALUES ('测试事件', 'CLASS_START', '08:00:00', 31)");
    long eventId =
        jdbc.queryForObject("SELECT id FROM campus_event WHERE name = '测试事件'", Long.class);
    jdbc.update(
        "INSERT INTO event_target"
            + " (event_id, station_id, target_mode, target_value, direction, rationale)"
            + " VALUES (?, ?, 'DELTA', -20, 'SUPPLY', '上课前调出')",
        eventId,
        stationId);

    assertRejected(
        "INSERT INTO station (code, name, area, node_code, capacity)"
            + " VALUES ('IT02', '零容量', 'EAST', 'N-IT02', 0)");
    assertRejected(
        "INSERT INTO station (code, name, area, node_code, capacity)"
            + " VALUES ('IT03', '   ', 'EAST', 'N-IT03', 10)");
    assertRejected(
        "INSERT INTO campus_event (name, kind, local_time, weekdays)"
            + " VALUES ('非法类型', 'NOT_A_KIND', '08:00:00', 1)");
    assertRejected(
        "INSERT INTO campus_event (name, kind, local_time, weekdays)"
            + " VALUES ('非法星期', 'MEAL', '12:00:00', 0)");
    assertRejected(
        "INSERT INTO event_target"
            + " (event_id, station_id, target_mode, target_value, direction, rationale)"
            + " VALUES (?, ?, 'DELTA', 1, 'SIDEWAYS', '方向非法')",
        eventId,
        stationId);
    assertRejected("UPDATE station_policy SET urgent_pct = 30 WHERE station_id = ?", stationId);
  }

  @Test
  @Transactional
  void enforcesSimulationAndInventoryConstraints() {
    jdbc.update(
        "INSERT INTO station (code, name, area, node_code, capacity)"
            + " VALUES ('IT11', '库存站', 'EAST', 'N-IT11', 100)");
    long stationId = jdbc.queryForObject("SELECT id FROM station WHERE code = 'IT11'", Long.class);
    jdbc.update(
        "INSERT INTO simulation_run"
            + " (sim_at, seed, scene_version, start_at, scene_snapshot)"
            + " VALUES ('2026-12-19 08:00:00', 2026121906, 'nuist-pukou-v1',"
            + " '2026-12-19 08:00:00', JSON_OBJECT())");
    long runId =
        jdbc.queryForObject("SELECT id FROM simulation_run WHERE seed = 2026121906", Long.class);
    jdbc.update(
        "INSERT INTO station_inventory (run_id, station_id, on_hand, sim_at)"
            + " VALUES (?, ?, 100, '2026-12-19 08:00:00')",
        runId,
        stationId);
    jdbc.update(
        "INSERT INTO dispatch_truck (run_id, code, node_code, available_at)"
            + " VALUES (?, 'T-IT1', 'N-IT11', '2026-12-19 08:00:00')",
        runId);
    long truckId =
        jdbc.queryForObject("SELECT id FROM dispatch_truck WHERE code = 'T-IT1'", Long.class);
    jdbc.update(
        "INSERT INTO inventory_movement"
            + " (run_id, movement_key, kind, to_station_id, quantity, sim_at, balances)"
            + " VALUES (?, 'INIT:IT11', 'INIT', ?, 100, '2026-12-19 08:00:00', JSON_OBJECT())",
        runId,
        stationId);

    assertRejected(
        "INSERT INTO simulation_run"
            + " (active_slot, sim_at, seed, scene_version, start_at, scene_snapshot)"
            + " VALUES (2, '2026-12-19 08:00:00', 2026121907, 'nuist-pukou-v1',"
            + " '2026-12-19 08:00:00', JSON_OBJECT())");
    assertRejected(
        "INSERT INTO simulation_run"
            + " (clock, sim_at, seed, scene_version, start_at, scene_snapshot)"
            + " VALUES ('BROKEN', '2026-12-19 08:00:00', 2026121908, 'nuist-pukou-v1',"
            + " '2026-12-19 08:00:00', JSON_OBJECT())");
    jdbc.update("UPDATE simulation_run SET active_slot = 1 WHERE id = ?", runId);
    assertRejected(
        "INSERT INTO simulation_run"
            + " (active_slot, sim_at, seed, scene_version, start_at, scene_snapshot)"
            + " VALUES (1, '2026-12-19 08:00:00', 2026121909, 'nuist-pukou-v1',"
            + " '2026-12-19 08:00:00', JSON_OBJECT())");
    assertRejected(
        "UPDATE station_inventory SET reserved_out = 101 WHERE run_id = ? AND station_id = ?",
        runId,
        stationId);
    assertRejected(
        "INSERT INTO dispatch_truck (run_id, code, node_code, available_at, cargo)"
            + " VALUES (?, 'T-IT2', 'N-IT11', '2026-12-19 08:00:00', 21)",
        runId);
    assertRejected(
        "INSERT INTO inventory_movement"
            + " (run_id, movement_key, kind, from_station_id, to_station_id, quantity, sim_at, balances)"
            + " VALUES (?, 'RIDE:IT11', 'RIDE', ?, ?, 1, '2026-12-19 08:00:00', JSON_OBJECT())",
        runId,
        stationId,
        stationId);
    assertRejected(
        "INSERT INTO inventory_movement"
            + " (run_id, movement_key, kind, from_station_id, truck_id, quantity, sim_at, balances)"
            + " VALUES (?, 'LOAD:IT11', 'LOAD', ?, ?, 1, '2026-12-19 08:00:00', JSON_OBJECT())",
        runId,
        stationId,
        truckId);
    assertRejected(
        "INSERT INTO inventory_movement"
            + " (run_id, movement_key, kind, from_station_id, to_station_id, truck_id, quantity, sim_at, balances)"
            + " VALUES (?, 'UNLOAD:IT11', 'UNLOAD', ?, ?, ?, 1, '2026-12-19 08:00:00', JSON_OBJECT())",
        runId,
        stationId,
        stationId,
        truckId);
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
}
