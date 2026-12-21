package cn.campusbike.dispatch;

import static org.assertj.core.api.Assertions.assertThat;

import cn.campusbike.dispatch.domain.DemandRules;
import cn.campusbike.dispatch.domain.DemandRules.Policy;
import cn.campusbike.dispatch.domain.EventWindow;
import cn.campusbike.dispatch.domain.RealtimeAlert;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import org.junit.jupiter.api.Test;

class DemandRulesTest {
  private final Policy policy = Policy.fromPercentages(60, 24, 10, 20, 40);

  @Test
  void thresholdsAreStrictAtEntryAndUrgencyAndInclusiveAtClearance() {
    assertThat(policy.alertOpen(false, 12)).isFalse();
    assertThat(policy.alertOpen(false, 11)).isTrue();
    assertThat(policy.alertOpen(true, 12)).isTrue();
    assertThat(policy.alertOpen(true, 23)).isTrue();
    assertThat(policy.alertOpen(true, 24)).isFalse();
    assertThat(policy.priority(6)).isEqualTo(4);
    assertThat(policy.priority(5)).isEqualTo(2);
    assertThat(Policy.fromPercentages(61, 25, 10, 20, 40)).isEqualTo(new Policy(7, 13, 25));
  }

  @Test
  void reservationsAreCountedOnceAndTargetsUseBaseOnlyForDelta() {
    assertThat(DemandRules.netGap(22, 14, 0, 8)).isZero();
    assertThat(DemandRules.netGap(22, 14, 2, 8)).isEqualTo(2);
    assertThat(DemandRules.target(24, 60, "ABSOLUTE", 22)).isEqualTo(22);
    assertThat(DemandRules.target(24, 60, "DELTA", 2)).isEqualTo(26);
  }

  @Test
  void cooldownBlocksNewAlertsUntilTheExactExpiryAndRetainsAnExistingAlert() {
    var finish = LocalDateTime.of(2026, 12, 21, 0, 0);
    var cleared =
        new RealtimeAlert(true, 1, null)
            .afterTask(finish, finish, 10)
            .observe(policy, 24, finish, 10);
    assertThat(cleared.observe(policy, 5, finish.plusMinutes(9), 10).open()).isFalse();
    var reopened = cleared.observe(policy, 5, finish.plusMinutes(10), 10).nextCycle();
    assertThat(reopened).isEqualTo(new RealtimeAlert(true, 2, null));
    var open = new RealtimeAlert(true, 1, finish.plusMinutes(10));
    assertThat(open.observe(policy, 23, finish.plusMinutes(9), 10)).isEqualTo(open);
    // 任务 08:00 结束后库存维持在 23 直到 08:10 解除告警，不得重新开启额外 10 分钟冷却
    var clearedAtExpiry = open.observe(policy, 24, finish.plusMinutes(10), 10);
    assertThat(clearedAtExpiry.open()).isFalse();
    assertThat(clearedAtExpiry.cooldownUntil()).isEqualTo(finish.plusMinutes(10));
    assertThat(clearedAtExpiry.observe(policy, 5, finish.plusMinutes(11), 10).open()).isTrue();
  }

  @Test
  void campusMondayWindowStartsOnSundayAndUrgencyUpgradesAtTenMinutes() {
    var date = LocalDate.of(2026, 12, 21);
    var startUtc = LocalDateTime.of(2026, 12, 20, 15, 45);
    var time = LocalTime.of(0, 15);
    assertThat(EventWindow.active(3, time, 1, startUtc.minusSeconds(1))).isEmpty();
    var window = EventWindow.active(3, time, 1, startUtc).orElseThrow();
    assertThat(window.localDate()).isEqualTo(date);
    assertThat(window)
        .isEqualTo(EventWindow.active(3, time, 1, startUtc.plusMinutes(20)).orElseThrow());
    assertThat(window.priority(startUtc.plusMinutes(19))).isEqualTo(3);
    assertThat(window.priority(startUtc.plusMinutes(20))).isEqualTo(1);
    assertThat(EventWindow.active(3, time, 1, window.deadline())).isEmpty();
    assertThat(EventWindow.active(3, time, 64, startUtc)).isEmpty();
  }
}
