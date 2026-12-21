package cn.campusbike.inventory.persistence;

/** 调度车条件分页查询参数。 */
public record DispatchTruckQuery(
    long runId, String area, Boolean enabled, String state, int offset, int limit) {

  public DispatchTruckQuery {
    if (offset < 0) {
      throw new IllegalArgumentException("offset 不能为负");
    }
    if (limit <= 0) {
      throw new IllegalArgumentException("limit 必须为正");
    }
  }
}
