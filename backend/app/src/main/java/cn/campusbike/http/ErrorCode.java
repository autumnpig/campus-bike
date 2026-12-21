package cn.campusbike.http;

import java.util.Set;

public enum ErrorCode {
  SUCCESS(0, 200, "操作成功", Set.of(200, 201, 202)),
  INVALID_ARGUMENT(1001, 400, "请求参数无效"),
  UNAUTHENTICATED(1002, 401, "请先登录"),
  FORBIDDEN(1003, 403, "权限不足或写入凭据无效"),
  NOT_FOUND(1004, 404, "资源不存在"),
  RATE_LIMITED(1005, 429, "请求过于频繁"),
  VERSION_CONFLICT(2001, 409, "版本已更新，请重新读取"),
  IDEMPOTENCY_CONFLICT(2002, 409, "幂等键已用于不同的请求参数"),
  STATE_CONFLICT(2003, 409, "当前状态或模式不允许该操作"),
  RESOURCE_CONFLICT(2004, 409, "任务认领或资源冲突"),
  INSUFFICIENT_CAPACITY(3001, 409, "可用车辆数量或空位不足"),
  ROUTE_UNAVAILABLE(3002, 409, "路线不通"),
  INSUFFICIENT_TIME(3003, 409, "剩余时间不足"),
  COOLDOWN_OR_EVENT_OVERRIDE(3004, 409, "站点处于冷却期或由作息事件接管"),
  QUOTA_EXHAUSTED(3005, 409, "调度额度已耗尽"),
  BATCH_NOT_RETRYABLE(4001, 409, "批次不可重试或重试次数已耗尽"),
  COMPENSATION_EXCEEDS_LIMIT(4002, 409, "补偿数量超过可撤销量"),
  SERVICE_NOT_READY(5001, 503, "服务未就绪"),
  INVARIANT_VIOLATION(5002, 503, "库存守恒异常，仿真已冻结"),
  INTERNAL_ERROR(5003, 500, "服务内部错误");

  private final int code;
  private final int httpStatus;
  private final Set<Integer> httpStatuses;
  private final String message;

  ErrorCode(int code, int httpStatus, String message) {
    this(code, httpStatus, message, Set.of(httpStatus));
  }

  ErrorCode(int code, int httpStatus, String message, Set<Integer> httpStatuses) {
    this.code = code;
    this.httpStatus = httpStatus;
    this.message = message;
    this.httpStatuses = httpStatuses;
  }

  public int code() {
    return code;
  }

  public int httpStatus() {
    return httpStatus;
  }

  public Set<Integer> httpStatuses() {
    return httpStatuses;
  }

  public String message() {
    return message;
  }
}
