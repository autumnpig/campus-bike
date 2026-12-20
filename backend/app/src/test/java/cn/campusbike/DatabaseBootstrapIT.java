package cn.campusbike;

import static org.assertj.core.api.Assertions.assertThat;

import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationVersion;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;

@SpringBootTest
@ActiveProfiles("integration")
class DatabaseBootstrapIT {
  @Autowired private Flyway flyway;
  @Autowired private JdbcTemplate jdbc;
  @Autowired private PasswordEncoder passwords;

  @Value("${CAMPUS_TEST_ADMIN_PASSWORD}")
  private String password;

  @Test
  void initializesMySqlSchemaAndReusesMigrationHistory() {
    assertThat(jdbc.queryForObject("SELECT VERSION()", String.class)).startsWith("8.");
    assertThat(jdbc.queryForObject("SELECT @@default_storage_engine", String.class))
        .isEqualToIgnoringCase("InnoDB");
    assertThat(jdbc.queryForObject("SELECT @@session.time_zone", String.class)).isEqualTo("+00:00");
    assertThat(
            jdbc.queryForObject(
                """
                SELECT DEFAULT_COLLATION_NAME
                FROM information_schema.SCHEMATA
                WHERE SCHEMA_NAME = DATABASE()
                """,
                String.class))
        .isEqualTo("utf8mb4_0900_ai_ci");
    assertThat(flyway.info().applied())
        .filteredOn(migration -> MigrationVersion.fromVersion("1").equals(migration.getVersion()))
        .hasSize(1);
    assertThat(flyway.migrate().migrationsExecuted).isZero();
    assertThat(jdbc.queryForList("SELECT username FROM admin_account", String.class))
        .containsExactly("admin");
    String storedHash =
        jdbc.queryForObject("SELECT password_hash FROM admin_account", String.class);
    assertThat(password.equals(storedHash)).isFalse();
    assertThat(passwords.matches(password, storedHash)).isTrue();
  }
}
