package cn.campusbike.planner.schedule;

import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

public final class TargetEvaluator {
  private TargetEvaluator() {}

  public enum TargetType {
    ABSOLUTE,
    DELTA
  }

  public record EventTarget(Instant activeFrom, Instant deadline, TargetType type, int value) {
    public EventTarget {
      if (activeFrom == null
          || deadline == null
          || type == null
          || !activeFrom.isBefore(deadline)) {
        throw new IllegalArgumentException("A target requires a valid event window and type");
      }
    }
  }

  /** 求值单站目标，事件窗口包含开始时刻，截止时刻切换为下一目标。 */
  public static int evaluate(
      Instant simNow, int baseTarget, int capacity, List<EventTarget> events) {
    if (simNow == null || events == null || baseTarget < 0 || baseTarget > capacity) {
      throw new IllegalArgumentException("Invalid station target configuration");
    }

    Set<Instant> deadlines = new HashSet<>();
    Instant earliestDeadline = null;
    int effectiveTarget = baseTarget;
    for (EventTarget event : events) {
      if (event == null || !deadlines.add(event.deadline())) {
        throw new IllegalArgumentException("Missing event or duplicate station deadline");
      }
      long target =
          event.type() == TargetType.DELTA ? (long) baseTarget + event.value() : event.value();
      if (target < 0 || target > capacity) {
        throw new IllegalArgumentException("Event target exceeds station bounds: " + target);
      }
      if (!simNow.isBefore(event.activeFrom())
          && simNow.isBefore(event.deadline())
          && (earliestDeadline == null || event.deadline().isBefore(earliestDeadline))) {
        earliestDeadline = event.deadline();
        effectiveTarget = (int) target;
      }
    }
    return effectiveTarget;
  }
}
