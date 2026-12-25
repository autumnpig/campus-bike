package cn.campusbike.support;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

class TestSchemaIsolationGuardTest {

  @ParameterizedTest
  @ValueSource(
      strings = {
        "campus_bike_wt_charlie",
        "campus_bike_wt_t_06",
        "campus_bike_wt_a",
        "campus_bike_integration",
        "campus_bike_browser",
        "campus_bike_bootstrap"
      })
  void acceptsWorktreeAndDedicatedTestSchemas(String schema) {
    assertThat(TestSchemaIsolation.isSafeTestSchema(schema)).isTrue();
    assertThat(TestSchemaIsolation.requireSafeTestSchema(schema)).isEqualTo(schema);
  }

  @ParameterizedTest
  @NullAndEmptySource
  @ValueSource(
      strings = {
        " ",
        "campus_bike",
        "campus_bike_demo",
        "campus_bike_local",
        "campus_bike_prod",
        "CAMPUS_BIKE_WT_CHARLIE",
        "mysql",
        "information_schema",
        "performance_schema",
        "sys",
        "wt_charlie",
        "campus_bike_wt_",
        "campus_bike_wt__charlie",
        "campus_bike_wt_a-b",
        "campus_bike_wt_a;DROP DATABASE campus_bike",
        " campus_bike_wt_charlie",
        "campus_bike_wt_charlie ",
        "campus_bike_wt_aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
      })
  void rejectsDemoSystemAndMalformedSchemas(String schema) {
    assertThat(TestSchemaIsolation.isSafeTestSchema(schema)).isFalse();
    assertThatIllegalArgumentException()
        .isThrownBy(() -> TestSchemaIsolation.requireSafeTestSchema(schema))
        .withMessageContaining("拒绝操作非测试/非 campus_bike_wt_ 隔离库");
  }

  @Test
  void normalizesTaskIdsToWorktreeSchemaNames() {
    assertThat(TestSchemaIsolation.worktreeSchemaForTaskId("Charlie"))
        .isEqualTo("campus_bike_wt_charlie_6e81b125");
    assertThat(TestSchemaIsolation.worktreeSchemaForTaskId("T-06"))
        .isEqualTo("campus_bike_wt_t_06_71d716a0");
    assertThat(TestSchemaIsolation.worktreeSchemaForTaskId("  Backend  Upgrade!! "))
        .isEqualTo("campus_bike_wt_backend_upgrade_0a4b5f6c");
    assertThat(TestSchemaIsolation.isWorktreeSchema("campus_bike_wt_t_06")).isTrue();
    assertThat(TestSchemaIsolation.isWorktreeSchema("campus_bike_integration")).isFalse();
  }

  @Test
  void distinctRawTaskIdsThatSanitizeIdenticallyGetDistinctSchemas() {
    String upper = TestSchemaIsolation.worktreeSchemaForTaskId("T-06");
    String lower = TestSchemaIsolation.worktreeSchemaForTaskId("t_06");

    assertThat(upper).isNotEqualTo(lower);
    assertThat(upper).isEqualTo("campus_bike_wt_t_06_71d716a0");
    assertThat(lower).isEqualTo("campus_bike_wt_t_06_62bd1221");
    assertThat(upper.length()).isLessThanOrEqualTo(64);
    assertThat(lower.length()).isLessThanOrEqualTo(64);
  }

  @ParameterizedTest
  @NullAndEmptySource
  @ValueSource(
      strings = {
        " ",
        "---",
        "campus_bike",
        "campus_bike_demo",
        "campus_bike_integration",
        "campus_bike_prod",
        "demo",
        "Prod",
        "mysql",
        "my-demo-task",
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
      })
  void rejectsMissingProtectedDemoOrOverlongTaskIds(String taskId) {
    assertThatThrownBy(() -> TestSchemaIsolation.worktreeSchemaForTaskId(taskId))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void extractsAndValidatesSchemaFromJdbcUrl() {
    assertThat(
            TestSchemaIsolation.databaseNameFromJdbcUrl(
                "jdbc:mysql://127.0.0.1:3307/campus_bike_wt_charlie?useSSL=false"))
        .isEqualTo("campus_bike_wt_charlie");
    assertThat(
            TestSchemaIsolation.databaseNameFromJdbcUrl(
                "jdbc:mysql://127.0.0.1:3307/campus_bike_integration"))
        .isEqualTo("campus_bike_integration");
  }

  @ParameterizedTest
  @NullAndEmptySource
  @ValueSource(
      strings = {
        "jdbc:postgresql://127.0.0.1:3307/campus_bike_wt_charlie",
        "jdbc:mysql://127.0.0.1:3307",
        "jdbc:mysql://127.0.0.1:3307/",
        "jdbc:mysql://127.0.0.1:3307/campus_bike?useSSL=false",
        "jdbc:mysql://127.0.0.1:3307/campus_bike_demo",
        "jdbc:mysql://127.0.0.1:3307/wt_charlie"
      })
  void rejectsNonTestDatabaseUrls(String url) {
    assertThatThrownBy(() -> TestSchemaIsolation.databaseNameFromJdbcUrl(url))
        .isInstanceOf(IllegalArgumentException.class);
  }
}
