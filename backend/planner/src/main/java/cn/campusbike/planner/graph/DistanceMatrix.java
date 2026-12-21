package cn.campusbike.planner.graph;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;

public final class DistanceMatrix {
  private final Map<String, Map<String, PathStep>> pathsBySource;

  DistanceMatrix(Map<String, Map<String, PathStep>> pathsBySource) {
    Map<String, Map<String, PathStep>> snapshot = new HashMap<>();
    pathsBySource.forEach((source, paths) -> snapshot.put(source, Map.copyOf(paths)));
    this.pathsBySource = Map.copyOf(snapshot);
  }

  /** 两个节点均须存在。终点不可达时返回空值。 */
  public OptionalLong distanceM(String fromNodeId, String toNodeId) {
    PathStep step = findStep(fromNodeId, toNodeId);
    return step == null ? OptionalLong.empty() : OptionalLong.of(step.distanceM());
  }

  /** 两个节点均须存在。终点不可达时返回空值。 */
  public Optional<ShortestPath> path(String fromNodeId, String toNodeId) {
    return Optional.ofNullable(findStep(fromNodeId, toNodeId)).map(PathStep::toShortestPath);
  }

  private PathStep findStep(String fromNodeId, String toNodeId) {
    DirectedEdge.requireNodeId(fromNodeId);
    DirectedEdge.requireNodeId(toNodeId);
    Map<String, PathStep> paths = pathsBySource.get(fromNodeId);
    if (paths == null || !pathsBySource.containsKey(toNodeId)) {
      throw new IllegalArgumentException(
          "Unknown path endpoint: " + fromNodeId + " -> " + toNodeId);
    }
    return paths.get(toNodeId);
  }

  record PathStep(String nodeId, long distanceM, PathStep previous, int incomingLengthM) {
    List<String> nodeIds() {
      List<String> nodes = new ArrayList<>();
      for (PathStep step = this; step != null; step = step.previous) {
        nodes.add(step.nodeId);
      }
      return nodes.reversed();
    }

    ShortestPath toShortestPath() {
      List<Integer> lengthsM = new ArrayList<>();
      for (PathStep step = this; step.previous != null; step = step.previous) {
        lengthsM.add(step.incomingLengthM);
      }
      return new ShortestPath(nodeIds(), lengthsM.reversed(), distanceM);
    }
  }
}
