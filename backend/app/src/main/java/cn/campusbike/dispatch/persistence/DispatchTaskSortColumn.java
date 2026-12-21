package cn.campusbike.dispatch.persistence;

/** 统一任务池分页查询的白名单排序字段，禁止由调用方直接拼接列名。 */
public enum DispatchTaskSortColumn {
  PRIORITY,
  DEADLINE,
  CREATED_AT,
  UPDATED_AT,
  ID
}
