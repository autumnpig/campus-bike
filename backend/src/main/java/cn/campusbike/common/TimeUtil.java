package cn.campusbike.common;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;

/** 统一时间工具：数据库以东八区 LocalDateTime 存储，接口以 ISO-8601 (+08:00) 输出。 */
public final class TimeUtil {

  public static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
  public static final ZoneOffset OFFSET = ZoneOffset.of("+08:00");
  private static final DateTimeFormatter ISO_FORMATTER = DateTimeFormatter.ISO_OFFSET_DATE_TIME;

  private TimeUtil() {}

  public static String format(LocalDateTime time) {
    return time == null ? null : time.atOffset(OFFSET).format(ISO_FORMATTER);
  }

  public static Instant toInstant(LocalDateTime time) {
    return time == null ? null : time.toInstant(OFFSET);
  }

  public static LocalDateTime fromInstant(Instant instant) {
    return instant == null ? null : LocalDateTime.ofInstant(instant, OFFSET);
  }

  public static LocalDateTime parseIso(String text) {
    return OffsetDateTime.parse(text).withOffsetSameInstant(OFFSET).toLocalDateTime();
  }
}
