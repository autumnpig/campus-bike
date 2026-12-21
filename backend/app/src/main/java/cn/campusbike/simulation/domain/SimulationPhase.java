package cn.campusbike.simulation.domain;

/** 持久化的阶段表示当前仿真秒中下一项待处理的工作。 */
public enum SimulationPhase {
  READY,
  CLOCK,
  TRANSPORT,
  RETRY,
  RIDE,
  EVENT,
  DISPATCH,
  AUDIT;

  public SimulationPhase next() {
    return switch (this) {
      case READY -> CLOCK;
      case CLOCK -> TRANSPORT;
      case TRANSPORT -> RETRY;
      case RETRY -> RIDE;
      case RIDE -> EVENT;
      case EVENT -> DISPATCH;
      case DISPATCH -> AUDIT;
      case AUDIT -> READY;
    };
  }
}
