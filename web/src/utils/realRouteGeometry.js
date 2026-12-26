import { getRealEdgePolyline } from "../data/nuistRealMap.js";

function roadSegments(ids) {
  return ids.slice(1).map((to, i) => {
    const points = getRealEdgePolyline(ids[i], to);
    if (!points || points.length < 2) {
      throw new Error(`缺少道路折线 ${ids[i]} → ${to}`);
    }
    return points;
  });
}

// 只合并相邻边的公共端点，保留站点接入道路和装卸前后的反向行程。
function joinSegments(segments) {
  return segments.flatMap((points, i) => (i ? points.slice(1) : points));
}

export function expandRealCampusRoute(route) {
  const pickup = route.pickupNodeIndex ?? 0;
  const edgePolylines = roadSegments(route.nodeIds);
  if (
    !edgePolylines.length ||
    edgePolylines.length !== route.edgeLengthsM.length ||
    !Number.isInteger(pickup) || pickup < 0 || pickup >= edgePolylines.length ||
    route.edgeLengthsM.some((m) => !Number.isFinite(m) || m <= 0)
  ) {
    throw new Error(`趟次 ${route.tripId} 的道路里程或装车位置无效`);
  }
  return {
    edgePolylines,
    emptyPoints: joinSegments(edgePolylines.slice(0, pickup)),
    loadedPoints: joinSegments(edgePolylines.slice(pickup)),
  };
}

// 与 ShortestPathSolver 一致，使用有向边的整数米数，等长路线按完整节点序列排序。
function comparePaths(a, b) {
  if (a.distance !== b.distance) return a.distance - b.distance;
  for (let i = 0; i < Math.min(a.ids.length, b.ids.length); i++) {
    if (a.ids[i] !== b.ids[i]) return a.ids[i] < b.ids[i] ? -1 : 1;
  }
  return a.ids.length - b.ids.length;
}

export function findShortestPathOnMapEdges(from, to, edges) {
  const outgoing = new Map();
  for (const edge of edges) {
    if (!outgoing.has(edge.from)) outgoing.set(edge.from, []);
    outgoing.get(edge.from).push(edge);
  }
  const start = { distance: 0, ids: [from] };
  const best = new Map([[from, start]]);
  const queue = [start];
  while (queue.length) {
    queue.sort(comparePaths);
    const current = queue.shift();
    const id = current.ids.at(-1);
    if (current !== best.get(id)) continue;
    if (id === to) return current.ids;
    for (const edge of outgoing.get(id) ?? []) {
      const distance = current.distance + edge.lengthM;
      const previous = best.get(edge.to);
      if (previous && previous.distance < distance) continue;
      const next = { distance, ids: [...current.ids, edge.to] };
      if (previous && comparePaths(next, previous) >= 0) continue;
      best.set(edge.to, next);
      queue.push(next);
    }
  }
  return null;
}

export function expandRealCampusStudentFlow(from, to, edges) {
  const ids = findShortestPathOnMapEdges(from, to, edges);
  if (!ids || ids.length < 2) return null;
  return joinSegments(roadSegments(ids));
}

function length(a, b) {
  return Math.hypot(b.x - a.x, b.y - a.y);
}

function arcLength(points) {
  let total = 0;
  for (let i = 1; i < points.length; i++) total += length(points[i - 1], points[i]);
  return total;
}

function sample(points, remaining) {
  for (let i = 1; i < points.length; i++) {
    const a = points[i - 1];
    const b = points[i];
    const span = length(a, b);
    if (remaining <= span || i === points.length - 1) {
      const t = Math.min(1, remaining / span);
      return {
        x: a.x + (b.x - a.x) * t,
        y: a.y + (b.y - a.y) * t,
        angle: (Math.atan2(b.y - a.y, b.x - a.x) * 180) / Math.PI,
      };
    }
    remaining -= span;
  }
}

// 先按后端逐边里程定位，再沿当前边的折线插值，避免逐边取整误差累积到路口。
export function pointOnRealRouteAtDistance(route, expanded, distanceM) {
  let remaining = Math.max(0, distanceM);
  for (const [i, span] of route.edgeLengthsM.entries()) {
    const points = expanded.edgePolylines[i];
    if (remaining === 0) return points[0];
    if (remaining === span) return points.at(-1);
    if (remaining < span) {
      const { x, y } = sample(points, arcLength(points) * remaining / span);
      return { x, y };
    }
    remaining -= span;
  }
  return expanded.edgePolylines.at(-1).at(-1);
}

export function sampleArrowsAlongPolyline(points, spacing = 96) {
  const total = arcLength(points);
  if (total < 24) return [];
  const count = Math.max(1, Math.floor(total / spacing));
  return Array.from({ length: count }, (_, i) => sample(points, total * (i + 1) / (count + 1)));
}
