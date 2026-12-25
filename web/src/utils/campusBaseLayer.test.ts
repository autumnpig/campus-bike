import { describe, expect, it } from "vitest";
import type { MapNode } from "@/api/types";
import {
  buildCampusBaseLayer,
  resolveBuildingFootprint,
} from "./campusBaseLayer";
import { createMapProjection } from "./mapProjection";

describe("离线简化标准校园地图底图图层", () => {
  it("为标准场景 nuist-pukou-v1 生成水系、绿地、广场、运动场、网格与比例尺", () => {
    const projection = createMapProjection();
    const nodes = new Map<string, MapNode>([
      ["J01", { id: "J01", type: "JUNCTION", x: 180, y: 540 }],
      ["J04", { id: "J04", type: "JUNCTION", x: 250, y: 160 }],
      ["J05", { id: "J05", type: "JUNCTION", x: 710, y: 350 }],
      ["J06", { id: "J06", type: "JUNCTION", x: 950, y: 390 }],
    ]);

    const layer = buildCampusBaseLayer(projection, nodes, "nuist-pukou-v1");

    expect(layer.waters.some((item) => item.label === "天鹅湖")).toBe(true);
    expect(layer.parks.length).toBeGreaterThan(0);
    expect(layer.plazas.some((item) => item.label === "范仲淹广场")).toBe(true);
    expect(layer.sportsFields).toHaveLength(2);
    expect(layer.roadLabels.map((item) => item.text)).toEqual([
      "香樟路",
      "万象桥",
    ]);
    expect(layer.scaleBarMeters).toBe(200);
    expect(layer.scaleBarLength).toBe(200);
    expect(layer.gridLines.length).toBeGreaterThan(0);
  });

  it("非标准场景版本仅保留轮廓、坐标网与实际存在的路名，不硬编码标准水体", () => {
    const projection = createMapProjection();
    const layer = buildCampusBaseLayer(projection, new Map(), "custom-v1");

    expect(layer.waters).toHaveLength(0);
    expect(layer.parks).toHaveLength(0);
    expect(layer.sportsFields).toHaveLength(0);
    expect(layer.roadLabels).toHaveLength(0);
    expect(layer.campusOutline.width).toBe(2440);
    expect(layer.campusOutline.height).toBe(760);
  });

  it("按建筑类型区分简化轮廓尺寸", () => {
    expect(resolveBuildingFootprint("图书馆").kind).toBe("civic");
    expect(resolveBuildingFootprint("文园西").kind).toBe("dorm");
    expect(resolveBuildingFootprint("西苑食堂").kind).toBe("canteen");
    expect(resolveBuildingFootprint("西苑南门").kind).toBe("gate");
    expect(resolveBuildingFootprint("明德楼").kind).toBe("academic");
  });
});
