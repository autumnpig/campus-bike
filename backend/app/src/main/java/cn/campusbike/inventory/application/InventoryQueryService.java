package cn.campusbike.inventory.application;

import cn.campusbike.campus.persistence.CampusEventMapper;
import cn.campusbike.campus.persistence.EventTargetEntity;
import cn.campusbike.campus.persistence.EventTargetMapper;
import cn.campusbike.campus.persistence.StationEntity;
import cn.campusbike.campus.persistence.StationMapper;
import cn.campusbike.campus.persistence.StationPolicyEntity;
import cn.campusbike.campus.persistence.StationPolicyMapper;
import cn.campusbike.dispatch.application.BorrowForecastService;
import cn.campusbike.dispatch.application.ReservationEtaProvider;
import cn.campusbike.dispatch.domain.DemandRules;
import cn.campusbike.http.ApiException;
import cn.campusbike.http.ErrorCode;
import cn.campusbike.inventory.persistence.DispatchTruckMapper;
import cn.campusbike.inventory.persistence.StationInventoryEntity;
import cn.campusbike.inventory.persistence.StationInventoryMapper;
import cn.campusbike.reporting.persistence.ReportingQueryMapper;
import cn.campusbike.reporting.persistence.StationRideAggregate;
import cn.campusbike.simulation.persistence.SimulationRunEntity;
import cn.campusbike.simulation.persistence.SimulationRunMapper;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 库存一致快照与单站骑行曲线只读查询。
 *
 * <p>快照在单一只读事务内读取活动轮次的站点库存、车辆载货、策略与活动作息事件，保证全校汇总和站点明细同源；归档轮次优先从轮次冻结的 {@code scene_snapshot}
 * 解析站点、基础目标与事件配置，不受后续线上配置变更影响。骑行曲线只统计 {@code kind = 'RIDE'} 的流水，时间窗左闭右开。
 */
@Service
public class InventoryQueryService {
  private static final DateTimeFormatter OFFSET_TIME = DateTimeFormatter.ISO_OFFSET_DATE_TIME;
  private static final ZoneId CAMPUS_ZONE = ZoneId.of("Asia/Shanghai");
  private static final int EVENT_LEAD_MINUTES = 30;

  private final SimulationRunMapper runs;
  private final StationMapper stations;
  private final StationPolicyMapper policies;
  private final CampusEventMapper events;
  private final EventTargetMapper eventTargets;
  private final StationInventoryMapper inventories;
  private final DispatchTruckMapper trucks;
  private final ReportingQueryMapper reporting;
  private final ReservationEtaProvider reservationEtas;
  private final BorrowForecastService borrowForecast;
  private final ObjectMapper json;

  public InventoryQueryService(
      SimulationRunMapper runs,
      StationMapper stations,
      StationPolicyMapper policies,
      CampusEventMapper events,
      EventTargetMapper eventTargets,
      StationInventoryMapper inventories,
      DispatchTruckMapper trucks,
      ReportingQueryMapper reporting,
      ReservationEtaProvider reservationEtas,
      BorrowForecastService borrowForecast,
      ObjectMapper json) {
    this.runs = runs;
    this.stations = stations;
    this.policies = policies;
    this.events = events;
    this.eventTargets = eventTargets;
    this.inventories = inventories;
    this.trucks = trucks;
    this.reporting = reporting;
    this.reservationEtas = reservationEtas;
    this.borrowForecast = borrowForecast;
    this.json = json;
  }

  /** 读取指定轮次（默认活动轮次）的全校库存汇总与站点明细；单站筛选不改变全校汇总。 */
  @Transactional(readOnly = true)
  public InventorySnapshotView inventory(Long roundId, Long stationId) {
    SimulationRunEntity run = resolveRun(roundId);
    List<StationInventoryEntity> rows = inventories.findByRunId(run.id());
    long atStation = rows.stream().mapToLong(StationInventoryEntity::onHand).sum();
    long inTransit = trucks.sumCargoByRunId(run.id());

    ResolvedConfig config = resolveConfig(run);
    var pendingUnloads = reservationEtas.pendingUnloads(run.id());
    var upcomingBorrows = borrowForecast.upcomingBorrowsByStationId(run.id(), run.simAt());

    List<StationInventoryItemView> items =
        rows.stream()
            .filter(row -> stationId == null || row.stationId() == stationId)
            .map(
                row ->
                    item(
                        row,
                        config,
                        pendingUnloads.getOrDefault(row.stationId(), List.of()),
                        upcomingBorrows))
            .toList();
    var conservation = conservationOf(run.id(), atStation, inTransit);
    return new InventorySnapshotView(
        Long.toString(run.id()),
        formatSimTime(run.simAt()),
        atStation,
        riding(conservation),
        inTransit,
        atStation + inTransit,
        expectedTotal(conservation),
        conserved(conservation),
        conservation,
        items);
  }

  /** 只读核对当前轮次三元守恒：站内 + 骑行中 + 调度在途 == 720。 */
  @Transactional(readOnly = true)
  public ConservationView conservation(long runId) {
    long atStation =
        inventories.findByRunId(runId).stream().mapToLong(StationInventoryEntity::onHand).sum();
    long inTransit = trucks.sumCargoByRunId(runId);
    return conservationOf(runId, atStation, inTransit);
  }

  private static long riding(ConservationView conservation) {
    return conservation.riding();
  }

  private static long expectedTotal(ConservationView conservation) {
    return conservation.expectedTotal();
  }

  private static boolean conserved(ConservationView conservation) {
    return conservation.conserved();
  }

  private static ConservationView conservationOf(long runId, long atStation, long inTransit) {
    long riding = 0;
    long total = atStation + riding + inTransit;
    long expectedTotal =
        cn.campusbike.inventory.domain.InventoryInvariantValidator.TOTAL_SCHOOL_BIKES;
    boolean conserved =
        cn.campusbike.inventory.domain.InventoryInvariantValidator.conserved(
            atStation, riding, inTransit, expectedTotal);
    return new ConservationView(atStation, riding, inTransit, total, expectedTotal, conserved);
  }

  /** 按左闭右开仿真时间窗读取单站自然骑行曲线，仅统计 RIDE 流水。 */
  @Transactional(readOnly = true)
  public StationRidesView rides(
      long stationId, LocalDateTime simFrom, LocalDateTime simTo, Long roundId) {
    StationEntity station = stations.findById(stationId);
    if (station == null) {
      throw new ApiException(ErrorCode.NOT_FOUND, "站点不存在");
    }
    SimulationRunEntity run = resolveRun(roundId);
    List<StationRidePointView> items =
        reporting.findStationRides(run.id(), stationId, simFrom, simTo).stream()
            .map(InventoryQueryService::ridePoint)
            .toList();
    return new StationRidesView(Long.toString(run.id()), Long.toString(stationId), items);
  }

  private SimulationRunEntity resolveRun(Long roundId) {
    if (roundId == null) {
      SimulationRunEntity active = runs.findActive();
      if (active == null) {
        throw new ApiException(ErrorCode.NOT_FOUND, "当前没有活动的仿真轮次");
      }
      return active;
    }
    SimulationRunEntity run = runs.findById(roundId);
    if (run == null) {
      throw new ApiException(ErrorCode.NOT_FOUND, "仿真轮次不存在");
    }
    return run;
  }

  private ResolvedConfig resolveConfig(SimulationRunEntity run) {
    if (run.activeSlot() == null && run.sceneSnapshot() != null && !run.sceneSnapshot().isBlank()) {
      ResolvedConfig frozen = parseFrozenConfig(run.sceneSnapshot(), run.simAt());
      if (frozen != null) {
        return frozen;
      }
    }
    Map<Long, Integer> baseTargetByStation = new HashMap<>();
    for (StationPolicyEntity policy : policies.findAll()) {
      baseTargetByStation.put(policy.stationId(), policy.baseTarget());
    }
    return new ResolvedConfig(
        Map.of(), baseTargetByStation, activeEventTargetsFromLiveDb(run.simAt()));
  }

  private ResolvedConfig parseFrozenConfig(String rawSnapshot, LocalDateTime simAt) {
    try {
      JsonNode root = json.readTree(rawSnapshot);
      if (root == null || !root.isObject()) {
        return null;
      }
      boolean hasExplicit = root.has("stations") || root.has("policies") || root.has("events");
      boolean hasCatalog = root.has("catalog") && root.get("catalog").isObject();
      if (!hasExplicit && !hasCatalog) {
        return null;
      }
      Map<Long, StationMeta> stationMetaById = new HashMap<>();
      if (root.has("stations") && root.get("stations").isArray()) {
        for (JsonNode node : root.get("stations")) {
          long id = node.path("id").asLong();
          stationMetaById.put(
              id,
              new StationMeta(
                  node.path("code").asText(),
                  node.path("name").asText(),
                  node.path("area").asText(),
                  node.path("capacity").asInt()));
        }
      }
      Map<Long, Integer> baseTargetByStation = new HashMap<>();
      if (root.has("policies") && root.get("policies").isArray()) {
        for (JsonNode node : root.get("policies")) {
          baseTargetByStation.put(node.path("stationId").asLong(), node.path("baseTarget").asInt());
        }
      }
      Map<Long, ActiveEventTarget> activeTargets = new HashMap<>();
      if (root.has("events") && root.get("events").isArray()) {
        List<FrozenEvent> frozenEvents = new ArrayList<>();
        for (JsonNode eventNode : root.get("events")) {
          if (!eventNode.path("enabled").asBoolean(true)) {
            continue;
          }
          long eventId = eventNode.path("id").asLong();
          LocalTime localTime = LocalTime.parse(eventNode.path("localTime").asText());
          int weekdays = eventNode.path("weekdays").asInt();
          ActiveEventInstance instance = activeInstance(eventId, localTime, weekdays, simAt);
          if (instance != null) {
            List<ActiveEventTarget> eventTargetList = new ArrayList<>();
            for (JsonNode t : eventNode.path("targets")) {
              eventTargetList.add(
                  new ActiveEventTarget(
                      eventId,
                      t.path("stationId").asLong(),
                      t.path("targetMode").asText(),
                      t.path("targetValue").asInt(),
                      instance.deadline()));
            }
            frozenEvents.add(new FrozenEvent(instance, eventTargetList));
          }
        }
        frozenEvents.sort(
            Comparator.comparing((FrozenEvent e) -> e.instance().deadline())
                .thenComparingLong(e -> e.instance().eventId()));
        for (FrozenEvent event : frozenEvents) {
          for (ActiveEventTarget target : event.targets()) {
            activeTargets.putIfAbsent(target.stationId(), target);
          }
        }
      } else if (hasCatalog) {
        JsonNode catalogNode = root.get("catalog");
        for (JsonNode node : catalogNode.path("stations")) {
          String code = node.path("code").asText();
          StationEntity live = stations.findByCode(code);
          if (live != null) {
            stationMetaById.putIfAbsent(
                live.id(),
                new StationMeta(
                    code,
                    node.path("name").asText(),
                    node.path("area").asText(),
                    node.path("capacity").asInt()));
            baseTargetByStation.putIfAbsent(live.id(), node.path("baseTarget").asInt());
          }
        }
      }
      return new ResolvedConfig(stationMetaById, baseTargetByStation, activeTargets);
    } catch (Exception ignored) {
      return null;
    }
  }

  private Map<Long, ActiveEventTarget> activeEventTargetsFromLiveDb(LocalDateTime simAt) {
    List<ActiveEventInstance> activeEvents =
        events.findAllEnabled().stream()
            .map(event -> activeInstance(event.id(), event.localTime(), event.weekdays(), simAt))
            .filter(instance -> instance != null)
            .sorted(
                Comparator.comparing(ActiveEventInstance::deadline)
                    .thenComparingLong(ActiveEventInstance::eventId))
            .toList();
    if (activeEvents.isEmpty()) {
      return Map.of();
    }
    Map<Long, List<EventTargetEntity>> targetsByEvent = new HashMap<>();
    for (EventTargetEntity target :
        eventTargets.findByEventIds(
            activeEvents.stream().map(ActiveEventInstance::eventId).toList())) {
      targetsByEvent.computeIfAbsent(target.eventId(), ignored -> new ArrayList<>()).add(target);
    }
    Map<Long, ActiveEventTarget> selected = new HashMap<>();
    for (ActiveEventInstance instance : activeEvents) {
      for (EventTargetEntity target : targetsByEvent.getOrDefault(instance.eventId(), List.of())) {
        selected.putIfAbsent(
            target.stationId(),
            new ActiveEventTarget(
                instance.eventId(),
                target.stationId(),
                target.targetMode(),
                target.targetValue(),
                instance.deadline()));
      }
    }
    return selected;
  }

  private static ActiveEventInstance activeInstance(
      long eventId, LocalTime localTime, int weekdays, LocalDateTime simAt) {
    LocalDate today = simAt.atOffset(ZoneOffset.UTC).atZoneSameInstant(CAMPUS_ZONE).toLocalDate();
    ActiveEventInstance todayInstance = instanceOnDate(eventId, localTime, weekdays, today, simAt);
    if (todayInstance != null) {
      return todayInstance;
    }
    return instanceOnDate(eventId, localTime, weekdays, today.plusDays(1), simAt);
  }

  private static ActiveEventInstance instanceOnDate(
      long eventId, LocalTime localTime, int weekdays, LocalDate localDate, LocalDateTime simAt) {
    int weekdayBit = 1 << (localDate.getDayOfWeek().getValue() - 1);
    if ((weekdays & weekdayBit) == 0) {
      return null;
    }
    LocalDateTime deadline =
        localDate
            .atTime(localTime)
            .atZone(CAMPUS_ZONE)
            .withZoneSameInstant(ZoneOffset.UTC)
            .toLocalDateTime();
    LocalDateTime start = deadline.minusMinutes(EVENT_LEAD_MINUTES);
    if (!simAt.isBefore(start) && simAt.isBefore(deadline)) {
      return new ActiveEventInstance(eventId, deadline);
    }
    return null;
  }

  private StationInventoryItemView item(
      StationInventoryEntity row,
      ResolvedConfig config,
      List<DemandRules.ReservedInEta> reservations,
      Map<Long, Integer> upcomingBorrows) {
    StationMeta meta = config.stationsById().get(row.stationId());
    if (meta == null) {
      StationEntity live = stations.findById(row.stationId());
      if (live == null) {
        throw new IllegalStateException("库存记录引用了不存在的站点: " + row.stationId());
      }
      meta = new StationMeta(live.code(), live.name(), live.area(), live.capacity());
    }
    int baseTarget = config.baseTargetByStation().getOrDefault(row.stationId(), 0);
    ActiveEventTarget activeEventTarget = config.activeTargetsByStation().get(row.stationId());
    int target = baseTarget;
    String targetSource = "BASE";
    String activeEventId = null;
    if (activeEventTarget != null) {
      int evaluated =
          "DELTA".equals(activeEventTarget.targetMode())
              ? Math.addExact(baseTarget, activeEventTarget.targetValue())
              : activeEventTarget.targetValue();
      target = Math.clamp(evaluated, 0, meta.capacity());
      targetSource = "EVENT";
      activeEventId = Long.toString(activeEventTarget.eventId());
    }
    long gap = Math.max(0L, (long) target - (row.onHand() - row.reservedOut() + row.reservedIn()));
    long surplus = Math.max(0L, (long) row.onHand() - row.reservedOut() - target);
    LocalDateTime dueAt = activeEventTarget == null ? null : activeEventTarget.deadline();
    var split = DemandRules.splitReservations(dueAt, reservations);
    int reservedIn = row.reservedIn();
    int late = Math.min(split.lateReservedIn(), reservedIn);
    int onTime = Math.min(split.onTimeReservedIn(), reservedIn - late);
    onTime += reservedIn - late - onTime;
    var deadlineGap =
        DemandRules.deadlineGap(
            target, row.onHand(), row.reservedOut(), meta.capacity(), onTime, late);
    int donorReservedBorrow = upcomingBorrows.getOrDefault(row.stationId(), 0);
    long donorAvailableSupply =
        DemandRules.availableSupply(target, row.onHand(), row.reservedOut(), donorReservedBorrow);
    return new StationInventoryItemView(
        Long.toString(row.stationId()),
        meta.code(),
        meta.name(),
        meta.area(),
        meta.capacity(),
        row.onHand(),
        row.reservedOut(),
        row.reservedIn(),
        target,
        targetSource,
        activeEventId,
        gap,
        surplus,
        row.alertOpen(),
        row.alertCycle(),
        row.cooldownUntil() == null ? null : formatSimTime(row.cooldownUntil()),
        formatSimTime(row.simAt()),
        deadlineGap.onTimeReservedIn(),
        deadlineGap.lateReservedIn(),
        deadlineGap.remainingGap(),
        deadlineGap.postDeadlineOverflowRisk(),
        deadlineGap.projectedOverflow(),
        donorReservedBorrow,
        donorAvailableSupply);
  }

  private static StationRidePointView ridePoint(StationRideAggregate aggregate) {
    return new StationRidePointView(
        formatSimTime(aggregate.simAt()), aggregate.outCount(), aggregate.inCount());
  }

  private static String formatSimTime(LocalDateTime value) {
    return OFFSET_TIME.format(value.atOffset(ZoneOffset.UTC));
  }

  private record StationMeta(String code, String name, String area, int capacity) {}

  private record ActiveEventInstance(long eventId, LocalDateTime deadline) {}

  private record ActiveEventTarget(
      long eventId, long stationId, String targetMode, int targetValue, LocalDateTime deadline) {}

  private record FrozenEvent(ActiveEventInstance instance, List<ActiveEventTarget> targets) {}

  private record ResolvedConfig(
      Map<Long, StationMeta> stationsById,
      Map<Long, Integer> baseTargetByStation,
      Map<Long, ActiveEventTarget> activeTargetsByStation) {}

  public record InventorySnapshotView(
      String roundId,
      String simAt,
      long atStation,
      long riding,
      long inTransit,
      long total,
      long expectedTotal,
      boolean conserved,
      ConservationView conservation,
      List<StationInventoryItemView> items) {}

  public record ConservationView(
      long atStation,
      long riding,
      long inTransit,
      long total,
      long expectedTotal,
      boolean conserved) {}

  public record StationInventoryItemView(
      String stationId,
      String code,
      String name,
      String area,
      int capacity,
      int onHand,
      int reservedOut,
      int reservedIn,
      int target,
      String targetSource,
      @JsonInclude(JsonInclude.Include.NON_NULL) String activeEventId,
      long gap,
      long availableSurplus,
      boolean alertOpen,
      long alertCycle,
      @JsonInclude(JsonInclude.Include.NON_NULL) String cooldownUntil,
      String simAt,
      int onTimeReservedIn,
      int lateReservedIn,
      int remainingGap,
      boolean postDeadlineOverflowRisk,
      int projectedOverflow,
      int donorReservedBorrow,
      long donorAvailableSupply) {}

  public record StationRidesView(
      String roundId, String stationId, List<StationRidePointView> items) {}

  public record StationRidePointView(String simAt, long out, long in) {}
}
