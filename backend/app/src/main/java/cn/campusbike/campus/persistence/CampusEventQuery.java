package cn.campusbike.campus.persistence;

/** 作息事件条件分页查询参数。 */
public record CampusEventQuery(
    String kind, Boolean enabled, Long stationId, int offset, int limit) {

  public CampusEventQuery {
    if (offset < 0) {
      throw new IllegalArgumentException("offset 不能为负");
    }
    if (limit <= 0) {
      throw new IllegalArgumentException("limit 必须为正");
    }
  }
}
