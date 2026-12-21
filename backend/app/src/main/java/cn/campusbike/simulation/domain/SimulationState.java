package cn.campusbike.simulation.domain;

import java.math.BigDecimal;
import java.time.Instant;

public record SimulationState(
    long roundId,
    String scenarioVersion,
    long seed,
    Clock clock,
    Mode mode,
    long modeEpoch,
    Instant simAt,
    Instant startAt,
    BigDecimal speed,
    int tickSeconds,
    long cursorNo,
    SimulationPhase phase,
    long configVersion,
    Instant stepTargetSimAt,
    int lastCode) {

  public SimulationState {
    speed = speed.setScale(2);
  }

  public enum Clock {
    STOPPED,
    RUNNING,
    PAUSED,
    FAULTED
  }

  public enum Mode {
    AUTO,
    MANUAL
  }
}
