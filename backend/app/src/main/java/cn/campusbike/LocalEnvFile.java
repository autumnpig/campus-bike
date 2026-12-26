package cn.campusbike;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * 本地直接运行交付包时的配置引导。
 *
 * <p>在项目根目录执行 {@code java -jar backend/app/target/campus-bike.jar} 时，工作目录下通常只有 gitignored 的 {@code
 * .env}（本机 MySQL 与管理员口令），并未导出环境变量。本类把 .env 中缺失的键 写入系统属性，供 application.yml 的 {@code ${DB_URL}}
 * 等占位符解析，使离线演示只需一条 java 命令。
 *
 * <p>优先级固定为「真实环境变量 &gt; 已有系统属性 &gt; .env 文件」，因此 CI、容器与显式导出的配置行为不变； 文件缺失、不可读或格式非法时静默跳过，随后照常由启动校验报错。
 */
public final class LocalEnvFile {

  /** .env 里只接受标准环境变量名，避免误把说明文字当成配置项。 */
  private static final Pattern KEY_PATTERN = Pattern.compile("[A-Za-z_][A-Za-z0-9_]*");

  private LocalEnvFile() {}

  /** 读取 .env，仅写入环境变量与系统属性都缺失的键；返回实际写入的键数。 */
  public static int loadIntoSystemProperties(Path file) {
    if (!Files.isRegularFile(file)) {
      return 0;
    }
    List<String> lines;
    try {
      lines = Files.readAllLines(file, StandardCharsets.UTF_8);
    } catch (IOException unreadable) {
      return 0;
    }
    int loaded = 0;
    for (String line : lines) {
      Map.Entry<String, String> entry = parse(line);
      if (entry == null) {
        continue;
      }
      String key = entry.getKey();
      if (System.getenv().containsKey(key) || System.getProperty(key) != null) {
        continue;
      }
      System.setProperty(key, entry.getValue());
      loaded++;
    }
    return loaded;
  }

  private static Map.Entry<String, String> parse(String rawLine) {
    String line = rawLine.strip();
    if (line.isEmpty() || line.startsWith("#")) {
      return null;
    }
    int split = line.indexOf('=');
    if (split <= 0) {
      return null;
    }
    String key = line.substring(0, split).strip();
    if (!KEY_PATTERN.matcher(key).matches()) {
      return null;
    }
    return Map.entry(key, unquote(line.substring(split + 1).strip()));
  }

  /** 兼容 .env 常见的 '...' / "..." 写法；不做变量插值。 */
  private static String unquote(String value) {
    if (value.length() >= 2) {
      char first = value.charAt(0);
      char last = value.charAt(value.length() - 1);
      if ((first == '\'' || first == '"') && last == first) {
        return value.substring(1, value.length() - 1);
      }
    }
    return value;
  }
}
