package cn.campusbike.dispatch.domain;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Optional;

/** 窗口使用 UTC 仿真时刻，实例编号使用校园当地日期和完整起止时间。 */
public record EventWindow(
    long eventId, LocalDate localDate, LocalDateTime start, LocalDateTime deadline) {
  private static final ZoneId CAMPUS_ZONE = ZoneId.of("Asia/Shanghai");
  private static final int LEAD_MINUTES = 30;
  private static final int NEAR_DEADLINE_MINUTES = 10;

  public static Optional<EventWindow> active(
      long eventId, LocalTime localTime, int weekdays, LocalDateTime simAt) {
    var today = simAt.atOffset(ZoneOffset.UTC).atZoneSameInstant(CAMPUS_ZONE).toLocalDate();
    return onDate(eventId, localTime, weekdays, today)
        .filter(window -> window.contains(simAt))
        .or(
            () ->
                onDate(eventId, localTime, weekdays, today.plusDays(1))
                    .filter(window -> window.contains(simAt)));
  }

  public static Optional<EventWindow> onDate(
      long eventId, LocalTime localTime, int weekdays, LocalDate localDate) {
    int weekdayBit = 1 << (localDate.getDayOfWeek().getValue() - 1);
    if ((weekdays & weekdayBit) == 0) {
      return Optional.empty();
    }
    var deadline =
        localDate
            .atTime(localTime)
            .atZone(CAMPUS_ZONE)
            .withZoneSameInstant(ZoneOffset.UTC)
            .toLocalDateTime();
    return Optional.of(
        new EventWindow(eventId, localDate, deadline.minusMinutes(LEAD_MINUTES), deadline));
  }

  public boolean contains(LocalDateTime simAt) {
    return !simAt.isBefore(start) && simAt.isBefore(deadline);
  }

  public String instanceId() {
    return localDate + ":" + eventId + ":" + start + "Z:" + deadline + "Z";
  }

  public int priority(LocalDateTime simAt) {
    return simAt.isBefore(deadline) && !simAt.isBefore(deadline.minusMinutes(NEAR_DEADLINE_MINUTES))
        ? 1
        : 3;
  }
}
