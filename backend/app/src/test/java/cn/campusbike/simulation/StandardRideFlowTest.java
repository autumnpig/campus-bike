package cn.campusbike.simulation;

import static org.assertj.core.api.Assertions.assertThat;

import cn.campusbike.campus.domain.ScenarioCatalog;
import cn.campusbike.simulation.domain.StandardRideFlow;
import java.time.Instant;
import org.junit.jupiter.api.Test;

class StandardRideFlowTest {
  private final ScenarioCatalog catalog = ScenarioCatalog.loadStandard();
  private final StandardRideFlow flow = new StandardRideFlow(catalog);

  @Test
  void usesCampusTimeAndWestCentralEastOrder() {
    var minute = flow.minute(catalog.seed(), Instant.parse("2026-12-20T23:40:00Z"), 42);
    assertThat(minute.cursorNo()).isEqualTo(42);
    assertThat(minute.rides())
        .extracting(ride -> ride.fromStationCode() + ":" + ride.toStationCode())
        .containsExactly("S01:S12", "S10:S20", "S18:S04");
    assertThat(flow.minute(catalog.seed(), Instant.parse("2026-12-21T00:10:00Z"), 72).rides())
        .isEmpty();
    assertThat(flow.minute(catalog.seed(), Instant.parse("2026-12-19T23:40:00Z"), 42).rides())
        .isEmpty();
  }

  @Test
  void snapshotExcludesItsOwnMinuteAndPreservesZeroBalances() {
    var start = Instant.parse("2026-12-20T23:40:00Z");
    assertThat(flow.initialSnapshot(start).onHandByStationCode()).containsEntry("S01", 44);
    assertThat(flow.initialSnapshot(start.plusSeconds(60)).onHandByStationCode())
        .containsEntry("S01", 43)
        .containsEntry("S12", 31);
    var later = flow.initialSnapshot(Instant.parse("2026-12-21T00:10:00Z"));
    assertThat(later.onHandByStationCode()).containsEntry("S02", 0);
    assertThat(later.onHandByStationCode().values().stream().mapToInt(Integer::intValue).sum())
        .isEqualTo(720);
  }
}
