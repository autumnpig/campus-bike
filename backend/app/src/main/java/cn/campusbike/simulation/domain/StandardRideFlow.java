package cn.campusbike.simulation.domain;

import cn.campusbike.campus.domain.ScenarioCatalog;
import cn.campusbike.simulation.domain.InventorySource.Minute;
import cn.campusbike.simulation.domain.InventorySource.Ride;
import cn.campusbike.simulation.domain.InventorySource.Snapshot;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

public final class StandardRideFlow {
  public static final int SECONDS_PER_MINUTE = 60;
  private static final int SEQUENCE_LENGTH = 10;
  private static final int CROSS_AREA_THRESHOLD = 8;
  private static final List<String> AREAS = List.of("WEST", "CENTRAL", "EAST");

  private final ScenarioCatalog catalog;
  private final ZoneId zone;
  private final List<Window> windows;
  private final Map<StationPosition, String> stationCodes;
  private final Map<String, ScenarioCatalog.Station> stations;

  public StandardRideFlow(ScenarioCatalog catalog) {
    this.catalog = catalog;
    zone = ZoneId.of(catalog.timezone());
    windows = catalog.rideProfiles().stream().map(Window::new).toList();
    stationCodes =
        catalog.stations().stream()
            .collect(
                Collectors.toUnmodifiableMap(
                    station -> new StationPosition(station.area(), station.k()),
                    ScenarioCatalog.Station::code));
    stations =
        catalog.stations().stream()
            .collect(
                Collectors.toUnmodifiableMap(ScenarioCatalog.Station::code, Function.identity()));
  }

  public Minute minute(long seed, Instant simAt, long cursorNo) {
    var local = simAt.atZone(zone);
    if (local.getDayOfWeek().getValue() > DayOfWeek.FRIDAY.getValue()) {
      return new Minute(simAt, cursorNo, List.of());
    }
    for (var window : windows) {
      var time = local.toLocalTime();
      if (!time.isBefore(window.start()) && time.isBefore(window.end())) {
        int minuteOffset = (int) ChronoUnit.MINUTES.between(window.start(), time);
        return new Minute(simAt, cursorNo, rides(window.profile(), seed, minuteOffset));
      }
    }
    return new Minute(simAt, cursorNo, List.of());
  }

  public Snapshot initialSnapshot(Instant startAt) {
    if (!startAt.equals(startAt.truncatedTo(ChronoUnit.MINUTES))) {
      throw new IllegalArgumentException("仿真起点必须为整分钟");
    }
    var onHand = new HashMap<String, Integer>();
    stations.forEach((code, station) -> onHand.put(code, station.initialBikes()));
    var midnight = startAt.atZone(zone).toLocalDate().atStartOfDay(zone).toInstant();
    for (var simAt = midnight;
        simAt.isBefore(startAt);
        simAt = simAt.plusSeconds(SECONDS_PER_MINUTE)) {
      for (var ride : minute(catalog.seed(), simAt, 0).rides()) {
        var origin = ride.fromStationCode();
        var destination = ride.toStationCode();
        if (onHand.get(origin) > 0
            && onHand.get(destination) < stations.get(destination).capacity()) {
          onHand.put(origin, onHand.get(origin) - 1);
          onHand.put(destination, onHand.get(destination) + 1);
        }
      }
    }
    return new Snapshot(startAt, onHand);
  }

  private List<Ride> rides(ScenarioCatalog.RideProfile profile, long seed, int minuteOffset) {
    int seedOffset = Math.floorMod(seed, SEQUENCE_LENGTH);
    int profileIndex = profile.index();
    int destinationIndex =
        (seedOffset + 7 * minuteOffset + 3 * profileIndex + minuteOffset / SEQUENCE_LENGTH)
            % SEQUENCE_LENGTH;
    boolean crossesArea =
        (seedOffset + 7 * minuteOffset + profileIndex) % SEQUENCE_LENGTH >= CROSS_AREA_THRESHOLD;
    int destinationPosition = position(profile.destinationSequence(), destinationIndex);
    var rides = new ArrayList<Ride>(AREAS.size());
    for (int area = 0; area < AREAS.size(); area++) {
      int originIndex = (seedOffset + 3 * minuteOffset + area + 7 * profileIndex) % SEQUENCE_LENGTH;
      int originPosition = position(profile.originSequence(), originIndex);
      int destinationArea = crossesArea ? (area + 1) % AREAS.size() : area;
      rides.add(
          new Ride(
              stationCode(area, originPosition),
              stationCode(destinationArea, destinationPosition)));
    }
    return rides;
  }

  private String stationCode(int area, int position) {
    return stationCodes.get(new StationPosition(AREAS.get(area), position));
  }

  private static int position(String sequence, int index) {
    return Character.digit(sequence.charAt(index), 10);
  }

  private record StationPosition(String area, int position) {}

  private record Window(ScenarioCatalog.RideProfile profile, LocalTime start, LocalTime end) {
    Window(ScenarioCatalog.RideProfile profile) {
      this(
          profile,
          LocalTime.parse(profile.startLocalTime()),
          LocalTime.parse(profile.endLocalTime()));
    }
  }
}
