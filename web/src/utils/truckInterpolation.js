/**
 * 调度车沿趟次路线的纯函数位置插值工具。
 * 按仿真时刻、业务阶段（空驶/装车/在途/卸车）与边长进行定位，仅用于地图视觉展示。
 */

const STAGE_BY_TRUCK_STATE = {
  IDLE: null,
  TO_PICKUP: "EMPTY",
  LOADING: "LOADING",
  IN_TRANSIT: "LOADED",
  UNLOADING: "UNLOADING",
};

const EPSILON = 1e-6;

export function stageForTruckState(state) {
  return STAGE_BY_TRUCK_STATE[state] ?? null;
}

function toNodeMap(nodes) {
  if (!nodes) return new Map();
  if (nodes instanceof Map) return new Map(nodes);
  if (typeof nodes.get === "function") return new Map(nodes);
  return new Map(nodes.map((node) => [node.id, node]));
}

function clamp(value, min, max) {
  return Math.min(Math.max(value, min), max);
}

/** 由 TripRoute 的 nodeIds 与 edgeLengthsM 构建带累计里程的路线折线 */
export function buildRoutePath(route, nodes) {
  if (!route || !Array.isArray(route.nodeIds) || route.nodeIds.length < 2) {
    return null;
  }
  if (
    !Array.isArray(route.edgeLengthsM) ||
    route.edgeLengthsM.length !== route.nodeIds.length - 1
  ) {
    return null;
  }

  const nodeMap = toNodeMap(nodes);
  const coordinates = [];
  for (const nodeId of route.nodeIds) {
    const node = nodeMap.get(nodeId);
    if (!node || !Number.isFinite(node.x) || !Number.isFinite(node.y)) {
      return null;
    }
    coordinates.push({ x: node.x, y: node.y });
  }

  const segments = [];
  const cumulativeM = [0];
  let cursor = 0;
  for (let index = 0; index < route.edgeLengthsM.length; index += 1) {
    const lengthM = route.edgeLengthsM[index];
    if (!Number.isFinite(lengthM) || lengthM < 0) return null;
    const from = coordinates[index];
    const to = coordinates[index + 1];
    const startM = cursor;
    const endM = cursor + lengthM;
    segments.push({
      index,
      fromIndex: index,
      fromId: route.nodeIds[index],
      toId: route.nodeIds[index + 1],
      fromX: from.x,
      fromY: from.y,
      toX: to.x,
      toY: to.y,
      lengthM,
      startM,
      endM,
    });
    cursor = endM;
    cumulativeM.push(cursor);
  }

  return {
    nodeIds: [...route.nodeIds],
    segments,
    cumulativeM,
    totalM: cursor,
  };
}

/** 沿路线折线按米制里程线性插值 */
export function pointAtDistance(path, distanceM) {
  if (path.segments.length === 0) return null;
  const safeDistance = Number.isFinite(distanceM)
    ? clamp(distanceM, 0, path.totalM)
    : 0;

  if (safeDistance >= path.totalM - EPSILON) {
    const lastIndex = path.nodeIds.length - 1;
    const last = path.segments[path.segments.length - 1];
    return {
      x: last.toX,
      y: last.toY,
      nodeId: path.nodeIds[lastIndex],
      nodeIndex: lastIndex,
      segmentIndex: last.index,
      distanceM: path.totalM,
    };
  }

  for (const segment of path.segments) {
    if (segment.lengthM <= 0) continue;
    if (safeDistance <= segment.endM + EPSILON) {
      const ratio = clamp((safeDistance - segment.startM) / segment.lengthM, 0, 1);
      return {
        x: segment.fromX + (segment.toX - segment.fromX) * ratio,
        y: segment.fromY + (segment.toY - segment.fromY) * ratio,
        nodeId: segment.fromId,
        nodeIndex: segment.fromIndex,
        segmentIndex: segment.index,
        distanceM: safeDistance,
      };
    }
  }

  const last = path.segments[path.segments.length - 1];
  return {
    x: last.toX,
    y: last.toY,
    nodeId: last.toId,
    nodeIndex: path.nodeIds.length - 1,
    segmentIndex: last.index,
    distanceM: path.totalM,
  };
}

function stopNodeIndexes(route, path) {
  const result = [];
  let cursor = (route.pickupNodeIndex ?? 0) + 1;
  for (const stop of route.stops ?? []) {
    const nodeIndex = path.nodeIds.indexOf(stop.nodeId, cursor);
    if (nodeIndex >= 0) {
      result.push({ nodeIndex, distanceM: path.cumulativeM[nodeIndex] });
      cursor = nodeIndex + 1;
    }
  }
  result.sort((a, b) => a.nodeIndex - b.nodeIndex);
  return result;
}

/** 计算当前业务阶段对应的合法里程区间 */
export function stageDistanceRange(route, path, stage, traveledM) {
  const lastNodeIndex = path.nodeIds.length - 1;
  const pickupIndex = clamp(Math.trunc(route.pickupNodeIndex ?? 0), 0, lastNodeIndex);
  const pickupM = path.cumulativeM[pickupIndex];
  const stops = stopNodeIndexes(route, path);

  switch (stage) {
    case "EMPTY":
      return { startM: 0, endM: pickupM, fixedNodeIndex: null };
    case "LOADING":
      return { startM: pickupM, endM: pickupM, fixedNodeIndex: pickupIndex };
    case "LOADED": {
      const afterPickup = stops.filter((stop) => stop.nodeIndex >= pickupIndex);
      const nextStop = afterPickup.find((stop) => stop.distanceM > traveledM);
      const lastStop = afterPickup[afterPickup.length - 1];
      const endM = nextStop
        ? nextStop.distanceM
        : lastStop
          ? lastStop.distanceM
          : path.totalM;
      return { startM: pickupM, endM: Math.max(pickupM, endM), fixedNodeIndex: null };
    }
    case "UNLOADING": {
      if (stops.length === 0) {
        return { startM: pickupM, endM: pickupM, fixedNodeIndex: pickupIndex };
      }
      const reached = stops.filter(
        (stop) => stop.nodeIndex >= pickupIndex && stop.distanceM <= traveledM,
      );
      const target = reached.length > 0 ? reached[reached.length - 1] : stops[0];
      return {
        startM: target.distanceM,
        endM: target.distanceM,
        fixedNodeIndex: target.nodeIndex,
      };
    }
    default:
      return { startM: 0, endM: path.totalM, fixedNodeIndex: null };
  }
}

export function elapsedSimSeconds(from, to) {
  if (!from || !to) return null;
  const start = Date.parse(from);
  const end = Date.parse(to);
  if (!Number.isFinite(start) || !Number.isFinite(end)) return null;
  return Math.max(0, (end - start) / 1000);
}

/** 计算调度车在当前仿真时刻的位置 */
export function resolveTruckPosition(input) {
  const nodeMap = toNodeMap(input.nodes);
  const lastConfirmedAt = input.lastConfirmedAt ?? null;
  const fallbackId = input.fallbackNodeId ?? null;
  const fallbackNode = fallbackId !== null ? (nodeMap.get(fallbackId) ?? null) : null;
  const reducedMotion = input.reducedMotion === true;
  const paused = input.paused === true;

  const rawTraveled =
    input.traveledM !== undefined ? input.traveledM : (input.route?.traveledM ?? 0);
  const baseDistance = Number.isFinite(rawTraveled) ? Math.max(0, rawTraveled) : 0;

  const stalePosition = () => ({
    x: fallbackNode ? fallbackNode.x : null,
    y: fallbackNode ? fallbackNode.y : null,
    nodeId: fallbackId,
    segmentIndex: null,
    distanceM: baseDistance,
    stage: input.stage ?? null,
    frozen: true,
    stale: true,
    lastConfirmedAt,
    snapped: reducedMotion,
  });

  const route = input.route;
  const stage = input.stage;
  if (!route || !stage) return stalePosition();

  const path = buildRoutePath(route, input.nodes);
  if (!path) return stalePosition();

  let distanceM = baseDistance;
  if (!paused) {
    const elapsed = elapsedSimSeconds(input.baseSimAt ?? null, input.simAt);
    const speed = input.speedMps ?? 0;
    if (elapsed !== null && elapsed > 0 && Number.isFinite(speed) && speed > 0) {
      distanceM += elapsed * speed;
    }
  }

  const range = stageDistanceRange(route, path, stage, distanceM);
  if (range.fixedNodeIndex !== null) {
    const nodeId = path.nodeIds[range.fixedNodeIndex];
    const node = nodeMap.get(nodeId);
    return {
      x: node ? node.x : null,
      y: node ? node.y : null,
      nodeId,
      segmentIndex: null,
      distanceM: path.cumulativeM[range.fixedNodeIndex],
      stage,
      frozen: paused,
      stale: false,
      lastConfirmedAt,
      snapped: true,
    };
  }

  const clamped = clamp(distanceM, range.startM, range.endM);
  const point = pointAtDistance(path, clamped);
  if (!point) return stalePosition();

  if (reducedMotion) {
    const snappedNodeId = path.nodeIds[point.nodeIndex];
    const snappedNode = nodeMap.get(snappedNodeId);
    return {
      x: snappedNode ? snappedNode.x : null,
      y: snappedNode ? snappedNode.y : null,
      nodeId: snappedNodeId,
      segmentIndex: point.segmentIndex,
      distanceM: path.cumulativeM[point.nodeIndex] ?? point.distanceM,
      stage,
      frozen: paused,
      stale: false,
      lastConfirmedAt,
      snapped: true,
    };
  }

  return {
    x: point.x,
    y: point.y,
    nodeId: point.nodeId,
    segmentIndex: point.segmentIndex,
    distanceM: point.distanceM,
    stage,
    frozen: paused,
    stale: false,
    lastConfirmedAt,
    snapped: false,
  };
}
