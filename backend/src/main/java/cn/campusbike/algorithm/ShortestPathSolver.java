package cn.campusbike.algorithm;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.PriorityQueue;

/**
 * 基于优先队列的 Dijkstra 全源最短路径求解器。
 *
 * <p>由于校园道路长度均为正整数，对每个节点执行一次 Dijkstra 即可得到全图任意两点间的最短距离与完整路径节点序列；
 * 当出现多条等长最短路时，按路径节点编码的字典序择优，保证调度路径完全确定。
 */
public final class ShortestPathSolver {

  private ShortestPathSolver() {}

  /** 计算路网中任意两节点之间的最短路径矩阵。 */
  public static DistanceMatrix solve(RoadGraph graph) {
    Objects.requireNonNull(graph, "graph 不能为空");
    Map<String, Map<String, PathStep>> pathsBySource = new HashMap<>();
    for (String source : graph.nodeIds()) {
      pathsBySource.put(source, dijkstraFrom(graph, source));
    }
    return new DistanceMatrix(pathsBySource);
  }

  /** 单源 Dijkstra：最小堆按累计距离排序，松弛所有出边。 */
  private static Map<String, PathStep> dijkstraFrom(RoadGraph graph, String source) {
    Map<String, PathStep> bestPaths = new HashMap<>();
    PriorityQueue<PathStep> queue =
        new PriorityQueue<>(Comparator.comparingLong(PathStep::distanceM));
    PathStep start = new PathStep(source, 0, null, 0);
    bestPaths.put(source, start);
    queue.add(start);

    while (!queue.isEmpty()) {
      PathStep current = queue.remove();
      // 跳过已被更优解替代的旧堆记录
      if (current != bestPaths.get(current.nodeId())) {
        continue;
      }
      for (RoadGraph.DirectedEdge edge : graph.outgoingEdges(current.nodeId())) {
        String nextNodeId = edge.toNodeId();
        PathStep candidate =
            new PathStep(
                nextNodeId, current.distanceM() + edge.lengthM(), current, edge.lengthM());
        PathStep existing = bestPaths.get(nextNodeId);
        if (existing == null || isBetter(candidate, existing)) {
          bestPaths.put(nextNodeId, candidate);
          queue.add(candidate);
        }
      }
    }
    return bestPaths;
  }

  /** 距离更短优先；若距离相同，按路径节点编码字典序较小者优先。 */
  private static boolean isBetter(PathStep candidate, PathStep existing) {
    if (candidate.distanceM() != existing.distanceM()) {
      return candidate.distanceM() < existing.distanceM();
    }
    List<String> candidateNodes = candidate.nodeIds();
    List<String> existingNodes = existing.nodeIds();
    int common = Math.min(candidateNodes.size(), existingNodes.size());
    for (int i = 0; i < common; i++) {
      int cmp = candidateNodes.get(i).compareTo(existingNodes.get(i));
      if (cmp != 0) {
        return cmp < 0;
      }
    }
    return candidateNodes.size() < existingNodes.size();
  }

  /** 单条最短路径快照（完整节点序列、逐段边长、总里程）。 */
  public record ShortestPath(List<String> nodeIds, List<Integer> edgeLengthsM, long distanceM) {
    public ShortestPath {
      nodeIds = List.copyOf(nodeIds);
      edgeLengthsM = List.copyOf(edgeLengthsM);
      if (nodeIds.isEmpty() || edgeLengthsM.size() != nodeIds.size() - 1) {
        throw new IllegalArgumentException("路径边数必须等于节点数减一");
      }
      long sum = 0;
      for (int len : edgeLengthsM) {
        if (len <= 0) {
          throw new IllegalArgumentException("路径边长必须为正整数: " + len);
        }
        sum += len;
      }
      if (distanceM != sum) {
        throw new IllegalArgumentException("路径总距离与分段边长之和不一致");
      }
    }
  }

  /** 预计算的全源最短路径距离矩阵。 */
  public static final class DistanceMatrix {
    private final Map<String, Map<String, PathStep>> pathsBySource;

    DistanceMatrix(Map<String, Map<String, PathStep>> pathsBySource) {
      Map<String, Map<String, PathStep>> snapshot = new HashMap<>();
      pathsBySource.forEach((source, paths) -> snapshot.put(source, Map.copyOf(paths)));
      this.pathsBySource = Map.copyOf(snapshot);
    }

    /** 查询两点间最短距离（米），不可达时返回 empty。 */
    public OptionalLong distanceM(String fromNodeId, String toNodeId) {
      PathStep step = findStep(fromNodeId, toNodeId);
      return step == null ? OptionalLong.empty() : OptionalLong.of(step.distanceM());
    }

    /** 查询两点间完整最短路径，不可达时返回 empty。 */
    public Optional<ShortestPath> path(String fromNodeId, String toNodeId) {
      return Optional.ofNullable(findStep(fromNodeId, toNodeId)).map(PathStep::toShortestPath);
    }

    private PathStep findStep(String fromNodeId, String toNodeId) {
      RoadGraph.requireNodeId(fromNodeId);
      RoadGraph.requireNodeId(toNodeId);
      Map<String, PathStep> paths = pathsBySource.get(fromNodeId);
      if (paths == null || !pathsBySource.containsKey(toNodeId)) {
        throw new IllegalArgumentException("未知路径端点: " + fromNodeId + " -> " + toNodeId);
      }
      return paths.get(toNodeId);
    }
  }

  private record PathStep(String nodeId, long distanceM, PathStep previous, int incomingLengthM) {
    List<String> nodeIds() {
      List<String> nodes = new ArrayList<>();
      for (PathStep step = this; step != null; step = step.previous) {
        nodes.add(step.nodeId);
      }
      return nodes.reversed();
    }

    ShortestPath toShortestPath() {
      List<Integer> lengths = new ArrayList<>();
      for (PathStep step = this; step.previous != null; step = step.previous) {
        lengths.add(step.incomingLengthM);
      }
      return new ShortestPath(nodeIds(), lengths.reversed(), distanceM);
    }
  }
}
