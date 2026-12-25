package cn.campusbike.support;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;

class TestDatabaseCleanerGuardTest {
  private static final Map<String, Set<String>> FOREIGN_KEY_PARENTS =
      Map.ofEntries(
          Map.entry("admin_account", Set.of()),
          Map.entry("station", Set.of()),
          Map.entry("campus_event", Set.of()),
          Map.entry("simulation_run", Set.of()),
          Map.entry(
              "operation_log",
              Set.of(
                  "admin_account",
                  "simulation_run",
                  "station",
                  "dispatch_task",
                  "dispatch_plan",
                  "execution_batch")),
          Map.entry("station_policy", Set.of("station")),
          Map.entry("event_target", Set.of("campus_event", "station")),
          Map.entry("station_inventory", Set.of("simulation_run", "station")),
          Map.entry("dispatch_truck", Set.of("simulation_run")),
          Map.entry(
              "inventory_movement",
              Set.of("simulation_run", "station", "dispatch_truck", "execution_batch")),
          Map.entry(
              "dispatch_task",
              Set.of("simulation_run", "station", "campus_event", "dispatch_truck")),
          Map.entry("dispatch_plan", Set.of("simulation_run")),
          Map.entry("dispatch_trip", Set.of("dispatch_plan", "dispatch_truck", "station")),
          Map.entry("trip_allocation", Set.of("dispatch_trip", "dispatch_task", "station")),
          Map.entry("execution_batch", Set.of("dispatch_trip", "station")),
          Map.entry("batch_failure", Set.of("execution_batch")),
          Map.entry(
              "reversal",
              Set.of(
                  "simulation_run",
                  "admin_account",
                  "dispatch_plan",
                  "dispatch_task",
                  "trip_allocation")));

  @Test
  void deleteOrderCoversEveryMigratedTableAndChildPrecedesParent() {
    assertThat(TestDatabaseCleaner.DELETE_ORDER)
        .doesNotHaveDuplicates()
        .containsExactlyInAnyOrderElementsOf(FOREIGN_KEY_PARENTS.keySet())
        .hasSize(17);

    for (String table : TestDatabaseCleaner.DELETE_ORDER) {
      for (String parent : FOREIGN_KEY_PARENTS.get(table)) {
        assertThat(TestDatabaseCleaner.DELETE_ORDER.indexOf(table))
            .as("%s 必须先于父表 %s 清理", table, parent)
            .isLessThan(TestDatabaseCleaner.DELETE_ORDER.indexOf(parent));
      }
    }
  }

  @Test
  void cleansAllTablesOnSingleConnectionWithSchemaQualifiedDeletes() {
    RecordingJdbcTemplate jdbc = new RecordingJdbcTemplate("campus_bike_wt_charlie");

    TestDatabaseCleaner.clean(jdbc, "campus_bike_wt_charlie");

    assertThat(jdbc.executeCalls).isEqualTo(1);
    assertThat(jdbc.statementCreations).isEqualTo(2);
    assertThat(jdbc.queries).containsExactly("SELECT DATABASE()");
    assertThat(jdbc.executedStatements)
        .containsExactlyElementsOf(
            TestDatabaseCleaner.DELETE_ORDER.stream()
                .map(table -> "DELETE FROM `campus_bike_wt_charlie`.`" + table + "`")
                .toList());
  }

  @Test
  void cleansDedicatedIntegrationTestSchemaWithExplicitSchemaQualification() {
    RecordingJdbcTemplate jdbc = new RecordingJdbcTemplate("campus_bike_integration");

    TestDatabaseCleaner.clean(jdbc);

    assertThat(jdbc.executeCalls).isEqualTo(1);
    assertThat(jdbc.executedStatements)
        .hasSize(17)
        .allSatisfy(sql -> assertThat(sql).startsWith("DELETE FROM `campus_bike_integration`."));
  }

  @Test
  void rejectsDemoAndNonTestDatabasesBeforeExecutingAnyDelete() {
    for (String database : List.of("campus_bike", "campus_bike_demo", "mysql", "wt_charlie")) {
      RecordingJdbcTemplate jdbc = new RecordingJdbcTemplate(database);

      assertThatIllegalArgumentException()
          .as("database %s", database)
          .isThrownBy(() -> TestDatabaseCleaner.clean(jdbc))
          .withMessageContaining("拒绝操作非测试/非 campus_bike_wt_ 隔离库");
      assertThat(jdbc.executeCalls).isEqualTo(1);
      assertThat(jdbc.executedStatements).isEmpty();
    }
  }

  @Test
  void rejectsMissingDatabaseSelectionAndNullJdbcTemplate() {
    RecordingJdbcTemplate jdbc = new RecordingJdbcTemplate(null);

    assertThatIllegalArgumentException()
        .isThrownBy(() -> TestDatabaseCleaner.clean(jdbc))
        .withMessageContaining("拒绝操作非测试/非 campus_bike_wt_ 隔离库");
    assertThat(jdbc.executeCalls).isEqualTo(1);
    assertThat(jdbc.executedStatements).isEmpty();
    assertThatIllegalArgumentException()
        .isThrownBy(() -> TestDatabaseCleaner.clean(null))
        .withMessageContaining("JdbcTemplate 不能为空");
  }

  @Test
  void rejectsMismatchedExpectedSchemaBeforeDeletingOnSameConnection() {
    RecordingJdbcTemplate jdbc = new RecordingJdbcTemplate("campus_bike_wt_charlie");

    assertThatIllegalStateException()
        .isThrownBy(() -> TestDatabaseCleaner.clean(jdbc, "campus_bike_wt_other"))
        .withMessageContaining("不一致");
    assertThat(jdbc.executeCalls).isEqualTo(1);
    assertThat(jdbc.executedStatements).isEmpty();
  }

  @Test
  void rejectsUnsafeExpectedSchemaBeforeOpeningAnyConnection() {
    RecordingJdbcTemplate jdbc = new RecordingJdbcTemplate("campus_bike_wt_charlie");

    assertThatIllegalArgumentException()
        .isThrownBy(() -> TestDatabaseCleaner.clean(jdbc, "campus_bike"))
        .withMessageContaining("拒绝操作");
    assertThat(jdbc.executeCalls).isZero();
    assertThat(jdbc.executedStatements).isEmpty();
  }

  private static final class RecordingJdbcTemplate extends JdbcTemplate {
    private final String database;
    private final Connection connection;
    private final List<String> queries = new ArrayList<>();
    private final List<String> executedStatements = new ArrayList<>();
    private int executeCalls;
    private int statementCreations;

    private RecordingJdbcTemplate(String database) {
      this.database = database;
      this.connection =
          (Connection)
              Proxy.newProxyInstance(
                  Connection.class.getClassLoader(),
                  new Class<?>[] {Connection.class},
                  new ConnectionHandler());
    }

    @Override
    public <T> T execute(ConnectionCallback<T> action) throws DataAccessException {
      executeCalls++;
      try {
        return action.doInConnection(connection);
      } catch (SQLException exception) {
        throw new DataAccessException("fake connection failure", exception) {};
      }
    }

    private Object newStatement() {
      statementCreations++;
      return Proxy.newProxyInstance(
          Statement.class.getClassLoader(),
          new Class<?>[] {Statement.class},
          new StatementHandler());
    }

    private Object newResultSet() {
      return Proxy.newProxyInstance(
          ResultSet.class.getClassLoader(),
          new Class<?>[] {ResultSet.class},
          new ResultSetHandler());
    }

    private final class ConnectionHandler implements InvocationHandler {
      @Override
      public Object invoke(Object proxy, Method method, Object[] args) {
        return switch (method.getName()) {
          case "createStatement" -> newStatement();
          case "toString" -> "RecordingConnection";
          case "hashCode" -> System.identityHashCode(proxy);
          case "equals" -> proxy == args[0];
          default -> null;
        };
      }
    }

    private final class StatementHandler implements InvocationHandler {
      @Override
      public Object invoke(Object proxy, Method method, Object[] args) {
        return switch (method.getName()) {
          case "executeQuery" -> {
            queries.add((String) args[0]);
            yield newResultSet();
          }
          case "executeUpdate", "execute" -> {
            executedStatements.add((String) args[0]);
            yield 1;
          }
          case "toString" -> "RecordingStatement";
          case "hashCode" -> System.identityHashCode(proxy);
          case "equals" -> proxy == args[0];
          default -> null;
        };
      }
    }

    private final class ResultSetHandler implements InvocationHandler {
      private boolean firstRowReturned;

      @Override
      public Object invoke(Object proxy, Method method, Object[] args) {
        return switch (method.getName()) {
          case "next" -> {
            if (firstRowReturned) {
              yield false;
            }
            firstRowReturned = true;
            yield true;
          }
          case "getString" -> database;
          case "toString" -> "RecordingResultSet";
          case "hashCode" -> System.identityHashCode(proxy);
          case "equals" -> proxy == args[0];
          default -> null;
        };
      }
    }
  }
}
