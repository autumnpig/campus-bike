package cn.campusbike.dispatch.persistence;

/** 统一任务池条件分页查询参数，默认按调度优先级升序。 */
public record DispatchTaskQuery(
    long runId,
    String state,
    String source,
    String taskType,
    Integer priority,
    Long stationId,
    Long truckId,
    DispatchTaskSortColumn sortColumn,
    boolean sortAscending,
    int offset,
    int limit) {

  public DispatchTaskQuery {
    if (sortColumn == null) {
      sortColumn = DispatchTaskSortColumn.PRIORITY;
    }
    if (offset < 0) {
      throw new IllegalArgumentException("offset 不能为负");
    }
    if (limit <= 0) {
      throw new IllegalArgumentException("limit 必须为正");
    }
  }
}
