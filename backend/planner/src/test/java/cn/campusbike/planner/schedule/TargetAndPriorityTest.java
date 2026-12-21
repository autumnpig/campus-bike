package cn.campusbike.planner.schedule;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import cn.campusbike.planner.schedule.DispatchTask.Kind;
import cn.campusbike.planner.schedule.TargetEvaluator.EventTarget;
import cn.campusbike.planner.schedule.TargetEvaluator.TargetType;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

class TargetAndPriorityTest {
  private static final Instant NOW = Instant.parse("2026-12-21T07:50:00Z");

  @Test
  void absoluteAndDeltaTargetsApplyOnlyWithinTheirWindows() {
    var early = new EventTarget(NOW, NOW.plusSeconds(600), TargetType.ABSOLUTE, 22);
    var late = new EventTarget(NOW.minusSeconds(600), NOW.plusSeconds(1200), TargetType.DELTA, 4);
    var events = List.of(late, early);

    assertEquals(28, TargetEvaluator.evaluate(NOW.minusSeconds(1), 24, 60, events));
    assertEquals(22, TargetEvaluator.evaluate(NOW, 24, 60, events));
    assertEquals(22, TargetEvaluator.evaluate(NOW, 10, 60, events));
    assertEquals(28, TargetEvaluator.evaluate(NOW.plusSeconds(600), 24, 60, events));
    assertEquals(24, TargetEvaluator.evaluate(NOW.plusSeconds(1200), 24, 60, events));
  }

  @Test
  void rejectsInvalidTargetsEvenOutsideTheActiveWindow() {
    var invalid = new EventTarget(NOW.plusSeconds(1), NOW.plusSeconds(2), TargetType.DELTA, -25);
    assertThrows(
        IllegalArgumentException.class,
        () -> TargetEvaluator.evaluate(NOW, 24, 60, List.of(invalid)));
    var overflow = new EventTarget(NOW, NOW.plusSeconds(1), TargetType.DELTA, Integer.MAX_VALUE);
    assertThrows(
        IllegalArgumentException.class,
        () -> TargetEvaluator.evaluate(NOW, 24, 60, List.of(overflow)));
    var conflicting = new EventTarget(NOW, NOW.plusSeconds(1), TargetType.ABSOLUTE, 22);
    assertThrows(
        IllegalArgumentException.class,
        () -> TargetEvaluator.evaluate(NOW, 24, 60, List.of(conflicting, conflicting)));
  }

  @Test
  void sortsEventTasksByDeadlineThenGapThenId() {
    var tasks =
        List.of(event("B", 20, 720), event("A", 5, 600), event("D", 8, 600), event("C", 8, 600));
    assertEquals(List.of("C", "D", "A", "B"), ids(TaskPrioritizer.prioritize(NOW, tasks)));
  }

  @Test
  void sortsFourPriorityGroupsIncludingTheExactBoundary() {
    var tasks =
        List.of(
            realtime("low", Kind.LOW, 30, -5),
            event("ordinary", 20, 601),
            realtime("high-new", Kind.HIGH, 7, -1),
            realtime("high-big", Kind.HIGH, 8, -1),
            realtime("high-old", Kind.HIGH, 7, -2),
            realtime("high-a", Kind.HIGH, 7, -1),
            event("near", 1, 600),
            event("expired", 10, 0),
            event("past", 10, -1),
            event("filled", 0, 600));
    assertEquals(
        List.of("near", "high-big", "high-old", "high-a", "high-new", "ordinary", "low"),
        ids(TaskPrioritizer.prioritize(NOW, tasks)));
  }

  private static DispatchTask event(String id, int gap, long seconds) {
    return new DispatchTask(id, "D", Kind.PRE_DISPATCH, gap, NOW, NOW.plusSeconds(seconds), "auto");
  }

  private static DispatchTask realtime(String id, Kind kind, int gap, long createdOffsetSeconds) {
    return new DispatchTask(
        id, "D", kind, gap, NOW.plusSeconds(createdOffsetSeconds), null, "auto");
  }

  private static List<String> ids(List<DispatchTask> tasks) {
    return tasks.stream().map(DispatchTask::taskId).toList();
  }
}
