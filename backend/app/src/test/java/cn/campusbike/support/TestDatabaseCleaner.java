package cn.campusbike.support;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * 集成测试可复用的全量清理工具。仅在测试进程内按 Flyway V1–V7 外键逆序删除数据，清理前强制校验当前库为测试库或 {@code campus_bike_wt_<id>}
 * 隔离库，防止误清演示库。
 *
 * <p>安全校验与全部 DELETE 在同一个物理 JDBC Connection 上顺序执行，且每个 DELETE 均显式使用通过白名单校验的 schema 名限定表名，避免连接池路由或默认
 * schema 漂移导致误删。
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
    String requiredSchema =
        expectedSchema == null ? null : TestSchemaIsolation.requireSafeTestSchema(expectedSchema);
    jdbc.execute(
        (ConnectionCallback<Void>)
            connection -> {
              cleanOnConnection(connection, requiredSchema);
              return null;
            });
  }

  private static void cleanOnConnection(Connection connection, String requiredSchema)
      throws SQLException {
    String currentSchema = currentDatabase(connection);
    TestSchemaIsolation.requireSafeTestSchema(currentSchema);
    if (requiredSchema != null && !requiredSchema.equals(currentSchema)) {
      throw new IllegalStateException(
          "当前数据库 " + currentSchema + " 与预期隔离库 " + requiredSchema + " 不一致，拒绝清理");
    }
    try (Statement statement = connection.createStatement()) {
      for (String table : DELETE_ORDER) {
        statement.executeUpdate(
            "DELETE FROM " + quoteIdentifier(currentSchema) + "." + quoteIdentifier(table));
      }
    }
  }

  private static String currentDatabase(Connection connection) throws SQLException {
    try (Statement statement = connection.createStatement();
        ResultSet resultSet = statement.executeQuery("SELECT DATABASE()")) {
      if (!resultSet.next()) {
        return null;
      }
      return resultSet.getString(1);
    }
  }

  private static String quoteIdentifier(String identifier) {
    return "`" + identifier.replace("`", "``") + "`";
  }
}
