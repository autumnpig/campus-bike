package cn.campusbike.dispatch.domain;

import java.time.LocalDateTime;

/** 站点实时补车的告警、周期和仿真冷却状态。 */
public record RealtimeAlert(boolean open, long cycle, LocalDateTime cooldownUntil) {

  public boolean coolingAt(LocalDateTime simAt) {
    return cooldownUntil != null && simAt.isBefore(cooldownUntil);
  }

  public RealtimeAlert observe(
      DemandRules.Policy policy, int onHand, LocalDateTime simAt, int cooldownMinutes) {
    boolean nextOpen = policy.alertOpen(open, onHand) && (open || !coolingAt(simAt));
    if (open && !nextOpen && !coolingAt(simAt)) {
      return new RealtimeAlert(false, cycle, simAt.plusMinutes(cooldownMinutes));
    }
    return new RealtimeAlert(nextOpen, cycle, cooldownUntil);
  }

  public RealtimeAlert afterTask(
      LocalDateTime finishedAt, LocalDateTime simAt, int cooldownMinutes) {
    if (finishedAt == null && cooldownUntil != null) {
      return this;
    }
    var until = (finishedAt == null ? simAt : finishedAt).plusMinutes(cooldownMinutes);
    if (cooldownUntil != null && !cooldownUntil.isBefore(until)) {
      return this;
    }
    return new RealtimeAlert(open, cycle, until);
  }

  public RealtimeAlert nextCycle() {
    return new RealtimeAlert(open, Math.incrementExact(cycle), null);
  }
}
