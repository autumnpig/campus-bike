package cn.campusbike.planner.graph;

public record DirectedEdge(String fromNodeId, String toNodeId, int lengthM) {
  public DirectedEdge {
    requireNodeId(fromNodeId);
    requireNodeId(toNodeId);
    if (fromNodeId.equals(toNodeId)) {
      throw new IllegalArgumentException("Self-loop at node " + fromNodeId);
    }
    if (lengthM <= 0) {
      throw new IllegalArgumentException("Edge length must be positive: " + lengthM);
    }
  }

  static void requireNodeId(String nodeId) {
    if (nodeId == null || nodeId.isBlank()) {
      throw new IllegalArgumentException("Node ID must contain a non-blank character");
    }
  }
}
