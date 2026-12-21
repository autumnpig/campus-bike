package cn.campusbike.planner.schedule;

public enum FailureReason {
  NO_SOURCE(3001),
  NO_DESTINATION_SPACE(3001),
  NO_TRUCK(3001),
  ROUTE_UNREACHABLE(3002),
  TIME_INSUFFICIENT(3003),
  CYCLE_LIMIT_REACHED(3005);

  private final int code;

  FailureReason(int code) {
    this.code = code;
  }

  public int code() {
    return code;
  }
}
