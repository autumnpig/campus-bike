import { describe, expect, it } from "vitest";
import type { MapNode, TripRoute } from "../api/types";
import { NUIST_REAL_NODE_COORDS } from "../data/nuistRealMap";
import {
  expandRealCampusRoute,
  expandRealCampusStudentFlow,
  pointOnRealRouteAtDistance,
  sampleArrowsAlongPolyline,
} from "./realRouteGeometry";

describe("真实校园路网路径展开与贴路插值", () => {
  it("全部 66 个标准场景节点（S01–S24、B01–B24、J01–J15、D01–D03）均有真实坐标，绝不回退旧坐标", () => {
    for (let i = 1; i <= 24; i += 1) {
      const num = String(i).padStart(2, "0");
      expect(NUIST_REAL_NODE_COORDS[`S${num}`]).toBeDefined();
      expect(NUIST_REAL_NODE_COORDS[`B${num}`]).toBeDefined();
    }
    for (let i = 1; i <= 15; i += 1) {
      const num = String(i).padStart(2, "0");
      expect(NUIST_REAL_NODE_COORDS[`J${num}`]).toBeDefined();
    }
    for (let i = 1; i <= 3; i += 1) {
      expect(NUIST_REAL_NODE_COORDS[`D0${i}`]).toBeDefined();
    }
  });

  it("文园西 -> 文园东（S01 -> B01 -> J01 -> B02 -> S02）严格沿西苑真实道路展开，不向北跳出至万家坝路", () => {
    const route: TripRoute = {
      tripId: "trip-wenyuan",
      scenarioVersion: "nuist-pukou-v1",
      nodeIds: ["S01", "B01", "J01", "B02", "S02"],
      edgeLengthsM: [10, 106, 106, 10],
      distanceM: 232,
      traveledM: 116,
      pickupNodeIndex: 0,
      stops: [
        {
          stopNo: 1,
          stationId: "2",
          stationName: "文园东",
          nodeId: "S02",
          quantity: 6,
        },
      ],
    };

    const expanded = expandRealCampusRoute(route, new Map<string, MapNode>());
    expect(expanded).not.toBeNull();
    expect(expanded!.edgePolylines).toHaveLength(4);
    expect(expanded!.loadedPoints.length).toBeGreaterThanOrEqual(5);

    // 路径全部停留在文园片区（y ∈ [245, 380], x ∈ [110, 315]），不会出现 y < 220 的万家坝路跳变。
    for (const pt of expanded!.loadedPoints) {
      expect(pt.y).toBeGreaterThan(240);
      expect(pt.y).toBeLessThan(385);
      expect(pt.x).toBeGreaterThan(105);
      expect(pt.x).toBeLessThan(315);
    }

    // 在路口 J01 处（累计 116m）插值点精确落在 J01 路口坐标上。
    const atJ01 = pointOnRealRouteAtDistance(route, expanded!, 116);
    expect(atJ01).not.toBeNull();
    expect(atJ01!.x).toBeCloseTo(NUIST_REAL_NODE_COORDS.J01.x, 1);
    expect(atJ01!.y).toBeCloseTo(NUIST_REAL_NODE_COORDS.J01.y, 1);

    const arrows = sampleArrowsAlongPolyline(expanded!.loadedPoints, 96);
    expect(arrows.length).toBeGreaterThanOrEqual(1);
  });

  it("学生流向（S01 -> S12）严格沿真实校内路网展开多段折线，绝不退化为两点穿楼直线", () => {
    const pts = expandRealCampusStudentFlow(
      "S01",
      "S12",
      [],
      new Map<string, MapNode>(),
    );
    expect(pts).not.toBeNull();
    expect(pts!.length).toBeGreaterThanOrEqual(8);
    expect(pts![0].x).toBeCloseTo(NUIST_REAL_NODE_COORDS.S01.x, 1);
    expect(pts![0].y).toBeCloseTo(NUIST_REAL_NODE_COORDS.S01.y, 1);
    const last = pts![pts!.length - 1];
    expect(last.x).toBeCloseTo(NUIST_REAL_NODE_COORDS.S12.x, 1);
    expect(last.y).toBeCloseTo(NUIST_REAL_NODE_COORDS.S12.y, 1);
  });
});
