package cn.campusbike.support;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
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
  void cleansAllTablesInForeignKeySafeOrderOnIsolatedWorktreeSchema() {
    RecordingJdbcTemplate jdbc = new RecordingJdbcTemplate("campus_bike_wt_charlie");

    TestDatabaseCleaner.clean(jdbc, "campus_bike_wt_charlie");

    assertThat(jdbc.queryForObject("SELECT DATABASE()", String.class))
        .isEqualTo("campus_bike_wt_charlie");
    assertThat(jdbc.executedStatements)
        .containsExactlyElementsOf(
            TestDatabaseCleaner.DELETE_ORDER.stream()
                .map(table -> "DELETE FROM " + table)
                .toList());
  }

  @Test
  void cleansDedicatedIntegrationTestSchema() {
    RecordingJdbcTemplate jdbc = new RecordingJdbcTemplate("campus_bike_integration");

    TestDatabaseCleaner.clean(jdbc);

    assertThat(jdbc.executedStatements).hasSize(17);
  }

  @Test
  void rejectsDemoAndNonTestDatabasesBeforeExecutingAnyDelete() {
    for (String database : List.of("campus_bike", "campus_bike_demo", "mysql", "wt_charlie")) {
      RecordingJdbcTemplate jdbc = new RecordingJdbcTemplate(database);

      assertThatIllegalArgumentException()
          .as("database %s", database)
          .isThrownBy(() -> TestDatabaseCleaner.clean(jdbc))
          .withMessageContaining("拒绝操作非测试/非 campus_bike_wt_ 隔离库");
      assertThat(jdbc.executedStatements).isEmpty();
    }
  }

  @Test
  void rejectsMissingDatabaseSelectionAndNullJdbcTemplate() {
    RecordingJdbcTemplate jdbc = new RecordingJdbcTemplate(null);

    assertThatIllegalArgumentException()
        .isThrownBy(() -> TestDatabaseCleaner.clean(jdbc))
        .withMessageContaining("拒绝操作非测试/非 campus_bike_wt_ 隔离库");
    assertThat(jdbc.executedStatements).isEmpty();
    assertThatIllegalArgumentException()
        .isThrownBy(() -> TestDatabaseCleaner.clean(null))
        .withMessageContaining("JdbcTemplate 不能为空");
  }

  @Test
  void rejectsMismatchedExpectedSchemaBeforeDeleting() {
    RecordingJdbcTemplate jdbc = new RecordingJdbcTemplate("campus_bike_wt_charlie");

    assertThatIllegalStateException()
        .isThrownBy(() -> TestDatabaseCleaner.clean(jdbc, "campus_bike_wt_other"))
        .withMessageContaining("不一致");
    assertThat(jdbc.executedStatements).isEmpty();
  }

  @Test
  void rejectsUnsafeExpectedSchemaEvenIfCurrentDatabaseIsSafe() {
    RecordingJdbcTemplate jdbc = new RecordingJdbcTemplate("campus_bike_wt_charlie");

    assertThatIllegalArgumentException()
        .isThrownBy(() -> TestDatabaseCleaner.clean(jdbc, "campus_bike"))
        .withMessageContaining("拒绝操作");
    assertThat(jdbc.executedStatements).isEmpty();
  }

  private static final class RecordingJdbcTemplate extends JdbcTemplate {
    private final String database;
    private final List<String> executedStatements = new ArrayList<>();

    private RecordingJdbcTemplate(String database) {
      this.database = database;
    }

    @Override
    @SuppressWarnings("unchecked")
    public <T> T queryForObject(String sql, Class<T> requiredType) {
      if ("SELECT DATABASE()".equals(sql)) {
        return (T) database;
      }
      throw new UnsupportedOperationException(sql);
    }

    @Override
    public int update(String sql) {
      executedStatements.add(sql);
      return 1;
    }
  }
}
