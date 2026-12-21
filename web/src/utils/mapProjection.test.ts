import { describe, expect, it } from "vitest";
import {
  createMapProjection,
  layoutLabels,
  MAP_PADDING,
  SCENARIO_HEIGHT_M,
  SCENARIO_WIDTH_M,
} from "./mapProjection";

describe("场景米制坐标等比投影", () => {
  it("默认按 2440×760 米、四周 24 px 留白生成 viewBox", () => {
    const projection = createMapProjection();
    expect(projection.widthM).toBe(SCENARIO_WIDTH_M);
    expect(projection.heightM).toBe(SCENARIO_HEIGHT_M);
    expect(projection.padding).toBe(MAP_PADDING);
    expect(projection.viewWidth).toBe(2440 + 48);
    expect(projection.viewHeight).toBe(760 + 48);
    expect(projection.viewBox).toBe("0 0 2488 808");
  });

  it("x 轴向东、y 轴翻转向上为北，并保留 24 px 边界留白", () => {
    const projection = createMapProjection();
    // 场景西南角 (0,0) 位于 SVG 左下（y 向下，所以为最大值）。
    expect(projection.project({ x: 0, y: 0 })).toEqual({
      x: 24,
      y: 24 + 760,
    });
    // 场景东北角位于 SVG 右上。
    expect(projection.project({ x: 2440, y: 760 })).toEqual({
      x: 24 + 2440,
      y: 24,
    });
    const south = projection.project({ x: 500, y: 100 });
    const north = projection.project({ x: 500, y: 600 });
    expect(north.y).toBeLessThan(south.y);
    expect(north.x).toBe(south.x);
  });

  it("等比缩放：SVG 距离与米制距离一致，不按屏幕像素反算", () => {
    const projection = createMapProjection();
    const a = projection.project({ x: 100, y: 200 });
    const b = projection.project({ x: 340, y: 500 });
    const svgDistance = Math.hypot(b.x - a.x, b.y - a.y);
    expect(svgDistance).toBeCloseTo(Math.hypot(240, 300), 6);
    expect(projection.projectLength(123.5)).toBe(123.5);

    const custom = createMapProjection({ widthM: 1200, heightM: 600 });
    expect(custom.viewWidth).toBe(1248);
    expect(custom.viewHeight).toBe(648);
    const p = custom.project({ x: 600, y: 300 });
    expect(p).toEqual({ x: 624, y: 24 + 300 });
  });

  it("区域矩形投影保持位置与尺寸对应", () => {
    const projection = createMapProjection();
    const rect = projection.projectRect({
      xMin: 0,
      xMax: 740,
      yMin: 0,
      yMax: 760,
    });
    expect(rect).toEqual({ x: 24, y: 24, width: 740, height: 760 });

    const east = projection.projectRect({
      xMin: 1550,
      xMax: 2440,
      yMin: 0,
      yMax: 760,
    });
    expect(east.x).toBe(24 + 1550);
    expect(east.width).toBe(890);
  });

  it("非法尺寸抛出 RangeError", () => {
    expect(() => createMapProjection({ widthM: 0 })).toThrow(RangeError);
    expect(() => createMapProjection({ heightM: -1 })).toThrow(RangeError);
    expect(() => createMapProjection({ padding: -1 })).toThrow(RangeError);
  });
});

describe("标签防重叠错位与引线锚点", () => {
  it("无重叠时保持原位且不生成引线", () => {
    const placements = layoutLabels([
      { id: "a", x: 100, y: 100, width: 40, height: 16 },
      { id: "b", x: 400, y: 100, width: 40, height: 16 },
    ]);
    expect(placements[0]).toMatchObject({
      id: "a",
      x: 80,
      y: 100 - 16 - 2,
      shifted: false,
      leader: null,
      anchorX: 100,
      anchorY: 100,
    });
    expect(placements[1].shifted).toBe(false);
  });

  it("拥挤时交错错位并用引线连接原锚点", () => {
    const anchors = [
      { id: "a", x: 100, y: 100, width: 40, height: 16 },
      { id: "b", x: 104, y: 100, width: 40, height: 16 },
      { id: "c", x: 108, y: 100, width: 40, height: 16 },
    ];
    const placements = layoutLabels(anchors, { gap: 2 });

    // 第一个留在原位，后两个被错位。
    expect(placements[0].shifted).toBe(false);
    expect(placements[1].shifted).toBe(true);
    expect(placements[2].shifted).toBe(true);

    // 任意两个标签矩形之间保留间距，互不重叠。
    for (let i = 0; i < placements.length; i += 1) {
      for (let j = i + 1; j < placements.length; j += 1) {
        const a = placements[i];
        const b = placements[j];
        const separated =
          a.x + a.width <= b.x ||
          b.x + b.width <= a.x ||
          a.y + a.height <= b.y ||
          b.y + b.height <= a.y;
        expect(separated).toBe(true);
      }
    }

    // 引线起点为原锚点，终点落在错位后的标签矩形边缘。
    for (const placement of placements.filter((item) => item.shifted)) {
      expect(placement.leader).not.toBeNull();
      const leader = placement.leader!;
      expect(leader.x1).toBe(placement.anchorX);
      expect(leader.y1).toBe(placement.anchorY);
      expect(leader.x2).toBeGreaterThanOrEqual(placement.x);
      expect(leader.x2).toBeLessThanOrEqual(placement.x + placement.width);
      expect(leader.y2).toBeGreaterThanOrEqual(placement.y);
      expect(leader.y2).toBeLessThanOrEqual(placement.y + placement.height);
    }
  });

  it("布局结果确定可复现", () => {
    const anchors = [
      { id: "a", x: 100, y: 100, width: 40, height: 16 },
      { id: "b", x: 100, y: 100, width: 40, height: 16 },
      { id: "c", x: 100, y: 100, width: 40, height: 16 },
    ];
    expect(layoutLabels(anchors)).toEqual(layoutLabels(anchors));
  });
});
