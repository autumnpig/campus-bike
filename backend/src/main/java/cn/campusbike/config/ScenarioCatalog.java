package cn.campusbike.config;

import cn.campusbike.algorithm.RoadGraph;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;

/** 南信大浦口校区标准场景数据目录（从 classpath:/scenarios/nuist-pukou-v1.json 加载）。 */
public record ScenarioCatalog(
    String scenarioVersion,
    long seed,
    String timezone,
    String defaultStartAt,
    int widthM,
    int heightM,
    List<AreaSpec> areas,
    List<StationSpec> stations,
    List<BuildingSpec> buildings,
    List<JunctionSpec> junctions,
    List<DepotSpec> depots,
    List<TruckSpec> trucks,
    List<EdgeSpec> edges,
    List<EventSpec> events,
    List<RideProfileSpec> rideProfiles) {

  public static final int EXPECTED_TOTAL_BIKES = 720;
  private static final String STANDARD_PATH = "/scenarios/nuist-pukou-v1.json";

  public static ScenarioCatalog loadStandard() {
    try (InputStream in = ScenarioCatalog.class.getResourceAsStream(STANDARD_PATH)) {
      if (in == null) {
        throw new IllegalStateException("场景配置文件缺失: " + STANDARD_PATH);
      }
      return new ObjectMapper().readValue(in, ScenarioCatalog.class);
    } catch (IOException e) {
      throw new IllegalStateException("解析场景配置文件失败", e);
    }
  }

  /** 将全部站点、建筑、路口、车库与有向边构造成路网图。 */
  public RoadGraph buildRoadGraph() {
    List<String> nodeIds = new ArrayList<>();
    stations.forEach(s -> nodeIds.add(s.code()));
    buildings.forEach(b -> nodeIds.add(b.code()));
    junctions.forEach(j -> nodeIds.add(j.code()));
    depots.forEach(d -> nodeIds.add(d.code()));

    List<RoadGraph.DirectedEdge> directedEdges =
        edges.stream()
            .map(e -> new RoadGraph.DirectedEdge(e.from(), e.to(), e.lengthM()))
            .toList();
    return new RoadGraph(nodeIds, directedEdges);
  }

  public record AreaSpec(
      String code, String name, int xMinM, int xMaxExclusiveM, int yMinM, int yMaxM) {}

  public record StationSpec(
      String code,
      String area,
      int k,
      String name,
      int x,
      int y,
      int capacity,
      int baseTarget,
      int initialBikes,
      String junctionCode) {}

  public record BuildingSpec(String code, String stationCode, String name, int x, int y) {}

  public record JunctionSpec(String code, String name, int x, int y) {}

  public record DepotSpec(String code, String name, String junctionCode, int x, int y) {}

  public record TruckSpec(String code, String area, String depotCode, int capacity) {}

  public record EdgeSpec(String from, String to, String kind, String name, int lengthM) {}

  public record EventSpec(
      String code,
      String name,
      String kind,
      String deadlineLocalTime,
      int effectiveLeadMinutes,
      List<Integer> weekdays,
      List<EventTargetSpec> targets) {}

  public record EventTargetSpec(
      String stationCode, String targetMode, int targetValue, String direction, String rationale) {}

  public record RideProfileSpec(
      int index,
      String startLocalTime,
      String endLocalTime,
      int requestsPerArea,
      String originSequence,
      String destinationSequence,
      String mainDirection) {}
}
