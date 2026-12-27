package cn.campusbike.algorithm;

import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * 校园有向路网图。
 *
 * <p>节点涵盖 24 个单车站点、24 栋楼宇、15 个道路交叉口与 3 个调度车库，边权为道路实际长度（米）。
 */
public final class RoadGraph {

  private final Map<String, List<DirectedEdge>> outgoingByNode;

  public RoadGraph(Collection<String> nodeIds, Collection<DirectedEdge> edges) {
    if (nodeIds == null || nodeIds.isEmpty()) {
      throw new IllegalArgumentException("路网至少需要一个节点");
    }
    if (edges == null) {
      throw new IllegalArgumentException("路网边集合不能为空");
    }

    // 使用 TreeMap 保证节点与出边遍历顺序确定，从而让算法结果完全可复现
    Map<String, Map<String, DirectedEdge>> edgesByNode = new TreeMap<>();
    for (String nodeId : nodeIds) {
      requireNodeId(nodeId);
      if (edgesByNode.putIfAbsent(nodeId, new TreeMap<>()) != null) {
        throw new IllegalArgumentException("重复的路网节点: " + nodeId);
      }
    }
    for (DirectedEdge edge : edges) {
      if (edge == null) {
        throw new IllegalArgumentException("有向边不能为空");
      }
      Map<String, DirectedEdge> outgoing = edgesByNode.get(edge.fromNodeId());
      if (outgoing == null || !edgesByNode.containsKey(edge.toNodeId())) {
        throw new IllegalArgumentException("边端点不存在: " + edge);
      }
      if (outgoing.putIfAbsent(edge.toNodeId(), edge) != null) {
        throw new IllegalArgumentException("重复的有向边: " + edge);
      }
    }

    Map<String, List<DirectedEdge>> snapshot = new TreeMap<>();
    edgesByNode.forEach((nodeId, out) -> snapshot.put(nodeId, List.copyOf(out.values())));
    this.outgoingByNode = Collections.unmodifiableMap(snapshot);
  }

  public Set<String> nodeIds() {
    return outgoingByNode.keySet();
  }

  public List<DirectedEdge> outgoingEdges(String nodeId) {
    requireNodeId(nodeId);
    List<DirectedEdge> outgoing = outgoingByNode.get(nodeId);
    if (outgoing == null) {
      throw new IllegalArgumentException("未知路网节点: " + nodeId);
    }
    return outgoing;
  }

  static void requireNodeId(String nodeId) {
    if (nodeId == null || nodeId.isBlank()) {
      throw new IllegalArgumentException("节点编码不能为空");
    }
  }

  /** 有向道路边（起点、终点、长度米）。 */
  public record DirectedEdge(String fromNodeId, String toNodeId, int lengthM) {
    public DirectedEdge {
      requireNodeId(fromNodeId);
      requireNodeId(toNodeId);
      if (fromNodeId.equals(toNodeId)) {
        throw new IllegalArgumentException("不允许自环边: " + fromNodeId);
      }
      if (lengthM <= 0) {
        throw new IllegalArgumentException("道路边长必须为正整数: " + lengthM);
      }
    }
  }
}
