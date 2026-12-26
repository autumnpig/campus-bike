package cn.campusbike;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class LocalEnvFileTest {

  @Test
  void loadsQuotedKeysAndSkipsCommentsBlankAndExistingProperties(@TempDir Path dir)
      throws Exception {
    Path file = dir.resolve(".env");
    Files.writeString(
        file,
        """
        # 本机演示配置
        DB_URL='jdbc:mysql://127.0.0.1:3306/campus_bike_dev'
        DB_USER=campus_dev
        DB_PASSWORD="p@ss word"

        NOT A KEY=1
        """);
    System.setProperty("DB_USER", "already");
    try {
      int loaded = LocalEnvFile.loadIntoSystemProperties(file);

      assertThat(loaded).isEqualTo(2);
      assertThat(System.getProperty("DB_URL"))
          .isEqualTo("jdbc:mysql://127.0.0.1:3306/campus_bike_dev");
      assertThat(System.getProperty("DB_PASSWORD")).isEqualTo("p@ss word");
      assertThat(System.getProperty("DB_USER")).isEqualTo("already");
    } finally {
      System.clearProperty("DB_URL");
      System.clearProperty("DB_PASSWORD");
      System.clearProperty("DB_USER");
    }
  }

  @Test
  void missingFileIsNoOp(@TempDir Path dir) {
    assertThat(LocalEnvFile.loadIntoSystemProperties(dir.resolve(".env"))).isZero();
  }
}
