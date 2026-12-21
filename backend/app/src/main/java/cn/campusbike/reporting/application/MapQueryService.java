package cn.campusbike.reporting.application;

import cn.campusbike.campus.domain.ScenarioCatalog;
import cn.campusbike.http.ApiException;
import cn.campusbike.http.ErrorCode;
import cn.campusbike.simulation.persistence.SimulationRunEntity;
import cn.campusbike.simulation.persistence.SimulationRunMapper;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 离线校园地图只读组装。
 *
 * <p>地图节点、建筑、路口、车库、有向边与区域完全取自版本化 {@link ScenarioCatalog}，站点数据库编号按站点编码关联，前端无需联网即可用 SVG
 * 渲染。活动轮次反映线上站点名称，归档轮次优先从冻结 {@code scene_snapshot} 还原历史站点名称并返回轮次自身 {@code scene_version}。
 */
@Service
public class MapQueryService {
  private final ScenarioCatalog catalog;
  private final SimulationRunMapper runs;
  private final JdbcTemplate jdbc;
  private final ObjectMapper json;

  public MapQueryService(
      ScenarioCatalog catalog, SimulationRunMapper runs, JdbcTemplate jdbc, ObjectMapper json) {
    this.catalog = catalog;
    this.runs = runs;
    this.jdbc = jdbc;
    this.json = json;
  }

  /** 读取指定轮次（默认活动轮次）的离线校园地图数据。 */
  @Transactional(readOnly = true)
  public CampusMapView campusMap(Long roundId) {
    SimulationRunEntity run = resolveRun(roundId);
    Map<String, Long> stationIdByCode = new HashMap<>();
    Map<String, String> liveNameByCode = new HashMap<>();
    jdbc.query(
        "SELECT id, code, name FROM station",
        resultSet -> {
          String code = resultSet.getString("code");
          stationIdByCode.put(code, resultSet.getLong("id"));
          liveNameByCode.put(code, resultSet.getString("name"));
        });
    Map<String, String> frozenNameByCode =
        run.activeSlot() == null ? parseFrozenStationNames(run.sceneSnapshot()) : Map.of();

    Map<String, String> areaByStationCode = new HashMap<>();
    for (ScenarioCatalog.Station station : catalog.stations()) {
      areaByStationCode.put(station.code(), station.area());
    }
    Map<String, String> buildingCodeByStationCode = new HashMap<>();
    for (ScenarioCatalog.Building building : catalog.buildings()) {
      buildingCodeByStationCode.putIfAbsent(building.stationCode(), building.code());
    }

    List<MapNodeView> nodes = new ArrayList<>();
    List<MapNodeView> buildings = new ArrayList<>();
    List<MapStationRefView> stations = new ArrayList<>();
    for (ScenarioCatalog.Station station : catalog.stations()) {
      String stationName = resolveStationName(station, frozenNameByCode, liveNameByCode);
      nodes.add(
          new MapNodeView(
              station.code(), "STATION", stationName, station.area(), station.x(), station.y()));
    }
    for (ScenarioCatalog.Building building : catalog.buildings()) {
      MapNodeView view =
          new MapNodeView(
              building.code(),
              "BUILDING",
              building.name(),
              areaByStationCode.get(building.stationCode()),
              building.x(),
              building.y());
      nodes.add(view);
      buildings.add(view);
    }
    for (ScenarioCatalog.Junction junction : catalog.junctions()) {
      nodes.add(
          new MapNodeView(
              junction.code(), "JUNCTION", junction.name(), null, junction.x(), junction.y()));
    }
    for (ScenarioCatalog.Depot depot : catalog.depots()) {
      nodes.add(new MapNodeView(depot.code(), "DEPOT", depot.name(), null, depot.x(), depot.y()));
    }
    for (ScenarioCatalog.Station station : catalog.stations()) {
      Long stationId = stationIdByCode.get(station.code());
      if (stationId == null) {
        throw new ApiException(ErrorCode.NOT_FOUND, "站点尚未初始化: " + station.code());
      }
      String buildingCode = buildingCodeByStationCode.get(station.code());
      if (buildingCode == null) {
        throw new IllegalStateException("标准场景缺少站点建筑: " + station.code());
      }
      String stationName = resolveStationName(station, frozenNameByCode, liveNameByCode);
      stations.add(
          new MapStationRefView(
              Long.toString(stationId),
              station.code(),
              stationName,
              station.area(),
              station.code(),
              buildingCode));
    }

    List<MapAreaView> areas =
        catalog.areas().stream()
            .map(
                area ->
                    new MapAreaView(
                        area.code(),
                        area.name(),
                        area.xMinM(),
                        area.xMaxExclusiveM(),
                        area.yMinM(),
                        area.yMaxM()))
            .toList();
    List<MapEdgeView> edges =
        catalog.edges().stream()
            .map(edge -> new MapEdgeView(edge.from(), edge.to(), edge.lengthM(), edge.kind()))
            .toList();

    return new CampusMapView(
        Long.toString(run.id()),
        run.sceneVersion(),
        catalog.widthM(),
        catalog.heightM(),
        areas,
        List.copyOf(nodes),
        edges,
        stations,
        List.copyOf(buildings));
  }

  private String resolveStationName(
      ScenarioCatalog.Station spec,
      Map<String, String> frozenNameByCode,
      Map<String, String> liveNameByCode) {
    String frozen = frozenNameByCode.get(spec.code());
    if (frozen != null && !frozen.isBlank()) {
      return frozen;
    }
    String live = liveNameByCode.get(spec.code());
    if (live != null && !live.isBlank()) {
      return live;
    }
    return spec.name();
  }

  private Map<String, String> parseFrozenStationNames(String rawSnapshot) {
    if (rawSnapshot == null || rawSnapshot.isBlank()) {
      return Map.of();
    }
    try {
      JsonNode root = json.readTree(rawSnapshot);
      JsonNode stationNodes = root.path("stations");
      if (!stationNodes.isArray()) {
        return Map.of();
      }
      Map<String, String> result = new HashMap<>();
      for (JsonNode node : stationNodes) {
        String code = node.path("code").asText(null);
        String name = node.path("name").asText(null);
        if (code != null && !code.isBlank() && name != null && !name.isBlank()) {
          result.put(code, name);
        }
      }
      return result;
    } catch (JsonProcessingException ignored) {
      return Map.of();
    }
  }

  private SimulationRunEntity resolveRun(Long roundId) {
    if (roundId == null) {
      SimulationRunEntity active = runs.findActive();
      if (active == null) {
        throw new ApiException(ErrorCode.NOT_FOUND, "当前没有活动的仿真轮次");
      }
      return active;
    }
    SimulationRunEntity run = runs.findById(roundId);
    if (run == null) {
      throw new ApiException(ErrorCode.NOT_FOUND, "仿真轮次不存在");
    }
    return run;
  }

  public record CampusMapView(
      String roundId,
      String scenarioVersion,
      int widthM,
      int heightM,
      List<MapAreaView> areas,
      List<MapNodeView> nodes,
      List<MapEdgeView> edges,
      List<MapStationRefView> stations,
      List<MapNodeView> buildings) {}

  public record MapAreaView(String code, String name, int xMin, int xMax, int yMin, int yMax) {}

  public record MapNodeView(String id, String type, String name, String area, int x, int y) {}

  public record MapEdgeView(String from, String to, int lengthM, String roadType) {}

  public record MapStationRefView(
      String stationId, String code, String name, String area, String nodeId, String buildingId) {}
}
