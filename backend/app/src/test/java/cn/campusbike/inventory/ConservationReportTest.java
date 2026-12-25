package cn.campusbike.inventory;

import static org.assertj.core.api.Assertions.assertThat;

import cn.campusbike.inventory.domain.ConservationReport;
import cn.campusbike.inventory.domain.InventoryInvariantValidator;
import java.util.List;
import org.junit.jupiter.api.Test;

class ConservationReportTest {
  @Test
  void ternaryIdentityHoldsWhenStationRidingAndInTransitSumToExpectedTotal() {
    var report = new ConservationReport(24, 1440, 690, 5, 25, 720, 720, true, List.of());
    assertThat(report.valid()).isTrue();
    assertThat(report.atStation() + report.riding() + report.inTransit()).isEqualTo(720);
    assertThat(InventoryInvariantValidator.conserved(690, 5, 25, 720)).isTrue();
    assertThat(InventoryInvariantValidator.conserved(690, 5, 24, 720)).isFalse();
  }

  @Test
  void legacyConstructorTreatsRidingAsZeroAndDetectsBrokenConservation() {
    var ok = new ConservationReport(24, 1440, 720, 0, List.of());
    assertThat(ok.riding()).isZero();
    assertThat(ok.expectedTotal()).isEqualTo(720);
    assertThat(ok.conserved()).isTrue();
    assertThat(ok.total()).isEqualTo(720);
    assertThat(ok.valid()).isTrue();

    var broken = new ConservationReport(24, 1440, 719, 0, List.of());
    assertThat(broken.conserved()).isFalse();
    assertThat(broken.valid()).isFalse();
  }
}
