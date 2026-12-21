package cn.campusbike.simulation.application;

import static java.time.ZoneOffset.UTC;

import cn.campusbike.http.PageRequest;
import cn.campusbike.http.PageResult;
import cn.campusbike.simulation.persistence.SimulationRunEntity;
import cn.campusbike.simulation.persistence.SimulationRunMapper;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import org.springframework.stereotype.Service;

/** 仿真轮次只读查询，向上层提供分页视图而非持久化实体。 */
@Service
public class SimulationQueryService {
  /** 轮次列表允许的排序字段，与 {@code SimulationRoundItem} 的公开字段及 {@code id} 对齐。 */
  public static final Set<String> SORT_FIELDS =
      Set.of(
          "roundId", "active", "scenarioVersion", "seed", "clock", "simAt", "startAt", "createdAt");

  private static final DateTimeFormatter OFFSET_TIME = DateTimeFormatter.ISO_OFFSET_DATE_TIME;

  private final SimulationRunMapper runs;

  public SimulationQueryService(SimulationRunMapper runs) {
    this.runs = runs;
  }

  public PageResult<SimulationRoundItemView> list(PageRequest page) {
    long total = runs.countRounds();
    List<SimulationRunEntity> slice;
    if (page.sort() == null) {
      long offset = page.offset();
      if (offset > Integer.MAX_VALUE) {
        slice = List.of();
      } else {
        slice = runs.listRounds((int) offset, page.size());
      }
    } else {
      List<SimulationRunEntity> all = new ArrayList<>(runs.listRounds(0, Integer.MAX_VALUE));
      all.sort(comparator(page.sort()));
      long offset = page.offset();
      int from = offset > all.size() ? all.size() : (int) offset;
      int to = Math.min(all.size(), from + page.size());
      slice = all.subList(from, to);
    }
    List<SimulationRoundItemView> items = slice.stream().map(SimulationQueryService::view).toList();
    return PageResult.of(page, total, items);
  }

  private static SimulationRoundItemView view(SimulationRunEntity run) {
    return new SimulationRoundItemView(
        Long.toString(run.id()),
        run.activeSlot() != null,
        run.sceneVersion(),
        run.seed(),
        run.clock(),
        formatTime(run.simAt()),
        formatTime(run.startAt()),
        formatTime(run.createdAt()));
  }

  private static String formatTime(LocalDateTime value) {
    return value == null ? null : OFFSET_TIME.format(value.atOffset(UTC));
  }

  private static Comparator<SimulationRunEntity> comparator(PageRequest.Sort sort) {
    Comparator<SimulationRunEntity> comparator =
        switch (sort.field()) {
          case "roundId", "id" -> Comparator.comparingLong(SimulationRunEntity::id);
          case "active" -> Comparator.comparingInt(run -> run.activeSlot() != null ? 1 : 0);
          case "scenarioVersion" -> Comparator.comparing(SimulationRunEntity::sceneVersion);
          case "seed" -> Comparator.comparingLong(SimulationRunEntity::seed);
          case "clock" -> Comparator.comparing(SimulationRunEntity::clock);
          case "simAt" -> Comparator.comparing(SimulationRunEntity::simAt);
          case "startAt" -> Comparator.comparing(SimulationRunEntity::startAt);
          case "createdAt" -> Comparator.comparing(SimulationRunEntity::createdAt);
          default -> throw new IllegalArgumentException("未支持的仿真轮次排序字段 " + sort.field());
        };
    comparator = comparator.thenComparingLong(SimulationRunEntity::id);
    return sort.direction() == PageRequest.Direction.DESC ? comparator.reversed() : comparator;
  }

  public record SimulationRoundItemView(
      String roundId,
      boolean active,
      String scenarioVersion,
      long seed,
      String clock,
      String simAt,
      String startAt,
      String createdAt) {}
}
