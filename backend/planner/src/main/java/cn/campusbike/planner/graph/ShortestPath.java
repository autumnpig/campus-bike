package cn.campusbike.planner.graph;

import java.util.List;

public record ShortestPath(List<String> nodeIds, List<Integer> edgeLengthsM, long distanceM) {
  public ShortestPath {
    nodeIds = List.copyOf(nodeIds);
    edgeLengthsM = List.copyOf(edgeLengthsM);
    if (nodeIds.isEmpty() || edgeLengthsM.size() != nodeIds.size() - 1) {
      throw new IllegalArgumentException("A path requires one edge between each pair of nodes");
    }
    nodeIds.forEach(DirectedEdge::requireNodeId);

    long totalLengthM = 0;
    for (int lengthM : edgeLengthsM) {
      if (lengthM <= 0) {
        throw new IllegalArgumentException("Path edge length must be positive: " + lengthM);
      }
      totalLengthM += lengthM;
    }
    if (distanceM != totalLengthM) {
      throw new IllegalArgumentException("Path distance must equal the sum of its edge lengths");
    }
  }
}
