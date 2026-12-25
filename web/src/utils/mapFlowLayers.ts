/**
 * 校园地图流向分层、三档缩放屏幕空间换算与避让纯函数工具。
 *
 * 严格遵循视觉与交互硬规格：
 * - 语义配色：步行 #64748B、骑行 #2563EB、调度运输暖色系（#EA580C / #D97706 / #E11D48）
 * - 三档缩放：overview (100%-140%) / mid (141%-200%) / detail (201%-280%)
 * - 统一换算：userVal = screenPx / ctmScale，保障 970×800 / 1412×800 / 1748×1003 三窗口清晰可读
 * - 站点圆屏幕直径锁定 32px；停靠车辆向外侧偏移 22px 配短引导线
 */
import type { StationInventoryItem } from "../api/types";
import type { Point2D } from "./realRouteGeometry";

export type ZoomTier = "overview" | "mid" | "detail";
export type FlowMode = "WALK" | "RIDE" | "DISPATCH";

export interface StudentFlowItem {
  id: string;
  fromStationId: number;
  toStationId: number;
  mode: "WALK" | "RIDE";
  count: number;
}

export interface InventoryDeltaItem {
  id: string;
  stationId: number;
  label: string;
  kind: "student" | "dispatch";
  delta: number;
}

export interface MergedStudentFlow {
  key: string;
  fromStationId: number;
  toStationId: number;
  mode: "WALK" | "RIDE";
  count: number;
  flowIds: string[];
}

export const MAP_SEMANTIC_COLORS = {
  walk: "#64748B",
  bike: "#2563EB",
  dispatch: "#EA580C",
  dispatchPalette: ["#EA580C", "#D97706", "#E11D48"] as readonly string[],
  shortage: "#DC2626",
  surplus: "#16A34A",
  dropoff: "#0284C7",
  blocked: "#86198F",
} as const;

export const STATION_SCREEN_DIAMETER_PX = 32;
export const STATION_SCREEN_RADIUS_PX = STATION_SCREEN_DIAMETER_PX / 2;
export const TRUCK_DOCK_OFFSET_PX = 22;
export const LABEL_MIN_STATION_CLEARANCE_PX = 22;
export const MIN_ROUTE_SCREEN_WIDTH_PX = 2;
export const OVERVIEW_MAX_ZOOM = 1.4;
export const MID_MAX_ZOOM = 2.0;
const MIN_SAFE_CTM_SCALE = 0.2;

/** 按缩放倍率划分三档信息密度。 */
export function resolveZoomTier(zoom: number): ZoomTier {
  const safeZoom = Number.isFinite(zoom) ? zoom : 1;
  if (safeZoom <= OVERVIEW_MAX_ZOOM + 1e-4) {
    return "overview";
  }
  if (safeZoom <= MID_MAX_ZOOM + 1e-4) {
    return "mid";
  }
  return "detail";
}

export interface CtmScaleParams {
  zoom: number;
  viewWidth: number;
  viewHeight: number;
  rectWidth?: number;
  rectHeight?: number;
  screenCtmA?: number | null;
}

/**
 * 计算当前 SVG 实际屏幕缩放因子（1 个 SVG user unit 对应的屏幕 CSS px）。
 * 优先使用 getBoundingClientRect + viewBox（兼容 preserveAspectRatio="xMidYMid meet"）；
 * 若 DOM 尺寸不可用（如 jsdom 单测），回退到 screenCtmA 或 zoom 值。
 */
export function computeCtmScale(params: CtmScaleParams): number {
  const safeZoom =
    Number.isFinite(params.zoom) && params.zoom > 0 ? params.zoom : 1;
  const vbW =
    Number.isFinite(params.viewWidth) && params.viewWidth > 0
      ? params.viewWidth / safeZoom
      : 0;
  const vbH =
    Number.isFinite(params.viewHeight) && params.viewHeight > 0
      ? params.viewHeight / safeZoom
      : 0;

  if (
    params.rectWidth &&
    params.rectHeight &&
    params.rectWidth > 0 &&
    params.rectHeight > 0 &&
    vbW > 0 &&
    vbH > 0
  ) {
    const scale = Math.min(params.rectWidth / vbW, params.rectHeight / vbH);
    if (Number.isFinite(scale) && scale > 0) {
      return Math.max(MIN_SAFE_CTM_SCALE, scale);
    }
  }

  if (
    typeof params.screenCtmA === "number" &&
    Number.isFinite(params.screenCtmA) &&
    params.screenCtmA > 0
  ) {
    return Math.max(MIN_SAFE_CTM_SCALE, params.screenCtmA);
  }

  return Math.max(MIN_SAFE_CTM_SCALE, safeZoom);
}

/** 屏幕像素换算为 SVG 用户坐标单位：userVal = screenPx / ctmScale。 */
export function screenToUser(screenPx: number, ctmScale: number): number {
  const safeScale =
    Number.isFinite(ctmScale) && ctmScale > 0
      ? Math.max(MIN_SAFE_CTM_SCALE, ctmScale)
      : 1;
  return screenPx / safeScale;
}

/**
 * 各模式在不同缩放档位下的屏幕空间法向量偏移（px）：
 * - overview：合并为单条主流线（0）
 * - mid：调度 -1.5px / 骑行 +1.5px / 步行 0px
 * - detail：调度 -3px / 骑行 0px / 步行 +3px（每道 2px + 1px 间隙 = 共 8px）
 */
export function laneScreenOffsetPx(mode: FlowMode, tier: ZoomTier): number {
  if (tier === "overview") {
    return 0;
  }
  if (tier === "mid") {
    if (mode === "DISPATCH") return -1.5;
    if (mode === "RIDE") return 1.5;
    return 0;
  }
  if (mode === "DISPATCH") return -3;
  if (mode === "RIDE") return 0;
  return 3;
}

/** 各模式在不同缩放档位下的屏幕线宽（px），始终保证 >= 2px。 */
export function laneScreenWidthPx(_mode: FlowMode, tier: ZoomTier): number {
  if (tier === "overview") {
    return 2.5;
  }
  return MIN_ROUTE_SCREEN_WIDTH_PX;
}

/** 沿折线法向量进行屏幕空间偏移，保证多车道并行不重叠。 */
export function offsetPolylineByScreenPx(
  points: readonly Point2D[],
  offsetPx: number,
  ctmScale: number,
): Point2D[] {
  if (points.length < 2 || Math.abs(offsetPx) < 1e-4) {
    return points.map((p) => ({ x: p.x, y: p.y }));
  }
  const offsetU = screenToUser(offsetPx, ctmScale);
  const out: Point2D[] = [];

  for (let i = 0; i < points.length; i += 1) {
    const prev = points[Math.max(0, i - 1)];
    const curr = points[i];
    const next = points[Math.min(points.length - 1, i + 1)];
    const dx = next.x - prev.x;
    const dy = next.y - prev.y;
    const len = Math.hypot(dx, dy);
    if (len < 1e-5) {
      out.push({ x: curr.x, y: curr.y });
      continue;
    }
    // 右手法向量 (-dy/len, dx/len)
    const nx = -dy / len;
    const ny = dx / len;
    out.push({
      x: curr.x + nx * offsetU,
      y: curr.y + ny * offsetU,
    });
  }
  return out;
}

/** 将折线点列转换为带平滑圆角拐点的 SVG Path（二次贝塞尔曲线 Q）。 */
export function buildRoundedPolylinePath(
  pts: readonly Point2D[],
  radius = 8,
): string {
  if (pts.length < 2) {
    return "";
  }
  if (pts.length === 2) {
    return `M ${pts[0].x.toFixed(1)} ${pts[0].y.toFixed(1)} L ${pts[1].x.toFixed(1)} ${pts[1].y.toFixed(1)}`;
  }
  const cmds: string[] = [`M ${pts[0].x.toFixed(1)} ${pts[0].y.toFixed(1)}`];
  for (let i = 1; i < pts.length - 1; i += 1) {
    const prev = pts[i - 1];
    const curr = pts[i];
    const next = pts[i + 1];
    const d1 = Math.hypot(curr.x - prev.x, curr.y - prev.y);
    const d2 = Math.hypot(next.x - curr.x, next.y - curr.y);
    if (d1 < 1 || d2 < 1) {
      cmds.push(`L ${curr.x.toFixed(1)} ${curr.y.toFixed(1)}`);
      continue;
    }
    const r = Math.min(radius, d1 * 0.36, d2 * 0.36);
    const inX = curr.x - ((curr.x - prev.x) / d1) * r;
    const inY = curr.y - ((curr.y - prev.y) / d1) * r;
    const outX = curr.x + ((next.x - curr.x) / d2) * r;
    const outY = curr.y + ((next.y - curr.y) / d2) * r;
    cmds.push(
      `L ${inX.toFixed(1)} ${inY.toFixed(1)} Q ${curr.x.toFixed(1)} ${curr.y.toFixed(1)} ${outX.toFixed(1)} ${outY.toFixed(1)}`,
    );
  }
  const last = pts[pts.length - 1];
  cmds.push(`L ${last.x.toFixed(1)} ${last.y.toFixed(1)}`);
  return cmds.join(" ");
}

/** 从 stationId 或 code（如 "1" / "id-S01" / "S01"）解析出数字站点编号（1..24）。 */
export function parseStationNumericId(
  stationIdOrCode: string | number | null | undefined,
): number | null {
  if (
    typeof stationIdOrCode === "number" &&
    Number.isInteger(stationIdOrCode)
  ) {
    return stationIdOrCode > 0 ? stationIdOrCode : null;
  }
  if (!stationIdOrCode) {
    return null;
  }
  const str = String(stationIdOrCode).trim();
  if (/^\d+$/.test(str)) {
    const n = Number(str);
    return n > 0 ? n : null;
  }
  const match = /(\d+)$/.exec(str);
  if (!match) {
    return null;
  }
  const n = Number(match[1]);
  return Number.isInteger(n) && n > 0 ? n : null;
}

export interface DockedTruckPlacement {
  x: number;
  y: number;
  dockedStationId: string | null;
  leaderFrom: Point2D | null;
  leaderTo: Point2D | null;
}

/**
 * 若调度车靠近任意站点圆心，则向站点外侧偏移 22px（屏幕像素换算），
 * 并返回连接站点圆心与车辆中心的短引导线坐标，绝不遮挡站点圆。
 */
export function computeDockedTruckOffset(
  truckPos: Point2D,
  stations: readonly { id: string; code: string; x: number; y: number }[],
  ctmScale: number,
  campusCenter: Point2D,
  minScreenOffsetPx = TRUCK_DOCK_OFFSET_PX,
): DockedTruckPlacement {
  const thresholdU = screenToUser(STATION_SCREEN_RADIUS_PX + 10, ctmScale);
  const offsetU = screenToUser(minScreenOffsetPx, ctmScale);

  let nearest: { id: string; code: string; x: number; y: number } | null = null;
  let nearestDist = Number.POSITIVE_INFINITY;
  for (const st of stations) {
    const d = Math.hypot(truckPos.x - st.x, truckPos.y - st.y);
    if (d < nearestDist) {
      nearestDist = d;
      nearest = st;
    }
  }

  if (!nearest || nearestDist > thresholdU) {
    return {
      x: truckPos.x,
      y: truckPos.y,
      dockedStationId: null,
      leaderFrom: null,
      leaderTo: null,
    };
  }

  let dirX = truckPos.x - nearest.x;
  let dirY = truckPos.y - nearest.y;
  const dirLen = Math.hypot(dirX, dirY);
  if (dirLen < 1e-3) {
    // 车辆与站点完全重合时，优先朝校园外侧偏置（避免向屏幕中心堆叠）
    const outX = nearest.x - campusCenter.x;
    const outY = nearest.y - campusCenter.y;
    const outLen = Math.hypot(outX, outY);
    if (outLen > 1e-3) {
      dirX = outX / outLen;
      dirY = outY / outLen;
    } else {
      dirX = 0;
      dirY = -1;
    }
  } else {
    dirX /= dirLen;
    dirY /= dirLen;
  }

  const shiftedX = nearest.x + dirX * offsetU;
  const shiftedY = nearest.y + dirY * offsetU;

  return {
    x: shiftedX,
    y: shiftedY,
    dockedStationId: nearest.id,
    leaderFrom: { x: nearest.x, y: nearest.y },
    leaderTo: { x: shiftedX, y: shiftedY },
  };
}

/**
 * 在折线上选取距离起终点站点圆心均 >= minClearancePx（屏幕像素换算）的安全标注点。
 */
export function computeSafeLabelPoint(
  points: readonly Point2D[],
  fromStation: Point2D,
  toStation: Point2D,
  ctmScale: number,
  minClearancePx = LABEL_MIN_STATION_CLEARANCE_PX,
): { x: number; y: number; angle: number } | null {
  if (points.length < 2) {
    return null;
  }
  const clearanceU = screenToUser(minClearancePx, ctmScale);
  const segLens: number[] = [];
  let total = 0;
  for (let i = 0; i < points.length - 1; i += 1) {
    const d = Math.hypot(
      points[i + 1].x - points[i].x,
      points[i + 1].y - points[i].y,
    );
    segLens.push(d);
    total += d;
  }
  if (total < 1e-3) {
    return null;
  }

  const sampleAt = (dist: number): { x: number; y: number; angle: number } => {
    let acc = 0;
    for (let i = 0; i < segLens.length; i += 1) {
      const len = segLens[i];
      if (acc + len >= dist || i === segLens.length - 1) {
        const t = len > 1e-6 ? Math.min(1, Math.max(0, (dist - acc) / len)) : 0;
        const a = points[i];
        const b = points[i + 1];
        return {
          x: a.x + (b.x - a.x) * t,
          y: a.y + (b.y - a.y) * t,
          angle: (Math.atan2(b.y - a.y, b.x - a.x) * 180) / Math.PI,
        };
      }
      acc += len;
    }
    const last = points[points.length - 1];
    return { x: last.x, y: last.y, angle: 0 };
  };

  // 先尝试中点，若距离站点圆心不足 22px 则向两端候选采样点搜索
  const candidates = [0.5, 0.42, 0.58, 0.35, 0.65, 0.28, 0.72];
  let best = sampleAt(total * 0.5);
  let bestMinDist = Math.min(
    Math.hypot(best.x - fromStation.x, best.y - fromStation.y),
    Math.hypot(best.x - toStation.x, best.y - toStation.y),
  );
  if (bestMinDist >= clearanceU) {
    return best;
  }
  for (const ratio of candidates.slice(1)) {
    const pt = sampleAt(total * ratio);
    const minDist = Math.min(
      Math.hypot(pt.x - fromStation.x, pt.y - fromStation.y),
      Math.hypot(pt.x - toStation.x, pt.y - toStation.y),
    );
    if (minDist > bestMinDist) {
      bestMinDist = minDist;
      best = pt;
    }
    if (minDist >= clearanceU) {
      return pt;
    }
  }
  // 线段本身过短时，沿法向推离至距中点至少 clearanceU 的位置
  const mid = sampleAt(total * 0.5);
  const rad = ((mid.angle + 90) * Math.PI) / 180;
  return {
    x: mid.x + Math.cos(rad) * clearanceU,
    y: mid.y + Math.sin(rad) * clearanceU,
    angle: mid.angle,
  };
}

/** 合并同路段同方向的学生流动，用于全景档主流线与人数胶囊展示。 */
export function mergeStudentFlowsBySegment(
  flows: readonly StudentFlowItem[],
): MergedStudentFlow[] {
  const grouped = new Map<string, MergedStudentFlow>();
  for (const flow of flows) {
    if (!Number.isFinite(flow.count) || flow.count <= 0) {
      continue;
    }
    const key = `${flow.fromStationId}->${flow.toStationId}:${flow.mode}`;
    const existing = grouped.get(key);
    if (existing) {
      existing.count += flow.count;
      existing.flowIds.push(flow.id);
    } else {
      grouped.set(key, {
        key,
        fromStationId: flow.fromStationId,
        toStationId: flow.toStationId,
        mode: flow.mode,
        count: flow.count,
        flowIds: [flow.id],
      });
    }
  }
  return Array.from(grouped.values());
}

/**
 * 判断站点名是否属于宿舍区（宿舍 / 园）。
 */
function isDormStation(station: StationInventoryItem): boolean {
  return /园|公寓|宿舍/.test(station.name);
}

/**
 * 判断站点名是否属于教学楼/公共教学区。
 */
function isAcademicStation(station: StationInventoryItem): boolean {
  return /楼|馆|中心|学院|实验|教室/.test(station.name);
}

/**
 * 当调用方未传 `studentFlows` 时，依据当前站点库存状态与仿真时间（早高峰/下课潮汐）
 * 自动推导基础的宿舍 ↔ 教学楼学生流动，确保开箱即可见步行与骑行潮汐。
 */
export function deriveDefaultStudentFlows(
  stations: readonly StationInventoryItem[],
  simTimeLabel?: string,
): StudentFlowItem[] {
  if (stations.length < 2) {
    return [];
  }
  const hourMatch = /(\d{1,2}):\d{2}/.exec(simTimeLabel ?? "");
  const hour = hourMatch ? Number(hourMatch[1]) : 7;
  // 06:00–11:59、13:00–15:59 为去教学楼潮汐；其余时段为回宿舍潮汐
  const toAcademic = (hour >= 6 && hour < 12) || (hour >= 13 && hour < 16);

  const dorms = stations
    .filter((s) => isDormStation(s))
    .map((s) => ({
      station: s,
      num: parseStationNumericId(s.code) ?? parseStationNumericId(s.stationId),
    }))
    .filter(
      (x): x is { station: StationInventoryItem; num: number } =>
        x.num !== null,
    );

  const academics = stations
    .filter((s) => isAcademicStation(s))
    .map((s) => ({
      station: s,
      num: parseStationNumericId(s.code) ?? parseStationNumericId(s.stationId),
    }))
    .filter(
      (x): x is { station: StationInventoryItem; num: number } =>
        x.num !== null,
    );

  const fallbackAll = stations
    .map((s) => ({
      station: s,
      num: parseStationNumericId(s.code) ?? parseStationNumericId(s.stationId),
    }))
    .filter(
      (x): x is { station: StationInventoryItem; num: number } =>
        x.num !== null,
    );

  const sources =
    dorms.length > 0
      ? dorms
      : fallbackAll.slice(0, Math.min(3, fallbackAll.length));
  const targets =
    academics.length > 0
      ? academics
      : fallbackAll.slice(Math.max(0, fallbackAll.length - 3));

  if (sources.length === 0 || targets.length === 0) {
    return [];
  }

  // 优先挑缺车宿舍 / 高库存站，生成克制清晰的 4~6 条代表性流向
  const rankedSources = [...sources].sort(
    (a, b) =>
      b.station.gap +
      (b.station.availableSurplus ?? 0) -
      (a.station.gap + (a.station.availableSurplus ?? 0)),
  );
  const rankedTargets = [...targets].sort(
    (a, b) =>
      b.station.capacity -
      b.station.onHand -
      (a.station.capacity - a.station.onHand),
  );

  const flows: StudentFlowItem[] = [];
  const pairCount = Math.min(3, rankedSources.length, rankedTargets.length);
  for (let i = 0; i < pairCount; i += 1) {
    const a = rankedSources[i];
    const b = rankedTargets[i % rankedTargets.length];
    if (a.num === b.num) {
      continue;
    }
    const fromId = toAcademic ? a.num : b.num;
    const toId = toAcademic ? b.num : a.num;
    const rideCount = Math.max(
      4,
      Math.min(18, 6 + Math.round(a.station.gap * 0.6)),
    );
    const walkCount = Math.max(3, Math.min(12, 4 + i * 2));
    flows.push({
      id: `auto-ride-${fromId}-${toId}`,
      fromStationId: fromId,
      toStationId: toId,
      mode: "RIDE",
      count: rideCount,
    });
    flows.push({
      id: `auto-walk-${fromId}-${toId}`,
      fromStationId: fromId,
      toStationId: toId,
      mode: "WALK",
      count: walkCount,
    });
  }
  return flows;
}
