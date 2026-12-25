package cn.campusbike.experiment;

import static org.assertj.core.api.Assertions.assertThat;

import cn.campusbike.campus.domain.ScenarioCatalog;
import org.junit.jupiter.api.Test;

class ExperimentComparisonServiceTest {
  private final ScenarioCatalog catalog = ScenarioCatalog.loadStandard();

  @Test
  void threeScenariosShareConditionsAndStayConservedWithSameSeed() {
    var service = new ExperimentComparisonService(catalog);
    var first = service.compare(null, null, null);
    var second = service.compare(null, null, null);

    assertThat(first).isEqualTo(second);
    assertThat(service.latest()).isEqualTo(first);
    assertThat(first.conditions().initialBikesTotal()).isEqualTo(720);
    assertThat(first.conditions().windowMinutes()).isEqualTo(60);
    assertThat(first.conditions().truckCount()).isEqualTo(3);
    assertThat(first.conditions().truckCapacityTotal()).isEqualTo(60);
    assertThat(first.scenarios())
        .extracting(ExperimentComparisonService.ScenarioSummary::key)
        .containsExactly("NO_DISPATCH", "FIXED_REBALANCE", "AUTO_DISPATCH");
    for (var scenario : first.scenarios()) {
      assertThat(scenario.finalAtStation() + scenario.finalInTransit()).isEqualTo(720);
      assertThat(scenario.stations()).hasSize(24);
    }
    var noDispatch = first.scenarios().get(0);
    var fixed = first.scenarios().get(1);
    var auto = first.scenarios().get(2);
    assertThat(noDispatch.relocatedBikes()).isZero();
    assertThat(noDispatch.truckDistanceMeters()).isZero();
    assertThat(auto.relocatedBikes()).isGreaterThan(0);
    assertThat(auto.truckDistanceMeters()).isGreaterThan(0);
    assertThat(first.stations()).hasSize(24);
    assertThat(first.limitationsNote())
        .contains("固定搬运与自动算法分别统计")
        .contains("不宣称全局最优")
        .contains("未改善站点")
        .contains("运力受限");
    // 固定搬运与自动调度单独统计，且自动调度在窗口内应优于无调度。
    assertThat(auto.shortageMinutes()).isLessThanOrEqualTo(noDispatch.shortageMinutes());
    assertThat(fixed.relocatedBikes()).isGreaterThan(0);
  }

  @Test
  void explicitWindowAndSeedAreDeterministic() {
    var service = new ExperimentComparisonService(catalog);
    var a = service.compare(20261219L, "07:30", "08:00");
    var b = new ExperimentComparisonService(catalog).compare(20261219L, "07:30", "08:00");
    assertThat(a).isEqualTo(b);
    assertThat(a.conditions().windowMinutes()).isEqualTo(30);
    assertThat(a.conditions().windowStart()).isEqualTo("2026-12-20T23:30:00Z");
    assertThat(a.conditions().windowEnd()).isEqualTo("2026-12-21T00:00:00Z");
  }
}
