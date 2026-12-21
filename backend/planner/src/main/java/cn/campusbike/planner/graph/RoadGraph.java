package cn.campusbike.planner.graph;

import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

public final class RoadGraph {
  private final Map<String, List<DirectedEdge>> outgoingByNode;

  public RoadGraph(Collection<String> nodeIds, Collection<DirectedEdge> edges) {
    if (nodeIds == null || nodeIds.isEmpty()) {
      throw new IllegalArgumentException("At least one node is required");
    }
    if (edges == null) {
      throw new IllegalArgumentException("Edge collection is required");
    }

    Map<String, Map<String, DirectedEdge>> edgesByNode = new TreeMap<>();
    for (String nodeId : nodeIds) {
      DirectedEdge.requireNodeId(nodeId);
      if (edgesByNode.putIfAbsent(nodeId, new TreeMap<>()) != null) {
        throw new IllegalArgumentException("Duplicate node ID: " + nodeId);
      }
    }
    for (DirectedEdge edge : edges) {
      if (edge == null) {
        throw new IllegalArgumentException("Edge is required");
      }
      Map<String, DirectedEdge> outgoing = edgesByNode.get(edge.fromNodeId());
      if (outgoing == null || !edgesByNode.containsKey(edge.toNodeId())) {
        throw new IllegalArgumentException("Unknown endpoint: " + edge);
      }
      if (outgoing.putIfAbsent(edge.toNodeId(), edge) != null) {
        throw new IllegalArgumentException("Duplicate directed edge: " + edge);
      }
    }

    Map<String, List<DirectedEdge>> snapshot = new TreeMap<>();
    edgesByNode.forEach((nodeId, outgoing) -> snapshot.put(nodeId, List.copyOf(outgoing.values())));
    outgoingByNode = Collections.unmodifiableMap(snapshot);
  }

  public Set<String> nodeIds() {
    return outgoingByNode.keySet();
  }

  public List<DirectedEdge> outgoingEdges(String nodeId) {
    DirectedEdge.requireNodeId(nodeId);
    List<DirectedEdge> outgoing = outgoingByNode.get(nodeId);
    if (outgoing == null) {
      throw new IllegalArgumentException("Unknown node ID: " + nodeId);
    }
    return outgoing;
  }
}
