/**
 * 校园地图流向分层、三档缩放屏幕空间换算与避让工具。
 * - 语义配色：步行 #64748B、骑行 #2563EB、调度运输暖色系（#EA580C / #D97706 / #E11D48）
 * - 三档缩放：overview (100%-140%) / mid (141%-200%) / detail (201%-280%)
 */

export const MAP_SEMANTIC_COLORS = {
  walk: "#64748B",
  bike: "#2563EB",
  dispatch: "#EA580C",
  dispatchPalette: ["#EA580C", "#D97706", "#E11D48"],
  shortage: "#DC2626",
  surplus: "#16A34A",
  dropoff: "#0284C7",
};

export const STATION_SCREEN_DIAMETER_PX = 32;
export const STATION_SCREEN_RADIUS_PX = STATION_SCREEN_DIAMETER_PX / 2;
export const TRUCK_DOCK_OFFSET_PX = 22;
export const LABEL_MIN_STATION_CLEARANCE_PX = 22;
export const MIN_ROUTE_SCREEN_WIDTH_PX = 2;
export const OVERVIEW_MAX_ZOOM = 1.4;
export const MID_MAX_ZOOM = 2.0;
const MIN_SAFE_CTM_SCALE = 0.2;

/** 按缩放倍率划分三档信息密度 */
export function resolveZoomTier(zoom) {
  const safeZoom = Number.isFinite(zoom) ? zoom : 1;
  if (safeZoom <= OVERVIEW_MAX_ZOOM + 1e-4) return "overview";
  if (safeZoom <= MID_MAX_ZOOM + 1e-4) return "mid";
  return "detail";
}

/** 计算当前 SVG 实际屏幕缩放因子（1 个 SVG user unit 对应的屏幕 CSS px） */
export function computeCtmScale(params) {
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

/** 屏幕像素换算为 SVG 用户坐标单位 */
export function screenToUser(screenPx, ctmScale) {
  const safeScale =
    Number.isFinite(ctmScale) && ctmScale > 0
      ? Math.max(MIN_SAFE_CTM_SCALE, ctmScale)
      : 1;
  return screenPx / safeScale;
}

/** 各模式在不同缩放档位下的屏幕空间法向量偏移（px） */
export function laneScreenOffsetPx(mode, tier) {
  if (tier === "overview") return 0;
  if (tier === "mid") {
    if (mode === "DISPATCH") return -1.5;
    if (mode === "RIDE") return 1.5;
    return 0;
  }
  if (mode === "DISPATCH") return -3;
  if (mode === "RIDE") return 0;
  return 3;
}

/** 各模式在不同缩放档位下的屏幕线宽（px） */
export function laneScreenWidthPx(_mode, tier) {
  if (tier === "overview") return 2.5;
  return MIN_ROUTE_SCREEN_WIDTH_PX;
}

/** 沿折线法向量进行屏幕空间偏移，保证多车道并行不重叠 */
export function offsetPolylineByScreenPx(points, offsetPx, ctmScale) {
  if (points.length < 2 || Math.abs(offsetPx) < 1e-4) {
    return points.map((p) => ({ x: p.x, y: p.y }));
  }
  const offsetU = screenToUser(offsetPx, ctmScale);
  const out = [];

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
    const nx = -dy / len;
    const ny = dx / len;
    out.push({ x: curr.x + nx * offsetU, y: curr.y + ny * offsetU });
  }
  return out;
}

/** 将折线点列转换为带平滑圆角拐点的 SVG Path（二次贝塞尔曲线 Q） */
export function buildRoundedPolylinePath(pts, radius = 8) {
  if (pts.length < 2) return "";
  if (pts.length === 2) {
    return `M ${pts[0].x.toFixed(1)} ${pts[0].y.toFixed(1)} L ${pts[1].x.toFixed(1)} ${pts[1].y.toFixed(1)}`;
  }
  const cmds = [`M ${pts[0].x.toFixed(1)} ${pts[0].y.toFixed(1)}`];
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

/** 从 stationId 或 code（如 1 / "S01"）解析出数字站点编号（1..24） */
export function parseStationNumericId(stationIdOrCode) {
  if (typeof stationIdOrCode === "number" && Number.isInteger(stationIdOrCode)) {
    return stationIdOrCode > 0 ? stationIdOrCode : null;
  }
  if (!stationIdOrCode) return null;
  const str = String(stationIdOrCode).trim();
  if (/^\d+$/.test(str)) {
    const n = Number(str);
    return n > 0 ? n : null;
  }
  const match = /(\d+)$/.exec(str);
  if (!match) return null;
  const n = Number(match[1]);
  return Number.isInteger(n) && n > 0 ? n : null;
}

export const TRUCK_PILL_SCREEN_WIDTH_PX = 84;
export const TRUCK_PILL_SCREEN_HEIGHT_PX = 24;

/**
 * 调度车胶囊真实屏幕矩形包围盒避让：
 * - 检测车胶囊（84×24px + 安全留白）是否与周围任意站点圆泡、站名标签或已排布调度车重叠；
 * - 若重叠，在多圈候选空位中挑选离原位置最近且零碰撞的停靠点，并输出短虚线引导端点。
 */
export function resolveTruckPlacement(
  truckPos,
  stations,
  placedTrucks,
  ctmScale,
  campusCenter,
) {
  const toU = (px) => screenToUser(px, ctmScale);
  const truckHalfW = toU(TRUCK_PILL_SCREEN_WIDTH_PX / 2 + 4);
  const truckHalfH = toU(TRUCK_PILL_SCREEN_HEIGHT_PX / 2 + 4);

  // 收集全部静态站点障碍（圆泡 + 站名标签）与已排布车辆障碍
  const obstacles = [];
  let nearestStation = null;
  let nearestDist = Number.POSITIVE_INFINITY;

  for (const st of stations) {
    const d = Math.hypot(truckPos.x - st.x, truckPos.y - st.y);
    if (d < nearestDist) {
      nearestDist = d;
      nearestStation = st;
    }

    const bubbleHalf = toU((st.isKeyStation ? 16 : 11) + 4);
    obstacles.push({
      cx: st.x,
      cy: st.y,
      hw: bubbleHalf,
      hh: bubbleHalf,
      stationId: st.id,
    });

    const labelChars = (st.name || st.labelText || "").length || 3;
    const labelHalfW = toU(Math.max(24, labelChars * 5.6 + 6));
    const labelHalfH = toU(8.5);
    const labelCx = st.label ? st.label.x + st.label.width / 2 : st.x;
    const labelCy = st.label ? st.label.y + toU(10) : st.y + bubbleHalf + toU(10);
    obstacles.push({
      cx: labelCx,
      cy: labelCy,
      hw: labelHalfW,
      hh: labelHalfH,
      stationId: st.id,
    });
  }

  for (const other of placedTrucks ?? []) {
    obstacles.push({
      cx: other.x,
      cy: other.y,
      hw: truckHalfW,
      hh: truckHalfH,
      stationId: null,
    });
  }

  const hitsAny = (x, y) =>
    obstacles.some(
      (obs) =>
        Math.abs(x - obs.cx) < truckHalfW + obs.hw &&
        Math.abs(y - obs.cy) < truckHalfH + obs.hh,
    );

  // 原位置本就不与任何站点或车辆重叠，直接就地绘制
  if (!hitsAny(truckPos.x, truckPos.y)) {
    return {
      x: truckPos.x,
      y: truckPos.y,
      dockedStationId: null,
      leaderFrom: null,
      leaderTo: null,
    };
  }

  // 若紧邻某站点，以该站点为中心按多圈候选空位搜索最近零碰撞点；否则以原位置为中心搜索
  const nearStationThresholdU = toU(36);
  const dockedStation =
    nearestStation && nearestDist <= nearStationThresholdU ? nearestStation : null;
  const anchor = dockedStation
    ? { x: dockedStation.x, y: dockedStation.y }
    : { x: truckPos.x, y: truckPos.y };

  const candidateOffsetsPx = [
    [0, -36],
    [-64, 0],
    [64, 0],
    [-58, -32],
    [58, -32],
    [0, 50],
    [-58, 40],
    [58, 40],
    [0, -64],
    [-66, -58],
    [66, -58],
    [-96, 0],
    [96, 0],
    [-96, -34],
    [96, -34],
    [-96, 40],
    [96, 40],
    [0, 78],
    [-66, 72],
    [66, 72],
  ];

  // 按距离原位置最近优先选择完全不碰撞的候选点（平局时倾向站点朝校园外侧方向）
  let best = null;
  let bestScore = Number.POSITIVE_INFINITY;
  const outX = campusCenter ? anchor.x - campusCenter.x : 0;
  const outY = campusCenter ? anchor.y - campusCenter.y : -1;
  const outLen = Math.hypot(outX, outY) || 1;

  for (const [dxPx, dyPx] of candidateOffsetsPx) {
    const cx = anchor.x + toU(dxPx);
    const cy = anchor.y + toU(dyPx);
    if (hitsAny(cx, cy)) continue;
    const distToTruck = Math.hypot(cx - truckPos.x, cy - truckPos.y);
    const dirDot = ((dxPx * outX) / outLen + (dyPx * outY) / outLen) * 0.02;
    const score = distToTruck - toU(dirDot);
    if (score < bestScore) {
      bestScore = score;
      best = { x: cx, y: cy };
    }
  }

  if (!best) {
    // 极端拥挤（如总览缩放下 3 辆车同停密集站点群）：按外扩环形多角度搜索首个零碰撞空位
    for (const radiusPx of [112, 144, 176]) {
      for (let k = 0; k < 16; k += 1) {
        const angle = (k * Math.PI * 2) / 16;
        const cx = anchor.x + toU(Math.cos(angle) * radiusPx);
        const cy = anchor.y + toU(Math.sin(angle) * radiusPx);
        if (!hitsAny(cx, cy)) {
          best = { x: cx, y: cy };
          break;
        }
      }
      if (best) break;
    }
  }

  if (!best) {
    best = {
      x: anchor.x + toU((outX / outLen) * 190),
      y: anchor.y + toU((outY / outLen) * 190),
    };
  }

  return {
    x: best.x,
    y: best.y,
    dockedStationId: dockedStation ? dockedStation.id : null,
    leaderFrom: dockedStation
      ? { x: dockedStation.x, y: dockedStation.y }
      : { x: truckPos.x, y: truckPos.y },
    leaderTo: { x: best.x, y: best.y },
  };
}

/** 兼容旧调用：单车停靠避让包装 */
export function computeDockedTruckOffset(
  truckPos,
  stations,
  ctmScale,
  campusCenter,
) {
  return resolveTruckPlacement(truckPos, stations, [], ctmScale, campusCenter);
}

/** 在折线上选取距离起终点站点圆心均 >= minClearancePx 的安全标注点 */
export function computeSafeLabelPoint(
  points,
  fromStation,
  toStation,
  ctmScale,
  minClearancePx = LABEL_MIN_STATION_CLEARANCE_PX,
  preferredRatio = 0.5,
) {
  if (points.length < 2) return null;
  const clearanceU = screenToUser(minClearancePx, ctmScale);
  const segLens = [];
  let total = 0;
  for (let i = 0; i < points.length - 1; i += 1) {
    const d = Math.hypot(points[i + 1].x - points[i].x, points[i + 1].y - points[i].y);
    segLens.push(d);
    total += d;
  }
  if (total < 1e-3) return null;

  const sampleAt = (dist) => {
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

  const baseCandidates = [preferredRatio, 0.5, 0.36, 0.64, 0.28, 0.72, 0.42, 0.58];
  const candidates = [];
  for (const r of baseCandidates) {
    if (!candidates.some((c) => Math.abs(c - r) < 1e-3)) {
      candidates.push(r);
    }
  }
  let best = sampleAt(total * candidates[0]);
  let bestMinDist = Math.min(
    Math.hypot(best.x - fromStation.x, best.y - fromStation.y),
    Math.hypot(best.x - toStation.x, best.y - toStation.y),
  );
  if (bestMinDist >= clearanceU) return best;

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
    if (minDist >= clearanceU) return pt;
  }

  const mid = sampleAt(total * candidates[0]);
  const rad = ((mid.angle + 90) * Math.PI) / 180;
  return {
    x: mid.x + Math.cos(rad) * clearanceU,
    y: mid.y + Math.sin(rad) * clearanceU,
    angle: mid.angle,
  };
}

/**
 * 屏幕空间胶囊防重叠避让：
 * 同一路段并行或相邻路段交汇时，确保所有可见的「骑 X / 步 X」胶囊两两不重叠。
 */
export function resolveFlowCapsuleCollisions(views, ctmScale) {
  const minW = screenToUser(50, ctmScale);
  const minH = screenToUser(22, ctmScale);
  const defaultOffsetY = screenToUser(-12, ctmScale);
  const placed = [];

  const collides = (x, y) =>
    placed.some((p) => Math.abs(p.x - x) < minW && Math.abs(p.y - y) < minH);

  const offsetsPx = [
    [0, -12],
    [0, 15],
    [0, -34],
    [0, 36],
    [34, -12],
    [-34, -12],
    [34, 15],
    [-34, 15],
    [54, -12],
    [-54, -12],
  ];

  for (const view of views) {
    if (!view.iconPoint || !view.showCapsule) {
      view.capsulePoint = view.iconPoint
        ? { x: view.iconPoint.x, y: view.iconPoint.y + defaultOffsetY }
        : null;
      continue;
    }

    const baseX = view.iconPoint.x;
    const baseY = view.iconPoint.y;
    let chosen = null;

    for (const [oxPx, oyPx] of offsetsPx) {
      const cx = baseX + screenToUser(oxPx, ctmScale);
      const cy = baseY + screenToUser(oyPx, ctmScale);
      if (!collides(cx, cy)) {
        chosen = { x: cx, y: cy };
        break;
      }
    }

    if (!chosen) {
      chosen = {
        x: baseX,
        y: baseY + screenToUser(placed.length % 2 === 0 ? 18 : -36, ctmScale),
      };
    }

    view.capsulePoint = chosen;
    placed.push(chosen);
  }

  return views;
}

/** 合并同路段同方向的学生流动 */
export function mergeStudentFlowsBySegment(flows) {
  const grouped = new Map();
  for (const flow of flows) {
    if (!Number.isFinite(flow.count) || flow.count <= 0) continue;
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

function isDormStation(station) {
  return /园|公寓|宿舍/.test(station.name || "");
}

function isAcademicStation(station) {
  return /楼|馆|中心|学院|实验|教室/.test(station.name || "");
}

/**
 * 依据当前站点库存状态与仿真时段推导三苑全部 6 个宿舍 ↔ 本苑教学楼的学生潮汐流动：
 * - 西苑：文园西 / 文园东 ↔ 滨江楼 / 揽江楼（确保早课前文园东也有人车流向南汇入西苑主路）
 * - 中苑：沁园西 / 沁园东 ↔ 图书馆 / 明德楼
 * - 东苑：晖园 / 硕园 ↔ 文德楼 / 气象楼
 */
export function deriveDefaultStudentFlows(stations, simTimeLabel) {
  if (!stations || stations.length < 2) return [];

  const hourMatch = /(\d{1,2}):\d{2}/.exec(simTimeLabel ?? "");
  const hour = hourMatch ? Number(hourMatch[1]) : 7;
  // 06:00-11:59、13:00-15:59 为去教学楼潮汐；其余时段为回宿舍潮汐
  const toAcademic = (hour >= 6 && hour < 12) || (hour >= 13 && hour < 16);

  const toPair = (s) => ({
    station: s,
    num: parseStationNumericId(s.code) ?? parseStationNumericId(s.id),
  });

  const dorms = stations.filter(isDormStation).map(toPair).filter((x) => x.num !== null);
  const academics = stations.filter(isAcademicStation).map(toPair).filter((x) => x.num !== null);
  if (dorms.length === 0 || academics.length === 0) return [];

  // 按片区分组，保证西/中/东三苑的全部 6 个宿舍都各自就近配对本苑教学楼
  const areas = ["WEST", "CENTRAL", "EAST"];
  const flows = [];
  const usedPairs = new Set();

  const pushFlowPair = (dormItem, acadItem, idx) => {
    if (!dormItem || !acadItem || dormItem.num === acadItem.num) return;
    const fromId = toAcademic ? dormItem.num : acadItem.num;
    const toId = toAcademic ? acadItem.num : dormItem.num;
    const pairKey = `${fromId}->${toId}`;
    if (usedPairs.has(pairKey)) return;
    usedPairs.add(pairKey);

    const rideCount = Math.max(
      4,
      Math.min(18, 6 + Math.round((dormItem.station.gap ?? 0) * 0.5)),
    );
    const walkCount = Math.max(3, Math.min(12, 4 + (idx % 3) * 2));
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
  };

  let flowIdx = 0;
  for (const area of areas) {
    const areaDorms = dorms
      .filter((d) => d.station.area === area)
      .sort((a, b) => a.num - b.num);
    const areaAcads = academics
      .filter((a) => a.station.area === area)
      .sort((a, b) => a.num - b.num);
    const targetPool = areaAcads.length > 0 ? areaAcads : academics;

    for (let i = 0; i < areaDorms.length; i += 1) {
      const target = targetPool[i % targetPool.length];
      pushFlowPair(areaDorms[i], target, flowIdx);
      flowIdx += 1;
    }
  }

  return flows;
}
