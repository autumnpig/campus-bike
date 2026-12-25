package cn.campusbike.dispatch;

import static org.assertj.core.api.Assertions.assertThat;

import cn.campusbike.dispatch.domain.DemandRules;
import cn.campusbike.dispatch.domain.DemandRules.Policy;
import cn.campusbike.dispatch.domain.DemandRules.ReservedInEta;
import cn.campusbike.dispatch.domain.EventWindow;
import cn.campusbike.dispatch.domain.FailureReasonText;
import cn.campusbike.dispatch.domain.RealtimeAlert;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.List;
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

  @Test
  void etaAwareGapSplitsOnTimeAndLateReservationsPerDeadline() {
    var due = LocalDateTime.of(2026, 12, 21, 8, 0);
    var reservations =
        List.of(
            new ReservedInEta(due.minusMinutes(5), 7), new ReservedInEta(due.plusMinutes(1), 5));
    var split = DemandRules.splitReservations(due, reservations);
    assertThat(split.onTimeReservedIn()).isEqualTo(7);
    assertThat(split.lateReservedIn()).isEqualTo(5);
    // 基础缺口 20（target 24 - onHand 4），预约 12 中按时 7、迟到 5 → 截止前剩余缺口 13。
    var gap = DemandRules.deadlineGap(24, 4, 0, 60, due, reservations);
    assertThat(gap.onTimeReservedIn()).isEqualTo(7);
    assertThat(gap.lateReservedIn()).isEqualTo(5);
    assertThat(gap.reservedIn()).isEqualTo(12);
    assertThat(gap.remainingGap()).isEqualTo(13);
    assertThat(gap.postDeadlineOverflowRisk()).isFalse();
    assertThat(DemandRules.netGap(24, 4, 0, 12)).isEqualTo(8);

    // 按时 12 / 迟到 5，基础缺口 25 → 剩余缺口 13。
    var second = DemandRules.deadlineGap(25, 0, 0, 60, 12, 5);
    assertThat(second.onTimeReservedIn()).isEqualTo(12);
    assertThat(second.lateReservedIn()).isEqualTo(5);
    assertThat(second.remainingGap()).isEqualTo(13);

    // dueAt 为空或 eta 为空/恰等于截止时刻均按按时处理，保持旧口径。
    assertThat(DemandRules.splitReservations(null, reservations).onTimeReservedIn()).isEqualTo(12);
    assertThat(
            DemandRules.splitReservations(
                due, List.of(new ReservedInEta(null, 3), new ReservedInEta(due, 4))))
        .isEqualTo(new DemandRules.ReservationSplit(7, 0));
  }

  @Test
  void lateArrivalsAfterNewDispatchCanTriggerPostDeadlineOverflowRisk() {
    var due = LocalDateTime.of(2026, 12, 21, 8, 0);
    // target 56, onHand 40, 按时 4 + 迟到 10 → 剩余缺口 12；最终 40 + 4 + 10 + 12 = 66 > 60。
    var gap = DemandRules.deadlineGap(56, 40, 0, 60, 4, 10);
    assertThat(gap.remainingGap()).isEqualTo(12);
    assertThat(gap.postDeadlineOverflowRisk()).isTrue();
    assertThat(gap.projectedOverflow()).isEqualTo(6);
  }

  @Test
  void donorSupplyDeductsUpcomingBorrowReserve() {
    assertThat(DemandRules.availableSupply(24, 40, 2)).isEqualTo(14);
    assertThat(DemandRules.availableSupply(24, 40, 2, 5)).isEqualTo(9);
    assertThat(DemandRules.availableSupply(24, 30, 0, 10)).isZero();
  }

  @Test
  void failureReasonTextAndOvertimeExplain3003Readably() {
    assertThat(FailureReasonText.of(3003)).isEqualTo("剩余时间不足，无法按期完成运输");
    assertThat(FailureReasonText.of(3001)).contains("不足");
    assertThat(FailureReasonText.of(0)).isNull();
    assertThat(
            FailureReasonText.overtimeMinutes(
                Instant.parse("2026-12-21T08:02:00Z"), Instant.parse("2026-12-21T08:00:00Z")))
        .isEqualTo(2);
    assertThat(
            FailureReasonText.overtimeMinutes(
                Instant.parse("2026-12-21T08:02:01Z"), Instant.parse("2026-12-21T08:00:00Z")))
        .isEqualTo(3);
    assertThat(
            FailureReasonText.overtimeMinutes(
                Instant.parse("2026-12-21T07:59:00Z"), Instant.parse("2026-12-21T08:00:00Z")))
        .isZero();
  }
}
