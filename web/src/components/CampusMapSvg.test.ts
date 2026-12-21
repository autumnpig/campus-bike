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
});
