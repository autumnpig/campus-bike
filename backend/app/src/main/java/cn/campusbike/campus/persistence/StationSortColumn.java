package cn.campusbike.campus.persistence;

/** 站点分页查询的白名单排序字段，禁止由调用方直接拼接列名。 */
public enum StationSortColumn {
  CODE,
  NAME,
  AREA,
  CAPACITY,
  UPDATED_AT,
  ID
}
