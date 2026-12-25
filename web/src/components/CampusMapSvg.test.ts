import { afterEach, describe, expect, it, vi } from "vitest";
import { createApp, type App } from "vue";
import type {
  CampusMap,
  MapArea,
  MapEdge,
  MapNode,
  StationInventoryItem,
  TripRoute,
  TruckItem,
} from "../api/types";
import CampusMapSvg from "./CampusMapSvg.vue";

const SIM_AT = "2026-12-21T07:30:00+08:00";

function buildFixture() {
  const areas: MapArea[] = [
    { code: "WEST", name: "西苑", xMin: 0, xMax: 740, yMin: 0, yMax: 760 },
    {
      code: "CENTRAL",
      name: "中苑",
      xMin: 740,
      xMax: 1550,
      yMin: 0,
      yMax: 760,
    },
    { code: "EAST", name: "东苑", xMin: 1550, xMax: 2440, yMin: 0, yMax: 760 },
  ];

  const storyNames = ["文园西", "文园东", "滨江楼", "揽江楼"];
  const nodes: MapNode[] = [
    { id: "J01", type: "JUNCTION", x: 100, y: 300 },
    { id: "J02", type: "JUNCTION", x: 500, y: 100 },
    { id: "J03", type: "JUNCTION", x: 500, y: 300 },
    { id: "D01", type: "DEPOT", x: 180, y: 80 },
  ];
  const buildings: MapNode[] = [];
  const stationRefs: CampusMap["stations"] = [];
  const stations: StationInventoryItem[] = [];

  for (let index = 0; index < 24; index += 1) {
    const number = String(index + 1).padStart(2, "0");
    const code = `S${number}`;
    const area = index < 8 ? "WEST" : index < 16 ? "CENTRAL" : "EAST";
    const x = 100 + (index % 8) * 280;
    const y = 120 + Math.floor(index / 8) * 200;
    const name = index === 0 ? "文园西" : `站点${number}`;
    const buildingId = `B${number}`;
    nodes.push({ id: code, type: "STATION", x, y, area, name });
    buildings.push({
      id: buildingId,
      type: "BUILDING",
      x,
      y: y + 10,
      area,
      name,
    });
    stationRefs.push({
      stationId: `id-${code}`,
      code,
      name,
      area,
      nodeId: code,
      buildingId,
    });
    const shortage = index === 0;
    const backlog = index === 23;
    stations.push({
      stationId: `id-${code}`,
      code,
      name,
      area,
      capacity: 60,
      onHand: 30,
      reservedOut: 2,
      reservedIn: 0,
      target: 24,
      gap: shortage ? 10 : 0,
      availableSurplus: backlog ? 6 : 0,
      alertOpen: shortage,
      alertCycle: 0,
      simAt: SIM_AT,
    });
  }

  const edges: MapEdge[] = [
    { from: "J01", to: "J02", lengthM: 400, roadType: "MAIN" },
    // 反向边重复出现，渲染时应去重。
    { from: "J02", to: "J01", lengthM: 400, roadType: "MAIN" },
    { from: "J02", to: "J03", lengthM: 200, roadType: "BRANCH" },
    { from: "J03", to: "D01", lengthM: 300, roadType: "BRANCH" },
  ];

  const map: CampusMap = {
    roundId: "1",
    scenarioVersion: "nuist-pukou-v1",
    widthM: 2440,
    heightM: 760,
    areas,
    nodes,
    edges,
    stations: stationRefs,
    buildings,
  };

  const route: TripRoute = {
    tripId: "trip-1",
    scenarioVersion: "nuist-pukou-v1",
    nodeIds: ["J01", "S01", "S02"],
    edgeLengthsM: [100, 100],
    distanceM: 200,
    traveledM: 150,
    pickupNodeIndex: 1,
    stops: [
      {
        stopNo: 1,
        stationId: "id-S01",
        stationName: "文园西",
        nodeId: "S01",
        quantity: 5,
      },
      {
        stopNo: 2,
        stationId: "id-S02",
        stationName: "站点02",
        nodeId: "S02",
        quantity: 3,
      },
    ],
  };

  const trucks: TruckItem[] = [
    {
      id: "truck-1",
      roundId: "1",
      code: "T01",
      area: "WEST",
      capacity: 20,
      enabled: true,
      state: "IN_TRANSIT",
      nodeCode: "S01",
      cargo: 5,
      availableAt: SIM_AT,
      activeTripId: "trip-1",
      version: 1,
    },
    {
      id: "truck-2",
      roundId: "1",
      code: "T02",
      area: "CENTRAL",
      capacity: 20,
      enabled: true,
      state: "BLOCKED",
      nodeCode: "D01",
      cargo: 3,
      availableAt: SIM_AT,
      activeTripId: null,
      version: 1,
    },
  ];

  return { map, stations, trucks, route, storyNames };
}

interface MountOptions {
  map?: CampusMap | null;
  stations?: StationInventoryItem[];
  trucks?: TruckItem[];
  selectedStationId?: string | null;
  selectedTripRoute?: TripRoute | null;
  simAt?: string | null;
  paused?: boolean;
  reducedMotion?: boolean;
  routeCapturedAt?: string | null;
  truckSpeedMps?: number;
  layoutMode?: "schematic" | "real-campus";
  immersive?: boolean;
  studentFlows?: Array<{
    id: string;
    fromStationId: number;
    toStationId: number;
    mode: "WALK" | "RIDE";
    count: number;
  }>;
  inventoryDeltas?: Array<{
    id: string;
    stationId: number;
    label: string;
    kind: "student" | "dispatch";
    delta: number;
  }>;
  highlightedStationIds?: number[];
  simTimeLabel?: string;
}

let mounted: {
  app: App<Element>;
  container: HTMLDivElement;
  onSelectStation: ReturnType<typeof vi.fn>;
  onSelectTruck: ReturnType<typeof vi.fn>;
} | null = null;

function mountMap(overrides: MountOptions = {}) {
  const fixture = buildFixture();
  const container = document.createElement("div");
  const onSelectStation = vi.fn();
  const onSelectTruck = vi.fn();
  const app = createApp(CampusMapSvg, {
    map: fixture.map,
    stations: fixture.stations,
    trucks: fixture.trucks,
    selectedStationId: null,
    selectedTripRoute: null,
    simAt: SIM_AT,
    paused: false,
    reducedMotion: false,
    ...overrides,
    onSelectStation,
    onSelectTruck,
  });
  app.mount(container);
  mounted = { app, container, onSelectStation, onSelectTruck };
  return mounted;
}

function normalizedText(element: Element): string {
  return (element.textContent ?? "").replace(/\s+/g, " ").trim();
}

afterEach(() => {
  mounted?.app.unmount();
  mounted = null;
});

describe("离线 SVG 校园地图渲染", () => {
  it("渲染三苑背景分区、道路与 24 个站点", () => {
    const { container } = mountMap();
    const svg = container.querySelector("svg");
    expect(svg).not.toBeNull();
    expect(svg?.getAttribute("viewBox")).toBe("0 0 2488 808");
    expect(svg?.getAttribute("preserveAspectRatio")).toBe("xMidYMid meet");

    // 三苑背景分区：西苑在左、东苑在右。
    const areas = Array.from(container.querySelectorAll("[data-area-code]"));
    expect(areas.map((area) => area.getAttribute("data-area-code"))).toEqual([
      "WEST",
      "CENTRAL",
      "EAST",
    ]);
    const westX = Number(areas[0].querySelector("rect")?.getAttribute("x"));
    const eastX = Number(areas[2].querySelector("rect")?.getAttribute("x"));
    expect(westX).toBeLessThan(eastX);

    // 道路：反向重复边去重，主干路灰色 4 px，支路 2 px。
    const mainRoads = container.querySelectorAll('[data-road-type="MAIN"]');
    expect(mainRoads).toHaveLength(1);
    expect(mainRoads[0].getAttribute("stroke-width")).toBe("4");
    const branchRoads = container.querySelectorAll('[data-road-type="BRANCH"]');
    expect(branchRoads).toHaveLength(2);
    for (const road of Array.from(branchRoads)) {
      expect(road.getAttribute("stroke-width")).toBe("2");
    }

    // 24 个站点，标记直径不小于 22 px，透明热区直径不小于 40 px。
    const stationGroups = Array.from(container.querySelectorAll("g.station"));
    expect(stationGroups).toHaveLength(24);
    for (const station of stationGroups) {
      expect(
        Number(station.getAttribute("data-marker-size")),
      ).toBeGreaterThanOrEqual(22);
      const hit = station.querySelector("circle.station-hit");
      expect(hit).not.toBeNull();
      expect(Number(hit?.getAttribute("r")) * 2).toBeGreaterThanOrEqual(40);
      const label = station.querySelector("[data-station-label]");
      expect(label).not.toBeNull();
    }

    // 默认显示站号与现存量。
    const firstStation = container.querySelector(
      'g.station[data-station-code="S01"]',
    );
    expect(normalizedText(firstStation!)).toContain("S01 30");

    // 建筑浅灰底渲染。
    expect(container.querySelectorAll("[data-building-id]")).toHaveLength(24);
  });

  it("y 轴向上为北：场景 y 更大的站点在 SVG 中位于更上方", () => {
    const { container } = mountMap();
    const hitCy = (code: string) =>
      Number(
        container
          .querySelector(
            `g.station[data-station-code="${code}"] circle.station-hit`,
          )
          ?.getAttribute("cy"),
      );
    // S01 位于 y=120，S09 位于 y=320（更靠北）。
    expect(hitCy("S09")).toBeLessThan(hitCy("S01"));
  });

  it("五种语义状态均提供非颜色提示", () => {
    const { container, onSelectStation } = mountMap({
      selectedStationId: "id-S01",
      selectedTripRoute: buildFixture().route,
    });

    // 缺车：向下三角 + 文字。
    const shortage = container.querySelector(
      'g.station[data-semantics="SHORTAGE"]',
    );
    expect(
      shortage?.querySelector("path.station-shape--shortage"),
    ).not.toBeNull();
    expect(normalizedText(shortage!)).toContain("缺车");

    // 正常：圆形 + 正常文字（aria-label）。
    const normal = container.querySelectorAll(
      'g.station[data-semantics="NORMAL"]',
    );
    expect(normal).toHaveLength(22);
    const firstNormalShape = normal[0].querySelector(
      "circle.station-shape--normal",
    );
    expect(firstNormalShape).not.toBeNull();
    expect(
      Number(firstNormalShape?.getAttribute("r")) * 2,
    ).toBeGreaterThanOrEqual(22);

    // 积压候选：向上三角 + 文字。
    const backlog = container.querySelector(
      'g.station[data-semantics="BACKLOG"]',
    );
    expect(
      backlog?.querySelector("path.station-shape--backlog"),
    ).not.toBeNull();
    expect(normalizedText(backlog!)).toContain("积压候选");

    // 在途：路线方向箭头。
    expect(container.querySelector("[data-route-arrow]")).not.toBeNull();

    // 故障：感叹号与冻结文字。
    const blocked = container.querySelector(
      'g.truck[data-truck-state="BLOCKED"]',
    );
    expect(blocked?.getAttribute("data-semantics")).toBe("FAULT");
    expect(
      blocked
        ?.querySelector('[data-testid="fault-indicator"]')
        ?.textContent?.trim(),
    ).toBe("!");
    expect(normalizedText(blocked!)).toContain("冻结");

    onSelectStation.mockClear();
  });

  it("选中站点后显示站名、容量、目标、预留与净缺口", () => {
    const { container } = mountMap({ selectedStationId: "id-S01" });
    const detail = container.querySelector('[data-testid="station-detail"]');
    expect(detail).not.toBeNull();
    const text = normalizedText(detail!);
    expect(text).toContain("文园西");
    expect(text).toContain("容量 60");
    expect(text).toContain("目标 24");
    expect(text).toContain("预留 出 2 / 入 0");
    expect(text).toContain("净缺口 10 辆");
  });

  it("选中趟次路线：空驶虚线、载货 4 px 实线与合趟卸车序号徽标", () => {
    const { container } = mountMap({ selectedTripRoute: buildFixture().route });
    const emptyLeg = container.querySelector('[data-route-leg="EMPTY"]');
    const loadedLeg = container.querySelector('[data-route-leg="LOADED"]');
    expect(emptyLeg).not.toBeNull();
    expect(loadedLeg).not.toBeNull();

    const emptyLine = emptyLeg?.querySelector("line");
    expect(emptyLine?.getAttribute("stroke-dasharray")).toBe("8 6");

    const loadedLine = loadedLeg?.querySelector("line");
    expect(loadedLine?.getAttribute("stroke-width")).toBe("4");
    expect(loadedLine?.getAttribute("stroke")).toBe("#1D4ED8");
    expect(loadedLine?.getAttribute("stroke-dasharray")).toBeNull();
    expect(loadedLeg?.querySelector("[data-route-arrow]")).not.toBeNull();

    const badges = Array.from(container.querySelectorAll("[data-stop-badge]"));
    expect(badges.map((badge) => badge.getAttribute("data-stop-no"))).toEqual([
      "1",
      "2",
    ]);
    expect(
      badges.map((badge) =>
        normalizedText(badge.querySelector(".stop-badge-text")!),
      ),
    ).toEqual(["1", "2"]);
  });

  it("暂停时车辆位置冻结在路线快照里程对应坐标", () => {
    const fixture = buildFixture();
    const { container } = mountMap({
      selectedTripRoute: fixture.route,
      paused: true,
      routeCapturedAt: SIM_AT,
      simAt: "2026-12-21T07:35:00+08:00",
      truckSpeedMps: 8,
    });
    const truck = container.querySelector('g.truck[data-truck-code="T01"]');
    expect(truck?.getAttribute("data-semantics")).toBe("IN_TRANSIT");
    // 载货阶段从装车点 S01 起算，暂停冻结在 traveledM=150（S01→S02 中点）。
    // S01(100,120) 投影 x=124；S02(380,120) 投影 x=404；中点 x=264，y=664。
    const transform = truck?.querySelector("g")?.getAttribute("transform");
    expect(transform).toBe("translate(264 664)");

    // 未暂停且给定仿真时刻差时沿路线推进；减少动态效果时按节点离散吸附。
    mounted?.app.unmount();
    const moving = mountMap({
      selectedTripRoute: fixture.route,
      paused: false,
      routeCapturedAt: SIM_AT,
      simAt: "2026-12-21T07:30:02+08:00",
      truckSpeedMps: 5,
      reducedMotion: true,
    });
    const movingTruck = moving.container.querySelector(
      'g.truck[data-truck-code="T01"]',
    );
    // 行驶里程 150 + 2×5 = 160，位于 S01→S02 边上；离散吸附到边起点 S01(124,664)。
    expect(movingTruck?.querySelector("g")?.getAttribute("transform")).toBe(
      "translate(124 664)",
    );
  });

  it("缺少路线位置数据时停靠最后确认节点并标明确认时间", () => {
    const fixture = buildFixture();
    const brokenRoute: TripRoute = {
      ...fixture.route,
      nodeIds: ["J01", "MISSING", "S02"],
    };
    const { container } = mountMap({
      selectedTripRoute: brokenRoute,
      routeCapturedAt: SIM_AT,
      simAt: "2026-12-21T07:33:00+08:00",
      truckSpeedMps: 8,
    });
    const truck = container.querySelector('g.truck[data-truck-code="T01"]');
    // 停在最后确认节点 S01，位置不因缺数据而漂移，并标注确认时间。
    expect(truck?.querySelector("g")?.getAttribute("transform")).toBe(
      "translate(124 664)",
    );
    const staleLabel = truck?.querySelector('[data-testid="truck-stale-time"]');
    expect(normalizedText(staleLabel!)).toContain("07:30:00");
  });

  it("站点与车辆可键盘聚焦并触发选中事件", () => {
    const { container, onSelectStation, onSelectTruck } = mountMap();
    const station = container.querySelector(
      'g.station[data-station-code="S01"]',
    ) as Element;
    expect(station.getAttribute("tabindex")).toBe("0");
    expect(station.getAttribute("role")).toBe("button");

    station.dispatchEvent(new MouseEvent("click", { bubbles: true }));
    expect(onSelectStation).toHaveBeenLastCalledWith("id-S01");

    station.dispatchEvent(
      new KeyboardEvent("keydown", { key: "Enter", bubbles: true }),
    );
    expect(onSelectStation).toHaveBeenCalledTimes(2);
    expect(onSelectStation).toHaveBeenLastCalledWith("id-S01");

    station.dispatchEvent(
      new KeyboardEvent("keydown", { key: " ", bubbles: true }),
    );
    expect(onSelectStation).toHaveBeenCalledTimes(3);
    expect(onSelectStation).toHaveBeenLastCalledWith("id-S01");

    const truck = container.querySelector(
      'g.truck[data-truck-code="T01"]',
    ) as Element;
    expect(truck.getAttribute("tabindex")).toBe("0");
    truck.dispatchEvent(new MouseEvent("click", { bubbles: true }));
    expect(onSelectTruck).toHaveBeenLastCalledWith("truck-1");
    truck.dispatchEvent(
      new KeyboardEvent("keydown", { key: "Enter", bubbles: true }),
    );
    expect(onSelectTruck).toHaveBeenCalledTimes(2);
  });

  it("未加载场景时显示空状态且不渲染 SVG", () => {
    const { container } = mountMap({ map: null });
    expect(container.querySelector("svg")).toBeNull();
    expect(container.textContent).toContain("校园场景尚未初始化。");
  });

  it("支持简化标准地图底图图层开关、比例尺、指北针与缩放重置", async () => {
    const { container } = mountMap();
    const svg = container.querySelector("svg");
    expect(
      container.querySelector('[data-testid="standard-basemap-layer"]'),
    ).not.toBeNull();
    expect(
      container.querySelector('[data-testid="north-arrow"]'),
    ).not.toBeNull();
    expect(container.querySelector('[data-testid="scale-bar"]')).not.toBeNull();
    expect(
      container.querySelector('[data-testid="metric-grid-layer"]'),
    ).toBeNull();

    // 切换 200m 坐标网显示
    const gridToggle = container.querySelector(
      '[data-testid="toggle-grid-layer"]',
    ) as HTMLButtonElement;
    gridToggle.click();
    await Promise.resolve();
    expect(
      container.querySelector('[data-testid="metric-grid-layer"]'),
    ).not.toBeNull();

    // 切换标准底图隐藏
    const standardToggle = container.querySelector(
      '[data-testid="toggle-standard-layer"]',
    ) as HTMLButtonElement;
    standardToggle.click();
    await Promise.resolve();
    expect(
      container.querySelector('[data-testid="standard-basemap-layer"]'),
    ).toBeNull();

    // 放大并重置视图，viewBox 恢复标准范围
    const zoomInBtn = container.querySelector(
      '[data-testid="map-zoom-in"]',
    ) as HTMLButtonElement;
    const resetBtn = container.querySelector(
      '[data-testid="map-zoom-reset"]',
    ) as HTMLButtonElement;
    zoomInBtn.click();
    await Promise.resolve();
    expect(svg?.getAttribute("viewBox")).not.toBe("0 0 2488 808");

    resetBtn.click();
    await Promise.resolve();
    expect(svg?.getAttribute("viewBox")).toBe("0 0 2488 808");
  });

  it("仅 Command 加纵向滚轮改变地图比例，并限制缩放范围", async () => {
    const { container } = mountMap({ layoutMode: "real-campus" });
    const svg = container.querySelector("svg")!;
    const scroll = async (
      deltaY: number,
      metaKey = true,
      extra: WheelEventInit = {},
    ) => {
      const event = new WheelEvent("wheel", {
        deltaY,
        metaKey,
        cancelable: true,
        ...extra,
      });
      svg.dispatchEvent(event);
      await Promise.resolve();
      return event.defaultPrevented;
    };
    expect(await scroll(-100, false)).toBe(false);
    expect(await scroll(-100, true, { ctrlKey: true })).toBe(false);
    expect(await scroll(0)).toBe(false);
    expect(svg.getAttribute("viewBox")).toBe("0 0 1600 892");
    expect(await scroll(-100)).toBe(true);
    expect(svg.getAttribute("viewBox")).toBe("160 89.2 1280 713.6");
    await scroll(100);
    expect(svg.getAttribute("viewBox")).toBe("0 0 1600 892");
    for (let i = 0; i < 10; i++) await scroll(-100);
    expect(svg.getAttribute("viewBox")).toBe("514.3 286.7 571.4 318.6");
    // 达到上限后继续 Command+滚轮仍阻止浏览器默认缩放，且比例不再越界
    expect(await scroll(-100)).toBe(true);
    expect(svg.getAttribute("viewBox")).toBe("514.3 286.7 571.4 318.6");
    for (let i = 0; i < 10; i++) await scroll(100);
    expect(svg.getAttribute("viewBox")).toBe("0 0 1600 892");
    // 达到下限后继续 Command+滚轮仍阻止默认动作，且比例不低于 100%
    expect(await scroll(100)).toBe(true);
    expect(svg.getAttribute("viewBox")).toBe("0 0 1600 892");
  });

  it("Command+滚轮以鼠标指针为中心缩放，并兼容细小滚动、拖动、按钮控件与重置", async () => {
    const { container } = mountMap({ layoutMode: "real-campus" });
    const svg = container.querySelector("svg")!;

    // 模拟非等比容器（留白 letterboxing），验证 preserveAspectRatio="xMidYMid meet" 下光标锚定精度
    const box = {
      x: 100,
      y: 50,
      left: 100,
      top: 50,
      right: 1100,
      bottom: 942,
      width: 1000,
      height: 892,
      toJSON: () => ({}),
    } as DOMRect;
    Object.defineProperty(svg, "getBoundingClientRect", {
      value: () => box,
      configurable: true,
    });

    const parseViewBox = () => {
      const [x, y, width, height] = (svg.getAttribute("viewBox") ?? "")
        .split(/\s+/)
        .map(Number);
      return { x, y, width, height };
    };

    const clientToSvgWorld = (clientX: number, clientY: number) => {
      const vb = parseViewBox();
      const scale = Math.min(box.width / vb.width, box.height / vb.height);
      const renderedW = vb.width * scale;
      const renderedH = vb.height * scale;
      const offsetX = (box.width - renderedW) / 2;
      const offsetY = (box.height - renderedH) / 2;
      return {
        x: vb.x + (clientX - box.left - offsetX) / scale,
        y: vb.y + (clientY - box.top - offsetY) / scale,
      };
    };

    // 1. 细小触控板滚动（deltaY = -2）应平滑生效，不被四舍五入吞掉，也不会一次跳变 25%
    const initialVb = parseViewBox();
    const tinyEvent = new WheelEvent("wheel", {
      metaKey: true,
      deltaY: -2,
      clientX: 600,
      clientY: 496,
      cancelable: true,
    });
    svg.dispatchEvent(tinyEvent);
    await Promise.resolve();
    expect(tinyEvent.defaultPrevented).toBe(true);
    const afterTiny = parseViewBox();
    expect(afterTiny.width).toBeLessThan(initialVb.width);
    expect(afterTiny.width).toBeGreaterThan(1550);

    // 反向细小滚动应平滑回到原范围
    svg.dispatchEvent(
      new WheelEvent("wheel", {
        metaKey: true,
        deltaY: 2,
        clientX: 600,
        clientY: 496,
        cancelable: true,
      }),
    );
    await Promise.resolve();
    expect(svg.getAttribute("viewBox")).toBe("0 0 1600 892");

    // 2. 偏离中心的光标位置缩放（u = 0.75, v = 0.25），缩放前后指针下方 SVG 世界坐标保持不变
    const scale0 = Math.min(box.width / 1600, box.height / 892);
    const renderedW0 = 1600 * scale0;
    const renderedH0 = 892 * scale0;
    const cursorX = box.left + (box.width - renderedW0) / 2 + renderedW0 * 0.75;
    const cursorY = box.top + (box.height - renderedH0) / 2 + renderedH0 * 0.25;

    const worldBefore = clientToSvgWorld(cursorX, cursorY);
    const zoomInWheel = new WheelEvent("wheel", {
      metaKey: true,
      deltaY: -100,
      clientX: cursorX,
      clientY: cursorY,
      cancelable: true,
    });
    svg.dispatchEvent(zoomInWheel);
    await Promise.resolve();
    expect(zoomInWheel.defaultPrevented).toBe(true);

    const vbAfterIn = parseViewBox();
    expect(vbAfterIn.width).toBeCloseTo(1280, 1);
    const worldAfterIn = clientToSvgWorld(cursorX, cursorY);
    expect(worldAfterIn.x).toBeCloseTo(worldBefore.x, 0);
    expect(worldAfterIn.y).toBeCloseTo(worldBefore.y, 0);

    // 3. 滚轮缩放后可继续正常拖动平移
    const beforeDrag = parseViewBox();
    svg.dispatchEvent(
      new PointerEvent("pointerdown", {
        clientX: 500,
        clientY: 400,
        pointerId: 1,
        bubbles: true,
      }),
    );
    svg.dispatchEvent(
      new PointerEvent("pointermove", {
        clientX: 440,
        clientY: 360,
        pointerId: 1,
        bubbles: true,
      }),
    );
    svg.dispatchEvent(
      new PointerEvent("pointerup", {
        clientX: 440,
        clientY: 360,
        pointerId: 1,
        bubbles: true,
      }),
    );
    await Promise.resolve();
    const afterDrag = parseViewBox();
    expect(afterDrag.x).toBeGreaterThan(beforeDrag.x);
    expect(afterDrag.y).toBeGreaterThan(beforeDrag.y);

    // 4. 缩放控件按钮（放大/缩小/重置）与滚轮缩放无缝衔接
    const zoomInBtn = container.querySelector(
      '[data-testid="map-zoom-in"]',
    ) as HTMLButtonElement;
    const zoomOutBtn = container.querySelector(
      '[data-testid="map-zoom-out"]',
    ) as HTMLButtonElement;
    const resetBtn = container.querySelector(
      '[data-testid="map-zoom-reset"]',
    ) as HTMLButtonElement;

    const widthBeforeBtn = parseViewBox().width;
    zoomInBtn.click();
    await Promise.resolve();
    expect(parseViewBox().width).toBeLessThan(widthBeforeBtn);

    const widthBeforeOut = parseViewBox().width;
    zoomOutBtn.click();
    await Promise.resolve();
    expect(parseViewBox().width).toBeGreaterThan(widthBeforeOut);

    resetBtn.click();
    await Promise.resolve();
    expect(svg.getAttribute("viewBox")).toBe("0 0 1600 892");
    expect(resetBtn.disabled).toBe(true);
  });

  it("real-campus 模式渲染三苑高精度离线矢量底图（分级路网、分类建筑与1600×892等比视图）", () => {
    const fixture = buildFixture();
    const { container } = mountMap({
      selectedTripRoute: fixture.route,
      layoutMode: "real-campus",
    });

    const svg = container.querySelector("svg");
    expect(svg?.getAttribute("viewBox")).toBe("0 0 1600 892");
    expect(
      container.querySelectorAll(".real-building-layer path").length,
    ).toBeGreaterThanOrEqual(180);
    expect(
      container.querySelectorAll(".real-roads-footways path").length,
    ).toBeGreaterThan(50);
    expect(
      container.querySelectorAll(".real-roads-service path").length,
    ).toBeGreaterThan(100);
    expect(
      container.querySelectorAll(".building-micro-label").length,
    ).toBeGreaterThanOrEqual(20);
    expect(container.querySelectorAll("g.station")).toHaveLength(24);
    expect(
      container.querySelector('[data-testid="route-layer"]'),
    ).not.toBeNull();
  });

  it("三档缩放信息密度切换、动态图例同步与三个独立图层开关", async () => {
    const fixture = buildFixture();
    const { container } = mountMap({
      layoutMode: "real-campus",
      selectedTripRoute: fixture.route,
      studentFlows: [
        {
          id: "f-walk",
          fromStationId: 1,
          toStationId: 2,
          mode: "WALK",
          count: 6,
        },
        {
          id: "f-ride",
          fromStationId: 1,
          toStationId: 3,
          mode: "RIDE",
          count: 12,
        },
      ],
      inventoryDeltas: [
        {
          id: "d-1",
          stationId: 1,
          label: "学生借车 −1",
          kind: "student",
          delta: -1,
        },
        {
          id: "d-2",
          stationId: 2,
          label: "调度卸车 +12",
          kind: "dispatch",
          delta: 12,
        },
      ],
      highlightedStationIds: [1, 2],
    });

    const legend = () => container.querySelector('[data-testid="map-legend"]')!;
    const zoomInBtn = container.querySelector(
      '[data-testid="map-zoom-in"]',
    ) as HTMLButtonElement;

    // 100% overview 档：隐藏步行项与步行细线
    expect(legend().getAttribute("data-zoom-tier")).toBe("overview");
    expect(
      container.querySelector('[data-testid="legend-item-walk"]'),
    ).toBeNull();
    expect(
      container.querySelector('.student-flow-path[data-flow-mode="WALK"]'),
    ).toBeNull();
    expect(
      container.querySelector('.student-flow-path[data-flow-mode="RIDE"]'),
    ).not.toBeNull();

    // 点击 + 两次进入 150% mid 档：图例和地图同时显示步行
    zoomInBtn.click();
    zoomInBtn.click();
    await Promise.resolve();
    expect(legend().getAttribute("data-zoom-tier")).toBe("mid");
    expect(
      container
        .querySelector('[data-testid="zoom-percent"]')
        ?.textContent?.trim(),
    ).toBe("150%");
    expect(
      container.querySelector('[data-testid="legend-item-walk"]'),
    ).not.toBeNull();
    expect(
      container.querySelector('.student-flow-path[data-flow-mode="WALK"]'),
    ).not.toBeNull();

    // 继续点击 + 四次进入 250% detail 档
    zoomInBtn.click();
    zoomInBtn.click();
    zoomInBtn.click();
    zoomInBtn.click();
    await Promise.resolve();
    expect(legend().getAttribute("data-zoom-tier")).toBe("detail");
    expect(
      container
        .querySelector('[data-testid="route-layer"]')
        ?.getAttribute("data-zoom-tier"),
    ).toBe("detail");

    // 三个独立图层开关：步行 / 骑行 / 调度运输
    const walkToggle = container.querySelector(
      '[data-testid="layer-toggle-walk"]',
    ) as HTMLButtonElement;
    const bikeToggle = container.querySelector(
      '[data-testid="layer-toggle-bike"]',
    ) as HTMLButtonElement;
    const dispatchToggle = container.querySelector(
      '[data-testid="layer-toggle-dispatch"]',
    ) as HTMLButtonElement;

    walkToggle.click();
    await Promise.resolve();
    expect(
      container.querySelector('[data-testid="legend-item-walk"]'),
    ).toBeNull();
    expect(
      container.querySelector('.student-flow-path[data-flow-mode="WALK"]'),
    ).toBeNull();

    bikeToggle.click();
    await Promise.resolve();
    expect(
      container.querySelector('[data-testid="legend-item-bike"]'),
    ).toBeNull();
    expect(
      container.querySelector('[data-testid="student-flow-layer"]'),
    ).toBeNull();

    dispatchToggle.click();
    await Promise.resolve();
    expect(
      container.querySelector('[data-testid="legend-item-dispatch"]'),
    ).toBeNull();
    expect(container.querySelector('[data-testid="route-layer"]')).toBeNull();
    expect(container.querySelector('[data-testid="truck-layer"]')).toBeNull();

    // 首屏引导高亮环 & 库存变化浮标存在
    expect(
      container.querySelectorAll('[data-testid="station-guide-ring"]').length,
    ).toBeGreaterThanOrEqual(2);
    expect(
      container.querySelector('[data-testid="inventory-delta-layer"]'),
    ).not.toBeNull();
  });

  it("站点圆屏幕直径锁定 32px 且严格遵循 SVG 图层顺序与 pointer-events 约束", async () => {
    const fixture = buildFixture();
    const { container } = mountMap({
      layoutMode: "real-campus",
      selectedTripRoute: fixture.route,
      studentFlows: [
        {
          id: "f-ride",
          fromStationId: 1,
          toStationId: 2,
          mode: "RIDE",
          count: 9,
        },
      ],
      inventoryDeltas: [
        {
          id: "d-1",
          stationId: 1,
          label: "调度装车 −12",
          kind: "dispatch",
          delta: -12,
        },
      ],
    });

    const svg = container.querySelector("svg")!;
    const layerOrder = Array.from(svg.children)
      .map((el) => el.getAttribute("data-testid"))
      .filter((id): id is string =>
        [
          "standard-basemap-layer",
          "route-layer",
          "student-flow-layer",
          "student-icon-layer",
          "truck-layer",
          "station-layer",
          "inventory-delta-layer",
        ].includes(id ?? ""),
      );
    expect(layerOrder).toEqual([
      "standard-basemap-layer",
      "route-layer",
      "student-flow-layer",
      "student-icon-layer",
      "truck-layer",
      "station-layer",
      "inventory-delta-layer",
    ]);

    // 学生图标层与库存变化浮标层 pointer-events: none
    expect(
      (
        container.querySelector(
          '[data-testid="student-icon-layer"]',
        ) as HTMLElement
      ).style.pointerEvents,
    ).toBe("none");
    expect(
      (
        container.querySelector(
          '[data-testid="inventory-delta-layer"]',
        ) as HTMLElement
      ).style.pointerEvents,
    ).toBe("none");

    // 站点圆屏幕直径恒定 32px，缩放至 280% 不膨胀
    const checkDiameter = () => {
      const st = container.querySelector('g.station[data-station-code="S01"]')!;
      expect(Number(st.getAttribute("data-screen-diameter"))).toBe(32);
    };
    checkDiameter();
    const zoomInBtn = container.querySelector(
      '[data-testid="map-zoom-in"]',
    ) as HTMLButtonElement;
    for (let i = 0; i < 8; i += 1) {
      zoomInBtn.click();
    }
    await Promise.resolve();
    expect(
      container
        .querySelector('[data-testid="zoom-percent"]')
        ?.textContent?.trim(),
    ).toBe("280%");
    checkDiameter();
  });

  it("停靠在站点的调度车向外侧偏移 22px 配短引导线，且关闭标准底图时保留兜底道路", async () => {
    const fixture = buildFixture();
    // 让 T01 直接停靠在 S01（IDLE）
    fixture.trucks[0] = {
      ...fixture.trucks[0],
      state: "IDLE",
      nodeCode: "S01",
      activeTripId: null,
    };
    const { container } = mountMap({
      layoutMode: "real-campus",
      trucks: fixture.trucks,
    });

    const truck = container.querySelector('g.truck[data-truck-code="T01"]')!;
    expect(truck.getAttribute("data-docked-station-id")).toBe("id-S01");
    expect(
      truck.querySelector('[data-testid="truck-dock-leader"]'),
    ).not.toBeNull();

    // 关闭标准底图后，仍保留 readable fallback road layer
    const standardToggle = container.querySelector(
      '[data-testid="toggle-standard-layer"]',
    ) as HTMLButtonElement;
    standardToggle.click();
    await Promise.resolve();
    expect(
      container.querySelector('[data-testid="standard-basemap-layer"]'),
    ).toBeNull();
    expect(
      container.querySelector('[data-testid="fallback-road-layer"]'),
    ).not.toBeNull();
  });
});
