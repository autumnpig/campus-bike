/**
 * 离线简化标准校园地图底图图层（nuist-pukou-v1，2440×760 米）。
 *
 * 全部几何要素采用与 docs/SCENARIO.md 一致的局部米制坐标（x 向东、y 向北），
 * 经同一 MapProjection 等比投影到 SVG，保证 100% 离线渲染、零外网瓦片请求，
 * 仅用于视觉底图呈现，不参与任何业务距离或调度计算。
 */
import type { MapNode } from "@/api/types";
import type { MapProjection, ScenarioPoint } from "./mapProjection";

export interface ProjectedPolygon {
  id: string;
  label?: string;
  points: string;
  labelX?: number;
  labelY?: number;
}

export interface ProjectedSportsField {
  id: string;
  label: string;
  cx: number;
  cy: number;
  rx: number;
  ry: number;
  innerRx: number;
  innerRy: number;
}

export interface ProjectedRoadLabel {
  id: string;
  text: string;
  x: number;
  y: number;
  angle: number;
}

export interface GridLine {
  key: string;
  x1: number;
  y1: number;
  x2: number;
  y2: number;
  label?: string;
  labelX?: number;
  labelY?: number;
}

export interface BuildingFootprint {
  kind: "dorm" | "civic" | "academic" | "canteen" | "gate";
  width: number;
  height: number;
}

export interface CampusBaseLayer {
  campusOutline: { x: number; y: number; width: number; height: number };
  waters: ProjectedPolygon[];
  parks: ProjectedPolygon[];
  plazas: ProjectedPolygon[];
  sportsFields: ProjectedSportsField[];
  roadLabels: ProjectedRoadLabel[];
  gridLines: GridLine[];
  scaleBarLength: number;
  scaleBarMeters: number;
}

interface PolygonSpec {
  id: string;
  label?: string;
  labelPoint?: ScenarioPoint;
  vertices: readonly ScenarioPoint[];
}

interface SportsFieldSpec {
  id: string;
  label: string;
  center: ScenarioPoint;
  rxM: number;
  ryM: number;
}

interface RoadLabelSpec {
  id: string;
  from: string;
  to: string;
  text: string;
  offsetY?: number;
}

const STANDARD_WATERS: readonly PolygonSpec[] = [
  {
    id: "swan-lake",
    label: "天鹅湖",
    labelPoint: { x: 632, y: 462 },
    vertices: [
      { x: 568, y: 458 },
      { x: 586, y: 506 },
      { x: 635, y: 522 },
      { x: 686, y: 502 },
      { x: 706, y: 454 },
      { x: 696, y: 404 },
      { x: 662, y: 382 },
      { x: 616, y: 392 },
      { x: 576, y: 422 },
    ],
  },
  {
    id: "east-canal",
    label: "文澜河",
    labelPoint: { x: 1516, y: 345 },
    vertices: [
      { x: 1500, y: 748 },
      { x: 1528, y: 748 },
      { x: 1538, y: 560 },
      { x: 1526, y: 360 },
      { x: 1536, y: 170 },
      { x: 1522, y: 12 },
      { x: 1494, y: 12 },
      { x: 1506, y: 175 },
      { x: 1498, y: 360 },
      { x: 1508, y: 560 },
    ],
  },
];

const STANDARD_PARKS: readonly PolygonSpec[] = [
  {
    id: "west-north-belt",
    label: "文园绿带",
    labelPoint: { x: 185, y: 698 },
    vertices: [
      { x: 32, y: 666 },
      { x: 356, y: 666 },
      { x: 356, y: 734 },
      { x: 32, y: 734 },
    ],
  },
  {
    id: "west-south-grove",
    vertices: [
      { x: 38, y: 140 },
      { x: 186, y: 140 },
      { x: 172, y: 300 },
      { x: 38, y: 300 },
    ],
  },
  {
    id: "central-lawn",
    label: "沁园草坪",
    labelPoint: { x: 1068, y: 332 },
    vertices: [
      { x: 1002, y: 274 },
      { x: 1138, y: 274 },
      { x: 1138, y: 386 },
      { x: 1002, y: 386 },
    ],
  },
  {
    id: "central-north-belt",
    vertices: [
      { x: 800, y: 682 },
      { x: 1448, y: 682 },
      { x: 1448, y: 716 },
      { x: 800, y: 716 },
    ],
  },
  {
    id: "east-meteo-hill",
    label: "气象园",
    labelPoint: { x: 1730, y: 132 },
    vertices: [
      { x: 1612, y: 42 },
      { x: 1938, y: 42 },
      { x: 1954, y: 276 },
      { x: 1626, y: 276 },
    ],
  },
  {
    id: "east-south-park",
    vertices: [
      { x: 2046, y: 72 },
      { x: 2376, y: 72 },
      { x: 2376, y: 288 },
      { x: 2046, y: 288 },
    ],
  },
];

const STANDARD_PLAZAS: readonly PolygonSpec[] = [
  {
    id: "fanzhongyan-plaza",
    label: "范仲淹广场",
    labelPoint: { x: 1324, y: 556 },
    vertices: [
      { x: 1228, y: 520 },
      { x: 1424, y: 520 },
      { x: 1424, y: 598 },
      { x: 1228, y: 598 },
    ],
  },
  {
    id: "library-plaza",
    vertices: [
      { x: 1118, y: 400 },
      { x: 1228, y: 400 },
      { x: 1228, y: 472 },
      { x: 1118, y: 472 },
    ],
  },
];

const STANDARD_SPORTS_FIELDS: readonly SportsFieldSpec[] = [
  {
    id: "west-track",
    label: "西苑田径场",
    center: { x: 256, y: 318 },
    rxM: 86,
    ryM: 44,
  },
  {
    id: "central-track",
    label: "中苑运动场",
    center: { x: 1416, y: 424 },
    rxM: 68,
    ryM: 38,
  },
];

const STANDARD_ROAD_LABELS: readonly RoadLabelSpec[] = [
  { id: "road-xiangzhang", from: "J01", to: "J04", text: "香樟路" },
  { id: "road-swan-west", from: "J02", to: "J03", text: "天鹅湖西路" },
  { id: "road-wanxiang-bridge", from: "J05", to: "J06", text: "万象桥" },
  { id: "road-wanxiang", from: "J06", to: "J07", text: "万象路" },
  { id: "road-wenda", from: "J09", to: "J11", text: "文达通道" },
  { id: "road-wenchang", from: "J10", to: "J12", text: "文畅通道" },
  { id: "road-zhengqi", from: "J11", to: "J13", text: "正气路" },
  { id: "road-east-main", from: "J13", to: "J15", text: "东苑大道" },
];

function projectPolygon(
  spec: PolygonSpec,
  projection: MapProjection,
): ProjectedPolygon {
  const projected = spec.vertices.map((vertex) => projection.project(vertex));
  const points = projected
    .map((point) => `${Math.round(point.x)},${Math.round(point.y)}`)
    .join(" ");
  const labelPos = spec.labelPoint
    ? projection.project(spec.labelPoint)
    : undefined;
  return {
    id: spec.id,
    label: spec.label,
    points,
    labelX: labelPos?.x,
    labelY: labelPos?.y,
  };
}

function normalizeLabelAngle(angleDeg: number): number {
  let angle = angleDeg;
  if (angle > 90) {
    angle -= 180;
  } else if (angle < -90) {
    angle += 180;
  }
  return Math.round(angle * 10) / 10;
}

/**
 * 依据建筑名称推导简化建筑轮廓类别，使宿舍、教学楼、图书馆、食堂、校门在底图上有清晰比例区分。
 */
export function resolveBuildingFootprint(name: string): BuildingFootprint {
  if (/门$/.test(name)) {
    return { kind: "gate", width: 26, height: 12 };
  }
  if (/食堂/.test(name)) {
    return { kind: "canteen", width: 42, height: 22 };
  }
  if (/图书馆|体育馆|剧场/.test(name)) {
    return { kind: "civic", width: 48, height: 28 };
  }
  if (/园/.test(name)) {
    return { kind: "dorm", width: 40, height: 24 };
  }
  return { kind: "academic", width: 38, height: 22 };
}

/**
 * 构建当前场景版本的离线简化标准地图底图要素。
 * 当场景为 nuist-pukou-v1 时生成完整水系、绿地、广场与田径场；
 * 路名仅针对当前节点集合中实际存在的道路段生成。
 */
export function buildCampusBaseLayer(
  projection: MapProjection,
  nodesById: ReadonlyMap<string, MapNode>,
  scenarioVersion: string,
): CampusBaseLayer {
  const isStandardCampus = scenarioVersion === "nuist-pukou-v1";
  const campusOutline = projection.projectRect({
    xMin: 0,
    xMax: projection.widthM,
    yMin: 0,
    yMax: projection.heightM,
  });

  const waters = isStandardCampus
    ? STANDARD_WATERS.map((spec) => projectPolygon(spec, projection))
    : [];
  const parks = isStandardCampus
    ? STANDARD_PARKS.map((spec) => projectPolygon(spec, projection))
    : [];
  const plazas = isStandardCampus
    ? STANDARD_PLAZAS.map((spec) => projectPolygon(spec, projection))
    : [];
  const sportsFields: ProjectedSportsField[] = isStandardCampus
    ? STANDARD_SPORTS_FIELDS.map((field) => {
        const center = projection.project(field.center);
        const rx = projection.projectLength(field.rxM);
        const ry = projection.projectLength(field.ryM);
        return {
          id: field.id,
          label: field.label,
          cx: center.x,
          cy: center.y,
          rx,
          ry,
          innerRx: Math.max(12, rx - 11),
          innerRy: Math.max(8, ry - 10),
        };
      })
    : [];

  const roadLabels: ProjectedRoadLabel[] = [];
  for (const spec of STANDARD_ROAD_LABELS) {
    const from = nodesById.get(spec.from);
    const to = nodesById.get(spec.to);
    if (!from || !to) {
      continue;
    }
    const p1 = projection.project(from);
    const p2 = projection.project(to);
    const dx = p2.x - p1.x;
    const dy = p2.y - p1.y;
    if (Math.hypot(dx, dy) < 40) {
      continue;
    }
    const angle = normalizeLabelAngle((Math.atan2(dy, dx) * 180) / Math.PI);
    roadLabels.push({
      id: spec.id,
      text: spec.text,
      x: (p1.x + p2.x) / 2,
      y: (p1.y + p2.y) / 2 + (spec.offsetY ?? -10),
      angle,
    });
  }

  const gridStepM = 200;
  const gridLines: GridLine[] = [];
  for (let xM = gridStepM; xM < projection.widthM; xM += gridStepM) {
    const top = projection.project({ x: xM, y: projection.heightM });
    const bottom = projection.project({ x: xM, y: 0 });
    gridLines.push({
      key: `gx-${xM}`,
      x1: top.x,
      y1: top.y,
      x2: bottom.x,
      y2: bottom.y,
      label: `${xM}m`,
      labelX: bottom.x + 4,
      labelY: bottom.y - 6,
    });
  }
  for (let yM = gridStepM; yM < projection.heightM; yM += gridStepM) {
    const left = projection.project({ x: 0, y: yM });
    const right = projection.project({ x: projection.widthM, y: yM });
    gridLines.push({
      key: `gy-${yM}`,
      x1: left.x,
      y1: left.y,
      x2: right.x,
      y2: right.y,
      label: `${yM}m`,
      labelX: left.x + 6,
      labelY: left.y - 5,
    });
  }

  const scaleBarMeters = 200;
  const scaleBarLength = projection.projectLength(scaleBarMeters);

  return {
    campusOutline,
    waters,
    parks,
    plazas,
    sportsFields,
    roadLabels,
    gridLines,
    scaleBarLength,
    scaleBarMeters,
  };
}
