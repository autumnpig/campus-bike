import assert from "node:assert/strict";
import test from "node:test";
import campus from "../../backend/src/main/resources/scenarios/nuist-pukou-v1.json" with { type: "json" };
import {
  getRealEdgePolyline,
  NUIST_METERS_PER_UNIT as scale,
  NUIST_REAL_EDGE_POLYLINES as lines,
  NUIST_REAL_HEIGHT as height,
  NUIST_REAL_NODE_COORDS as coords,
  NUIST_REAL_WIDTH as width,
} from "../src/data/nuistRealMap.js";
import {
  expandRealCampusRoute,
  expandRealCampusStudentFlow,
  findShortestPathOnMapEdges,
  pointOnRealRouteAtDistance,
} from "../src/utils/realRouteGeometry.js";
import { resolveTruckPosition } from "../src/utils/truckInterpolation.js";
import { updateMotion, advanceMotion } from "../src/utils/truckMotion.js";
import { deriveDefaultStudentFlows } from "../src/utils/mapFlowLayers.js";
import { resolveTidalPeriod } from "../src/stores/appState.js";

const meters = new Map(campus.edges.map((e) => [e.from + "|" + e.to, e.lengthM]));
const nodes = new Map(Object.entries(coords));

test("场景节点与底图使用相同的米制投影和片区范围", () => {
  assert.equal(campus.widthM, Math.round(width * scale));
  assert.equal(campus.heightM, Math.round(height * scale));
  const all = [...campus.stations, ...campus.buildings, ...campus.junctions, ...campus.depots];
  assert.equal(nodes.size, all.length);
  for (const { code, x, y, area } of all) {
    const point = nodes.get(code);
    assert.ok(Math.abs(x - point.x * scale) <= 1, code);
    assert.ok(Math.abs(y - (height - point.y) * scale) <= 1, code);
    if (area) {
      const bounds = campus.areas.find((a) => a.code === area);
      assert.ok(x >= bounds.xMinM && x < bounds.xMaxExclusiveM, code);
      assert.ok(y >= bounds.yMinM && y <= bounds.yMaxM, code);
    }
  }
});

test("每条有向道路的端点、方向和整米长度与完整折线一致", () => {
  assert.equal(meters.size, Object.keys(lines).length * 2);
  for (const { from, to, lengthM } of campus.edges) {
    const points = getRealEdgePolyline(from, to);
    assert.deepEqual(points[0], coords[from]);
    assert.deepEqual(points.at(-1), coords[to]);
    assert.deepEqual([...points].reverse(), getRealEdgePolyline(to, from));
    let length = 0;
    for (let i = 1; i < points.length; i++) {
      const a = points[i - 1], b = points[i];
      const span = Math.hypot(b.x - a.x, b.y - a.y);
      assert.ok(span > 0);
      length += span;
    }
    assert.equal(Math.round(length * scale), lengthM, from + " → " + to);
  }
});

function routeFor(nodeIds, pickupNodeIndex = 0) {
  const edgeLengthsM = nodeIds.slice(1).map((to, i) => meters.get(nodeIds[i] + "|" + to));
  return { nodeIds, pickupNodeIndex, edgeLengthsM };
}

function trip(id, from, to) {
  const route = routeFor(findShortestPathOnMapEdges(from, to, campus.edges));
  route.tripId = id;
  route.distanceM = route.edgeLengthsM.reduce((sum, m) => sum + m, 0);
  const expanded = expandRealCampusRoute(route);
  return (distanceM = route.distanceM) => ({
    route, expanded, distanceM, point: pointOnRealRouteAtDistance(route, expanded, distanceM),
  });
}

test("轮询期间沿道路连续转弯，重复快照不会让车辆倒退", () => {
  const snapshot = trip(1, "D01", "S06");
  let motion = updateMotion(null, snapshot(0), 60);
  motion = updateMotion(motion, snapshot(100), 60);
  advanceMotion(motion, 22 / 250);
  assert.deepEqual(motion.point, coords.R011);
  motion = updateMotion(motion, snapshot(100), 60);
  advanceMotion(motion, 68 / 250);
  assert.deepEqual(motion.point, coords.R008);
  motion = updateMotion(motion, snapshot(), 60);
  advanceMotion(motion, 1);
  assert.deepEqual(motion.point, coords.S06);
  assert.equal(motion.legs.length, 0);
});

test("跨趟刷新必须经过卸车站，趟次结束后沿剩余道路抵达停靠位置", () => {
  const first = trip(1, "S03", "S02");
  const second = trip(2, "S02", "S01");
  let motion = updateMotion(null, first(first().route.distanceM - 25), 60);
  motion = updateMotion(motion, second(50), 60);
  advanceMotion(motion, 0.1);
  assert.deepEqual(motion.point, coords.S02);
  advanceMotion(motion, 0.2);
  assert.deepEqual(motion.point, second(50).point);
  motion = updateMotion(motion, { point: coords.S01, route: null }, 60);
  advanceMotion(motion, 0.1);
  assert.notDeepEqual(motion.point, coords.S01);
  advanceMotion(motion, 1);
  assert.deepEqual(motion.point, coords.S01);
});

test("所有站点及车库到各站的路线逐边到达路口，学生与调度路线一致", () => {
  for (const { code: from } of [...campus.stations, ...campus.depots]) {
    for (const { code: to } of campus.stations) {
      if (from === to) continue;
      const ids = findShortestPathOnMapEdges(from, to, campus.edges);
      assert.equal(new Set(ids).size, ids.length);
      const route = routeFor(ids);
      const expanded = expandRealCampusRoute(route);
      assert.deepEqual(expanded.loadedPoints, expandRealCampusStudentFlow(from, to, campus.edges));
      let distance = 0;
      for (const [i, id] of ids.entries()) {
        assert.deepEqual(pointOnRealRouteAtDistance(route, expanded, distance), coords[id]);
        distance += route.edgeLengthsM[i] ?? 0;
      }
    }
  }
});

test("返回出发站卸车时使用装车后的停靠位置", () => {
  const out = findShortestPathOnMapEdges("S08", "S03", campus.edges);
  const back = findShortestPathOnMapEdges("S03", "S08", campus.edges);
  const route = routeFor([...out, ...back.slice(1)], out.length - 1);
  route.stops = [{ nodeId: "S08" }];
  route.traveledM = route.edgeLengthsM.reduce((a, b) => a + b);
  const expanded = expandRealCampusRoute(route);
  assert.deepEqual(expanded.emptyPoints.at(-1), coords.S03);
  assert.deepEqual(expanded.loadedPoints[0], coords.S03);
  const position = resolveTruckPosition({ route, nodes, stage: "UNLOADING" });
  assert.equal(position.distanceM, route.traveledM);
});

test("早课前、午高峰、晚高峰的流向遵循场景起止站配置", () => {
  for (const [time, index] of [["07:29", 0], ["11:55", 2], ["17:50", 4]]) {
    const period = resolveTidalPeriod(`2026-12-21T${time}:00+08:00`);
    const flows = deriveDefaultStudentFlows(campus.stations, period);
    const profile = campus.rideProfiles[index];
    assert.ok(flows.length > 0);
    for (const flow of flows) {
      const from = campus.stations[flow.fromStationId - 1];
      const to = campus.stations[flow.toStationId - 1];
      assert.ok(profile.originSequence.includes(from.k));
      assert.ok(profile.destinationSequence.includes(to.k));
    }
  }
});
