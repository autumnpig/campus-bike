/**
 * 校园场景米制坐标到 SVG 视口的等比投影与标签防重叠布局工具。
 * 场景范围默认 2440×760 米，x 向东、y 向北；投影后 1 SVG 单位 = 1 米。
 */

export const SCENARIO_WIDTH_M = 2440;
export const SCENARIO_HEIGHT_M = 760;
export const MAP_PADDING = 24;

function requirePositive(value, label) {
  if (!Number.isFinite(value) || value <= 0) {
    throw new RangeError(`${label} 必须为正有限数，实际为 ${value}`);
  }
  return value;
}

/** 创建等比场景投影实例 */
export function createMapProjection(options = {}) {
  const widthM = requirePositive(options.widthM ?? SCENARIO_WIDTH_M, "场景宽度");
  const heightM = requirePositive(options.heightM ?? SCENARIO_HEIGHT_M, "场景高度");
  const padding = options.padding ?? MAP_PADDING;
  if (!Number.isFinite(padding) || padding < 0) {
    throw new RangeError(`边界留白必须为非负有限数，实际为 ${padding}`);
  }

  const viewWidth = widthM + padding * 2;
  const viewHeight = heightM + padding * 2;

  return {
    widthM,
    heightM,
    padding,
    viewWidth,
    viewHeight,
    viewBox: `0 0 ${viewWidth} ${viewHeight}`,
    project(point) {
      return {
        x: padding + point.x,
        // y 轴向北：场景 y=0 位于 SVG 底部，y=heightM 位于顶部
        y: padding + (heightM - point.y),
      };
    },
    projectRect(rect) {
      return {
        x: padding + rect.xMin,
        y: padding + (heightM - rect.yMax),
        width: rect.xMax - rect.xMin,
        height: rect.yMax - rect.yMin,
      };
    },
    projectLength(lengthM) {
      if (!Number.isFinite(lengthM)) {
        throw new RangeError(`长度必须为有限数，实际为 ${lengthM}`);
      }
      return lengthM;
    },
  };
}

function overlaps(a, b, gap) {
  return !(
    a.x + a.width + gap <= b.x ||
    b.x + b.width + gap <= a.x ||
    a.y + a.height + gap <= b.y ||
    b.y + b.height + gap <= a.y
  );
}

function clamp(value, min, max) {
  return Math.min(Math.max(value, min), max);
}

function rectAnchorPoint(anchor, rect) {
  return {
    x: clamp(anchor.x, rect.x, rect.x + rect.width),
    y: clamp(anchor.y, rect.y, rect.y + rect.height),
  };
}

/**
 * 标签防重叠布局：默认居中置于锚点上方，逐个向上/向下交替错位避免重叠，
 * 错位标签附带指向原锚点的短引线。
 */
export function layoutLabels(anchors, options = {}) {
  const gap = options.gap ?? 2;
  const maxSteps = options.maxSteps ?? 6;
  const placed = [];

  for (const anchor of anchors) {
    const baseX = anchor.x - anchor.width / 2;
    const baseY = anchor.y - anchor.height - gap;
    const stride = anchor.height + gap;

    let chosenX = baseX;
    let chosenY = baseY;
    let chosenStep = 0;

    for (let step = 0; step <= maxSteps; step += 1) {
      const directions = step === 0 ? [0] : [step, -step];
      let found = false;
      for (const direction of directions) {
        const candidate = {
          x: baseX,
          y: baseY - direction * stride,
          width: anchor.width,
          height: anchor.height,
        };
        if (!placed.some((item) => overlaps(candidate, item, gap))) {
          chosenX = candidate.x;
          chosenY = candidate.y;
          chosenStep = direction;
          found = true;
          break;
        }
      }
      if (found) break;
    }

    const rect = {
      x: chosenX,
      y: chosenY,
      width: anchor.width,
      height: anchor.height,
    };
    const shifted = chosenStep !== 0;
    const anchorPoint = rectAnchorPoint({ x: anchor.x, y: anchor.y }, rect);
    placed.push({
      ...anchor,
      anchorX: anchor.x,
      anchorY: anchor.y,
      x: chosenX,
      y: chosenY,
      shifted,
      leader: shifted
        ? {
            x1: anchor.x,
            y1: anchor.y,
            x2: anchorPoint.x,
            y2: anchorPoint.y,
          }
        : null,
    });
  }

  return placed;
}
