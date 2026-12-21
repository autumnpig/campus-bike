package cn.campusbike.simulation.application;

import static java.time.ZoneOffset.UTC;

import cn.campusbike.http.PageRequest;
import cn.campusbike.http.PageResult;
import cn.campusbike.simulation.persistence.SimulationRunEntity;
import cn.campusbike.simulation.persistence.SimulationRunMapper;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Set;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 仿真轮次只读查询，在单一只读事务内完成数据库端白名单排序与分页，向上层提供视图而非持久化实体。 */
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

  @Transactional(readOnly = true)
  public PageResult<SimulationRoundItemView> list(PageRequest page) {
    long total = runs.countRounds();
    if (total == 0 || page.offset() >= total) {
      return PageResult.of(page, total, List.of());
    }
    String sortField = page.sort() == null ? "createdAt" : page.sort().field();
    boolean ascending = page.sort() != null && page.sort().direction() == PageRequest.Direction.ASC;
    List<SimulationRunEntity> slice =
        runs.listRoundsSorted(sortField, ascending, page.offset(), page.size());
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
