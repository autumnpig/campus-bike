package cn.campusbike.service;

import cn.campusbike.algorithm.TidalRideFlow;
import cn.campusbike.common.BusinessException;
import cn.campusbike.common.TimeUtil;
import cn.campusbike.config.ScenarioCatalog;
import cn.campusbike.dto.ApiRequests.SimulationControlRequest;
import cn.campusbike.dto.ApiResponses.ConservationView;
import cn.campusbike.dto.ApiResponses.SimulationControlResponse;
import cn.campusbike.entity.DispatchPlan;
import cn.campusbike.entity.DispatchTask;
import cn.campusbike.entity.DispatchTrip;
import cn.campusbike.entity.DispatchTruck;
import cn.campusbike.entity.RideRecord;
import cn.campusbike.entity.SimulationState;
import cn.campusbike.entity.Station;
import cn.campusbike.mapper.DispatchPlanMapper;
import cn.campusbike.mapper.DispatchTaskMapper;
import cn.campusbike.mapper.DispatchTripMapper;
import cn.campusbike.mapper.DispatchTruckMapper;
import cn.campusbike.mapper.RideRecordMapper;
import cn.campusbike.mapper.SimulationStateMapper;
import cn.campusbike.mapper.StationMapper;
import cn.campusbike.service.CampusConfigService.EffectiveTarget;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayDeque;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 仿真时钟驱动与控制服务。
 *
 * <p>每秒定时推进仿真时间（RUNNING 时按 speed 秒推进），在整分钟边界执行潮汐骑行、预警检测、作息事件任务生成、
 * 调度车装卸推进与 AUTO 自动调度，并全程保持全校 720 辆单车守恒。
 */
@Service
public class SimulationService {

  private static final Logger log = LoggerFactory.getLogger(SimulationService.class);
  private static final int MAX_HISTORY_SNAPSHOTS = 120;

  private final Deque<SimulationSnapshot> history = new ArrayDeque<>();

  private final ScenarioCatalog catalog;
  private final TidalRideFlow rideFlow;
  private final SimulationStateMapper simStateMapper;
  private final StationMapper stationMapper;
  private final DispatchTruckMapper truckMapper;
  private final DispatchTaskMapper taskMapper;
  private final DispatchPlanMapper planMapper;
  private final DispatchTripMapper tripMapper;
  private final RideRecordMapper rideRecordMapper;
  private final CampusConfigService configService;
  private final DispatchService dispatchService;

  public SimulationService(
      ScenarioCatalog catalog,
      TidalRideFlow rideFlow,
      SimulationStateMapper simStateMapper,
      StationMapper stationMapper,
      DispatchTruckMapper truckMapper,
      DispatchTaskMapper taskMapper,
      DispatchPlanMapper planMapper,
      DispatchTripMapper tripMapper,
      RideRecordMapper rideRecordMapper,
      CampusConfigService configService,
      DispatchService dispatchService) {
    this.catalog = catalog;
    this.rideFlow = rideFlow;
    this.simStateMapper = simStateMapper;
    this.stationMapper = stationMapper;
    this.truckMapper = truckMapper;
    this.taskMapper = taskMapper;
    this.planMapper = planMapper;
    this.tripMapper = tripMapper;
    this.rideRecordMapper = rideRecordMapper;
    this.configService = configService;
    this.dispatchService = dispatchService;
  }

  /** 后台每秒驱动一次仿真时钟。 */
  @Scheduled(fixedDelay = 1000)
  public synchronized void scheduledTick() {
    try {
      SimulationState state = simStateMapper.selectById(1L);
      if (state == null || !"RUNNING".equals(state.getClock())) {
        return;
      }
      int stepSec = Math.max(1, Math.min(3600, state.getSpeed()));
      pushSnapshot(state);
      advanceBySeconds(state, stepSec);
    } catch (Exception e) {
      log.error("仿真定时推进发生异常", e);
    }
  }

  /** 统一仿真控制入口：START / PAUSE / STEP / RESET / CONFIG。 */
  @Transactional
  public synchronized SimulationControlResponse control(SimulationControlRequest req) {
    if (req == null || req.action() == null || req.action().isBlank()) {
      throw BusinessException.badRequest("action 不能为空");
    }
    SimulationState state = simStateMapper.selectById(1L);
    if (state == null) {
      throw BusinessException.notFound("仿真状态尚未初始化");
    }

    String action = req.action().trim().toUpperCase(Locale.ROOT);
    switch (action) {
      case "START" -> {
        state.setClock("RUNNING");
        simStateMapper.updateById(state);
      }
      case "PAUSE" -> {
        state.setClock("PAUSED");
        simStateMapper.updateById(state);
      }
      case "STEP" -> {
        pushSnapshot(state);
        advanceBySeconds(state, 60);
      }
      case "STEP_BACK" -> stepBack(state);
      case "CONFIG" -> {
        if (req.speed() != null) {
          if (req.speed() < 1 || req.speed() > 3600) {
            throw BusinessException.badRequest("仿真倍速须在 1 到 3600 之间");
          }
          state.setSpeed(req.speed());
        }
        if (req.mode() != null && !req.mode().isBlank()) {
          String mode = req.mode().trim().toUpperCase(Locale.ROOT);
          if (!"AUTO".equals(mode) && !"MANUAL".equals(mode)) {
            throw BusinessException.badRequest("调度模式必须为 AUTO 或 MANUAL");
          }
          state.setMode(mode);
        }
        simStateMapper.updateById(state);
      }
      case "RESET" -> resetSimulation(state, req.targetTime());
      default -> throw BusinessException.badRequest("不支持的仿真控制动作: " + action);
    }

    SimulationState latest = simStateMapper.selectById(1L);
    return new SimulationControlResponse(
        latest.getClock(),
        latest.getMode(),
        TimeUtil.format(latest.getSimAt()),
        TimeUtil.format(latest.getStartAt()),
        latest.getSpeed(),
        latest.getCursorNo(),
        computeConservation());
  }

  public ConservationView computeConservation() {
    int atStation =
        stationMapper.selectList(null).stream().mapToInt(Station::getOnHand).sum();
    int inTransit =
        truckMapper.selectList(null).stream().mapToInt(DispatchTruck::getCargo).sum();
    int total = atStation + inTransit;
    return new ConservationView(
        atStation,
        inTransit,
        total,
        ScenarioCatalog.EXPECTED_TOTAL_BIKES,
        total == ScenarioCatalog.EXPECTED_TOTAL_BIKES);
  }

  /** 将仿真时钟向前推进 deltaSeconds 秒，逐分钟执行潮汐骑行、任务生成、在途车推进与自动调度。 */
  private void advanceBySeconds(SimulationState state, int deltaSeconds) {
    LocalDateTime prev = state.getSimAt();
    LocalDateTime next = prev.plusSeconds(deltaSeconds);

    // 找到 (prev, next] 区间内所有整分钟边界
    LocalDateTime minute = prev.withSecond(0).withNano(0).plusMinutes(1);
    boolean processedAtNext = false;
    while (!minute.isAfter(next)) {
      applyMinuteBoundary(state, minute);
      if (minute.equals(next)) {
        processedAtNext = true;
      }
      minute = minute.plusMinutes(1);
    }

    // 非整分钟末刻同样推进在途调度车里程与状态，保证前端贴路动画每秒丝滑移动
    if (!processedAtNext) {
      dispatchService.advanceTrips(next);
    }

    state.setSimAt(next);
    simStateMapper.updateById(state);
  }

  private void applyMinuteBoundary(SimulationState state, LocalDateTime minute) {
    // 1. 先推进到点的调度车装卸
    dispatchService.advanceTrips(minute);

    // 2. 执行本分钟学生潮汐骑行并写入 ride_record（保留预留库存不被借空，确保守恒）
    List<Station> stations = stationMapper.selectList(null);
    Map<String, Station> byCode =
        stations.stream().collect(Collectors.toMap(Station::getCode, Function.identity()));
    for (TidalRideFlow.RideOrder order : rideFlow.ridesForMinute(state.getSeed(), minute)) {
      Station from = byCode.get(order.fromStationCode());
      Station to = byCode.get(order.toStationCode());
      if (from == null || to == null) {
        continue;
      }
      if (from.getOnHand() - from.getReservedOut() >= 1
          && to.getOnHand() + to.getReservedIn() < to.getCapacity()) {
        from.setOnHand(from.getOnHand() - 1);
        to.setOnHand(to.getOnHand() + 1);
        RideRecord rec = new RideRecord();
        rec.setFromStationId(from.getId());
        rec.setToStationId(to.getId());
        rec.setQuantity(1);
        rec.setSimAt(minute);
        rideRecordMapper.insert(rec);
      }
    }

    // 3. 刷新各站点预警状态
    for (Station s : stations) {
      s.setAlertOpen(configService.computeAlertOpen(s));
      stationMapper.updateById(s);
    }

    // 4. 清理过期未执行的预调度任务，并为当前有效事件及预警站点生成调度任务
    syncTasksAt(minute, stations, state.getSeed());

    // 5. 自动模式下若存在待处理任务则触发自动调度
    if ("AUTO".equals(state.getMode())) {
      dispatchService.tryAutoDispatch(minute);
    }

    state.setCursorNo(state.getCursorNo() + 1);
  }

  private void syncTasksAt(LocalDateTime simAt, List<Station> stations, long seed) {
    // 取消已过 deadline 仍处于 WAITING 的预调度任务
    List<DispatchTask> activeTasks =
        taskMapper.selectList(
            new LambdaQueryWrapper<DispatchTask>()
                .in(DispatchTask::getState, List.of("WAITING", "EXECUTING")));
    for (DispatchTask t : activeTasks) {
      if ("WAITING".equals(t.getState())
          && t.getDeadline() != null
          && !simAt.isBefore(t.getDeadline())) {
        t.setState("CANCELLED");
        taskMapper.updateById(t);
      }
    }

    // 重新统计仍活跃的站点任务集合，避免重复派单
    Map<Long, List<DispatchTask>> activeByStation = activeTasks.stream()
        .filter(t -> !"CANCELLED".equals(t.getState()))
        .sorted(Comparator.comparing(DispatchTask::getId))
        .collect(Collectors.groupingBy(DispatchTask::getStationId));

    Map<String, EffectiveTarget> targets = configService.evaluateEffectiveTargets(simAt, stations);
    Map<LocalDateTime, Map<String, Integer>> forecasts = new HashMap<>();
    for (Station s : stations) {
      EffectiveTarget et = targets.get(s.getCode());
      List<DispatchTask> existing = activeByStation.getOrDefault(s.getId(), List.of());
      DispatchTask waiting = null;
      boolean executing = false;
      int reported = 0;
      for (DispatchTask t : existing) {
        if ("EXECUTING".equals(t.getState())) {
          executing = true;
        } else if ("REPORT".equals(t.getSource())) {
          reported += t.getQuantity() - t.getDelivered();
        } else if (waiting == null) {
          waiting = t;
        } else {
          t.setState("CANCELLED");
          taskMapper.updateById(t);
        }
      }
      boolean event = et.eventId() != null && "DEMAND".equalsIgnoreCase(et.direction());
      int stock = s.getOnHand() - s.getReservedOut() + s.getReservedIn();
      int gap = et.target() - stock - reported;
      if (event) {
        // 按同一仿真种子预留事件截止前的净借出量，每分钟用实际库存重新校正。
        Map<String, Integer> net = forecasts.computeIfAbsent(et.deadline(),
            deadline -> rideFlow.netWithdrawals(seed, simAt, deadline));
        gap = Math.min(gap + net.getOrDefault(s.getCode(), 0), s.getCapacity() - stock - reported);
      }
      if (gap <= 0 || executing) {
        if (waiting != null) {
          waiting.setState("CANCELLED");
          taskMapper.updateById(waiting);
        }
        continue;
      }
      if (waiting == null && !event && !Boolean.TRUE.equals(s.getAlertOpen())) continue;
      DispatchTask task = waiting == null ? new DispatchTask() : waiting;
      if (waiting == null) {
        task.setStationId(s.getId());
        task.setDelivered(0);
        task.setState("WAITING");
        task.setSimAt(simAt);
      }
      boolean urgent = event ? Duration.between(simAt, et.deadline()).compareTo(Duration.ofMinutes(10)) <= 0
          : s.getOnHand() < Math.ceilDiv(s.getCapacity() * s.getUrgentPct(), 100);
      task.setSource(event ? "EVENT" : "PATROL");
      task.setTaskType(event ? "PRE_DISPATCH" : "REALTIME");
      task.setEventId(event ? et.eventId() : null);
      task.setDeadline(event ? et.deadline() : null);
      task.setQuantity(task.getDelivered() + gap);
      task.setPriority(event ? (urgent ? 1 : 3) : (urgent ? 2 : 4));
      task.setUrgency(urgent ? "HIGH" : "NORMAL");
      task.setNote(event ? "作息事件「" + et.eventName() + "」提前补车" : "当前库存低于目标线，待补车");
      if (waiting == null) taskMapper.insert(task);
      else taskMapper.updateById(task);
    }
  }

  /** 重置仿真状态到默认起点（07:29）或指定时间点（如 07:45 / 11:55 / 17:50）。 */
  private void resetSimulation(SimulationState state, String targetTimeStr) {
    LocalDateTime defaultStart = TimeUtil.parseIso(catalog.defaultStartAt());
    LocalDateTime targetSimAt = defaultStart;
    if (targetTimeStr != null && !targetTimeStr.isBlank()) {
      try {
        LocalTime lt = LocalTime.parse(targetTimeStr.trim());
        targetSimAt = LocalDateTime.of(defaultStart.toLocalDate(), lt);
      } catch (DateTimeParseException e) {
        throw BusinessException.badRequest("targetTime 格式须为 HH:mm，例如 07:29 或 11:55");
      }
    }

    // 清空动态调度与骑行流水表
    rideRecordMapper.delete(null);
    tripMapper.delete(null);
    planMapper.delete(null);
    taskMapper.delete(null);

    // 还原 24 个站点初始库存并重放当日 00:00 至目标时刻的潮汐骑行
    List<Station> stations =
        stationMapper.selectList(new LambdaQueryWrapper<Station>().orderByAsc(Station::getId));
    Map<String, Station> byCode =
        stations.stream().collect(Collectors.toMap(Station::getCode, Function.identity()));
    for (Station s : stations) {
      s.setOnHand(s.getInitialBikes());
      s.setReservedOut(0);
      s.setReservedIn(0);
      s.setAlertOpen(false);
    }

    LocalDateTime cursor = targetSimAt.toLocalDate().atStartOfDay();
    while (cursor.isBefore(targetSimAt)) {
      for (TidalRideFlow.RideOrder order : rideFlow.ridesForMinute(state.getSeed(), cursor)) {
        Station from = byCode.get(order.fromStationCode());
        Station to = byCode.get(order.toStationCode());
        if (from != null && to != null && from.getOnHand() > 0 && to.getOnHand() < to.getCapacity()) {
          from.setOnHand(from.getOnHand() - 1);
          to.setOnHand(to.getOnHand() + 1);
          RideRecord rec = new RideRecord();
          rec.setFromStationId(from.getId());
          rec.setToStationId(to.getId());
          rec.setQuantity(1);
          rec.setSimAt(cursor);
          rideRecordMapper.insert(rec);
        }
      }
      cursor = cursor.plusMinutes(1);
    }

    for (Station s : stations) {
      s.setAlertOpen(configService.computeAlertOpen(s));
      stationMapper.updateById(s);
    }

    // 还原 3 辆调度车至各自车库空闲待命
    for (DispatchTruck truck : truckMapper.selectList(null)) {
      truck.setState("IDLE");
      truck.setNodeCode(truck.getDepotCode());
      truck.setCargo(0);
      truck.setAvailableAt(targetSimAt);
      truck.setActiveTripId(null);
      truckMapper.updateById(truck);
    }

    // 生成目标时刻的初始待调度任务
    syncTasksAt(targetSimAt, stations, state.getSeed());
    if (taskMapper.selectCount(null) == 0) {
      Map<String, EffectiveTarget> targets = configService.evaluateEffectiveTargets(targetSimAt, stations);
      for (Station s : stations) {
        int gap = Math.max(0, targets.get(s.getCode()).target() - s.getOnHand());
        if (gap > 0) {
          DispatchTask task = new DispatchTask();
          task.setSource("PATROL");
          task.setTaskType("REALTIME");
          task.setStationId(s.getId());
          task.setPriority(2);
          task.setUrgency("HIGH");
          task.setQuantity(gap);
          task.setDelivered(0);
          task.setState("WAITING");
          task.setNote("当前库存低于目标线，待补车");
          task.setSimAt(targetSimAt);
          taskMapper.insert(task);
        }
      }
    }

    state.setClock("PAUSED");
    state.setSimAt(targetSimAt);
    state.setStartAt(targetSimAt);
    state.setCursorNo(0L);
    simStateMapper.updateById(state);
    history.clear();
  }

  /** 保存当前时刻仿真全量快照（用于 ← / -60s 无损回退，最多保留 120 步）。 */
  private void pushSnapshot(SimulationState state) {
    RideRecord latestRide =
        rideRecordMapper.selectOne(
            new LambdaQueryWrapper<RideRecord>()
                .orderByDesc(RideRecord::getId)
                .last("LIMIT 1"));
    long maxRideId = latestRide == null || latestRide.getId() == null ? 0L : latestRide.getId();

    SimulationSnapshot snap =
        new SimulationSnapshot(
            state.getSimAt(),
            state.getCursorNo(),
            stationMapper.selectList(null).stream().map(SimulationService::copyStation).toList(),
            truckMapper.selectList(null).stream().map(SimulationService::copyTruck).toList(),
            taskMapper.selectList(null).stream().map(SimulationService::copyTask).toList(),
            planMapper.selectList(null).stream().map(SimulationService::copyPlan).toList(),
            tripMapper.selectList(null).stream().map(SimulationService::copyTrip).toList(),
            maxRideId);

    history.push(snap);
    while (history.size() > MAX_HISTORY_SNAPSHOTS) {
      history.removeLast();
    }
  }

  /** 弹出最近一份历史快照，将仿真时钟、站点库存、调度车、任务/方案/趟次与骑行流水精准回退（严守 720 守恒）。 */
  private void stepBack(SimulationState state) {
    SimulationSnapshot snap = history.poll();
    if (snap == null) {
      throw BusinessException.conflict("已回到最早可回退时刻");
    }

    // 1. 删除快照之后新增的骑行流水
    if (snap.maxRideRecordId() <= 0L) {
      rideRecordMapper.delete(null);
    } else {
      rideRecordMapper.delete(
          new LambdaQueryWrapper<RideRecord>().gt(RideRecord::getId, snap.maxRideRecordId()));
    }

    // 2. 清理快照之后新生成的趟次/方案/任务，并原位还原快照内的记录（保留原主键 ID）
    Set<Long> tripIds =
        snap.trips().stream().map(DispatchTrip::getId).collect(Collectors.toSet());
    if (tripIds.isEmpty()) {
      tripMapper.delete(null);
    } else {
      tripMapper.delete(new LambdaQueryWrapper<DispatchTrip>().notIn(DispatchTrip::getId, tripIds));
    }
    for (DispatchTrip trip : snap.trips()) {
      tripMapper.updateById(copyTrip(trip));
    }

    Set<Long> planIds =
        snap.plans().stream().map(DispatchPlan::getId).collect(Collectors.toSet());
    if (planIds.isEmpty()) {
      planMapper.delete(null);
    } else {
      planMapper.delete(new LambdaQueryWrapper<DispatchPlan>().notIn(DispatchPlan::getId, planIds));
    }
    for (DispatchPlan plan : snap.plans()) {
      planMapper.updateById(copyPlan(plan));
    }

    Set<Long> taskIds =
        snap.tasks().stream().map(DispatchTask::getId).collect(Collectors.toSet());
    if (taskIds.isEmpty()) {
      taskMapper.delete(null);
    } else {
      taskMapper.delete(new LambdaQueryWrapper<DispatchTask>().notIn(DispatchTask::getId, taskIds));
    }
    for (DispatchTask task : snap.tasks()) {
      taskMapper.updateById(copyTask(task));
    }

    // 3. 还原站点库存与调度车状态
    for (Station st : snap.stations()) {
      stationMapper.updateById(copyStation(st));
    }
    for (DispatchTruck truck : snap.trucks()) {
      truckMapper.updateById(copyTruck(truck));
    }

    // 4. 还原仿真时钟并暂停，方便用户观察回退后的当前帧
    state.setClock("PAUSED");
    state.setSimAt(snap.simAt());
    state.setCursorNo(snap.cursorNo());
    simStateMapper.updateById(state);
  }

  private static Station copyStation(Station src) {
    Station s = new Station();
    s.setId(src.getId());
    s.setCode(src.getCode());
    s.setName(src.getName());
    s.setArea(src.getArea());
    s.setNodeCode(src.getNodeCode());
    s.setCapacity(src.getCapacity());
    s.setBaseTarget(src.getBaseTarget());
    s.setUrgentPct(src.getUrgentPct());
    s.setTriggerPct(src.getTriggerPct());
    s.setClearPct(src.getClearPct());
    s.setInitialBikes(src.getInitialBikes());
    s.setOnHand(src.getOnHand());
    s.setReservedOut(src.getReservedOut());
    s.setReservedIn(src.getReservedIn());
    s.setAlertOpen(src.getAlertOpen());
    return s;
  }

  private static DispatchTruck copyTruck(DispatchTruck src) {
    DispatchTruck t = new DispatchTruck();
    t.setId(src.getId());
    t.setCode(src.getCode());
    t.setArea(src.getArea());
    t.setDepotCode(src.getDepotCode());
    t.setCapacity(src.getCapacity());
    t.setEnabled(src.getEnabled());
    t.setState(src.getState());
    t.setNodeCode(src.getNodeCode());
    t.setCargo(src.getCargo());
    t.setAvailableAt(src.getAvailableAt());
    t.setActiveTripId(src.getActiveTripId());
    return t;
  }

  private static DispatchTask copyTask(DispatchTask src) {
    DispatchTask t = new DispatchTask();
    t.setId(src.getId());
    t.setSource(src.getSource());
    t.setTaskType(src.getTaskType());
    t.setStationId(src.getStationId());
    t.setEventId(src.getEventId());
    t.setPriority(src.getPriority());
    t.setUrgency(src.getUrgency());
    t.setQuantity(src.getQuantity());
    t.setDelivered(src.getDelivered());
    t.setState(src.getState());
    t.setDeadline(src.getDeadline());
    t.setNote(src.getNote());
    t.setSimAt(src.getSimAt());
    t.setCreatedAt(src.getCreatedAt());
    return t;
  }

  private static DispatchPlan copyPlan(DispatchPlan src) {
    DispatchPlan p = new DispatchPlan();
    p.setId(src.getId());
    p.setSource(src.getSource());
    p.setState(src.getState());
    p.setTotalBikes(src.getTotalBikes());
    p.setDeliveredBikes(src.getDeliveredBikes());
    p.setTotalDistanceM(src.getTotalDistanceM());
    p.setSimAt(src.getSimAt());
    p.setFinishAt(src.getFinishAt());
    p.setCreatedAt(src.getCreatedAt());
    return p;
  }

  private static DispatchTrip copyTrip(DispatchTrip src) {
    DispatchTrip t = new DispatchTrip();
    t.setId(src.getId());
    t.setPlanId(src.getPlanId());
    t.setTripNo(src.getTripNo());
    t.setTruckId(src.getTruckId());
    t.setPickupStationId(src.getPickupStationId());
    t.setDropoffStationId(src.getDropoffStationId());
    t.setQuantity(src.getQuantity());
    t.setDistanceM(src.getDistanceM());
    t.setTraveledM(src.getTraveledM());
    t.setState(src.getState());
    t.setDepartAt(src.getDepartAt());
    t.setEta(src.getEta());
    t.setFinishAt(src.getFinishAt());
    t.setRouteJson(src.getRouteJson());
    t.setStopsJson(src.getStopsJson());
    t.setCreatedAt(src.getCreatedAt());
    return t;
  }

  private record SimulationSnapshot(
      LocalDateTime simAt,
      Long cursorNo,
      List<Station> stations,
      List<DispatchTruck> trucks,
      List<DispatchTask> tasks,
      List<DispatchPlan> plans,
      List<DispatchTrip> trips,
      long maxRideRecordId) {}
}
