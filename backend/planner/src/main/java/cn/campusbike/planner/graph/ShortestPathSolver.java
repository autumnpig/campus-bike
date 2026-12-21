package cn.campusbike.planner.graph;

import cn.campusbike.planner.graph.DistanceMatrix.PathStep;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.PriorityQueue;

public final class ShortestPathSolver {
  private ShortestPathSolver() {}

  public static DistanceMatrix solve(RoadGraph graph) {
    Objects.requireNonNull(graph, "graph");
    Map<String, Map<String, PathStep>> pathsBySource = new HashMap<>();
    for (String source : graph.nodeIds()) {
      pathsBySource.put(source, shortestPathsFrom(graph, source));
    }
    return new DistanceMatrix(pathsBySource);
  }

  private static Map<String, PathStep> shortestPathsFrom(RoadGraph graph, String source) {
    Map<String, PathStep> bestPaths = new HashMap<>();
    PriorityQueue<PathStep> queue =
        new PriorityQueue<>(Comparator.comparingLong(PathStep::distanceM));
    PathStep start = new PathStep(source, 0, null, 0);
    bestPaths.put(source, start);
    queue.add(start);

    while (!queue.isEmpty()) {
      PathStep current = queue.remove();
      if (current != bestPaths.get(current.nodeId())) {
        continue;
      }
      // 正边长保证所有同长候选路线的前驱都先于终点出队。
      for (DirectedEdge edge : graph.outgoingEdges(current.nodeId())) {
        String nextNodeId = edge.toNodeId();
        PathStep candidate =
            new PathStep(nextNodeId, current.distanceM() + edge.lengthM(), current, edge.lengthM());
        PathStep existing = bestPaths.get(nextNodeId);
        if (existing == null || isBetter(candidate, existing)) {
          bestPaths.put(nextNodeId, candidate);
          queue.add(candidate);
        }
      }
    }
    return bestPaths;
  }

  private static boolean isBetter(PathStep candidate, PathStep existing) {
    if (candidate.distanceM() != existing.distanceM()) {
      return candidate.distanceM() < existing.distanceM();
    }

    List<String> candidateNodes = candidate.nodeIds();
    List<String> existingNodes = existing.nodeIds();
    int commonLength = Math.min(candidateNodes.size(), existingNodes.size());
    for (int index = 0; index < commonLength; index++) {
      int order = candidateNodes.get(index).compareTo(existingNodes.get(index));
      if (order != 0) {
        return order < 0;
      }
    }
    return candidateNodes.size() < existingNodes.size();
  }
}
