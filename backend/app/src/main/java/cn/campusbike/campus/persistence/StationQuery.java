package cn.campusbike.campus.persistence;

/** 站点条件分页查询参数，默认按编号升序。 */
public record StationQuery(
    String keyword,
    String area,
    StationSortColumn sortColumn,
    boolean sortAscending,
    int offset,
    int limit) {

  public StationQuery {
    if (sortColumn == null) {
      sortColumn = StationSortColumn.CODE;
    }
    if (offset < 0) {
      throw new IllegalArgumentException("offset 不能为负");
    }
    if (limit <= 0) {
      throw new IllegalArgumentException("limit 必须为正");
    }
  }
}
