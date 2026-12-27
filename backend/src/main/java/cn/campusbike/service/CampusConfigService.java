package cn.campusbike.service;

import cn.campusbike.common.BusinessException;
import cn.campusbike.common.TimeUtil;
import cn.campusbike.dto.ApiRequests.EventUpsertRequest;
import cn.campusbike.dto.ApiRequests.StationUpdateRequest;
import cn.campusbike.dto.ApiRequests.TruckUpdateRequest;
import cn.campusbike.dto.ApiResponses.EventItem;
import cn.campusbike.dto.ApiResponses.EventTargetItem;
import cn.campusbike.dto.ApiResponses.RideBucketItem;
import cn.campusbike.dto.ApiResponses.StationItem;
import cn.campusbike.dto.ApiResponses.StationRidesView;
import cn.campusbike.dto.ApiResponses.TruckItem;
import cn.campusbike.entity.CampusEvent;
import cn.campusbike.entity.DispatchTruck;
import cn.campusbike.entity.RideRecord;
import cn.campusbike.entity.SimulationState;
import cn.campusbike.entity.Station;
import cn.campusbike.mapper.CampusEventMapper;
import cn.campusbike.mapper.DispatchTruckMapper;
import cn.campusbike.mapper.RideRecordMapper;
import cn.campusbike.mapper.SimulationStateMapper;
import cn.campusbike.mapper.StationMapper;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 站点、作息事件与调度车配置服务，兼负责按当前仿真时刻求值各站点有效目标库存。 */
@Service
public class CampusConfigService {

  private static final Set<String> VALID_AREAS = Set.of("WEST", "CENTRAL", "EAST");
  private static final Set<String> VALID_EVENT_KINDS =
      Set.of("CLASS_START", "CLASS_END", "MEAL", "LIBRARY_OPEN", "LIBRARY_CLOSE");

  private final StationMapper stationMapper;
  private final CampusEventMapper eventMapper;
  private final DispatchTruckMapper truckMapper;
  private final RideRecordMapper rideRecordMapper;
  private final SimulationStateMapper simStateMapper;
  private final ObjectMapper objectMapper;

  public CampusConfigService(
      StationMapper stationMapper,
      CampusEventMapper eventMapper,
      DispatchTruckMapper truckMapper,
      RideRecordMapper rideRecordMapper,
      SimulationStateMapper simStateMapper,
      ObjectMapper objectMapper) {
    this.stationMapper = stationMapper;
    this.eventMapper = eventMapper;
    this.truckMapper = truckMapper;
    this.rideRecordMapper = rideRecordMapper;
    this.simStateMapper = simStateMapper;
    this.objectMapper = objectMapper;
  }

  public LocalDateTime currentSimAt() {
    SimulationState state = simStateMapper.selectById(1L);
    return state == null ? LocalDateTime.of(2026, 12, 21, 7, 29) : state.getSimAt();
  }

  public List<StationItem> listStations(String area, String keyword) {
    LocalDateTime simAt = currentSimAt();
    List<Station> stations =
        stationMapper.selectList(new LambdaQueryWrapper<Station>().orderByAsc(Station::getId));
    Map<String, EffectiveTarget> targets = evaluateEffectiveTargets(simAt, stations);

    String kw = keyword == null ? "" : keyword.trim().toLowerCase(Locale.ROOT);
    String areaFilter = area == null ? "" : area.trim().toUpperCase(Locale.ROOT);
    return stations.stream()
        .filter(s -> areaFilter.isEmpty() || areaFilter.equalsIgnoreCase(s.getArea()))
        .filter(
            s ->
                kw.isEmpty()
                    || s.getName().toLowerCase(Locale.ROOT).contains(kw)
                    || s.getCode().toLowerCase(Locale.ROOT).contains(kw))
        .map(s -> toStationItem(s, targets.get(s.getCode()), simAt))
        .toList();
  }

  @Transactional
  public StationItem updateStation(Long id, StationUpdateRequest req) {
    Station station = stationMapper.selectById(id);
    if (station == null) {
      throw BusinessException.notFound("站点不存在");
    }
    String name = req.name() != null && !req.name().isBlank() ? req.name().trim() : station.getName();
    int capacity = req.capacity() != null ? req.capacity() : station.getCapacity();
    int baseTarget = req.baseTarget() != null ? req.baseTarget() : station.getBaseTarget();
    int urgentPct = req.urgentPct() != null ? req.urgentPct() : station.getUrgentPct();
    int triggerPct = req.triggerPct() != null ? req.triggerPct() : station.getTriggerPct();
    int clearPct = req.clearPct() != null ? req.clearPct() : station.getClearPct();

    if (capacity < station.getOnHand() + station.getReservedIn()) {
      throw BusinessException.badRequest("站点容量不能小于当前库存与在途调入之和");
    }
    if (baseTarget < 0 || baseTarget > capacity) {
      throw BusinessException.badRequest("基础目标必须在 0 到容量之间");
    }
    if (!(0 < urgentPct && urgentPct < triggerPct && triggerPct < clearPct && clearPct <= 100)) {
      throw BusinessException.badRequest("预警阈值必须满足 0 < 紧急% < 触发% < 解除% <= 100");
    }

    station.setName(name);
    station.setCapacity(capacity);
    station.setBaseTarget(baseTarget);
    station.setUrgentPct(urgentPct);
    station.setTriggerPct(triggerPct);
    station.setClearPct(clearPct);
    station.setAlertOpen(computeAlertOpen(station));
    stationMapper.updateById(station);

    LocalDateTime simAt = currentSimAt();
    Map<String, EffectiveTarget> targets = evaluateEffectiveTargets(simAt, List.of(station));
    return toStationItem(station, targets.get(station.getCode()), simAt);
  }

  public StationRidesView getStationRides(Long id) {
    Station station = stationMapper.selectById(id);
    if (station == null) {
      throw BusinessException.notFound("站点不存在");
    }
    List<RideRecord> records =
        rideRecordMapper.selectList(
            new LambdaQueryWrapper<RideRecord>()
                .eq(RideRecord::getFromStationId, id)
                .or()
                .eq(RideRecord::getToStationId, id)
                .orderByAsc(RideRecord::getSimAt));

    Map<LocalDateTime, int[]> buckets = new LinkedHashMap<>();
    for (RideRecord r : records) {
      int[] pair = buckets.computeIfAbsent(r.getSimAt(), k -> new int[2]);
      if (id.equals(r.getFromStationId())) {
        pair[0] += r.getQuantity();
      }
      if (id.equals(r.getToStationId())) {
        pair[1] += r.getQuantity();
      }
    }
    List<RideBucketItem> items =
        buckets.entrySet().stream()
            .map(
                e ->
                    new RideBucketItem(
                        TimeUtil.format(e.getKey()), e.getValue()[0], e.getValue()[1]))
            .toList();
    return new StationRidesView(station.getId(), station.getCode(), station.getName(), items);
  }

  public List<EventItem> listEvents() {
    Map<String, String> nameByCode = stationNameMap();
    return eventMapper
        .selectList(new LambdaQueryWrapper<CampusEvent>().orderByAsc(CampusEvent::getLocalTime))
        .stream()
        .map(e -> toEventItem(e, nameByCode))
        .toList();
  }

  @Transactional
  public EventItem createEvent(EventUpsertRequest req) {
    validateEventRequest(req);
    CampusEvent ev = new CampusEvent();
    ev.setCode("E" + (System.currentTimeMillis() % 100000));
    applyEventRequest(ev, req);
    eventMapper.insert(ev);
    return toEventItem(ev, stationNameMap());
  }

  @Transactional
  public EventItem updateEvent(Long id, EventUpsertRequest req) {
    CampusEvent ev = eventMapper.selectById(id);
    if (ev == null) {
      throw BusinessException.notFound("作息事件不存在");
    }
    validateEventRequest(req);
    applyEventRequest(ev, req);
    eventMapper.updateById(ev);
    return toEventItem(ev, stationNameMap());
  }

  @Transactional
  public void deleteEvent(Long id) {
    CampusEvent ev = eventMapper.selectById(id);
    if (ev == null) {
      throw BusinessException.notFound("作息事件不存在");
    }
    eventMapper.deleteById(id);
  }

  public List<TruckItem> listTrucks() {
    return truckMapper
        .selectList(new LambdaQueryWrapper<DispatchTruck>().orderByAsc(DispatchTruck::getId))
        .stream()
        .map(this::toTruckItem)
        .toList();
  }

  @Transactional
  public TruckItem updateTruck(Long id, TruckUpdateRequest req) {
    DispatchTruck truck = truckMapper.selectById(id);
    if (truck == null) {
      throw BusinessException.notFound("调度车不存在");
    }
    if (req.area() != null && !req.area().isBlank()) {
      String area = req.area().trim().toUpperCase(Locale.ROOT);
      if (!VALID_AREAS.contains(area)) {
        throw BusinessException.badRequest("区域必须为 WEST、CENTRAL 或 EAST");
      }
      truck.setArea(area);
    }
    if (req.capacity() != null) {
      if (req.capacity() < 1 || req.capacity() > 30) {
        throw BusinessException.badRequest("调度车载重必须在 1 到 30 之间");
      }
      if (req.capacity() < truck.getCargo()) {
        throw BusinessException.conflict("调度车当前已载货 " + truck.getCargo() + " 辆，容量不能低于当前载货量");
      }
      truck.setCapacity(req.capacity());
    }
    if (req.enabled() != null) {
      if (!req.enabled() && !"IDLE".equals(truck.getState())) {
        throw BusinessException.conflict("调度车正在执行任务，无法停用");
      }
      truck.setEnabled(req.enabled());
    }
    truckMapper.updateById(truck);
    return toTruckItem(truck);
  }

  /** 按当前仿真时刻计算每个站点的有效目标库存（命中多个事件时取截止最早者）。 */
  public Map<String, EffectiveTarget> evaluateEffectiveTargets(
      LocalDateTime simAt, List<Station> stations) {
    Map<String, Station> byCode =
        stations.stream().collect(Collectors.toMap(Station::getCode, s -> s));
    Map<String, EffectiveTarget> result = new HashMap<>();
    for (Station s : stations) {
      result.put(s.getCode(), new EffectiveTarget(s.getBaseTarget(), null, null, null, null));
    }

    int weekday = simAt.getDayOfWeek().getValue();
    List<CampusEvent> events =
        eventMapper.selectList(
            new LambdaQueryWrapper<CampusEvent>().eq(CampusEvent::getEnabled, true));

    List<ActiveEvent> activeEvents = new ArrayList<>();
    for (CampusEvent ev : events) {
      List<Integer> days = parseWeekdays(ev.getWeekdays());
      if (!days.contains(weekday)) {
        continue;
      }
      LocalTime eventTime = LocalTime.parse(ev.getLocalTime());
      LocalDateTime deadline = LocalDateTime.of(simAt.toLocalDate(), eventTime);
      LocalDateTime activeFrom = deadline.minusMinutes(ev.getLeadMinutes());
      if (!simAt.isBefore(activeFrom) && simAt.isBefore(deadline)) {
        activeEvents.add(new ActiveEvent(ev, deadline));
      }
    }
    // 截止越早的事件优先级越高，因此按 deadline 倒序写入或正序不覆盖
    activeEvents.sort(Comparator.comparing(ActiveEvent::deadline));

    Map<String, LocalDateTime> appliedDeadline = new HashMap<>();
    for (ActiveEvent active : activeEvents) {
      for (RawTarget t : parseRawTargets(active.event.getTargetsJson())) {
        Station s = byCode.get(t.stationCode());
        if (s == null) {
          continue;
        }
        LocalDateTime existingDl = appliedDeadline.get(s.getCode());
        if (existingDl != null && !active.deadline.isBefore(existingDl)) {
          continue;
        }
        int computed =
            "DELTA".equalsIgnoreCase(t.targetMode())
                ? s.getBaseTarget() + t.targetValue()
                : t.targetValue();
        computed = Math.max(0, Math.min(s.getCapacity(), computed));
        appliedDeadline.put(s.getCode(), active.deadline);
        result.put(
            s.getCode(),
            new EffectiveTarget(
                computed, active.event.getId(), active.event.getName(), active.deadline, t.direction()));
      }
    }
    return result;
  }

  public boolean computeAlertOpen(Station s) {
    int trigger = Math.ceilDiv(s.getCapacity() * s.getTriggerPct(), 100);
    int clear = Math.ceilDiv(s.getCapacity() * s.getClearPct(), 100);
    boolean wasOpen = Boolean.TRUE.equals(s.getAlertOpen());
    return s.getOnHand() < (wasOpen ? clear : trigger);
  }

  public StationItem toStationItem(Station s, EffectiveTarget et, LocalDateTime simAt) {
    int target = et == null ? s.getBaseTarget() : et.target();
    int gap = Math.max(0, target - (s.getOnHand() - s.getReservedOut() + s.getReservedIn()));
    return new StationItem(
        s.getId(),
        s.getCode(),
        s.getName(),
        s.getArea(),
        s.getNodeCode(),
        s.getCapacity(),
        s.getBaseTarget(),
        s.getUrgentPct(),
        s.getTriggerPct(),
        s.getClearPct(),
        s.getOnHand(),
        s.getReservedOut(),
        s.getReservedIn(),
        target,
        gap,
        Boolean.TRUE.equals(s.getAlertOpen()),
        TimeUtil.format(simAt));
  }

  public TruckItem toTruckItem(DispatchTruck t) {
    return new TruckItem(
        t.getId(),
        t.getCode(),
        t.getArea(),
        t.getCapacity(),
        Boolean.TRUE.equals(t.getEnabled()),
        t.getState(),
        t.getNodeCode(),
        t.getCargo(),
        TimeUtil.format(t.getAvailableAt()),
        t.getActiveTripId());
  }

  private Map<String, String> stationNameMap() {
    return stationMapper.selectList(null).stream()
        .collect(Collectors.toMap(Station::getCode, Station::getName, (a, b) -> a));
  }

  private void validateEventRequest(EventUpsertRequest req) {
    if (req == null || req.name() == null || req.name().isBlank()) {
      throw BusinessException.badRequest("事件名称不能为空");
    }
    if (req.kind() == null || !VALID_EVENT_KINDS.contains(req.kind())) {
      throw BusinessException.badRequest("事件类型无效");
    }
    if (req.localTime() == null || req.localTime().isBlank()) {
      throw BusinessException.badRequest("事件时间不能为空");
    }
    try {
      LocalTime.parse(req.localTime().trim());
    } catch (DateTimeParseException e) {
      throw BusinessException.badRequest("事件时间格式须为 HH:mm");
    }
    if (req.leadMinutes() != null && req.leadMinutes() < 0) {
      throw BusinessException.badRequest("提前生效分钟数不能为负");
    }
    if (req.weekdays() == null || req.weekdays().isEmpty()) {
      throw BusinessException.badRequest("生效星期不能为空");
    }
  }

  private void applyEventRequest(CampusEvent ev, EventUpsertRequest req) {
    ev.setName(req.name().trim());
    ev.setKind(req.kind().trim());
    ev.setLocalTime(req.localTime().trim());
    ev.setLeadMinutes(req.leadMinutes() == null ? 30 : req.leadMinutes());
    ev.setWeekdays(
        req.weekdays().stream()
            .filter(d -> d != null && d >= 1 && d <= 7)
            .distinct()
            .sorted()
            .map(String::valueOf)
            .collect(Collectors.joining(",")));
    ev.setEnabled(req.enabled() == null || req.enabled());
    List<RawTarget> rawTargets =
        req.targets() == null
            ? List.of()
            : req.targets().stream()
                .map(
                    t ->
                        new RawTarget(
                            t.stationCode(),
                            t.targetMode() == null ? "ABSOLUTE" : t.targetMode(),
                            t.targetValue(),
                            t.direction() == null ? "DEMAND" : t.direction(),
                            t.rationale() == null ? "" : t.rationale()))
                .toList();
    try {
      ev.setTargetsJson(objectMapper.writeValueAsString(rawTargets));
    } catch (Exception e) {
      throw new IllegalStateException("序列化事件目标失败", e);
    }
  }

  private EventItem toEventItem(CampusEvent ev, Map<String, String> stationNames) {
    List<EventTargetItem> targets =
        parseRawTargets(ev.getTargetsJson()).stream()
            .map(
                t ->
                    new EventTargetItem(
                        t.stationCode(),
                        stationNames.getOrDefault(t.stationCode(), t.stationCode()),
                        t.targetMode(),
                        t.targetValue(),
                        t.direction(),
                        t.rationale()))
            .toList();
    return new EventItem(
        ev.getId(),
        ev.getCode(),
        ev.getName(),
        ev.getKind(),
        ev.getLocalTime(),
        ev.getLeadMinutes(),
        parseWeekdays(ev.getWeekdays()),
        Boolean.TRUE.equals(ev.getEnabled()),
        targets);
  }

  private List<Integer> parseWeekdays(String raw) {
    if (raw == null || raw.isBlank()) {
      return List.of();
    }
    return Arrays.stream(raw.split(","))
        .map(String::trim)
        .filter(s -> !s.isEmpty())
        .map(Integer::parseInt)
        .toList();
  }

  private List<RawTarget> parseRawTargets(String json) {
    if (json == null || json.isBlank()) {
      return List.of();
    }
    try {
      return objectMapper.readValue(json, new TypeReference<List<RawTarget>>() {});
    } catch (Exception e) {
      return List.of();
    }
  }

  private record ActiveEvent(CampusEvent event, LocalDateTime deadline) {}

  private record RawTarget(
      String stationCode, String targetMode, int targetValue, String direction, String rationale) {}

  public record EffectiveTarget(
      int target, Long eventId, String eventName, LocalDateTime deadline, String direction) {}
}
