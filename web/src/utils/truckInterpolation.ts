/**
 * 调度车沿趟次路线的纯函数位置插值。
 *
 * 依据 docs/DESIGN.md 第 4 节：车辆位置按仿真时刻、阶段和边长插值；
 * 暂停冻结，倍速变化时基于当前仿真时刻重算而不累积动画状态；
 * 缺少位置数据时停在最后确认节点并标明时间；减少动态效果时按节点离散更新。
 *
 * 本模块只做视觉定位，不修改任何库存、载货或送达状态。
 */

import type { MapNode, TripRoute, TruckState } from "../api/types";

/** 车辆在当前趟次中的业务阶段，用于确定插值区间。 */
export type TruckMotionStage = "EMPTY" | "LOADING" | "LOADED" | "UNLOADING";

/** 车辆状态到路线阶段的映射；IDLE 与 BLOCKED 无运动阶段。 */
const STAGE_BY_TRUCK_STATE: Readonly<
  Record<TruckState, TruckMotionStage | null>
> = {
  IDLE: null,
  TO_PICKUP: "EMPTY",
  LOADING: "LOADING",
  IN_TRANSIT: "LOADED",
  UNLOADING: "UNLOADING",
  BLOCKED: null,
};

const EPSILON = 1e-6;

export type NodeLookup = readonly MapNode[] | ReadonlyMap<string, MapNode>;

export function stageForTruckState(state: TruckState): TruckMotionStage | null {
  return STAGE_BY_TRUCK_STATE[state] ?? null;
}

function toNodeMap(nodes: NodeLookup | null | undefined): Map<string, MapNode> {
  if (!nodes) {
    return new Map();
  }
  if (nodes instanceof Map) {
    return new Map(nodes);
  }
  if (typeof (nodes as ReadonlyMap<string, MapNode>).get === "function") {
    return new Map(nodes as ReadonlyMap<string, MapNode>);
  }
  return new Map(
    (nodes as readonly MapNode[]).map((node) => [node.id, node] as const),
  );
}

export interface RouteSegment {
  /** 在 segments 数组中的序号（可能包含零长度边）。 */
  index: number;
  fromIndex: number;
  fromId: string;
  toId: string;
  fromX: number;
  fromY: number;
  toX: number;
  toY: number;
  lengthM: number;
  startM: number;
  endM: number;
}

export interface RoutePath {
  nodeIds: readonly string[];
  segments: readonly RouteSegment[];
  /** 每个节点索引处的累计里程（米）。 */
  cumulativeM: readonly number[];
  totalM: number;
}

/**
 * 由 TripRoute 的 nodeIds 与 edgeLengthsM 构建带累计里程的路线折线。
 * 节点缺失、边数与节点数不匹配或长度非法时返回 null。
 */
export function buildRoutePath(
  route: TripRoute | null | undefined,
  nodes: NodeLookup | null | undefined,
): RoutePath | null {
  if (!route || route.nodeIds.length < 2) {
    return null;
  }
  if (route.edgeLengthsM.length !== route.nodeIds.length - 1) {
    return null;
  }
  const nodeMap = toNodeMap(nodes);
  const coordinates: { x: number; y: number }[] = [];
  for (const nodeId of route.nodeIds) {
    const node = nodeMap.get(nodeId);
    if (!node || !Number.isFinite(node.x) || !Number.isFinite(node.y)) {
      return null;
    }
    coordinates.push({ x: node.x, y: node.y });
  }

  const segments: RouteSegment[] = [];
  const cumulativeM: number[] = [0];
  let cursor = 0;
  for (let index = 0; index < route.edgeLengthsM.length; index += 1) {
    const lengthM = route.edgeLengthsM[index];
    if (!Number.isFinite(lengthM) || lengthM < 0) {
      return null;
    }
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

export interface RoutePoint {
  /** 场景米制坐标。 */
  x: number;
  y: number;
  /** 当前所在边的起点节点；到达终点时为终点节点。 */
  nodeId: string;
  /** 当前边起点节点索引，用于减少动态效果时的离散吸附。 */
  nodeIndex: number;
  /** 所在边在 segments 中的序号。 */
  segmentIndex: number;
  /** 沿路线已行驶里程（米），已夹在 [0, totalM]。 */
  distanceM: number;
}

function clamp(value: number, min: number, max: number): number {
  return Math.min(Math.max(value, min), max);
}

/** 沿路线折线按米制里程线性插值。 */
export function pointAtDistance(
  path: RoutePath,
  distanceM: number,
): RoutePoint | null {
  if (path.segments.length === 0) {
    return null;
  }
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
    if (segment.lengthM <= 0) {
      continue;
    }
    if (safeDistance <= segment.endM + EPSILON) {
      const ratio = clamp(
        (safeDistance - segment.startM) / segment.lengthM,
        0,
        1,
      );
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

export interface StageDistanceRange {
  /** 阶段允许的最小里程（米）。 */
  startM: number;
  /** 阶段允许的最大里程（米）。 */
  endM: number;
  /** 装车/卸车阶段固定停靠的节点索引；运动中为 null。 */
  fixedNodeIndex: number | null;
}

function stopNodeIndexes(
  route: TripRoute,
  path: RoutePath,
): { nodeIndex: number; distanceM: number }[] {
  const result: { nodeIndex: number; distanceM: number }[] = [];
  for (const stop of route.stops) {
    const nodeIndex = path.nodeIds.indexOf(stop.nodeId);
    if (nodeIndex >= 0) {
      result.push({ nodeIndex, distanceM: path.cumulativeM[nodeIndex] });
    }
  }
  result.sort((a, b) => a.nodeIndex - b.nodeIndex);
  return result;
}

/**
 * 计算阶段对应的里程区间：
 * - EMPTY：起点至装车节点；
 * - LOADING：固定停靠在装车节点；
 * - LOADED：装车节点至最后一个卸车站点（端点取自 stops，缺省取路线终点）；
 * - UNLOADING：固定停靠在已到达的最后一个卸车站点。
 */
export function stageDistanceRange(
  route: TripRoute,
  path: RoutePath,
  stage: TruckMotionStage,
  traveledM: number,
): StageDistanceRange {
  const lastNodeIndex = path.nodeIds.length - 1;
  const pickupIndex = clamp(
    Math.trunc(route.pickupNodeIndex ?? 0),
    0,
    lastNodeIndex,
  );
  const pickupM = path.cumulativeM[pickupIndex];
  const stops = stopNodeIndexes(route, path);

  switch (stage) {
    case "EMPTY":
      return { startM: 0, endM: pickupM, fixedNodeIndex: null };
    case "LOADING":
      return { startM: pickupM, endM: pickupM, fixedNodeIndex: pickupIndex };
    case "LOADED": {
      const afterPickup = stops.filter((stop) => stop.nodeIndex >= pickupIndex);
      // 合趟载货时最多推进至当前尚未到达的下一卸车站，绝不越过未卸车的中间站。
      const nextStop = afterPickup.find((stop) => stop.distanceM > traveledM);
      const lastStop = afterPickup[afterPickup.length - 1];
      const endM = nextStop
        ? nextStop.distanceM
        : lastStop
          ? lastStop.distanceM
          : path.totalM;
      return {
        startM: pickupM,
        endM: Math.max(pickupM, endM),
        fixedNodeIndex: null,
      };
    }
    case "UNLOADING": {
      if (stops.length === 0) {
        return {
          startM: pickupM,
          endM: pickupM,
          fixedNodeIndex: pickupIndex,
        };
      }
      const reached = stops.filter(
        (stop) => stop.nodeIndex >= pickupIndex && stop.distanceM <= traveledM,
      );
      const target =
        reached.length > 0 ? reached[reached.length - 1] : stops[0];
      return {
        startM: target.distanceM,
        endM: target.distanceM,
        fixedNodeIndex: target.nodeIndex,
      };
    }
  }
}

/** 两个仿真时刻之间的真实秒数差；无法解析时返回 null，倒退按 0 处理。 */
export function elapsedSimSeconds(
  from: string | null | undefined,
  to: string | null | undefined,
): number | null {
  if (!from || !to) {
    return null;
  }
  const start = Date.parse(from);
  const end = Date.parse(to);
  if (!Number.isFinite(start) || !Number.isFinite(end)) {
    return null;
  }
  return Math.max(0, (end - start) / 1000);
}

export interface TruckPositionInput {
  route: TripRoute | null | undefined;
  nodes: NodeLookup | null | undefined;
  /** 由 TruckState 映射得到的运动阶段；空表示无路线运动。 */
  stage: TruckMotionStage | null;
  /** 快照观测时刻的已行驶里程（米）；缺省取 route.traveledM。 */
  traveledM?: number;
  /** 观测时刻（仿真时间）；缺省时不按时间外推。 */
  baseSimAt?: string | null;
  /** 当前仿真时刻（仿真时间）。 */
  simAt?: string | null;
  /** 车辆速度（米/仿真秒）；缺省或非正数时不外推。 */
  speedMps?: number;
  /** 仿真暂停时严格冻结在快照里程。 */
  paused?: boolean;
  /** 减少动态效果时按节点离散更新，不做平滑补间。 */
  reducedMotion?: boolean;
  /** 缺少路线数据时用于停靠的最后确认节点编号。 */
  fallbackNodeId?: string | null;
  /** 最后确认位置的仿真时间。 */
  lastConfirmedAt?: string | null;
}

export interface TruckPosition {
  /** 场景米制坐标；完全缺失时为 null。 */
  x: number | null;
  y: number | null;
  nodeId: string | null;
  segmentIndex: number | null;
  distanceM: number;
  stage: TruckMotionStage | null;
  /** 暂停或数据缺失导致的冻结。 */
  frozen: boolean;
  /** 缺少路线/位置数据，停在最后确认节点。 */
  stale: boolean;
  lastConfirmedAt: string | null;
  /** 是否按节点离散吸附（减少动态效果）。 */
  snapped: boolean;
}

/**
 * 计算调度车在当前仿真时刻的位置。
 * 纯函数：相同输入恒得相同输出，倍速变化只需传入新的 simAt 即可重算。
 */
export function resolveTruckPosition(input: TruckPositionInput): TruckPosition {
  const nodeMap = toNodeMap(input.nodes);
  const lastConfirmedAt = input.lastConfirmedAt ?? null;
  const fallbackId = input.fallbackNodeId ?? null;
  const fallbackNode =
    fallbackId !== null ? (nodeMap.get(fallbackId) ?? null) : null;
  const reducedMotion = input.reducedMotion === true;
  const paused = input.paused === true;

  const rawTraveled =
    input.traveledM !== undefined
      ? input.traveledM
      : (input.route?.traveledM ?? 0);
  const baseDistance = Number.isFinite(rawTraveled)
    ? Math.max(0, rawTraveled)
    : 0;

  const stalePosition = (): TruckPosition => ({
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
  if (!route || !stage) {
    return stalePosition();
  }
  const path = buildRoutePath(route, input.nodes);
  if (!path) {
    return stalePosition();
  }

  let distanceM = baseDistance;
  if (!paused) {
    const elapsed = elapsedSimSeconds(input.baseSimAt ?? null, input.simAt);
    const speed = input.speedMps ?? 0;
    if (
      elapsed !== null &&
      elapsed > 0 &&
      Number.isFinite(speed) &&
      speed > 0
    ) {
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
  if (!point) {
    return stalePosition();
  }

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
