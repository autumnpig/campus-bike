package cn.campusbike.service;

import cn.campusbike.algorithm.DispatchPlanner;
import cn.campusbike.algorithm.DispatchPlanner.PlanResult;
import cn.campusbike.algorithm.DispatchPlanner.PlannedStop;
import cn.campusbike.algorithm.DispatchPlanner.PlannedTrip;
import cn.campusbike.algorithm.DispatchPlanner.PlanningInput;
import cn.campusbike.algorithm.DispatchPlanner.StationSnapshot;
import cn.campusbike.algorithm.DispatchPlanner.TaskInput;
import cn.campusbike.algorithm.DispatchPlanner.TaskKind;
import cn.campusbike.algorithm.DispatchPlanner.TruckSnapshot;
import cn.campusbike.algorithm.ShortestPathSolver.DistanceMatrix;
import cn.campusbike.algorithm.ShortestPathSolver.ShortestPath;
import cn.campusbike.algorithm.TravelTimeCalculator;
import cn.campusbike.algorithm.TidalRideFlow;
import cn.campusbike.common.BusinessException;
import cn.campusbike.common.TimeUtil;
import cn.campusbike.dto.ApiRequests.ExecuteDispatchRequest;
import cn.campusbike.dto.ApiRequests.ReportTaskRequest;
import cn.campusbike.dto.ApiResponses.PlanItem;
import cn.campusbike.dto.ApiResponses.TaskItem;
import cn.campusbike.dto.ApiResponses.TripItem;
import cn.campusbike.dto.ApiResponses.TripRoute;
import cn.campusbike.dto.ApiResponses.TripStopItem;
import cn.campusbike.entity.DispatchPlan;
import cn.campusbike.entity.DispatchTask;
import cn.campusbike.entity.DispatchTrip;
import cn.campusbike.entity.DispatchTruck;
import cn.campusbike.entity.Station;
import cn.campusbike.mapper.DispatchPlanMapper;
import cn.campusbike.mapper.DispatchTaskMapper;
import cn.campusbike.mapper.DispatchTripMapper;
import cn.campusbike.mapper.DispatchTruckMapper;
import cn.campusbike.mapper.SimulationStateMapper;
import cn.campusbike.mapper.StationMapper;
import cn.campusbike.service.CampusConfigService.EffectiveTarget;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 调度服务负责接收上报、执行车队规划、推进在途车辆装卸与里程、查询调度记录。
 */
@Service
public class DispatchService {

  private final StationMapper stationMapper;
  private final DispatchTruckMapper truckMapper;
  private final DispatchTaskMapper taskMapper;
  private final DispatchPlanMapper planMapper;
  private final DispatchTripMapper tripMapper;
  private final CampusConfigService configService;
  private final DistanceMatrix distanceMatrix;
  private final TidalRideFlow rideFlow;
  private final SimulationStateMapper simulation;
  private final ObjectMapper objectMapper;
  private final DispatchPlanner planner = new DispatchPlanner();
  private final TravelTimeCalculator travelTime = TravelTimeCalculator.defaults();

  public DispatchService(
      StationMapper stationMapper,
      DispatchTruckMapper truckMapper,
      DispatchTaskMapper taskMapper,
      DispatchPlanMapper planMapper,
      DispatchTripMapper tripMapper,
      CampusConfigService configService,
      DistanceMatrix distanceMatrix,
      TidalRideFlow rideFlow,
      SimulationStateMapper simulation,
      ObjectMapper objectMapper) {
    this.stationMapper = stationMapper;
    this.truckMapper = truckMapper;
    this.taskMapper = taskMapper;
    this.planMapper = planMapper;
    this.tripMapper = tripMapper;
    this.configService = configService;
    this.distanceMatrix = distanceMatrix;
    this.rideFlow = rideFlow;
    this.simulation = simulation;
    this.objectMapper = objectMapper;
  }

  /** 人工缺口上报 / 新增调度任务。 */
  @Transactional
  public TaskItem reportTask(ReportTaskRequest req) {
    if (req == null || req.stationId() == null) {
      throw BusinessException.badRequest("请选择缺车站点");
    }
    Station station = stationMapper.selectById(req.stationId());
    if (station == null) {
      throw BusinessException.notFound("站点不存在");
    }
    LocalDateTime simAt = configService.currentSimAt();
    Map<String, EffectiveTarget> targets =
        configService.evaluateEffectiveTargets(simAt, List.of(station));
    int target = targets.get(station.getCode()).target();
    int currentGap =
        Math.max(0, target - (station.getOnHand() - station.getReservedOut() + station.getReservedIn()));
    int qty =
        (req.quantity() != null && req.quantity() > 0)
            ? req.quantity()
            : (currentGap > 0 ? currentGap : 10);
    int maxFit = Math.max(1, station.getCapacity() - station.getOnHand() - station.getReservedIn());
    qty = Math.min(qty, maxFit);

    String urgency =
        req.urgency() == null || req.urgency().isBlank()
            ? "NORMAL"
            : req.urgency().trim().toUpperCase(Locale.ROOT);
    int priority =
        switch (urgency) {
          case "HIGH" -> 2;
          case "LOW" -> 4;
          default -> {
            urgency = "NORMAL";
            yield 3;
          }
        };

    DispatchTask task = new DispatchTask();
    task.setSource("REPORT");
    task.setTaskType("REALTIME");
    task.setStationId(station.getId());
    task.setPriority(priority);
    task.setUrgency(urgency);
    task.setQuantity(qty);
    task.setDelivered(0);
    task.setState("WAITING");
    task.setNote(req.note() == null || req.note().isBlank() ? "人工上报缺车待补车" : req.note().trim());
    task.setSimAt(simAt);
    task.setCreatedAt(LocalDateTime.now());
    taskMapper.insert(task);
    // 人工上报后可以立即派车，同站自动任务同步扣除已经上报的缺口。
    for (DispatchTask pending : taskMapper.selectList(new LambdaQueryWrapper<DispatchTask>()
        .eq(DispatchTask::getStationId, station.getId())
        .eq(DispatchTask::getState, "WAITING")
        .in(DispatchTask::getSource, "PATROL", "EVENT"))) {
      int remaining = pending.getQuantity() - pending.getDelivered() - qty;
      if (remaining <= 0) pending.setState("CANCELLED");
      else pending.setQuantity(pending.getDelivered() + remaining);
      taskMapper.updateById(pending);
    }
    return toTaskItem(task, Map.of(station.getId(), station));
  }

  /** 执行车队多趟规划并派出本轮车辆。 */
  @Transactional
  public PlanItem executeDispatch(ExecuteDispatchRequest req, String source) {
    LocalDateTime simAt = configService.currentSimAt();
    return executeDispatchAt(req, source, simAt);
  }

  /** AUTO 模式下静默触发自动调度（无任务或无运力时不抛异常）。 */
  @Transactional
  public void tryAutoDispatch(LocalDateTime simAt) {
    executeDispatchAt(null, "AUTO", simAt);
  }

  @Transactional
  public PlanItem executeDispatchAt(
      ExecuteDispatchRequest req, String source, LocalDateTime simAt) {
    List<Station> stations =
        stationMapper.selectList(new LambdaQueryWrapper<Station>().orderByAsc(Station::getId));
    Map<Long, Station> stationById =
        stations.stream().collect(Collectors.toMap(Station::getId, Function.identity()));
    Map<String, Station> stationByCode =
        stations.stream().collect(Collectors.toMap(Station::getCode, Function.identity()));
    Map<String, EffectiveTarget> targets = configService.evaluateEffectiveTargets(simAt, stations);

    LambdaQueryWrapper<DispatchTask> taskQuery =
        new LambdaQueryWrapper<DispatchTask>().eq(DispatchTask::getState, "WAITING");
    if (req != null && req.taskIds() != null && !req.taskIds().isEmpty()) {
      taskQuery.in(DispatchTask::getId, req.taskIds());
    }
    List<DispatchTask> waitingTasks = taskMapper.selectList(taskQuery);
    if (waitingTasks.isEmpty()) {
      if ("AUTO".equals(source)) return null;
      throw BusinessException.conflict("当前没有可调度的待处理任务");
    }

    List<DispatchTruck> idleTrucks =
        truckMapper.selectList(
            new LambdaQueryWrapper<DispatchTruck>()
                .eq(DispatchTruck::getEnabled, true)
                .eq(DispatchTruck::getState, "IDLE")
                .eq(DispatchTruck::getCargo, 0)
                .orderByAsc(DispatchTruck::getId));
    if (idleTrucks.isEmpty()) {
      if ("AUTO".equals(source)) return null;
      throw BusinessException.conflict("当前没有空闲可用的调度车，请稍后再试");
    }
    Map<String, DispatchTruck> truckByCode =
        idleTrucks.stream().collect(Collectors.toMap(DispatchTruck::getCode, Function.identity()));

    Instant simInstant = TimeUtil.toInstant(simAt);
    // 供车站保留本次高峰期间学生预计借走的车辆，避免把缺口转移到取车站。
    LocalDateTime horizon = targets.values().stream().map(EffectiveTarget::deadline)
        .filter(java.util.Objects::nonNull).max(LocalDateTime::compareTo).orElse(simAt);
    Map<String, Integer> forecast = rideFlow.netWithdrawals(simulation.selectById(1L).getSeed(), simAt, horizon);
    List<StationSnapshot> stationInputs =
        stations.stream()
            .map(
                s ->
                    new StationSnapshot(
                        s.getCode(),
                        s.getNodeCode(),
                        s.getArea(),
                        s.getOnHand(),
                        s.getReservedOut(),
                        s.getReservedIn(),
                        targets.get(s.getCode()).target() + Math.max(0, forecast.getOrDefault(s.getCode(), 0)),
                        s.getCapacity()))
            .toList();

    List<TruckSnapshot> truckInputs = new ArrayList<>(
        idleTrucks.stream()
            .map(
                t ->
                    new TruckSnapshot(
                        t.getCode(),
                        t.getNodeCode(),
                        t.getArea(),
                        t.getCapacity(),
                        simInstant))
            .toList());
    if ("AUTO".equals(source)) {
      // 在途车只参与后续比较，当前已预留的库存不会再参与供给。
      for (DispatchTrip trip : tripMapper.selectList(
          new LambdaQueryWrapper<DispatchTrip>().eq(DispatchTrip::getState, "EXECUTING"))) {
        DispatchTruck truck = truckMapper.selectById(trip.getTruckId());
        if (!truck.getEnabled() || !trip.getId().equals(truck.getActiveTripId())) continue;
        LocalDateTime ready = trip.getEta().withSecond(0).withNano(0);
        if (ready.isBefore(trip.getEta())) ready = ready.plusMinutes(1);
        if (!ready.isAfter(simAt)) continue;
        truckInputs.add(new TruckSnapshot(truck.getCode(),
            stationById.get(trip.getDropoffStationId()).getNodeCode(), truck.getArea(),
            truck.getCapacity(), TimeUtil.toInstant(ready)));
      }
    }

    Map<Long, DispatchTask> taskById = new HashMap<>();
    List<TaskInput> taskInputs = new ArrayList<>();
    for (DispatchTask t : waitingTasks) {
      Station dest = stationById.get(t.getStationId());
      int remain = Math.max(0, t.getQuantity() - t.getDelivered());
      if (dest == null || remain <= 0) {
        continue;
      }
      TaskKind kind;
      if ("PRE_DISPATCH".equals(t.getTaskType()) && t.getDeadline() != null) {
        kind = TaskKind.PRE_DISPATCH;
      } else if ("HIGH".equalsIgnoreCase(t.getUrgency()) || t.getPriority() <= 2) {
        kind = TaskKind.HIGH;
      } else {
        kind = TaskKind.LOW;
      }
      taskById.put(t.getId(), t);
      taskInputs.add(
          new TaskInput(
              String.valueOf(t.getId()),
              dest.getCode(),
              kind,
              remain,
              TimeUtil.toInstant(t.getSimAt()),
              TimeUtil.toInstant(t.getDeadline())));
    }
    if (taskInputs.isEmpty()) {
      if ("AUTO".equals(source)) return null;
      throw BusinessException.conflict("所选任务已全部完成或无需调度");
    }

    PlanResult result =
        planner.plan(
            new PlanningInput(
                simInstant,
                stationInputs,
                distanceMatrix,
                taskInputs,
                truckInputs,
                DispatchPlanner.DEFAULT_MAX_CYCLE_BIKES,
                travelTime));

    if (result.immediateTrips().isEmpty()) {
      if ("AUTO".equals(source)) return null;
      String reason =
          result.taskOutcomes().stream()
              .map(DispatchPlanner.TaskOutcome::reason)
              .filter(r -> r != null && !r.isBlank())
              .findFirst()
              .orElse("周边站点暂无可调出富余单车或目标站空位不足");
      throw BusinessException.conflict(reason);
    }

    int totalBikes = result.immediateTrips().stream().mapToInt(PlannedTrip::quantity).sum();
    long totalDist = result.immediateTrips().stream().mapToLong(PlannedTrip::totalDistanceM).sum();

    DispatchPlan plan = new DispatchPlan();
    plan.setSource(source);
    plan.setState("EXECUTING");
    plan.setTotalBikes(totalBikes);
    plan.setDeliveredBikes(0);
    plan.setTotalDistanceM(totalDist);
    plan.setSimAt(simAt);
    plan.setCreatedAt(LocalDateTime.now());
    planMapper.insert(plan);

    List<DispatchTrip> savedTrips = new ArrayList<>();
    int tripNo = 1;
    for (PlannedTrip pt : result.immediateTrips()) {
      DispatchTruck truck = truckByCode.get(pt.truckCode());
      Station pickup = stationByCode.get(pt.pickupStationCode());
      PlannedStop lastStop = pt.stops().getLast();
      Station dropoff = stationByCode.get(lastStop.destinationStationCode());

      DispatchTrip trip =
          buildTripEntity(plan.getId(), tripNo++, pt, truck, pickup, dropoff, stationByCode);
      tripMapper.insert(trip);
      savedTrips.add(trip);

      // 预留取车站调出量，待车到站装车时再扣减 onHand 并增加 truck.cargo（全程 720 守恒）
      pickup.setReservedOut(pickup.getReservedOut() + pt.quantity());
      stationMapper.updateById(pickup);

      for (PlannedStop stop : pt.stops()) {
        Station dest = stationByCode.get(stop.destinationStationCode());
        dest.setReservedIn(dest.getReservedIn() + stop.quantity());
        stationMapper.updateById(dest);

        DispatchTask task = taskById.get(Long.parseLong(stop.taskId()));
        if (task != null && "WAITING".equals(task.getState())) {
          task.setState("EXECUTING");
          taskMapper.updateById(task);
        }
      }

      truck.setState("TO_PICKUP");
      truck.setActiveTripId(trip.getId());
      truck.setAvailableAt(TimeUtil.fromInstant(pt.finishAt()));
      truckMapper.updateById(truck);
    }

    Map<Long, DispatchTruck> allTrucksById =
        truckMapper.selectList(null).stream()
            .collect(Collectors.toMap(DispatchTruck::getId, Function.identity()));
    return toPlanItem(plan, savedTrips, stationById, allTrucksById);
  }

  /**
   * 推进所有在途调度趟次到指定仿真时刻：更新车辆状态、已行驶里程 traveledM，并按里程碑执行装车与卸车。
   *
   * <p>每次装车：station.onHand -= Q, truck.cargo += Q；每次卸车：truck.cargo -= q, station.onHand += q。
   * 严格保证全校 720 辆单车守恒。
   */
  @Transactional
  public void advanceTrips(LocalDateTime simAt) {
    List<DispatchTrip> activeTrips =
        tripMapper.selectList(
            new LambdaQueryWrapper<DispatchTrip>()
                .eq(DispatchTrip::getState, "EXECUTING")
                .orderByAsc(DispatchTrip::getId));
    if (activeTrips.isEmpty()) {
      return;
    }
    Instant now = TimeUtil.toInstant(simAt);

    for (DispatchTrip trip : activeTrips) {
      try {
        ObjectNode route = (ObjectNode) objectMapper.readTree(trip.getRouteJson());
        ArrayNode stops = (ArrayNode) objectMapper.readTree(trip.getStopsJson());
        DispatchTruck truck = truckMapper.selectById(trip.getTruckId());
        if (truck == null) {
          continue;
        }

        Instant departAt = TimeUtil.toInstant(trip.getDepartAt());
        Instant pickupArriveAt = Instant.parse(route.path("pickupArriveAt").asText());
        Instant loadFinishAt = Instant.parse(route.path("loadFinishAt").asText());
        int deadheadM = route.path("deadheadDistanceM").asInt(0);
        boolean loaded = route.path("loaded").asBoolean(false);
        boolean tripChanged = false;

        // 阶段一：空驶前往取车站 & 装车
        if (!loaded) {
          if (now.isBefore(pickupArriveAt)) {
            int traveled = interpolateDistance(departAt, pickupArriveAt, now, 0, deadheadM);
            if (traveled != trip.getTraveledM()) {
              trip.setTraveledM(traveled);
              tripChanged = true;
            }
            if (!"TO_PICKUP".equals(truck.getState())) {
              truck.setState("TO_PICKUP");
              truckMapper.updateById(truck);
            }
          } else if (now.isBefore(loadFinishAt)) {
            Station pickup = stationMapper.selectById(trip.getPickupStationId());
            if (trip.getTraveledM() != deadheadM) {
              trip.setTraveledM(deadheadM);
              tripChanged = true;
            }
            truck.setState("LOADING");
            if (pickup != null) {
              truck.setNodeCode(pickup.getNodeCode());
            }
            truckMapper.updateById(truck);
          } else {
            // 装车完成：扣减站点现存、增加调度车载货（净变化 = 0）
            Station pickup = stationMapper.selectById(trip.getPickupStationId());
            int qty = trip.getQuantity();
            if (pickup != null) {
              pickup.setOnHand(pickup.getOnHand() - qty);
              pickup.setReservedOut(Math.max(0, pickup.getReservedOut() - qty));
              pickup.setAlertOpen(configService.computeAlertOpen(pickup));
              stationMapper.updateById(pickup);
              truck.setNodeCode(pickup.getNodeCode());
            }
            truck.setCargo(truck.getCargo() + qty);
            truck.setState("IN_TRANSIT");
            truckMapper.updateById(truck);

            route.put("loaded", true);
            loaded = true;
            trip.setTraveledM(Math.max(trip.getTraveledM(), deadheadM));
            tripChanged = true;
          }
        }

        // 阶段二：载货行驶与沿途多站卸车
        if (loaded) {
          Instant prevTime = loadFinishAt;
          int prevDist = deadheadM;
          boolean allUnloaded = true;
          int newlyDeliveredPlanBikes = 0;

          for (JsonNode stopNodeRaw : stops) {
            ObjectNode stopNode = (ObjectNode) stopNodeRaw;
            int stopDist = stopNode.path("cumulativeDistanceM").asInt(trip.getDistanceM());
            Instant stopArriveAt = Instant.parse(stopNode.path("arriveAt").asText());
            Instant stopFinishAt = Instant.parse(stopNode.path("finishAt").asText());

            if (stopNode.path("unloaded").asBoolean(false)) {
              prevTime = stopFinishAt;
              prevDist = stopDist;
              continue;
            }

            if (!now.isBefore(stopFinishAt)) {
              // 卸车完成：扣减调度车载货、增加目的站现存（净变化 = 0）
              long dropStationId = stopNode.path("stationId").asLong();
              int stopQty = stopNode.path("quantity").asInt();
              Station drop = stationMapper.selectById(dropStationId);
              if (drop != null) {
                drop.setOnHand(drop.getOnHand() + stopQty);
                drop.setReservedIn(Math.max(0, drop.getReservedIn() - stopQty));
                drop.setAlertOpen(configService.computeAlertOpen(drop));
                stationMapper.updateById(drop);
                truck.setNodeCode(drop.getNodeCode());
              }
              truck.setCargo(Math.max(0, truck.getCargo() - stopQty));
              truckMapper.updateById(truck);

              stopNode.put("unloaded", true);
              trip.setTraveledM(Math.max(trip.getTraveledM(), stopDist));
              tripChanged = true;
              newlyDeliveredPlanBikes += stopQty;

              long taskId = stopNode.path("taskId").asLong(-1);
              if (taskId > 0) {
                DispatchTask task = taskMapper.selectById(taskId);
                if (task != null) {
                  task.setDelivered(task.getDelivered() + stopQty);
                  if (task.getDelivered() >= task.getQuantity()) {
                    task.setState("COMPLETED");
                  } else {
                    task.setState("WAITING");
                  }
                  taskMapper.updateById(task);
                }
              }
              prevTime = stopFinishAt;
              prevDist = stopDist;
            } else if (!now.isBefore(stopArriveAt)) {
              allUnloaded = false;
              long dropStationId = stopNode.path("stationId").asLong();
              Station drop = stationMapper.selectById(dropStationId);
              if (drop != null) {
                truck.setNodeCode(drop.getNodeCode());
              }
              truck.setState("UNLOADING");
              truckMapper.updateById(truck);
              if (trip.getTraveledM() != stopDist) {
                trip.setTraveledM(stopDist);
                tripChanged = true;
              }
              break;
            } else {
              allUnloaded = false;
              int traveled = interpolateDistance(prevTime, stopArriveAt, now, prevDist, stopDist);
              if (traveled != trip.getTraveledM()) {
                trip.setTraveledM(traveled);
                tripChanged = true;
              }
              if (!"IN_TRANSIT".equals(truck.getState())) {
                truck.setState("IN_TRANSIT");
                truckMapper.updateById(truck);
              }
              break;
            }
          }

          if (newlyDeliveredPlanBikes > 0) {
            DispatchPlan plan = planMapper.selectById(trip.getPlanId());
            if (plan != null) {
              plan.setDeliveredBikes(plan.getDeliveredBikes() + newlyDeliveredPlanBikes);
              planMapper.updateById(plan);
            }
          }

          if (allUnloaded) {
            trip.setState("COMPLETED");
            trip.setTraveledM(trip.getDistanceM());
            trip.setFinishAt(simAt);
            tripChanged = true;

            truck.setState("IDLE");
            truck.setCargo(0);
            truck.setActiveTripId(null);
            truck.setAvailableAt(simAt);
            truckMapper.updateById(truck);
          }
        }

        if (tripChanged) {
          trip.setRouteJson(objectMapper.writeValueAsString(route));
          trip.setStopsJson(objectMapper.writeValueAsString(stops));
          tripMapper.updateById(trip);
          if ("COMPLETED".equals(trip.getState())) {
            settlePlanIfComplete(trip.getPlanId(), simAt);
          }
        }
      } catch (Exception e) {
        throw new IllegalStateException("推进调度趟次失败 tripId=" + trip.getId(), e);
      }
    }
  }

  /** 查询调度记录列表（按 id DESC 排序，支持 source / state / keyword 过滤）。 */
  public List<PlanItem> listPlans(String source, String state, String keyword) {
    LambdaQueryWrapper<DispatchPlan> wrapper =
        new LambdaQueryWrapper<DispatchPlan>().orderByDesc(DispatchPlan::getId);
    if (source != null && !source.isBlank()) {
      wrapper.eq(DispatchPlan::getSource, source.trim().toUpperCase(Locale.ROOT));
    }
    if (state != null && !state.isBlank()) {
      wrapper.eq(DispatchPlan::getState, state.trim().toUpperCase(Locale.ROOT));
    }
    List<DispatchPlan> plans = planMapper.selectList(wrapper);
    if (plans.isEmpty()) {
      return List.of();
    }
    Map<Long, Station> stationById =
        stationMapper.selectList(null).stream()
            .collect(Collectors.toMap(Station::getId, Function.identity()));
    Map<Long, DispatchTruck> truckById =
        truckMapper.selectList(null).stream()
            .collect(Collectors.toMap(DispatchTruck::getId, Function.identity()));
    List<Long> planIds = plans.stream().map(DispatchPlan::getId).toList();
    Map<Long, List<DispatchTrip>> tripsByPlan =
        tripMapper
            .selectList(
                new LambdaQueryWrapper<DispatchTrip>()
                    .in(DispatchTrip::getPlanId, planIds)
                    .orderByAsc(DispatchTrip::getTripNo))
            .stream()
            .collect(Collectors.groupingBy(DispatchTrip::getPlanId));

    String kw = keyword == null ? "" : keyword.trim().toLowerCase(Locale.ROOT);
    return plans.stream()
        .map(
            p ->
                toPlanItem(
                    p, tripsByPlan.getOrDefault(p.getId(), List.of()), stationById, truckById))
        .filter(item -> matchesKeyword(item, kw))
        .toList();
  }

  /** 读取所有在途趟次的贴路动画数据（直接喂给 CampusMapSvg）。 */
  public List<TripRoute> listActiveTripRoutes(
      Map<Long, Station> stationById, Map<Long, DispatchTruck> truckById) {
    List<DispatchTrip> active =
        tripMapper.selectList(
            new LambdaQueryWrapper<DispatchTrip>()
                .eq(DispatchTrip::getState, "EXECUTING")
                .orderByAsc(DispatchTrip::getId));
    return active.stream().map(t -> toTripRoute(t, stationById, truckById)).toList();
  }

  public TaskItem toTaskItem(DispatchTask t, Map<Long, Station> stationById) {
    Station s = stationById.get(t.getStationId());
    return new TaskItem(
        t.getId(),
        t.getSource(),
        t.getTaskType(),
        t.getStationId(),
        s == null ? "" : s.getCode(),
        s == null ? "" : s.getName(),
        t.getPriority(),
        t.getUrgency(),
        t.getQuantity(),
        t.getDelivered(),
        t.getState(),
        TimeUtil.format(t.getDeadline()),
        t.getNote(),
        TimeUtil.format(t.getSimAt()),
        TimeUtil.format(t.getCreatedAt()));
  }

  private void settlePlanIfComplete(Long planId, LocalDateTime simAt) {
    Long unfinished =
        tripMapper.selectCount(
            new LambdaQueryWrapper<DispatchTrip>()
                .eq(DispatchTrip::getPlanId, planId)
                .ne(DispatchTrip::getState, "COMPLETED"));
    if (unfinished == 0) {
      DispatchPlan plan = planMapper.selectById(planId);
      if (plan != null && !"COMPLETED".equals(plan.getState())) {
        plan.setState("COMPLETED");
        plan.setFinishAt(simAt);
        planMapper.updateById(plan);
      }
    }
  }

  private DispatchTrip buildTripEntity(
      Long planId,
      int tripNo,
      PlannedTrip pt,
      DispatchTruck truck,
      Station pickup,
      Station dropoff,
      Map<String, Station> stationByCode) {
    ShortestPath deadhead = pt.deadheadPath();
    ShortestPath loaded = pt.loadedPath();

    // 合并空驶段与载货段路径节点与边长（在取车站处去重衔接）
    List<String> nodeIds = new ArrayList<>(deadhead.nodeIds());
    List<Integer> edgeLengths = new ArrayList<>(deadhead.edgeLengthsM());
    int pickupNodeIndex = nodeIds.size() - 1;
    for (int i = 1; i < loaded.nodeIds().size(); i++) {
      nodeIds.add(loaded.nodeIds().get(i));
    }
    edgeLengths.addAll(loaded.edgeLengthsM());

    Instant pickupArriveAt =
        pt.departAt().plusSeconds(travelTime.drivingSeconds(deadhead.distanceM()));
    Instant loadFinishAt = pickupArriveAt.plusSeconds(travelTime.loadSeconds(pt.quantity()));

    List<String> stationNames = new ArrayList<>();
    stationNames.add(pickup.getName());

    ArrayNode stopsArray = objectMapper.createArrayNode();
    int stopNo = 1;
    int loadedIndex = 0;
    int loadedDistToStop = 0;
    for (PlannedStop stop : pt.stops()) {
      Station dest = stationByCode.get(stop.destinationStationCode());
      if (dest != null && !stationNames.contains(dest.getName())) {
        stationNames.add(dest.getName());
      }
      do {
        loadedDistToStop += loaded.edgeLengthsM().get(loadedIndex++);
      } while (!loaded.nodeIds().get(loadedIndex).equals(dest.getNodeCode()));
      ObjectNode stopJson = objectMapper.createObjectNode();
      stopJson.put("stopNo", stopNo++);
      stopJson.put("taskId", Long.parseLong(stop.taskId()));
      stopJson.put("stationId", dest.getId());
      stopJson.put("stationCode", dest.getCode());
      stopJson.put("stationName", dest.getName());
      stopJson.put("nodeId", dest.getNodeCode());
      stopJson.put("quantity", stop.quantity());
      stopJson.put("arriveAt", stop.arriveAt().toString());
      stopJson.put("finishAt", stop.finishAt().toString());
      stopJson.put("cumulativeDistanceM", (int) deadhead.distanceM() + loadedDistToStop);
      stopJson.put("unloaded", false);
      stopsArray.add(stopJson);
    }

    ObjectNode routeJson = objectMapper.createObjectNode();
    ArrayNode nodesArr = routeJson.putArray("nodeIds");
    nodeIds.forEach(nodesArr::add);
    ArrayNode edgesArr = routeJson.putArray("edgeLengthsM");
    edgeLengths.forEach(edgesArr::add);
    ArrayNode namesArr = routeJson.putArray("routeStationNames");
    stationNames.forEach(namesArr::add);
    routeJson.put("pickupNodeIndex", pickupNodeIndex);
    routeJson.put("deadheadDistanceM", (int) deadhead.distanceM());
    routeJson.put("pickupArriveAt", pickupArriveAt.toString());
    routeJson.put("loadFinishAt", loadFinishAt.toString());
    routeJson.put("loaded", false);

    DispatchTrip trip = new DispatchTrip();
    trip.setPlanId(planId);
    trip.setTripNo(tripNo);
    trip.setTruckId(truck.getId());
    trip.setPickupStationId(pickup.getId());
    trip.setDropoffStationId(dropoff.getId());
    trip.setQuantity(pt.quantity());
    trip.setDistanceM((int) pt.totalDistanceM());
    trip.setTraveledM(0);
    trip.setState("EXECUTING");
    trip.setDepartAt(TimeUtil.fromInstant(pt.departAt()));
    trip.setEta(TimeUtil.fromInstant(pt.finishAt()));
    try {
      trip.setRouteJson(objectMapper.writeValueAsString(routeJson));
      trip.setStopsJson(objectMapper.writeValueAsString(stopsArray));
    } catch (Exception e) {
      throw new IllegalStateException("序列化趟次路线失败", e);
    }
    return trip;
  }

  private PlanItem toPlanItem(
      DispatchPlan p,
      List<DispatchTrip> trips,
      Map<Long, Station> stationById,
      Map<Long, DispatchTruck> truckById) {
    List<TripItem> tripItems =
        trips.stream().map(t -> toTripItem(t, stationById, truckById)).toList();
    return new PlanItem(
        p.getId(),
        p.getSource(),
        p.getState(),
        p.getTotalBikes(),
        p.getDeliveredBikes(),
        p.getTotalDistanceM(),
        TimeUtil.format(p.getSimAt()),
        TimeUtil.format(p.getFinishAt()),
        TimeUtil.format(p.getCreatedAt()),
        tripItems);
  }

  private TripItem toTripItem(
      DispatchTrip t, Map<Long, Station> stationById, Map<Long, DispatchTruck> truckById) {
    DispatchTruck truck = truckById.get(t.getTruckId());
    Station pickup = stationById.get(t.getPickupStationId());
    Station dropoff = stationById.get(t.getDropoffStationId());
    ParsedRoute parsed = parseRouteAndStops(t);

    return new TripItem(
        t.getId(),
        t.getTripNo(),
        t.getTruckId(),
        truck == null ? "" : truck.getCode(),
        t.getPickupStationId(),
        pickup == null ? "" : pickup.getCode(),
        pickup == null ? "" : pickup.getName(),
        t.getDropoffStationId(),
        dropoff == null ? "" : dropoff.getCode(),
        dropoff == null ? "" : dropoff.getName(),
        t.getQuantity(),
        t.getDistanceM(),
        t.getTraveledM(),
        t.getState(),
        TimeUtil.format(t.getDepartAt()),
        TimeUtil.format(t.getEta()),
        TimeUtil.format(t.getFinishAt()),
        parsed.nodeIds,
        parsed.routeStationNames,
        parsed.edgeLengthsM,
        parsed.pickupNodeIndex,
        parsed.stops);
  }

  private TripRoute toTripRoute(
      DispatchTrip t, Map<Long, Station> stationById, Map<Long, DispatchTruck> truckById) {
    DispatchTruck truck = truckById.get(t.getTruckId());
    Station pickup = stationById.get(t.getPickupStationId());
    ParsedRoute parsed = parseRouteAndStops(t);
    return new TripRoute(
        t.getId(),
        t.getTruckId(),
        truck == null ? "" : truck.getCode(),
        t.getPickupStationId(),
        pickup == null ? "" : pickup.getCode(),
        pickup == null ? "" : pickup.getName(),
        parsed.nodeIds,
        parsed.edgeLengthsM,
        parsed.pickupNodeIndex,
        t.getDistanceM(),
        t.getTraveledM(),
        parsed.stops);
  }

  private ParsedRoute parseRouteAndStops(DispatchTrip t) {
    List<String> nodeIds = new ArrayList<>();
    List<Integer> edgeLengthsM = new ArrayList<>();
    List<String> routeStationNames = new ArrayList<>();
    Integer pickupNodeIndex = 0;
    List<TripStopItem> stops = new ArrayList<>();
    try {
      JsonNode route = objectMapper.readTree(t.getRouteJson());
      route.path("nodeIds").forEach(n -> nodeIds.add(n.asText()));
      route.path("edgeLengthsM").forEach(n -> edgeLengthsM.add(n.asInt()));
      route.path("routeStationNames").forEach(n -> routeStationNames.add(n.asText()));
      if (route.hasNonNull("pickupNodeIndex")) {
        pickupNodeIndex = route.path("pickupNodeIndex").asInt();
      }
      JsonNode stopsNode = objectMapper.readTree(t.getStopsJson());
      for (JsonNode s : stopsNode) {
        stops.add(
            new TripStopItem(
                s.path("stopNo").asInt(),
                s.path("stationId").asLong(),
                s.path("stationCode").asText(),
                s.path("stationName").asText(),
                s.path("nodeId").asText(),
                s.path("quantity").asInt()));
      }
    } catch (Exception ignored) {
      // 返回空集合兜底
    }
    return new ParsedRoute(nodeIds, edgeLengthsM, routeStationNames, pickupNodeIndex, stops);
  }

  private static int interpolateDistance(
      Instant start, Instant end, Instant now, int startDist, int endDist) {
    long totalSec = Math.max(1, Duration.between(start, end).getSeconds());
    long elapsed = Math.max(0, Duration.between(start, now).getSeconds());
    double ratio = Math.min(1.0, (double) elapsed / totalSec);
    return startDist + (int) Math.round((endDist - startDist) * ratio);
  }

  private static boolean matchesKeyword(PlanItem item, String kw) {
    if (kw.isEmpty()) {
      return true;
    }
    if (String.valueOf(item.id()).contains(kw)
        || item.source().toLowerCase(Locale.ROOT).contains(kw)) {
      return true;
    }
    for (TripItem t : item.trips()) {
      if (t.truckCode().toLowerCase(Locale.ROOT).contains(kw)
          || t.pickupStationCode().toLowerCase(Locale.ROOT).contains(kw)
          || t.pickupStationName().toLowerCase(Locale.ROOT).contains(kw)
          || t.dropoffStationCode().toLowerCase(Locale.ROOT).contains(kw)
          || t.dropoffStationName().toLowerCase(Locale.ROOT).contains(kw)) {
        return true;
      }
    }
    return false;
  }

  private record ParsedRoute(
      List<String> nodeIds,
      List<Integer> edgeLengthsM,
      List<String> routeStationNames,
      Integer pickupNodeIndex,
      List<TripStopItem> stops) {}
}
