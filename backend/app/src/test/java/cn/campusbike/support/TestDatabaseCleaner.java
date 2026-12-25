package cn.campusbike.support;

import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * 集成测试可复用的全量清理工具。仅在测试进程内按 Flyway V1–V7 外键逆序删除数据，清理前强制校验当前库为测试库或 {@code campus_bike_wt_<id>}
 * 隔离库，防止误清演示库。
 */
public final class TestDatabaseCleaner {
  public static final List<String> DELETE_ORDER =
      List.of(
          "batch_failure",
          "operation_log",
          "reversal",
          "inventory_movement",
          "trip_allocation",
          "execution_batch",
          "dispatch_trip",
          "dispatch_plan",
          "dispatch_task",
          "station_inventory",
          "dispatch_truck",
          "event_target",
          "station_policy",
          "campus_event",
          "simulation_run",
          "station",
          "admin_account");

  private TestDatabaseCleaner() {}

  public static void clean(JdbcTemplate jdbc) {
    clean(jdbc, null);
  }

  /** 清理当前连接所在测试库的全部业务表。若传入 {@code expectedSchema}，还会校验当前连接库与预期隔离库一致。 */
  public static void clean(JdbcTemplate jdbc, String expectedSchema) {
    if (jdbc == null) {
      throw new IllegalArgumentException("JdbcTemplate 不能为空");
    }
    String currentSchema = jdbc.queryForObject("SELECT DATABASE()", String.class);
    TestSchemaIsolation.requireSafeTestSchema(currentSchema);
    if (expectedSchema != null
        && !TestSchemaIsolation.requireSafeTestSchema(expectedSchema).equals(currentSchema)) {
      throw new IllegalStateException(
          "当前数据库 " + currentSchema + " 与预期隔离库 " + expectedSchema + " 不一致，拒绝清理");
    }
    for (String table : DELETE_ORDER) {
      jdbc.update("DELETE FROM " + table);
    }
  }
}
