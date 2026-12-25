package cn.campusbike.support;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/** 集成测试数据库隔离护栏：仅允许清理明确的白名单测试库或 {@code campus_bike_wt_<id>} 隔离库。 */
public final class TestSchemaIsolation {
  public static final int MAX_MYSQL_IDENTIFIER_LENGTH = 64;
  public static final String WORKTREE_SCHEMA_PREFIX = "campus_bike_wt_";
  public static final int MAX_TASK_ID_LENGTH = 40;

  private static final Pattern WORKTREE_SCHEMA =
      Pattern.compile("^campus_bike_wt_[a-z0-9][a-z0-9_]*$");
  private static final Set<String> DEDICATED_TEST_SCHEMAS =
      Set.of("campus_bike_integration", "campus_bike_browser", "campus_bike_bootstrap");
  private static final Set<String> PROTECTED_SCHEMAS =
      Set.of(
          "campus_bike",
          "campus_bike_demo",
          "campus_bike_local",
          "campus_bike_prod",
          "campus_bike_production",
          "mysql",
          "information_schema",
          "performance_schema",
          "sys");
  private static final Set<String> FORBIDDEN_TASK_IDS =
      Set.of(
          "campus_bike",
          "campus_bike_demo",
          "campus_bike_local",
          "campus_bike_prod",
          "campus_bike_production",
          "campus_bike_integration",
          "campus_bike_browser",
          "campus_bike_bootstrap",
          "demo",
          "prod",
          "production",
          "mysql",
          "information_schema",
          "performance_schema",
          "sys");

  private TestSchemaIsolation() {}

  public static boolean isWorktreeSchema(String schemaName) {
    return schemaName != null
        && schemaName.length() <= MAX_MYSQL_IDENTIFIER_LENGTH
        && WORKTREE_SCHEMA.matcher(schemaName).matches();
  }

  public static boolean isSafeTestSchema(String schemaName) {
    if (schemaName == null || schemaName.isBlank()) {
      return false;
    }
    if (PROTECTED_SCHEMAS.contains(schemaName)) {
      return false;
    }
    return DEDICATED_TEST_SCHEMAS.contains(schemaName) || isWorktreeSchema(schemaName);
  }

  public static String requireSafeTestSchema(String schemaName) {
    if (!isSafeTestSchema(schemaName)) {
      throw new IllegalArgumentException(
          "拒绝操作非测试/非 " + WORKTREE_SCHEMA_PREFIX + " 隔离库: " + schemaName);
    }
    return schemaName;
  }

  /**
   * 将任意 taskId 规范化为 {@code campus_bike_wt_<sanitized>_<8位sha256>}，并拒绝演示库/系统库名。 原始 taskId 参与哈希，避免
   * T-06 与 t_06 规范化后撞库。
   */
  public static String worktreeSchemaForTaskId(String taskId) {
    if (taskId == null || taskId.isBlank()) {
      throw new IllegalArgumentException("taskId 不能为空");
    }
    String trimmed = taskId.trim();
    String normalized =
        trimmed.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", "_").replaceAll("^_+|_+$", "");
    if (normalized.isEmpty()) {
      throw new IllegalArgumentException("taskId 规范化后为空: " + taskId);
    }
    if (FORBIDDEN_TASK_IDS.contains(normalized)
        || normalized.contains("demo")
        || normalized.contains("prod")) {
      throw new IllegalArgumentException("拒绝使用演示库/受保护库名作为 taskId: " + taskId);
    }
    if (normalized.length() > MAX_TASK_ID_LENGTH) {
      throw new IllegalArgumentException("taskId 过长（上限 " + MAX_TASK_ID_LENGTH + " 字符）: " + taskId);
    }
    String schema = WORKTREE_SCHEMA_PREFIX + normalized + "_" + shortHash(trimmed);
    return requireSafeTestSchema(schema);
  }

  private static String shortHash(String value) {
    try {
      byte[] digest =
          MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
      return HexFormat.of().formatHex(digest, 0, 4);
    } catch (NoSuchAlgorithmException exception) {
      throw new IllegalStateException("当前 JVM 不支持 SHA-256", exception);
    }
  }

  /** 从 JDBC URL 提取数据库名并校验为安全测试库。 */
  public static String databaseNameFromJdbcUrl(String jdbcUrl) {
    String prefix = "jdbc:mysql://";
    if (jdbcUrl == null || !jdbcUrl.startsWith(prefix)) {
      throw new IllegalArgumentException("不是有效的 MySQL JDBC URL: " + jdbcUrl);
    }
    int pathStart = jdbcUrl.indexOf('/', prefix.length());
    if (pathStart < 0) {
      throw new IllegalArgumentException("JDBC URL 缺少数据库名: " + jdbcUrl);
    }
    int pathEnd = pathStart + 1;
    while (pathEnd < jdbcUrl.length()) {
      char ch = jdbcUrl.charAt(pathEnd);
      if (ch == '?' || ch == ';' || ch == '/') {
        break;
      }
      pathEnd++;
    }
    String schema = jdbcUrl.substring(pathStart + 1, pathEnd);
    if (schema.isEmpty()) {
      throw new IllegalArgumentException("JDBC URL 缺少数据库名: " + jdbcUrl);
    }
    return requireSafeTestSchema(schema);
  }
}
