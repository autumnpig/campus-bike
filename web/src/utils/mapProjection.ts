/**
 * 校园场景米制坐标到 SVG 视口的等比投影。
 *
 * 依据 docs/SCENARIO.md 第 2 节：场景范围 2440×760 米，x 向东、y 向北。
 * 依据 docs/DESIGN.md 第 4 节：等比缩放、居中、向上为北，边界留 24 px。
 *
 * 投影后一个 SVG 单位恒等于一米，因此禁止根据屏幕像素反算业务距离；
 * 所有里程一律使用后端返回的米制字段。
 */

/** 标准场景宽度（米）。 */
export const SCENARIO_WIDTH_M = 2440;

/** 标准场景高度（米）。 */
export const SCENARIO_HEIGHT_M = 760;

/** 视口四周留白（SVG 单位，等比投影下与米同尺度）。 */
export const MAP_PADDING = 24;

export interface ScenarioPoint {
  x: number;
  y: number;
}

export interface SvgPoint {
  x: number;
  y: number;
}

export interface ScenarioRect {
  xMin: number;
  xMax: number;
  yMin: number;
  yMax: number;
}

export interface SvgRect {
  x: number;
  y: number;
  width: number;
  height: number;
}

export interface MapProjectionOptions {
  widthM?: number;
  heightM?: number;
  padding?: number;
}

export interface MapProjection {
  readonly widthM: number;
  readonly heightM: number;
  readonly padding: number;
  /** viewBox 宽度（米 + 两侧留白）。 */
  readonly viewWidth: number;
  /** viewBox 高度（米 + 上下留白）。 */
  readonly viewHeight: number;
  /** 可直接用于 SVG 的 viewBox 字符串。 */
  readonly viewBox: string;
  /** 米制场景坐标（y 向北）投影为 SVG 坐标（y 向下）。 */
  project(point: ScenarioPoint): SvgPoint;
  /** 区域矩形投影，返回可直接绘制的背景分区矩形。 */
  projectRect(rect: ScenarioRect): SvgRect;
  /** 米制长度投影为 SVG 长度；等比缩放恒为 1。 */
  projectLength(lengthM: number): number;
}

function requirePositive(value: number, label: string): number {
  if (!Number.isFinite(value) || value <= 0) {
    throw new RangeError(`${label} 必须为正有限数，实际为 ${value}`);
  }
  return value;
}

/**
 * 创建场景投影。默认按标准场景 2440×760 米、24 px 留白。
 * 同一实例内 x、y 使用相同比例（1:1），因此视觉距离与业务里程一致。
 */
export function createMapProjection(
  options: MapProjectionOptions = {},
): MapProjection {
  const widthM = requirePositive(
    options.widthM ?? SCENARIO_WIDTH_M,
    "场景宽度",
  );
  const heightM = requirePositive(
    options.heightM ?? SCENARIO_HEIGHT_M,
    "场景高度",
  );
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
    project(point: ScenarioPoint): SvgPoint {
      return {
        x: padding + point.x,
        // y 轴向北：场景 y=0 位于 SVG 底部，y=heightM 位于顶部。
        y: padding + (heightM - point.y),
      };
    },
    projectRect(rect: ScenarioRect): SvgRect {
      return {
        x: padding + rect.xMin,
        y: padding + (heightM - rect.yMax),
        width: rect.xMax - rect.xMin,
        height: rect.yMax - rect.yMin,
      };
    },
    projectLength(lengthM: number): number {
      if (!Number.isFinite(lengthM)) {
        throw new RangeError(`长度必须为有限数，实际为 ${lengthM}`);
      }
      return lengthM;
    },
  };
}

/* -------------------------------------------------------------------------- */
/* 标签防重叠布局                                                             */
/* -------------------------------------------------------------------------- */

export interface LabelBox {
  id: string;
  /** 标签锚点（通常为站点投影坐标）。 */
  x: number;
  y: number;
  width: number;
  height: number;
}

export interface LabelPlacement extends LabelBox {
  /** 原锚点坐标，引线由此出发。 */
  anchorX: number;
  anchorY: number;
  /** 是否因防重叠发生错位。 */
  shifted: boolean;
  /** 错位时的引线端点；未错位为 null。 */
  leader: { x1: number; y1: number; x2: number; y2: number } | null;
}

export interface LabelLayoutOptions {
  /** 标签与锚点、标签之间的最小间距。 */
  gap?: number;
  /** 单个标签最多尝试的上下错位次数。 */
  maxSteps?: number;
}

function overlaps(a: SvgRect, b: SvgRect, gap: number): boolean {
  return !(
    a.x + a.width + gap <= b.x ||
    b.x + b.width + gap <= a.x ||
    a.y + a.height + gap <= b.y ||
    b.y + b.height + gap <= a.y
  );
}

function clamp(value: number, min: number, max: number): number {
  return Math.min(Math.max(value, min), max);
}

/** 求锚点到矩形最近点，作为引线落点。 */
function rectAnchorPoint(
  anchor: ScenarioPoint,
  rect: SvgRect,
): { x: number; y: number } {
  return {
    x: clamp(anchor.x, rect.x, rect.x + rect.width),
    y: clamp(anchor.y, rect.y, rect.y + rect.height),
  };
}

/**
 * 标签防重叠布局：标签默认居中置于锚点上方，逐个向下/向上交替错位，
 * 直到与已放置标签不再重叠。错位标签附带指向原锚点的引线。
 * 结果是确定性的：输入顺序相同则输出相同。
 */
export function layoutLabels(
  anchors: readonly LabelBox[],
  options: LabelLayoutOptions = {},
): LabelPlacement[] {
  const gap = options.gap ?? 2;
  const maxSteps = options.maxSteps ?? 6;
  const placed: LabelPlacement[] = [];

  for (const anchor of anchors) {
    const baseX = anchor.x - anchor.width / 2;
    const baseY = anchor.y - anchor.height - gap;
    const stride = anchor.height + gap;

    let chosenX = baseX;
    let chosenY = baseY;
    let chosenStep = 0;

    for (let step = 0; step <= maxSteps; step += 1) {
      // step=0 为原位，其后向上、向下交替尝试。
      const directions = step === 0 ? [0] : [step, -step];
      let found = false;
      for (const direction of directions) {
        const candidate: SvgRect = {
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
      if (found) {
        break;
      }
    }

    const rect: SvgRect = {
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
