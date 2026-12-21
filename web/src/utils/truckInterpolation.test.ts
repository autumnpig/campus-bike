import { describe, expect, it } from "vitest";
import type { MapNode, TripRoute } from "../api/types";
import {
  buildRoutePath,
  elapsedSimSeconds,
  pointAtDistance,
  resolveTruckPosition,
  stageDistanceRange,
  stageForTruckState,
} from "./truckInterpolation";

const nodes: MapNode[] = [
  { id: "A", type: "JUNCTION", x: 0, y: 0 },
  { id: "B", type: "STATION", x: 100, y: 0 },
  { id: "C", type: "JUNCTION", x: 100, y: 100 },
  { id: "D", type: "STATION", x: 200, y: 100 },
];

const route: TripRoute = {
  tripId: "trip-1",
  scenarioVersion: "nuist-pukou-v1",
  nodeIds: ["A", "B", "C", "D"],
  edgeLengthsM: [100, 100, 100],
  distanceM: 300,
  traveledM: 100,
  pickupNodeIndex: 1,
  stops: [
    {
      stopNo: 1,
      stationId: "st-d",
      stationName: "D 站",
      nodeId: "D",
      quantity: 4,
    },
  ],
};

const T0 = "2026-12-21T07:30:00+08:00";

describe("路线折线与里程插值", () => {
  it("按边累加里程并线性插值", () => {
    const path = buildRoutePath(route, nodes);
    expect(path).not.toBeNull();
    expect(path!.cumulativeM).toEqual([0, 100, 200, 300]);
    expect(path!.totalM).toBe(300);

    expect(pointAtDistance(path!, 0)).toMatchObject({
      x: 0,
      y: 0,
      nodeId: "A",
    });
    expect(pointAtDistance(path!, 50)).toMatchObject({
      x: 50,
      y: 0,
      nodeId: "A",
      segmentIndex: 0,
    });
    expect(pointAtDistance(path!, 150)).toMatchObject({
      x: 100,
      y: 50,
      nodeId: "B",
      segmentIndex: 1,
    });
    // 超出总里程时夹在终点节点。
    expect(pointAtDistance(path!, 999)).toMatchObject({
      x: 200,
      y: 100,
      nodeId: "D",
      distanceM: 300,
    });
  });

  it("节点缺失或边长数量不匹配时拒绝构建路线", () => {
    expect(
      buildRoutePath({ ...route, nodeIds: ["A", "MISSING"] }, nodes),
    ).toBeNull();
    expect(
      buildRoutePath({ ...route, edgeLengthsM: [100, 100] }, nodes),
    ).toBeNull();
    expect(buildRoutePath(null, nodes)).toBeNull();
  });

  it("阶段区间：空驶至装车点、装车固定、载货至最后卸车点、卸车固定", () => {
    const path = buildRoutePath(route, nodes)!;
    expect(stageDistanceRange(route, path, "EMPTY", 0)).toEqual({
      startM: 0,
      endM: 100,
      fixedNodeIndex: null,
    });
    expect(stageDistanceRange(route, path, "LOADING", 100)).toEqual({
      startM: 100,
      endM: 100,
      fixedNodeIndex: 1,
    });
    expect(stageDistanceRange(route, path, "LOADED", 100)).toEqual({
      startM: 100,
      endM: 300,
      fixedNodeIndex: null,
    });
    expect(stageDistanceRange(route, path, "UNLOADING", 300)).toEqual({
      startM: 300,
      endM: 300,
      fixedNodeIndex: 3,
    });
  });

  it("车辆状态映射到运动阶段", () => {
    expect(stageForTruckState("TO_PICKUP")).toBe("EMPTY");
    expect(stageForTruckState("LOADING")).toBe("LOADING");
    expect(stageForTruckState("IN_TRANSIT")).toBe("LOADED");
    expect(stageForTruckState("UNLOADING")).toBe("UNLOADING");
    expect(stageForTruckState("IDLE")).toBeNull();
    expect(stageForTruckState("BLOCKED")).toBeNull();
  });
});

describe("调度车按仿真时刻、阶段与边长插值", () => {
  it("载货阶段按经过的仿真时间推进，不跳变", () => {
    const position = resolveTruckPosition({
      route,
      nodes,
      stage: "LOADED",
      traveledM: 100,
      baseSimAt: T0,
      simAt: "2026-12-21T07:30:10+08:00",
      speedMps: 5,
    });
    expect(position).toMatchObject({
      x: 100,
      y: 50,
      nodeId: "B",
      stage: "LOADED",
      frozen: false,
      stale: false,
      snapped: false,
    });
    expect(position.distanceM).toBe(150);
  });

  it("暂停时严格冻结在快照里程，不随仿真时刻推进", () => {
    const position = resolveTruckPosition({
      route,
      nodes,
      stage: "LOADED",
      traveledM: 100,
      baseSimAt: T0,
      simAt: "2026-12-21T07:35:00+08:00",
      speedMps: 5,
      paused: true,
    });
    expect(position).toMatchObject({ x: 100, y: 0, frozen: true });
    expect(position.distanceM).toBe(100);
  });

  it("倍速变化时基于当前仿真时刻重算，位置连续不跳变", () => {
    const atTenSeconds = resolveTruckPosition({
      route,
      nodes,
      stage: "LOADED",
      traveledM: 100,
      baseSimAt: T0,
      simAt: "2026-12-21T07:30:10+08:00",
      speedMps: 5,
    });
    expect(atTenSeconds.distanceM).toBe(150);

    // 倍速上调后，以新倍速从同一当前仿真时刻继续外推。
    const sameInstantWithNewSpeed = resolveTruckPosition({
      route,
      nodes,
      stage: "LOADED",
      traveledM: 150,
      baseSimAt: "2026-12-21T07:30:10+08:00",
      simAt: "2026-12-21T07:30:10+08:00",
      speedMps: 10,
    });
    expect(sameInstantWithNewSpeed.x).toBeCloseTo(atTenSeconds.x!, 6);
    expect(sameInstantWithNewSpeed.y).toBeCloseTo(atTenSeconds.y!, 6);

    const laterAtDoubleSpeed = resolveTruckPosition({
      route,
      nodes,
      stage: "LOADED",
      traveledM: 150,
      baseSimAt: "2026-12-21T07:30:10+08:00",
      simAt: "2026-12-21T07:30:15+08:00",
      speedMps: 10,
    });
    expect(laterAtDoubleSpeed.distanceM).toBe(200);
    expect(laterAtDoubleSpeed).toMatchObject({ x: 100, y: 100 });
  });

  it("空驶阶段只推进到装车点，装车阶段固定在装车节点", () => {
    const empty = resolveTruckPosition({
      route,
      nodes,
      stage: "EMPTY",
      traveledM: 0,
      baseSimAt: T0,
      simAt: "2026-12-21T07:30:10+08:00",
      speedMps: 5,
    });
    expect(empty).toMatchObject({ x: 50, y: 0 });
    expect(empty.distanceM).toBe(50);

    const clamped = resolveTruckPosition({
      route,
      nodes,
      stage: "EMPTY",
      traveledM: 0,
      baseSimAt: T0,
      simAt: "2026-12-21T07:31:00+08:00",
      speedMps: 5,
    });
    expect(clamped).toMatchObject({ x: 100, y: 0, distanceM: 100 });

    const loading = resolveTruckPosition({
      route,
      nodes,
      stage: "LOADING",
      traveledM: 100,
      baseSimAt: T0,
      simAt: "2026-12-21T07:31:00+08:00",
      speedMps: 5,
    });
    expect(loading).toMatchObject({ x: 100, y: 0, nodeId: "B", snapped: true });
  });

  it("缺少路线或位置数据时停在最后确认节点并标明确认时间", () => {
    const position = resolveTruckPosition({
      route: null,
      nodes,
      stage: "LOADED",
      fallbackNodeId: "B",
      lastConfirmedAt: "2026-12-21T07:30:00+08:00",
      simAt: "2026-12-21T07:31:00+08:00",
      baseSimAt: T0,
      speedMps: 5,
    });
    expect(position).toMatchObject({
      x: 100,
      y: 0,
      nodeId: "B",
      stale: true,
      frozen: true,
      lastConfirmedAt: "2026-12-21T07:30:00+08:00",
    });

    const missingNode = resolveTruckPosition({
      route,
      nodes: nodes.filter((node) => node.id !== "C"),
      stage: "LOADED",
      fallbackNodeId: "A",
      lastConfirmedAt: T0,
    });
    expect(missingNode).toMatchObject({ x: 0, y: 0, nodeId: "A", stale: true });

    const idle = resolveTruckPosition({
      route,
      nodes,
      stage: null,
      fallbackNodeId: "D",
      lastConfirmedAt: T0,
    });
    expect(idle).toMatchObject({ x: 200, y: 100, nodeId: "D", stale: true });
  });

  it("减少动态效果时按节点离散更新，不做平滑补间", () => {
    const midEdge = resolveTruckPosition({
      route,
      nodes,
      stage: "LOADED",
      traveledM: 150,
      baseSimAt: T0,
      simAt: T0,
      reducedMotion: true,
    });
    expect(midEdge).toMatchObject({
      x: 100,
      y: 0,
      nodeId: "B",
      snapped: true,
      distanceM: 100,
    });

    const nextEdge = resolveTruckPosition({
      route,
      nodes,
      stage: "LOADED",
      traveledM: 210,
      baseSimAt: T0,
      simAt: T0,
      reducedMotion: true,
    });
    expect(nextEdge).toMatchObject({
      x: 100,
      y: 100,
      nodeId: "C",
      snapped: true,
      distanceM: 200,
    });
  });

  it("仿真时间差解析：倒退按 0，非法或缺失返回 null", () => {
    expect(elapsedSimSeconds(T0, "2026-12-21T07:30:05+08:00")).toBe(5);
    expect(elapsedSimSeconds("2026-12-21T07:30:05+08:00", T0)).toBe(0);
    expect(elapsedSimSeconds(T0, null)).toBeNull();
    expect(elapsedSimSeconds("not-a-date", T0)).toBeNull();
  });
});
