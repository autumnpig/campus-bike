package cn.campusbike.config;

import cn.campusbike.common.TimeUtil;
import cn.campusbike.entity.CampusEvent;
import cn.campusbike.entity.DispatchTask;
import cn.campusbike.entity.DispatchTruck;
import cn.campusbike.entity.SimulationState;
import cn.campusbike.entity.Station;
import cn.campusbike.mapper.CampusEventMapper;
import cn.campusbike.mapper.DispatchTaskMapper;
import cn.campusbike.mapper.DispatchTruckMapper;
import cn.campusbike.mapper.SimulationStateMapper;
import cn.campusbike.mapper.StationMapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.LocalDateTime;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** 首次启动自动从 nuist-pukou-v1.json 初始化 24 站 / 720 车 / 6 事件 / 3 调度车 / 仿真时钟。 */
@Component
public class DataInitializer implements ApplicationRunner {

  private static final Logger log = LoggerFactory.getLogger(DataInitializer.class);

  private final ScenarioCatalog catalog;
  private final StationMapper stationMapper;
  private final CampusEventMapper eventMapper;
  private final DispatchTruckMapper truckMapper;
  private final SimulationStateMapper simStateMapper;
  private final DispatchTaskMapper taskMapper;
  private final ObjectMapper objectMapper;

  public DataInitializer(
      ScenarioCatalog catalog,
      StationMapper stationMapper,
      CampusEventMapper eventMapper,
      DispatchTruckMapper truckMapper,
      SimulationStateMapper simStateMapper,
      DispatchTaskMapper taskMapper,
      ObjectMapper objectMapper) {
    this.catalog = catalog;
    this.stationMapper = stationMapper;
    this.eventMapper = eventMapper;
    this.truckMapper = truckMapper;
    this.simStateMapper = simStateMapper;
    this.taskMapper = taskMapper;
    this.objectMapper = objectMapper;
  }

  @Override
  @Transactional
  public void run(ApplicationArguments args) throws Exception {
    LocalDateTime startAt = TimeUtil.parseIso(catalog.defaultStartAt());

    if (stationMapper.selectCount(null) == 0) {
      log.info("检测到站点表为空，开始初始化标准校园场景 {}", catalog.scenarioVersion());
      for (ScenarioCatalog.StationSpec spec : catalog.stations()) {
        Station s = new Station();
        s.setCode(spec.code());
        s.setName(spec.name());
        s.setArea(spec.area());
        s.setNodeCode(spec.code());
        s.setCapacity(spec.capacity());
        s.setBaseTarget(spec.baseTarget());
        s.setUrgentPct(10);
        s.setTriggerPct(20);
        s.setClearPct(40);
        s.setInitialBikes(spec.initialBikes());
        s.setOnHand(spec.initialBikes());
        s.setReservedOut(0);
        s.setReservedIn(0);
        int triggerQty = Math.ceilDiv(spec.capacity() * 20, 100);
        s.setAlertOpen(spec.initialBikes() < triggerQty);
        stationMapper.insert(s);

        // 初始库存低于基础目标的站点预置待调度任务，方便首屏直接体验派车闭环
        int gap = spec.baseTarget() - spec.initialBikes();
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
          task.setNote("早高峰前初始库存低于目标线，待补车");
          task.setSimAt(startAt);
          taskMapper.insert(task);
        }
      }
    }

    if (eventMapper.selectCount(null) == 0) {
      for (ScenarioCatalog.EventSpec spec : catalog.events()) {
        CampusEvent ev = new CampusEvent();
        ev.setCode(spec.code());
        ev.setName(spec.name());
        ev.setKind(spec.kind());
        ev.setLocalTime(spec.deadlineLocalTime());
        ev.setLeadMinutes(spec.effectiveLeadMinutes());
        ev.setWeekdays(
            spec.weekdays().stream().map(String::valueOf).collect(Collectors.joining(",")));
        ev.setEnabled(true);
        ev.setTargetsJson(objectMapper.writeValueAsString(spec.targets()));
        eventMapper.insert(ev);
      }
    }

    if (truckMapper.selectCount(null) == 0) {
      for (ScenarioCatalog.TruckSpec spec : catalog.trucks()) {
        DispatchTruck truck = new DispatchTruck();
        truck.setCode(spec.code());
        truck.setArea(spec.area());
        truck.setDepotCode(spec.depotCode());
        truck.setCapacity(spec.capacity());
        truck.setEnabled(true);
        truck.setState("IDLE");
        truck.setNodeCode(spec.depotCode());
        truck.setCargo(0);
        truck.setAvailableAt(startAt);
        truck.setActiveTripId(null);
        truckMapper.insert(truck);
      }
    }

    SimulationState existingState = simStateMapper.selectById(1L);
    if (existingState == null) {
      SimulationState state = new SimulationState();
      state.setId(1L);
      state.setScenarioVersion(catalog.scenarioVersion());
      state.setSeed(catalog.seed());
      state.setClock("PAUSED");
      state.setMode("MANUAL");
      state.setSimAt(startAt);
      state.setStartAt(startAt);
      state.setSpeed(30);
      state.setCursorNo(0L);
      simStateMapper.insert(state);
    } else if (Integer.valueOf(10).equals(existingState.getSpeed())) {
      // 兼容旧库残留的 10× 档位，自动归整为新版默认 30×
      existingState.setSpeed(30);
      simStateMapper.updateById(existingState);
    }
  }
}
