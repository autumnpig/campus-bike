import { describe, expect, it } from "vitest";
import {
  computeCtmScale,
  computeDockedTruckOffset,
  computeSafeLabelPoint,
  deriveDefaultStudentFlows,
  laneScreenOffsetPx,
  laneScreenWidthPx,
  mergeStudentFlowsBySegment,
  offsetPolylineByScreenPx,
  parseStationNumericId,
  resolveZoomTier,
  screenToUser,
} from "./mapFlowLayers";

describe("mapFlowLayers 工具函数", () => {
  it("正确划分三档缩放信息密度", () => {
    expect(resolveZoomTier(1)).toBe("overview");
    expect(resolveZoomTier(1.4)).toBe("overview");
    expect(resolveZoomTier(1.41)).toBe("mid");
    expect(resolveZoomTier(2.0)).toBe("mid");
    expect(resolveZoomTier(2.01)).toBe("detail");
    expect(resolveZoomTier(2.8)).toBe("detail");
  });

  it("按 SVG 实际尺寸计算 ctmScale 并在无尺寸时安全回退", () => {
    const scale970 = computeCtmScale({
      zoom: 1,
      viewWidth: 1600,
      viewHeight: 892,
      rectWidth: 970,
      rectHeight: 800,
    });
    expect(scale970).toBeCloseTo(970 / 1600, 4);

    const scale240 = computeCtmScale({
      zoom: 2.4,
      viewWidth: 1600,
      viewHeight: 892,
      rectWidth: 1412,
      rectHeight: 800,
    });
    expect(scale240).toBeCloseTo(1412 / (1600 / 2.4), 4);

    // jsdom 无 rect 时回退至 screenCtmA 或 zoom
    expect(
      computeCtmScale({
        zoom: 1.5,
        viewWidth: 1600,
        viewHeight: 892,
        rectWidth: 0,
        rectHeight: 0,
        screenCtmA: 1.25,
      }),
    ).toBe(1.25);

    expect(
      computeCtmScale({
        zoom: 2.2,
        viewWidth: 1600,
        viewHeight: 892,
      }),
    ).toBe(2.2);
  });

  it("三档缩放车道偏移与线宽满足屏幕空间规格", () => {
    expect(laneScreenOffsetPx("DISPATCH", "overview")).toBe(0);
    expect(laneScreenOffsetPx("RIDE", "overview")).toBe(0);
    expect(laneScreenOffsetPx("WALK", "overview")).toBe(0);
    expect(laneScreenWidthPx("DISPATCH", "overview")).toBe(2.5);

    expect(laneScreenOffsetPx("DISPATCH", "mid")).toBe(-1.5);
    expect(laneScreenOffsetPx("RIDE", "mid")).toBe(1.5);
    expect(laneScreenWidthPx("RIDE", "mid")).toBe(2);

    expect(laneScreenOffsetPx("DISPATCH", "detail")).toBe(-3);
    expect(laneScreenOffsetPx("RIDE", "detail")).toBe(0);
    expect(laneScreenOffsetPx("WALK", "detail")).toBe(3);
    expect(laneScreenWidthPx("WALK", "detail")).toBe(2);
  });

  it("折线法向量偏移按 1 / ctmScale 换算", () => {
    const pts = [
      { x: 0, y: 0 },
      { x: 100, y: 0 },
    ];
    const shifted = offsetPolylineByScreenPx(pts, 3, 0.5);
    expect(shifted[0].y).toBeCloseTo(screenToUser(3, 0.5), 4);
    expect(shifted[1].y).toBeCloseTo(6, 4);
  });

  it("停靠在站点圆上的调度车向外侧偏移 22px 屏幕像素并返回引导线", () => {
    const placed = computeDockedTruckOffset(
      { x: 100, y: 100 },
      [{ id: "id-S01", code: "S01", x: 100, y: 100 }],
      1,
      { x: 800, y: 446 },
    );
    expect(placed.dockedStationId).toBe("id-S01");
    expect(placed.leaderFrom).toEqual({ x: 100, y: 100 });
    expect(Math.hypot(placed.x - 100, placed.y - 100)).toBeCloseTo(22, 3);
  });

  it("标注点与起终点站点圆心保持 >= 22px 屏幕间距", () => {
    const pt = computeSafeLabelPoint(
      [
        { x: 100, y: 100 },
        { x: 200, y: 100 },
      ],
      { x: 100, y: 100 },
      { x: 200, y: 100 },
      1,
      22,
    );
    expect(pt).not.toBeNull();
    expect(Math.hypot(pt!.x - 100, pt!.y - 100)).toBeGreaterThanOrEqual(22);
    expect(Math.hypot(pt!.x - 200, pt!.y - 100)).toBeGreaterThanOrEqual(22);
  });

  it("正确解析数字站点编号、合并同段流向并推导默认早高峰潮汐", () => {
    expect(parseStationNumericId("id-S01")).toBe(1);
    expect(parseStationNumericId("S24")).toBe(24);
    expect(parseStationNumericId(5)).toBe(5);

    const merged = mergeStudentFlowsBySegment([
      { id: "a", fromStationId: 1, toStationId: 10, mode: "RIDE", count: 5 },
      { id: "b", fromStationId: 1, toStationId: 10, mode: "RIDE", count: 7 },
    ]);
    expect(merged).toHaveLength(1);
    expect(merged[0].count).toBe(12);

    const auto = deriveDefaultStudentFlows(
      [
        {
          stationId: "id-S01",
          code: "S01",
          name: "文园西",
          area: "WEST",
          capacity: 60,
          onHand: 10,
          reservedOut: 0,
          reservedIn: 0,
          target: 30,
          gap: 10,
          availableSurplus: 0,
          alertOpen: true,
          alertCycle: 0,
          simAt: "2026-12-21T07:30:00+08:00",
        },
        {
          stationId: "id-S13",
          code: "S13",
          name: "揽江楼",
          area: "CENTRAL",
          capacity: 60,
          onHand: 20,
          reservedOut: 0,
          reservedIn: 0,
          target: 30,
          gap: 0,
          availableSurplus: 0,
          alertOpen: false,
          alertCycle: 0,
          simAt: "2026-12-21T07:30:00+08:00",
        },
      ],
      "07:30",
    );
    expect(auto.some((f) => f.mode === "RIDE")).toBe(true);
    expect(auto.some((f) => f.mode === "WALK")).toBe(true);
    expect(auto[0].fromStationId).toBe(1);
    expect(auto[0].toStationId).toBe(13);
  });
});
