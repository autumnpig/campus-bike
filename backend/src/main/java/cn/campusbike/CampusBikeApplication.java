package cn.campusbike;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@EnableScheduling
@MapperScan("cn.campusbike.mapper")
public class CampusBikeApplication {

  public static void main(String[] args) {
    loadDotEnv(Path.of(".env"), Path.of("../.env"));
    SpringApplication.run(CampusBikeApplication.class, args);
  }

  /** 读取项目根目录 .env 补全未设置的 DB_* 等系统属性（绝不打印任何敏感值）。 */
  private static void loadDotEnv(Path... candidates) {
    for (Path file : candidates) {
      if (!Files.isRegularFile(file)) {
        continue;
      }
      try {
        for (String raw : Files.readAllLines(file, StandardCharsets.UTF_8)) {
          String line = raw.strip();
          int eq = line.indexOf('=');
          if (line.isEmpty() || line.startsWith("#") || eq <= 0) {
            continue;
          }
          String key = line.substring(0, eq).strip();
          String val = line.substring(eq + 1).strip();
          if (val.length() >= 2 && ((val.startsWith("\"") && val.endsWith("\""))
              || (val.startsWith("'") && val.endsWith("'")))) {
            val = val.substring(1, val.length() - 1);
          }
          if (!key.isEmpty() && System.getenv(key) == null && System.getProperty(key) == null) {
            System.setProperty(key, val);
          }
        }
        return;
      } catch (Exception ignored) {
        // 文件不可读时静默回退到环境变量或 application.yml 默认值
      }
    }
  }
}
