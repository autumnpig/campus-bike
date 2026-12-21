package cn.campusbike.planner.graph;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.OptionalLong;
import org.junit.jupiter.api.Test;

class ShortestPathTest {
  @Test
  void computesDirectedDistancesAndMarksUnreachablePairs() {
    RoadGraph graph =
        new RoadGraph(
            List.of("A", "B", "C", "D"),
            List.of(
                new DirectedEdge("A", "B", 900),
                new DirectedEdge("A", "C", 300),
                new DirectedEdge("C", "B", 400)));

    DistanceMatrix matrix = ShortestPathSolver.solve(graph);

    assertEquals(OptionalLong.of(700), matrix.distanceM("A", "B"));
    assertEquals(
        new ShortestPath(List.of("A", "C", "B"), List.of(300, 400), 700),
        matrix.path("A", "B").orElseThrow());
    assertEquals(OptionalLong.of(400), matrix.distanceM("C", "B"));
    assertTrue(matrix.path("B", "A").isEmpty());
    assertTrue(matrix.distanceM("B", "A").isEmpty());
    assertTrue(matrix.path("A", "D").isEmpty());
    assertEquals(OptionalLong.of(0), matrix.distanceM("B", "B"));
    assertEquals(new ShortestPath(List.of("B"), List.of(), 0), matrix.path("B", "B").orElseThrow());
    assertThrows(IllegalArgumentException.class, () -> matrix.path("unknown", "B"));
    assertThrows(IllegalArgumentException.class, () -> matrix.distanceM("A", "unknown"));
  }

  @Test
  void comparesCompleteRoutesEvenWhenTheLexicographicWinnerIsDiscoveredLater() {
    RoadGraph graph =
        new RoadGraph(
            List.of("S", "A", "B", "C", "Y", "T", "U"),
            List.of(
                new DirectedEdge("S", "A", 1),
                new DirectedEdge("A", "C", 3),
                new DirectedEdge("C", "T", 2),
                new DirectedEdge("A", "B", 2),
                new DirectedEdge("B", "Y", 2),
                new DirectedEdge("Y", "T", 1),
                new DirectedEdge("T", "U", 2),
                new DirectedEdge("U", "S", 1)));

    DistanceMatrix matrix = ShortestPathSolver.solve(graph);

    assertEquals(
        new ShortestPath(List.of("S", "A", "B", "Y", "T"), List.of(1, 2, 2, 1), 6),
        matrix.path("S", "T").orElseThrow());
    assertEquals(
        new ShortestPath(List.of("S", "A", "B", "Y", "T", "U"), List.of(1, 2, 2, 1, 2), 8),
        matrix.path("S", "U").orElseThrow());
  }

  @Test
  void comparesDirectAndMultihopRoutesAtEqualDistance() {
    RoadGraph graph =
        new RoadGraph(
            List.of("A", "B", "C"),
            List.of(
                new DirectedEdge("A", "C", 2),
                new DirectedEdge("A", "B", 1),
                new DirectedEdge("B", "C", 1)));

    assertEquals(
        new ShortestPath(List.of("A", "B", "C"), List.of(1, 1), 2),
        ShortestPathSolver.solve(graph).path("A", "C").orElseThrow());
  }

  @Test
  void rejectsEmptyAndMalformedNodeSets() {
    assertThrows(IllegalArgumentException.class, () -> new RoadGraph(List.of(), List.of()));
    assertThrows(IllegalArgumentException.class, () -> new RoadGraph(List.of(""), List.of()));
    assertThrows(IllegalArgumentException.class, () -> new RoadGraph(List.of(" \t"), List.of()));
    assertThrows(
        IllegalArgumentException.class, () -> new RoadGraph(Arrays.asList("A", null), List.of()));
    assertThrows(IllegalArgumentException.class, () -> new RoadGraph(List.of("A", "A"), List.of()));
  }

  @Test
  void rejectsInvalidRoads() {
    assertThrows(IllegalArgumentException.class, () -> new DirectedEdge("A", "B", -1));
    assertThrows(IllegalArgumentException.class, () -> new DirectedEdge("A", "B", 0));
    assertThrows(IllegalArgumentException.class, () -> new DirectedEdge("A", "A", 1));
    assertThrows(IllegalArgumentException.class, () -> new DirectedEdge("A", " ", 1));
    assertThrows(
        IllegalArgumentException.class,
        () -> new RoadGraph(List.of("A"), List.of(new DirectedEdge("A", "B", 1))));
    assertThrows(
        IllegalArgumentException.class,
        () -> new RoadGraph(List.of("B"), List.of(new DirectedEdge("A", "B", 1))));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new RoadGraph(
                List.of("A", "B"),
                List.of(new DirectedEdge("A", "B", 1), new DirectedEdge("A", "B", 2))));
  }

  @Test
  void producesIdenticalResultsForEveryPairOnRepeatedAndReorderedInput() {
    List<String> nodeIds = List.of("A", "B", "C", "D", "E");
    List<DirectedEdge> edges =
        List.of(
            new DirectedEdge("A", "B", 1),
            new DirectedEdge("A", "C", 1),
            new DirectedEdge("B", "D", 1),
            new DirectedEdge("C", "D", 1),
            new DirectedEdge("D", "A", 2));
    RoadGraph graph = new RoadGraph(nodeIds, edges);

    DistanceMatrix first = ShortestPathSolver.solve(graph);
    DistanceMatrix repeated = ShortestPathSolver.solve(graph);
    DistanceMatrix reordered =
        ShortestPathSolver.solve(new RoadGraph(nodeIds.reversed(), edges.reversed()));

    for (String fromNodeId : nodeIds) {
      for (String toNodeId : nodeIds) {
        assertEquals(first.path(fromNodeId, toNodeId), repeated.path(fromNodeId, toNodeId));
        assertEquals(first.path(fromNodeId, toNodeId), reordered.path(fromNodeId, toNodeId));
        assertEquals(
            first.distanceM(fromNodeId, toNodeId), reordered.distanceM(fromNodeId, toNodeId));
      }
    }
  }

  @Test
  void addsRoadLengthsBeyondTheIntegerRange() {
    RoadGraph graph =
        new RoadGraph(
            List.of("A", "B", "C"),
            List.of(
                new DirectedEdge("A", "B", Integer.MAX_VALUE),
                new DirectedEdge("B", "C", Integer.MAX_VALUE)));

    DistanceMatrix matrix = ShortestPathSolver.solve(graph);

    assertEquals(OptionalLong.of(2L * Integer.MAX_VALUE), matrix.distanceM("A", "C"));
    assertEquals(
        new ShortestPath(
            List.of("A", "B", "C"),
            List.of(Integer.MAX_VALUE, Integer.MAX_VALUE),
            2L * Integer.MAX_VALUE),
        matrix.path("A", "C").orElseThrow());
  }

  @Test
  void snapshotsGraphAndProtectsReturnedRoutes() {
    List<String> nodeIds = new ArrayList<>(List.of("A", "B"));
    DirectedEdge edge = new DirectedEdge("A", "B", 1);
    List<DirectedEdge> edges = new ArrayList<>(List.of(edge));
    RoadGraph graph = new RoadGraph(nodeIds, edges);
    nodeIds.clear();
    edges.clear();

    assertThrows(UnsupportedOperationException.class, () -> graph.nodeIds().clear());
    assertThrows(UnsupportedOperationException.class, () -> graph.outgoingEdges("A").clear());
    assertEquals(List.of(edge), graph.outgoingEdges("A"));

    ShortestPath route = ShortestPathSolver.solve(graph).path("A", "B").orElseThrow();

    assertEquals(List.of("A", "B"), route.nodeIds());
    assertEquals(List.of(1), route.edgeLengthsM());
    assertThrows(UnsupportedOperationException.class, () -> route.nodeIds().clear());
    assertThrows(UnsupportedOperationException.class, () -> route.edgeLengthsM().clear());
  }

  @Test
  void rejectsInconsistentPathResults() {
    assertThrows(IllegalArgumentException.class, () -> new ShortestPath(List.of(), List.of(), 0));
    assertThrows(
        IllegalArgumentException.class, () -> new ShortestPath(List.of("A", "B"), List.of(), 0));
    assertThrows(
        IllegalArgumentException.class, () -> new ShortestPath(List.of("A", "B"), List.of(0), 0));
    assertThrows(
        IllegalArgumentException.class, () -> new ShortestPath(List.of("A", "B"), List.of(3), 4));
  }
}
