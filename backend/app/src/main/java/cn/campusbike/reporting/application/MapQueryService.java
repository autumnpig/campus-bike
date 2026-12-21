package cn.campusbike.reporting.application;

import cn.campusbike.campus.domain.ScenarioCatalog;
import cn.campusbike.http.ApiException;
import cn.campusbike.http.ErrorCode;
import cn.campusbike.simulation.persistence.SimulationRunEntity;
import cn.campusbike.simulation.persistence.SimulationRunMapper;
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
 * 渲染。归档轮次返回同一静态路网，并以请求轮次编号作为 {@code roundId}。
 */
@Service
public class MapQueryService {
  private final ScenarioCatalog catalog;
  private final SimulationRunMapper runs;
  private final JdbcTemplate jdbc;

  public MapQueryService(ScenarioCatalog catalog, SimulationRunMapper runs, JdbcTemplate jdbc) {
    this.catalog = catalog;
    this.runs = runs;
    this.jdbc = jdbc;
  }

  /** 读取指定轮次（默认活动轮次）的离线校园地图数据。 */
  @Transactional(readOnly = true)
  public CampusMapView campusMap(Long roundId) {
    SimulationRunEntity run = resolveRun(roundId);
    Map<String, Long> stationIdByCode = new HashMap<>();
    jdbc.query(
        "SELECT id, code FROM station",
        resultSet -> {
          stationIdByCode.put(resultSet.getString("code"), resultSet.getLong("id"));
        });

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
      nodes.add(
          new MapNodeView(
              station.code(), "STATION", station.name(), station.area(), station.x(), station.y()));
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
      stations.add(
          new MapStationRefView(
              Long.toString(stationId),
              station.code(),
              station.name(),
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
        catalog.scenarioVersion(),
        catalog.widthM(),
        catalog.heightM(),
        areas,
        List.copyOf(nodes),
        edges,
        stations,
        List.copyOf(buildings));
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
