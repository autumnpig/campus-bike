package cn.campusbike.algorithm;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import cn.campusbike.algorithm.ShortestPathSolver.DistanceMatrix;
import cn.campusbike.algorithm.ShortestPathSolver.ShortestPath;
import cn.campusbike.config.ScenarioCatalog;
import java.util.List;
import org.junit.jupiter.api.Test;

/** 验证 Dijkstra 最短路径算法与 24 站全源距离矩阵的正确性与确定性。 */
class ShortestPathSolverTest {

  @Test
  void shouldSolveAll24CampusStationsSymmetrically() {
    ScenarioCatalog catalog = ScenarioCatalog.loadStandard();
    assertEquals(24, catalog.stations().size());

    RoadGraph graph = catalog.buildRoadGraph();
    DistanceMatrix matrix = ShortestPathSolver.solve(graph);

    List<String> stationCodes = catalog.stations().stream().map(ScenarioCatalog.StationSpec::code).toList();
    for (String from : stationCodes) {
      assertEquals(0L, matrix.distanceM(from, from).orElseThrow());
      for (String to : stationCodes) {
        ShortestPath forward = matrix.path(from, to).orElseThrow();
        ShortestPath backward = matrix.path(to, from).orElseThrow();
        assertEquals(forward.distanceM(), backward.distanceM(), from + " <-> " + to);
        assertEquals(from, forward.nodeIds().getFirst());
        assertEquals(to, forward.nodeIds().getLast());
        long edgeSum = forward.edgeLengthsM().stream().mapToLong(Integer::longValue).sum();
        assertEquals(forward.distanceM(), edgeSum);
      }
    }

    // 校验 3 个调度车库到全部 24 站 100% 连通
    for (var depot : catalog.depots()) {
      for (String station : stationCodes) {
        assertTrue(matrix.path(depot.code(), station).isPresent(), depot.code() + " -> " + station);
      }
    }

    // 防绕路回归：东苑东门(S24) -> 硕园(S18) 应走正气路直行过桥，而非绕行行政楼南侧
    ShortestPath eastGateToShuoyuan = matrix.path("S24", "S18").orElseThrow();
    assertTrue(
        eastGateToShuoyuan.distanceM() <= 680L,
        "S24->S18 应沿正气路直行，实际距离过长: " + eastGateToShuoyuan.distanceM() + "m");
  }

  @Test
  void shouldBreakEqualLengthTiesLexicographically() {
    RoadGraph diamond =
        new RoadGraph(
            List.of("A", "B", "C", "D"),
            List.of(
                new RoadGraph.DirectedEdge("A", "C", 100),
                new RoadGraph.DirectedEdge("C", "D", 100),
                new RoadGraph.DirectedEdge("A", "B", 100),
                new RoadGraph.DirectedEdge("B", "D", 100)));

    DistanceMatrix matrix = ShortestPathSolver.solve(diamond);
    ShortestPath path = matrix.path("A", "D").orElseThrow();
    assertEquals(200L, path.distanceM());
    assertEquals(List.of("A", "B", "D"), path.nodeIds());
  }
}
