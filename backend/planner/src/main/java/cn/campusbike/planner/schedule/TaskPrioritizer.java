package cn.campusbike.planner.schedule;

import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;

public final class TaskPrioritizer {
  private static final Duration NEAR_DEADLINE = Duration.ofMinutes(10);

  private TaskPrioritizer() {}

  public static List<DispatchTask> prioritize(Instant simNow, List<DispatchTask> tasks) {
    if (simNow == null || tasks == null || tasks.stream().anyMatch(task -> task == null)) {
      throw new IllegalArgumentException("Simulation time and tasks are required");
    }
    return tasks.stream()
        .filter(task -> task.remainingGap() > 0 && !expired(simNow, task))
        .sorted(
            Comparator.comparingInt((DispatchTask task) -> rank(simNow, task))
                .thenComparing(
                    task ->
                        task.kind() == DispatchTask.Kind.PRE_DISPATCH
                            ? task.deadline()
                            : Instant.MIN)
                .thenComparing(Comparator.comparingInt(DispatchTask::remainingGap).reversed())
                .thenComparing(
                    task ->
                        task.kind() == DispatchTask.Kind.PRE_DISPATCH
                            ? Instant.MIN
                            : task.createdAt())
                .thenComparing(DispatchTask::taskId))
        .toList();
  }

  static boolean expired(Instant simNow, DispatchTask task) {
    return task.deadline() != null && !simNow.isBefore(task.deadline());
  }

  private static int rank(Instant simNow, DispatchTask task) {
    return switch (task.kind()) {
      case PRE_DISPATCH ->
          Duration.between(simNow, task.deadline()).compareTo(NEAR_DEADLINE) <= 0 ? 1 : 3;
      case HIGH -> 2;
      case LOW -> 4;
    };
  }
}
