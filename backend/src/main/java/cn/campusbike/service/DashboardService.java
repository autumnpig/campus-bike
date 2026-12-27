package cn.campusbike.service;

import cn.campusbike.common.TimeUtil;
import cn.campusbike.config.ScenarioCatalog;
import cn.campusbike.dto.ApiResponses.ConservationView;
import cn.campusbike.dto.ApiResponses.DashboardView;
import cn.campusbike.dto.ApiResponses.MapArea;
import cn.campusbike.dto.ApiResponses.MapEdge;
import cn.campusbike.dto.ApiResponses.MapNode;
import cn.campusbike.dto.ApiResponses.MapStationRef;
import cn.campusbike.dto.ApiResponses.MapView;
import cn.campusbike.dto.ApiResponses.SimulationView;
import cn.campusbike.dto.ApiResponses.StationItem;
import cn.campusbike.dto.ApiResponses.SummaryView;
import cn.campusbike.dto.ApiResponses.TaskItem;
import cn.campusbike.dto.ApiResponses.TripRoute;
import cn.campusbike.dto.ApiResponses.TruckItem;
import cn.campusbike.entity.DispatchTask;
import cn.campusbike.entity.DispatchTruck;
import cn.campusbike.entity.SimulationState;
import cn.campusbike.entity.Station;
import cn.campusbike.mapper.DispatchTaskMapper;
import cn.campusbike.mapper.DispatchTruckMapper;
import cn.campusbike.mapper.SimulationStateMapper;
import cn.campusbike.mapper.StationMapper;
import cn.campusbike.service.CampusConfigService.EffectiveTarget;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;

/** 地图静态路网与调度总控首页快照聚合服务。 */
@Service
public class DashboardService {

  private final ScenarioCatalog catalog;
  private final SimulationStateMapper simStateMapper;
  private final StationMapper stationMapper;
  private final DispatchTruckMapper truckMapper;
  private final DispatchTaskMapper taskMapper;
  private final CampusConfigService configService;
  private final DispatchService dispatchService;

  public DashboardService(
      ScenarioCatalog catalog,
      SimulationStateMapper simStateMapper,
      StationMapper stationMapper,
      DispatchTruckMapper truckMapper,
      DispatchTaskMapper taskMapper,
      CampusConfigService configService,
      DispatchService dispatchService) {
    this.catalog = catalog;
    this.simStateMapper = simStateMapper;
    this.stationMapper = stationMapper;
    this.truckMapper = truckMapper;
    this.taskMapper = taskMapper;
    this.configService = configService;
    this.dispatchService = dispatchService;
  }

  /** 组装静态校园路网数据（直接兼容前端 CampusMapSvg.vue）。 */
  public MapView getMap() {
    List<Station> dbStations = stationMapper.selectList(null);
    Map<String, Station> byCode =
        dbStations.stream().collect(Collectors.toMap(Station::getCode, Function.identity()));
    Map<String, String> buildingByStation = new HashMap<>();
    catalog.buildings().forEach(b -> buildingByStation.putIfAbsent(b.stationCode(), b.code()));

    List<MapNode> nodes = new ArrayList<>();
    List<MapNode> buildings = new ArrayList<>();
    List<MapStationRef> stationRefs = new ArrayList<>();

    for (ScenarioCatalog.StationSpec s : catalog.stations()) {
      Station live = byCode.get(s.code());
      String name = live != null ? live.getName() : s.name();
      nodes.add(new MapNode(s.code(), "STATION", name, s.area(), s.x(), s.y()));
      stationRefs.add(
          new MapStationRef(
              live != null ? live.getId() : null,
              s.code(),
              name,
              s.area(),
              s.code(),
              buildingByStation.get(s.code())));
    }
    for (ScenarioCatalog.BuildingSpec b : catalog.buildings()) {
      Station live = byCode.get(b.stationCode());
      String area = live != null ? live.getArea() : null;
      MapNode node = new MapNode(b.code(), "BUILDING", b.name(), area, b.x(), b.y());
      nodes.add(node);
      buildings.add(node);
    }
    for (ScenarioCatalog.JunctionSpec j : catalog.junctions()) {
      nodes.add(new MapNode(j.code(), "JUNCTION", j.name(), null, j.x(), j.y()));
    }
    for (ScenarioCatalog.DepotSpec d : catalog.depots()) {
      nodes.add(new MapNode(d.code(), "DEPOT", d.name(), null, d.x(), d.y()));
    }

    List<MapArea> areas =
        catalog.areas().stream()
            .map(a -> new MapArea(a.code(), a.name(), a.xMinM(), a.xMaxExclusiveM(), a.yMinM(), a.yMaxM()))
            .toList();
    List<MapEdge> edges =
        catalog.edges().stream()
            .map(e -> new MapEdge(e.from(), e.to(), e.lengthM(), e.kind()))
            .toList();

    return new MapView(
        catalog.scenarioVersion(),
        catalog.widthM(),
        catalog.heightM(),
        areas,
        nodes,
        edges,
        stationRefs,
        buildings);
  }

  /** 组装首页每秒轮询的完整仪表盘快照。 */
  public DashboardView getDashboard() {
    SimulationState state = simStateMapper.selectById(1L);
    LocalDateTime simAt = state != null ? state.getSimAt() : TimeUtil.parseIso(catalog.defaultStartAt());

    List<Station> stations =
        stationMapper.selectList(new LambdaQueryWrapper<Station>().orderByAsc(Station::getId));
    Map<Long, Station> stationById =
        stations.stream().collect(Collectors.toMap(Station::getId, Function.identity()));
    Map<String, EffectiveTarget> targets = configService.evaluateEffectiveTargets(simAt, stations);

    List<StationItem> stationItems =
        stations.stream()
            .map(s -> configService.toStationItem(s, targets.get(s.getCode()), simAt))
            .toList();

    List<DispatchTruck> trucks =
        truckMapper.selectList(
            new LambdaQueryWrapper<DispatchTruck>().orderByAsc(DispatchTruck::getId));
    Map<Long, DispatchTruck> truckById =
        trucks.stream().collect(Collectors.toMap(DispatchTruck::getId, Function.identity()));
    List<TruckItem> truckItems = trucks.stream().map(configService::toTruckItem).toList();

    // 任务池：未结束任务（WAITING/EXECUTING）排在前面，附加近期已完成/取消记录
    List<DispatchTask> allTasks =
        taskMapper.selectList(
            new LambdaQueryWrapper<DispatchTask>()
                .orderByDesc(DispatchTask::getId)
                .last("LIMIT 50"));
    List<TaskItem> taskItems =
        allTasks.stream()
            .sorted(
                Comparator.comparingInt((DispatchTask t) -> taskStateOrder(t.getState()))
                    .thenComparingInt(DispatchTask::getPriority)
                    .thenComparing(DispatchTask::getId, Comparator.reverseOrder()))
            .map(t -> dispatchService.toTaskItem(t, stationById))
            .toList();

    List<TripRoute> activeTripRoutes = dispatchService.listActiveTripRoutes(stationById, truckById);

    int atStation = stations.stream().mapToInt(Station::getOnHand).sum();
    int inTransit = trucks.stream().mapToInt(DispatchTruck::getCargo).sum();
    int total = atStation + inTransit;
    ConservationView conservation =
        new ConservationView(
            atStation,
            inTransit,
            total,
            ScenarioCatalog.EXPECTED_TOTAL_BIKES,
            total == ScenarioCatalog.EXPECTED_TOTAL_BIKES);

    int totalGap = stationItems.stream().mapToInt(StationItem::gap).sum();
    int shortageStations = (int) stationItems.stream().filter(s -> s.gap() > 0).count();
    int waitingTasks = (int) allTasks.stream().filter(t -> "WAITING".equals(t.getState())).count();

    SimulationView simView =
        state == null
            ? new SimulationView("PAUSED", "MANUAL", TimeUtil.format(simAt), TimeUtil.format(simAt), 30, 0L)
            : new SimulationView(
                state.getClock(),
                state.getMode(),
                TimeUtil.format(state.getSimAt()),
                TimeUtil.format(state.getStartAt()),
                state.getSpeed(),
                state.getCursorNo());

    return new DashboardView(
        simView,
        conservation,
        new SummaryView(totalGap, shortageStations, activeTripRoutes.size(), waitingTasks),
        stationItems,
        truckItems,
        taskItems,
        activeTripRoutes);
  }

  private static int taskStateOrder(String state) {
    return switch (state) {
      case "WAITING" -> 1;
      case "EXECUTING" -> 2;
      case "COMPLETED" -> 3;
      default -> 4;
    };
  }
}
