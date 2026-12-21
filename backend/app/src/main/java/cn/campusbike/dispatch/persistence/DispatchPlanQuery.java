package cn.campusbike.dispatch.persistence;

import java.time.LocalDateTime;

/** 方案条件分页查询参数，{@code from} 含、{@code to} 不含，均为创建真实时刻。 */
public record DispatchPlanQuery(
    long runId,
    String state,
    String source,
    LocalDateTime from,
    LocalDateTime to,
    DispatchPlanSortColumn sortColumn,
    boolean sortAscending,
    int offset,
    int limit) {

  public DispatchPlanQuery {
    if (sortColumn == null) {
      sortColumn = DispatchPlanSortColumn.CREATED_AT;
    }
    if (offset < 0) {
      throw new IllegalArgumentException("offset 不能为负");
    }
    if (limit <= 0) {
      throw new IllegalArgumentException("limit 必须为正");
    }
  }
}
