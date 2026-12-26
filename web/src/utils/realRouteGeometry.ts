/**
 * 真实校园路网（nuist-pukou-v1）的路径贴路展开与沿路插值工具。
 *
 * 将后端下发的抽象节点序列（如 S01 -> B01 -> J01 -> B02 -> S02）逐边展开为
 * OpenStreetMap 真实校内道路折线，用于：
 * 1) 渲染贴合真实校园道路的平滑调度路径（杜绝穿楼直线与坐标错位跳变）；
 * 2) 按后端边长比例将调度车位置精确插值到真实道路折线上。
 */
import type { MapEdge, MapNode, TripRoute } from "../api/types";
import {
  getRealEdgePolyline,
  NUIST_REAL_EDGE_POLYLINES,
  NUIST_REAL_NODE_COORDS,
} from "../data/nuistRealMap";

export interface Point2D {
  x: number;
  y: number;
}

export interface ExpandedRealRoute {
  /** 与 route.edgeLengthsM 一一对应的每条场景边的真实道路折线。 */
  edgePolylines: Point2D[][];
  /** 空驶段（pickupNodeIndex 之前）拼接并清理后的连续点列。 */
  emptyPoints: Point2D[];
  /** 载货段（pickupNodeIndex 之后）拼接并清理后的连续点列。 */
  loadedPoints: Point2D[];
}

function pointDist(a: Point2D, b: Point2D): number {
  return Math.hypot(a.x - b.x, a.y - b.y);
}

/** 拼接多条边折线，去除重合点与极短折返毛刺（例如节点微偏移造成的 18px 内来回折返）。 */
export function stitchAndCleanPolyline(
  segments: readonly Point2D[][],
): Point2D[] {
  const merged: Point2D[] = [];
  for (const seg of segments) {
    for (const pt of seg) {
      const last = merged[merged.length - 1];
      if (!last || pointDist(last, pt) >= 1.2) {
        merged.push({ x: pt.x, y: pt.y });
      }
    }
  }
  if (merged.length <= 2) {
    return merged;
  }

  // 消除极短的尖刺折返（A -> B -> C 中，B 与 A/C 夹角近 180° 且突出长度极短）
  const cleaned: Point2D[] = [merged[0]];
  for (let i = 1; i < merged.length - 1; i += 1) {
    const prev = cleaned[cleaned.length - 1];
    const curr = merged[i];
    const next = merged[i + 1];
    const d1 = pointDist(prev, curr);
    const d2 = pointDist(curr, next);
    if (d1 < 1.2 || d2 < 1.2) {
      continue;
    }
    const dot =
      ((curr.x - prev.x) * (next.x - curr.x) +
        (curr.y - prev.y) * (next.y - curr.y)) /
      (d1 * d2);
    // 若出现极锐利回折（dot < -0.92）且回折刺很短（< 22px），裁剪该毛刺点
    if (dot < -0.92 && Math.min(d1, d2) < 22) {
      continue;
    }
    cleaned.push(curr);
  }
  const tail = merged[merged.length - 1];
  if (pointDist(cleaned[cleaned.length - 1], tail) >= 1.2) {
    cleaned.push(tail);
  }
  return cleaned;
}

/**
 * 将后端 TripRoute 展开为真实校园路网上的逐边折线。
 * 所有已知场景节点（S01–S24、B01–B24、J01–J15、D01–D03）均严格使用真实坐标，
 * 绝不回退到旧 schematic 坐标系造成坐标跳变。
 */
export function expandRealCampusRoute(
  route: TripRoute,
  nodesById: ReadonlyMap<string, MapNode>,
  fallbackProject?: (node: MapNode) => Point2D,
): ExpandedRealRoute | null {
  if (route.nodeIds.length < 2) {
    return null;
  }

  const resolveCoord = (nodeId: string): Point2D | null => {
    const real = NUIST_REAL_NODE_COORDS[nodeId];
    if (real) {
      return { x: real.x, y: real.y };
    }
    const node = nodesById.get(nodeId);
    if (node && fallbackProject) {
      return fallbackProject(node);
    }
    return null;
  };

  const edgePolylines: Point2D[][] = [];
  for (let i = 0; i < route.nodeIds.length - 1; i += 1) {
    const fromId = route.nodeIds[i];
    const toId = route.nodeIds[i + 1];
    const realPoly = getRealEdgePolyline(fromId, toId);
    if (realPoly && realPoly.length >= 2) {
      edgePolylines.push(realPoly);
      continue;
    }
    const pFrom = resolveCoord(fromId);
    const pTo = resolveCoord(toId);
    if (!pFrom || !pTo) {
      return null;
    }
    edgePolylines.push([pFrom, pTo]);
  }

  const pickupIndex = Math.min(
    Math.max(route.pickupNodeIndex ?? 0, 0),
    Math.max(route.nodeIds.length - 1, 0),
  );

  const emptySegments = edgePolylines.slice(0, pickupIndex);
  const loadedSegments = edgePolylines.slice(pickupIndex);

  return {
    edgePolylines,
    emptyPoints: stitchAndCleanPolyline(emptySegments),
    loadedPoints: stitchAndCleanPolyline(loadedSegments),
  };
}

/**
 * 在场景路网边集合上执行 Dijkstra 最短路，返回从 fromNodeId 到 toNodeId 的有序节点 ID 序列。
 */
export function findShortestPathOnMapEdges(
  fromNodeId: string,
  toNodeId: string,
  edges: readonly MapEdge[],
): string[] | null {
  if (!fromNodeId || !toNodeId) {
    return null;
  }
  if (fromNodeId === toNodeId) {
    return [fromNodeId];
  }
  const adj = new Map<string, { to: string; weight: number }[]>();
  const addEdge = (u: string, v: string, w: number) => {
    let list = adj.get(u);
    if (!list) {
      list = [];
      adj.set(u, list);
    }
    list.push({ to: v, weight: w });
  };
  for (const edge of edges) {
    const w = Math.max(1, Number.isFinite(edge.lengthM) ? edge.lengthM : 1);
    addEdge(edge.from, edge.to, w);
    addEdge(edge.to, edge.from, w);
  }
  if (!adj.has(fromNodeId) || !adj.has(toNodeId)) {
    return null;
  }

  const dist = new Map<string, number>([[fromNodeId, 0]]);
  const prev = new Map<string, string>();
  const visited = new Set<string>();
  const queue: { id: string; d: number }[] = [{ id: fromNodeId, d: 0 }];

  while (queue.length > 0) {
    let bestIdx = 0;
    for (let i = 1; i < queue.length; i += 1) {
      if (queue[i].d < queue[bestIdx].d) {
        bestIdx = i;
      }
    }
    const curr = queue.splice(bestIdx, 1)[0];
    if (visited.has(curr.id)) {
      continue;
    }
    visited.add(curr.id);
    if (curr.id === toNodeId) {
      break;
    }
    const neighbors = adj.get(curr.id);
    if (!neighbors) {
      continue;
    }
    for (const next of neighbors) {
      if (visited.has(next.to)) {
        continue;
      }
      const nd = curr.d + next.weight;
      const old = dist.get(next.to);
      if (old === undefined || nd < old) {
        dist.set(next.to, nd);
        prev.set(next.to, curr.id);
        queue.push({ id: next.to, d: nd });
      }
    }
  }

  if (!dist.has(toNodeId)) {
    return null;
  }
  const path: string[] = [];
  let cursor: string | undefined = toNodeId;
  while (cursor !== undefined) {
    path.push(cursor);
    if (cursor === fromNodeId) {
      break;
    }
    cursor = prev.get(cursor);
  }
  path.reverse();
  return path[0] === fromNodeId ? path : null;
}

let cachedRealGraphEdges: MapEdge[] | null = null;

function getBuiltInRealCampusEdges(): MapEdge[] {
  if (cachedRealGraphEdges) {
    return cachedRealGraphEdges;
  }
  const edges: MapEdge[] = [];
  for (const [key, raw] of Object.entries(NUIST_REAL_EDGE_POLYLINES)) {
    const [from, to] = key.split("|");
    if (!from || !to || raw.length < 2) {
      continue;
    }
    let len = 0;
    for (let i = 0; i < raw.length - 1; i += 1) {
      len += Math.hypot(raw[i + 1][0] - raw[i][0], raw[i + 1][1] - raw[i][1]);
    }
    edges.push({
      from,
      to,
      lengthM: Math.max(1, len),
      roadType: "BRANCH",
    });
  }
  cachedRealGraphEdges = edges;
  return edges;
}

/**
 * 将真实校园路网上的起止节点展开为严格贴合校内道路的连续点列，杜绝穿楼直线。
 */
export function expandRealCampusStudentFlow(
  fromNodeId: string,
  toNodeId: string,
  edges: readonly MapEdge[],
  nodesById: ReadonlyMap<string, MapNode>,
  fallbackProject?: (node: MapNode) => Point2D,
): Point2D[] | null {
  const nodeIds =
    findShortestPathOnMapEdges(fromNodeId, toNodeId, edges) ??
    findShortestPathOnMapEdges(
      fromNodeId,
      toNodeId,
      getBuiltInRealCampusEdges(),
    );
  if (!nodeIds || nodeIds.length < 2) {
    return null;
  }
  const resolveCoord = (nodeId: string): Point2D | null => {
    const real = NUIST_REAL_NODE_COORDS[nodeId];
    if (real) {
      return { x: real.x, y: real.y };
    }
    const node = nodesById.get(nodeId);
    if (node && fallbackProject) {
      return fallbackProject(node);
    }
    return null;
  };
  const segments: Point2D[][] = [];
  for (let i = 0; i < nodeIds.length - 1; i += 1) {
    const u = nodeIds[i];
    const v = nodeIds[i + 1];
    const realPoly = getRealEdgePolyline(u, v);
    if (realPoly && realPoly.length >= 2) {
      segments.push(realPoly);
      continue;
    }
    const pFrom = resolveCoord(u);
    const pTo = resolveCoord(v);
    if (!pFrom || !pTo) {
      return null;
    }
    segments.push([pFrom, pTo]);
  }
  const stitched = stitchAndCleanPolyline(segments);
  return stitched.length >= 2 ? stitched : null;
}

/** 按比例 ratio ∈ [0, 1] 沿单条折线按弧长线性插值。 */
export function samplePolylineAtRatio(
  pts: readonly Point2D[],
  ratio: number,
): Point2D | null {
  if (pts.length === 0) {
    return null;
  }
  if (pts.length === 1 || ratio <= 0) {
    return pts[0];
  }
  if (ratio >= 1) {
    return pts[pts.length - 1];
  }
  let total = 0;
  const lens: number[] = [];
  for (let i = 0; i < pts.length - 1; i += 1) {
    const d = pointDist(pts[i], pts[i + 1]);
    lens.push(d);
    total += d;
  }
  if (total <= 1e-6) {
    return pts[0];
  }
  const target = total * ratio;
  let acc = 0;
  for (let i = 0; i < lens.length; i += 1) {
    const segLen = lens[i];
    if (acc + segLen >= target || i === lens.length - 1) {
      const localT =
        segLen > 1e-6 ? Math.min(1, Math.max(0, (target - acc) / segLen)) : 0;
      return {
        x: pts[i].x + (pts[i + 1].x - pts[i].x) * localT,
        y: pts[i].y + (pts[i + 1].y - pts[i].y) * localT,
      };
    }
    acc += segLen;
  }
  return pts[pts.length - 1];
}

/**
 * 给定后端累计里程 distanceM（米），将其映射到真实道路折线上的精确像素坐标。
 */
export function pointOnRealRouteAtDistance(
  route: TripRoute,
  expanded: ExpandedRealRoute,
  distanceM: number,
): Point2D | null {
  const { edgeLengthsM } = route;
  const { edgePolylines } = expanded;
  if (edgePolylines.length === 0) {
    return null;
  }
  const safeDist = Math.max(0, Number.isFinite(distanceM) ? distanceM : 0);
  let cursor = 0;
  for (let i = 0; i < edgePolylines.length; i += 1) {
    const edgeLen = edgeLengthsM[i] ?? 0;
    const end = cursor + Math.max(0, edgeLen);
    if (safeDist <= end + 1e-6 || i === edgePolylines.length - 1) {
      const ratio =
        edgeLen > 1e-6
          ? Math.min(1, Math.max(0, (safeDist - cursor) / edgeLen))
          : 1;
      return samplePolylineAtRatio(edgePolylines[i], ratio);
    }
    cursor = end;
  }
  const lastPoly = edgePolylines[edgePolylines.length - 1];
  return lastPoly[lastPoly.length - 1] ?? null;
}

/** 沿真实道路折线按固定间距采样方向箭头（避免拐点密集时箭头重叠）。 */
export function sampleArrowsAlongPolyline(
  pts: readonly Point2D[],
  spacing = 96,
): { x: number; y: number; angle: number }[] {
  if (pts.length < 2) {
    return [];
  }
  const lens: number[] = [];
  let total = 0;
  for (let i = 0; i < pts.length - 1; i += 1) {
    const d = pointDist(pts[i], pts[i + 1]);
    lens.push(d);
    total += d;
  }
  if (total < 24) {
    return [];
  }

  const targets: number[] = [];
  if (total < spacing * 1.4) {
    targets.push(total * 0.52);
  } else {
    const count = Math.max(1, Math.floor(total / spacing));
    const step = total / (count + 1);
    for (let k = 1; k <= count; k += 1) {
      targets.push(step * k);
    }
  }

  const arrows: { x: number; y: number; angle: number }[] = [];
  for (const distTarget of targets) {
    let acc = 0;
    for (let i = 0; i < lens.length; i += 1) {
      const segLen = lens[i];
      if (segLen <= 1e-6) continue;
      if (acc + segLen >= distTarget || i === lens.length - 1) {
        const t = Math.min(1, Math.max(0, (distTarget - acc) / segLen));
        const a = pts[i];
        const b = pts[i + 1];
        arrows.push({
          x: a.x + (b.x - a.x) * t,
          y: a.y + (b.y - a.y) * t,
          angle: (Math.atan2(b.y - a.y, b.x - a.x) * 180) / Math.PI,
        });
        break;
      }
      acc += segLen;
    }
  }
  return arrows;
}
