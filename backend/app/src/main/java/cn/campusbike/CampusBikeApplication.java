package cn.campusbike;

import java.nio.file.Path;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

@SpringBootApplication
public class CampusBikeApplication {
  public static void main(String[] args) {
    // 在项目根目录直接 `java -jar ...` 时补上 gitignored 的 .env（真实环境变量优先）。
    LocalEnvFile.loadIntoSystemProperties(Path.of(".env"));
    SpringApplication.run(CampusBikeApplication.class, args);
  }
}
