package cn.campusbike.dispatch.application;

import cn.campusbike.campus.domain.ScenarioCatalog;
import cn.campusbike.planner.graph.DirectedEdge;
import cn.campusbike.planner.graph.DistanceMatrix;
import cn.campusbike.planner.graph.RoadGraph;
import cn.campusbike.planner.graph.ShortestPathSolver;
import java.util.HashSet;
import org.springframework.stereotype.Component;

@Component
class CampusRoadMatrixProvider {
  private final String scenarioVersion;
  private final DistanceMatrix distances;

  CampusRoadMatrixProvider(ScenarioCatalog catalog) {
    scenarioVersion = catalog.scenarioVersion();
    var nodes = new HashSet<String>();
    catalog.stations().forEach(station -> nodes.add(station.code()));
    catalog.buildings().forEach(building -> nodes.add(building.code()));
    catalog.junctions().forEach(junction -> nodes.add(junction.code()));
    catalog.depots().forEach(depot -> nodes.add(depot.code()));
    var edges =
        catalog.edges().stream()
            .map(edge -> new DirectedEdge(edge.from(), edge.to(), edge.lengthM()))
            .toList();
    distances = ShortestPathSolver.solve(new RoadGraph(nodes, edges));
  }

  DistanceMatrix distances(String version) {
    if (!scenarioVersion.equals(version)) {
      throw new IllegalStateException("当前轮次使用未加载的路网版本 " + version);
    }
    return distances;
  }
}
