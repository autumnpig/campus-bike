package cn.campusbike.dispatch.persistence;

/** 方案分页查询的白名单排序字段，禁止由调用方直接拼接列名。 */
public enum DispatchPlanSortColumn {
  CREATED_AT,
  SIM_AT,
  FINISH_AT,
  ID
}
