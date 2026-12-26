/**
 * 真实校园路网（nuist-pukou-v1）的路径贴路展开与沿路插值工具。
 *
 * 将后端下发的节点序列（如 S01 -> B01 -> J01 -> B02 -> S02）逐边展开为
 * OpenStreetMap 真实校内道路折线，避免穿楼直线并支持沿路平滑插值。
 */
import {
  getRealEdgePolyline,
  NUIST_REAL_EDGE_POLYLINES,
  NUIST_REAL_NODE_COORDS,
} from "../data/nuistRealMap";

function pointDist(a, b) {
  return Math.hypot(a.x - b.x, a.y - b.y);
}

/** 计算点 p 到线段 a->b 的最近投影点、参数 t ∈ [0,1] 及距离 */
function projectPointToSegment(p, a, b) {
  const dx = b.x - a.x;
  const dy = b.y - a.y;
  const lenSq = dx * dx + dy * dy;
  if (lenSq < 1e-8) {
    return { x: a.x, y: a.y, t: 0, dist: pointDist(p, a) };
  }
  const t = Math.max(0, Math.min(1, ((p.x - a.x) * dx + (p.y - a.y) * dy) / lenSq));
  const x = a.x + dx * t;
  const y = a.y + dy * t;
  return { x, y, t, dist: Math.hypot(p.x - x, p.y - y) };
}

/** 去除折线中相邻重复点 */
function dedupePoints(pts, minGap = 1.2) {
  const out = [];
  for (const pt of pts) {
    const last = out[out.length - 1];
    if (!last || pointDist(last, pt) >= minGap) {
      out.push({ x: pt.x, y: pt.y });
    }
  }
  return out;
}

/**
 * 剪除单段路径中的「原路进出折返/死胡同环」（例如因抽象枢纽节点 J01/J02/J14 产生的来回折返）：
 * 1) 顶点重合回溯：pts[i] 与后续 pts[j] 重合（<= 4.5）-> 直接剪掉中间死胡同环；
 * 2) T 型路口回溯：pts[i] 落在后续线段 pts[j]->pts[j+1] 上（或 pts[j] 落在前方线段 pts[i]->pts[i+1] 上）-> 在垂足处直接转弯，剪掉死胡同；
 * 3) 锐角回折毛刺：180° 急折返点。
 */
function exciseDeadEndBacktracks(inputPts) {
  let pts = dedupePoints(inputPts, 1.2);
  if (pts.length <= 2) return pts;

  const SNAP_TOL = 4.5;

  for (let pass = 0; pass < 12; pass += 1) {
    let changed = false;

    // 1. 顶点重合回溯（优先剪掉最长死胡同环）
    for (let i = 0; i < pts.length - 2 && !changed; i += 1) {
      for (let j = pts.length - 1; j >= i + 2; j -= 1) {
        if (pointDist(pts[i], pts[j]) <= SNAP_TOL) {
          pts = [...pts.slice(0, i + 1), ...pts.slice(j + 1)];
          changed = true;
          break;
        }
      }
    }
    if (changed) {
      pts = dedupePoints(pts, 1.2);
      continue;
    }

    // 2. 早期顶点 pts[i] 落在后续线段 pts[j]->pts[j+1] 上（典型如 B02->J01->J02 在路口向西折返）
    for (let i = 0; i < pts.length - 2 && !changed; i += 1) {
      for (let j = pts.length - 2; j >= i + 1; j -= 1) {
        const proj = projectPointToSegment(pts[i], pts[j], pts[j + 1]);
        if (proj.dist <= SNAP_TOL && proj.t > 0.01 && proj.t < 0.99) {
          pts = [...pts.slice(0, i + 1), { x: proj.x, y: proj.y }, ...pts.slice(j + 1)];
          changed = true;
          break;
        }
      }
    }
    if (changed) {
      pts = dedupePoints(pts, 1.2);
      continue;
    }

    // 3. 后续顶点 pts[j] 落在早期线段 pts[i]->pts[i+1] 上（典型如 J13->J14->B18 越过 B18 再掉头）
    for (let i = 0; i < pts.length - 2 && !changed; i += 1) {
      for (let j = pts.length - 1; j >= i + 2; j -= 1) {
        const proj = projectPointToSegment(pts[j], pts[i], pts[i + 1]);
        if (proj.dist <= SNAP_TOL && proj.t > 0.01 && proj.t < 0.99) {
          pts = [...pts.slice(0, i + 1), { x: proj.x, y: proj.y }, ...pts.slice(j)];
          changed = true;
          break;
        }
      }
    }
    if (changed) {
      pts = dedupePoints(pts, 1.2);
      continue;
    }

    break;
  }

  if (pts.length <= 2) return pts;

  const cleaned = [pts[0]];
  for (let i = 1; i < pts.length - 1; i += 1) {
    const prev = cleaned[cleaned.length - 1];
    const curr = pts[i];
    const next = pts[i + 1];
    const d1 = pointDist(prev, curr);
    const d2 = pointDist(curr, next);
    if (d1 < 1.2 || d2 < 1.2) continue;
    const dot =
      ((curr.x - prev.x) * (next.x - curr.x) +
        (curr.y - prev.y) * (next.y - curr.y)) /
      (d1 * d2);
    if (dot < -0.92 && Math.min(d1, d2) < 28) continue;
    cleaned.push(curr);
  }
  const tail = pts[pts.length - 1];
  if (pointDist(cleaned[cleaned.length - 1], tail) >= 1.2) {
    cleaned.push(tail);
  }
  return cleaned;
}

/** 拼接多条边折线，去除重合点与原路折返毛刺 */
export function stitchAndCleanPolyline(segments) {
  const merged = [];
  for (const seg of segments) {
    for (const pt of seg) {
      merged.push({ x: pt.x, y: pt.y });
    }
  }
  return exciseDeadEndBacktracks(merged);
}

/**
 * 判断一条边是否为「紧贴路边的 2 点离路短刺」（长度 <= 28 单位，如沁园东 14、硕园 22）。
 * 距离车行道较远的广场/运动场内部站点（如距离 50 的图书馆 S13）保留路边垂足直连进站点的直线段，避免留出大空隙。
 */
function isOffRoadStationStub(fromId, toId, poly) {
  if (!poly || poly.length !== 2) return false;
  const isPair =
    (/^S\d+$/.test(fromId) && /^B\d+$/.test(toId)) ||
    (/^B\d+$/.test(fromId) && /^S\d+$/.test(toId));
  if (!isPair) return false;
  return pointDist(poly[0], poly[1]) <= 28;
}

/**
 * 将折线末端（或起端）沿道路裁剪到离目标站点最近的路上垂足点，
 * 避免路线走过站点后再急弯折回（如沁园东 S10、硕园 S18）。
 */
function trimRoadEndToStation(pts, stationPt, maxScanDist = 65) {
  if (!pts || pts.length < 2 || !stationPt) return pts;
  let acc = 0;
  let best = null;

  for (let i = pts.length - 2; i >= 0; i -= 1) {
    const a = pts[i];
    const b = pts[i + 1];
    const segLen = pointDist(a, b);
    const proj = projectPointToSegment(stationPt, a, b);
    const distFromEnd = acc + segLen * (1 - proj.t);
    if (distFromEnd <= maxScanDist) {
      if (!best || proj.dist < best.dist - 0.1) {
        best = { segIdx: i, x: proj.x, y: proj.y, dist: proj.dist };
      }
    }
    acc += segLen;
    if (acc > maxScanDist) break;
  }

  if (!best) return pts;
  const trimmed = [...pts.slice(0, best.segIdx + 1), { x: best.x, y: best.y }];
  return dedupePoints(trimmed, 1.2);
}

function trimRoadStartToStation(pts, stationPt, maxScanDist = 65) {
  if (!pts || pts.length < 2 || !stationPt) return pts;
  const reversed = [...pts].reverse();
  const trimmed = trimRoadEndToStation(reversed, stationPt, maxScanDist);
  return trimmed.reverse();
}

/** 展开一段节点序列 [u0..uk] 为贴路折线：去离路短刺、剪折返环、裁剪起止点到站点旁路上 */
function buildCleanRoadLeg(nodeIds, resolveCoord) {
  if (!nodeIds || nodeIds.length < 2) return [];
  const rawEdges = [];
  for (let i = 0; i < nodeIds.length - 1; i += 1) {
    const fromId = nodeIds[i];
    const toId = nodeIds[i + 1];
    const realPoly = getRealEdgePolyline(fromId, toId);
    let poly = realPoly && realPoly.length >= 2 ? realPoly : null;
    if (!poly) {
      const pFrom = resolveCoord(fromId);
      const pTo = resolveCoord(toId);
      if (!pFrom || !pTo) return [];
      poly = [pFrom, pTo];
    }
    rawEdges.push({ fromId, toId, poly });
  }

  let startStationPt = null;
  let endStationPt = null;
  let startIdx = 0;
  let endIdx = rawEdges.length;

  if (
    endIdx - startIdx > 1 &&
    isOffRoadStationStub(
      rawEdges[startIdx].fromId,
      rawEdges[startIdx].toId,
      rawEdges[startIdx].poly,
    )
  ) {
    startStationPt = resolveCoord(rawEdges[startIdx].fromId);
    startIdx += 1;
  }

  if (
    endIdx - startIdx > 1 &&
    isOffRoadStationStub(
      rawEdges[endIdx - 1].fromId,
      rawEdges[endIdx - 1].toId,
      rawEdges[endIdx - 1].poly,
    )
  ) {
    endStationPt = resolveCoord(rawEdges[endIdx - 1].toId);
    endIdx -= 1;
  }

  const roadSegments = rawEdges.slice(startIdx, endIdx).map((e) => e.poly);
  let cleaned = stitchAndCleanPolyline(roadSegments);

  if (cleaned.length >= 2 && startStationPt) {
    const candidate = trimRoadStartToStation(cleaned, startStationPt);
    if (candidate.length >= 2) cleaned = candidate;
  }
  if (cleaned.length >= 2 && endStationPt) {
    const candidate = trimRoadEndToStation(cleaned, endStationPt);
    if (candidate.length >= 2) cleaned = candidate;
  }

  if (cleaned.length < 2) {
    return stitchAndCleanPolyline(rawEdges.map((e) => e.poly));
  }
  return cleaned;
}

/** 将后端 TripRoute 展开为真实校园路网上的逐边折线 */
export function expandRealCampusRoute(route, nodesById, fallbackProject) {
  if (!route?.nodeIds || route.nodeIds.length < 2) {
    return null;
  }

  const resolveCoord = (nodeId) => {
    const real = NUIST_REAL_NODE_COORDS[nodeId];
    if (real) return { x: real.x, y: real.y };
    const node = nodesById.get(nodeId);
    if (node && fallbackProject) return fallbackProject(node);
    return null;
  };

  const edgePolylines = [];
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
    if (!pFrom || !pTo) return null;
    edgePolylines.push([pFrom, pTo]);
  }

  const pickupIndex = Math.min(
    Math.max(route.pickupNodeIndex ?? 0, 0),
    Math.max(route.nodeIds.length - 1, 0),
  );

  const emptyNodeIds = route.nodeIds.slice(0, pickupIndex + 1);
  const loadedNodeIds = route.nodeIds.slice(pickupIndex);

  // 按卸车停靠站点拆分载货段，避免跨站误删合法折返，同时每段内部彻底去死胡同与离路短刺
  const loadedPoints = [];
  const stopNodeIds = (route.stops ?? []).map((s) => s.nodeId).filter(Boolean);
  let legStart = 0;
  for (const stopNodeId of stopNodeIds) {
    const foundIdx = loadedNodeIds.indexOf(stopNodeId, legStart + 1);
    if (foundIdx > legStart) {
      const legPts = buildCleanRoadLeg(
        loadedNodeIds.slice(legStart, foundIdx + 1),
        resolveCoord,
      );
      for (const pt of legPts) loadedPoints.push(pt);
      legStart = foundIdx;
    }
  }
  if (legStart < loadedNodeIds.length - 1) {
    const tailPts = buildCleanRoadLeg(loadedNodeIds.slice(legStart), resolveCoord);
    for (const pt of tailPts) loadedPoints.push(pt);
  }

  return {
    edgePolylines,
    emptyPoints:
      emptyNodeIds.length >= 2 ? buildCleanRoadLeg(emptyNodeIds, resolveCoord) : [],
    loadedPoints: dedupePoints(loadedPoints, 1.2),
  };
}

/** 在路网边集合上执行 Dijkstra 最短路，返回有序节点 ID 序列 */
export function findShortestPathOnMapEdges(fromNodeId, toNodeId, edges) {
  if (!fromNodeId || !toNodeId) return null;
  if (fromNodeId === toNodeId) return [fromNodeId];

  const adj = new Map();
  const addEdge = (u, v, w) => {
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
  if (!adj.has(fromNodeId) || !adj.has(toNodeId)) return null;

  const dist = new Map([[fromNodeId, 0]]);
  const prev = new Map();
  const visited = new Set();
  const queue = [{ id: fromNodeId, d: 0 }];

  while (queue.length > 0) {
    let bestIdx = 0;
    for (let i = 1; i < queue.length; i += 1) {
      if (queue[i].d < queue[bestIdx].d) bestIdx = i;
    }
    const curr = queue.splice(bestIdx, 1)[0];
    if (visited.has(curr.id)) continue;
    visited.add(curr.id);
    if (curr.id === toNodeId) break;

    const neighbors = adj.get(curr.id);
    if (!neighbors) continue;
    for (const next of neighbors) {
      if (visited.has(next.to)) continue;
      const nd = curr.d + next.weight;
      const old = dist.get(next.to);
      if (old === undefined || nd < old) {
        dist.set(next.to, nd);
        prev.set(next.to, curr.id);
        queue.push({ id: next.to, d: nd });
      }
    }
  }

  if (!dist.has(toNodeId)) return null;
  const path = [];
  let cursor = toNodeId;
  while (cursor !== undefined) {
    path.push(cursor);
    if (cursor === fromNodeId) break;
    cursor = prev.get(cursor);
  }
  path.reverse();
  return path[0] === fromNodeId ? path : null;
}

let cachedRealGraphEdges = null;

function getBuiltInRealCampusEdges() {
  if (cachedRealGraphEdges) return cachedRealGraphEdges;
  const edges = [];
  for (const [key, raw] of Object.entries(NUIST_REAL_EDGE_POLYLINES)) {
    const [from, to] = key.split("|");
    if (!from || !to || raw.length < 2) continue;
    let len = 0;
    for (let i = 0; i < raw.length - 1; i += 1) {
      len += Math.hypot(raw[i + 1][0] - raw[i][0], raw[i + 1][1] - raw[i][1]);
    }
    edges.push({ from, to, lengthM: Math.max(1, len), roadType: "BRANCH" });
  }
  cachedRealGraphEdges = edges;
  return edges;
}

/** 将起止节点展开为严格贴合校内道路的连续点列（用于学生潮汐流向线） */
export function expandRealCampusStudentFlow(
  fromNodeId,
  toNodeId,
  edges,
  nodesById,
  fallbackProject,
) {
  // 优先使用与前端贴路折线 1:1 对应的内置真实路网边，避免后端未重启返回旧节点编号时出现跨楼直线
  const nodeIds =
    findShortestPathOnMapEdges(fromNodeId, toNodeId, getBuiltInRealCampusEdges()) ??
    findShortestPathOnMapEdges(fromNodeId, toNodeId, edges);
  if (!nodeIds || nodeIds.length < 2) return null;

  const resolveCoord = (nodeId) => {
    const real = NUIST_REAL_NODE_COORDS[nodeId];
    if (real) return { x: real.x, y: real.y };
    const node = nodesById.get(nodeId);
    if (node && fallbackProject) return fallbackProject(node);
    return null;
  };

  const cleaned = buildCleanRoadLeg(nodeIds, resolveCoord);
  return cleaned.length >= 2 ? cleaned : null;
}

/** 按比例 ratio ∈ [0, 1] 沿单条折线按弧长线性插值 */
export function samplePolylineAtRatio(pts, ratio) {
  if (pts.length === 0) return null;
  if (pts.length === 1 || ratio <= 0) return pts[0];
  if (ratio >= 1) return pts[pts.length - 1];

  let total = 0;
  const lens = [];
  for (let i = 0; i < pts.length - 1; i += 1) {
    const d = pointDist(pts[i], pts[i + 1]);
    lens.push(d);
    total += d;
  }
  if (total <= 1e-6) return pts[0];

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

/** 给定累计里程（米），映射到真实道路折线上的精确坐标（与渲染的去折返路线严格同步） */
export function pointOnRealRouteAtDistance(route, expanded, distanceM) {
  const edgeLengthsM = route.edgeLengthsM ?? [];
  const pickupIndex = Math.min(
    Math.max(route.pickupNodeIndex ?? 0, 0),
    edgeLengthsM.length,
  );
  const safeDist = Math.max(0, Number.isFinite(distanceM) ? distanceM : 0);

  let emptyLengthM = 0;
  for (let i = 0; i < pickupIndex; i += 1) {
    emptyLengthM += Math.max(0, edgeLengthsM[i] ?? 0);
  }
  let loadedLengthM = 0;
  for (let i = pickupIndex; i < edgeLengthsM.length; i += 1) {
    loadedLengthM += Math.max(0, edgeLengthsM[i] ?? 0);
  }

  if (
    expanded.emptyPoints?.length >= 2 &&
    (safeDist <= emptyLengthM + 1e-6 || !expanded.loadedPoints?.length)
  ) {
    const ratio = emptyLengthM > 1e-6 ? Math.min(1, safeDist / emptyLengthM) : 1;
    return samplePolylineAtRatio(expanded.emptyPoints, ratio);
  }

  if (expanded.loadedPoints?.length >= 2) {
    const loadedDist = Math.max(0, safeDist - emptyLengthM);
    const ratio = loadedLengthM > 1e-6 ? Math.min(1, loadedDist / loadedLengthM) : 1;
    return samplePolylineAtRatio(expanded.loadedPoints, ratio);
  }

  const { edgePolylines } = expanded;
  if (!edgePolylines || edgePolylines.length === 0) return null;
  const lastPoly = edgePolylines[edgePolylines.length - 1];
  return lastPoly[lastPoly.length - 1] ?? null;
}

/** 沿真实道路折线按固定间距采样方向箭头 */
export function sampleArrowsAlongPolyline(pts, spacing = 96) {
  if (pts.length < 2) return [];
  const lens = [];
  let total = 0;
  for (let i = 0; i < pts.length - 1; i += 1) {
    const d = pointDist(pts[i], pts[i + 1]);
    lens.push(d);
    total += d;
  }
  if (total < 24) return [];

  const targets = [];
  if (total < spacing * 1.4) {
    targets.push(total * 0.52);
  } else {
    const count = Math.max(1, Math.floor(total / spacing));
    const step = total / (count + 1);
    for (let k = 1; k <= count; k += 1) {
      targets.push(step * k);
    }
  }

  const arrows = [];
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
