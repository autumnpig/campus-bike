package cn.campusbike.campus.application;

import cn.campusbike.campus.persistence.CampusEventEntity;
import cn.campusbike.campus.persistence.CampusEventMapper;
import cn.campusbike.campus.persistence.CampusEventQuery;
import cn.campusbike.campus.persistence.EventTargetEntity;
import cn.campusbike.campus.persistence.EventTargetMapper;
import cn.campusbike.campus.persistence.StationEntity;
import cn.campusbike.campus.persistence.StationMapper;
import cn.campusbike.campus.persistence.StationPolicyEntity;
import cn.campusbike.campus.persistence.StationPolicyMapper;
import cn.campusbike.campus.persistence.StationQuery;
import cn.campusbike.campus.persistence.StationSortColumn;
import cn.campusbike.http.ApiException;
import cn.campusbike.http.ErrorCode;
import cn.campusbike.http.IfMatchHeader;
import cn.campusbike.http.OperationLogEntity;
import cn.campusbike.http.OperationLogMapper;
import cn.campusbike.http.PageRequest;
import cn.campusbike.http.PageResult;
import cn.campusbike.inventory.persistence.StationInventoryEntity;
import cn.campusbike.inventory.persistence.StationInventoryMapper;
import cn.campusbike.simulation.persistence.SimulationRunEntity;
import cn.campusbike.simulation.persistence.SimulationRunMapper;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 站点与阈值策略配置服务。
 *
 * <p>容量和阈值修改必须满足 {@code docs/DATABASE.md} 4.3 的换算约束：百分比乘容量向上取整后仍须 {@code
 * 0<触发辆数<解除辆数≤baseTarget≤capacity}；缩容还须容纳站内车辆与在途送入，并保证所有事件目标求值仍在容量范围内。
 */
@Service
public class StationConfigService {
  private static final int MAX_KEYWORD_LENGTH = 64;
  private static final int MAX_AREA_LENGTH = 32;
  private static final int MAX_NAME_LENGTH = 64;
  private static final int MAX_CAPACITY = Integer.MAX_VALUE;
  private static final int MIN_PERCENT = 1;
  private static final int MAX_URGENT_PERCENT = 98;
  private static final int MIN_TRIGGER_PERCENT = 2;
  private static final int MAX_TRIGGER_PERCENT = 99;
  private static final int MIN_CLEAR_PERCENT = 3;
  private static final int MAX_CLEAR_PERCENT = 100;
  private static final DateTimeFormatter OFFSET_TIME = DateTimeFormatter.ISO_OFFSET_DATE_TIME;

  private final StationMapper stations;
  private final StationPolicyMapper policies;
  private final StationInventoryMapper inventories;
  private final CampusEventMapper events;
  private final EventTargetMapper eventTargets;
  private final SimulationRunMapper runs;
  private final OperationLogMapper operationLogs;
  private final ObjectMapper json;

  public StationConfigService(
      StationMapper stations,
      StationPolicyMapper policies,
      StationInventoryMapper inventories,
      CampusEventMapper events,
      EventTargetMapper eventTargets,
      SimulationRunMapper runs,
      OperationLogMapper operationLogs,
      ObjectMapper json) {
    this.stations = stations;
    this.policies = policies;
    this.inventories = inventories;
    this.events = events;
    this.eventTargets = eventTargets;
    this.runs = runs;
    this.operationLogs = operationLogs;
    this.json = json;
  }

  public PageResult<StationView> list(StationsFilter filter, PageRequest page) {
    String keyword = filter.keyword();
    if (keyword != null && keyword.length() > MAX_KEYWORD_LENGTH) {
      throw new ApiException(ErrorCode.INVALID_ARGUMENT, "keyword 长度不能超过 64");
    }
    String area = filter.area();
    if (area != null && area.length() > MAX_AREA_LENGTH) {
      throw new ApiException(ErrorCode.INVALID_ARGUMENT, "area 长度不能超过 32");
    }
    StationSortColumn column = sortColumn(page.sort());
    boolean ascending = page.sort() == null || page.sort().direction() == PageRequest.Direction.ASC;
    StationQuery query = new StationQuery(keyword, area, column, ascending, 0, page.size());
    long total = stations.count(query);
    List<StationEntity> slice;
    long offset = page.offset();
    if (offset > Integer.MAX_VALUE) {
      slice = List.of();
    } else {
      slice =
          stations.findPage(
              new StationQuery(keyword, area, column, ascending, (int) offset, page.size()));
    }
    return PageResult.of(page, total, slice.stream().map(StationConfigService::view).toList());
  }

  public StationView get(long id) {
    StationEntity station = stations.findById(id);
    if (station == null) {
      throw new ApiException(ErrorCode.NOT_FOUND, "站点不存在");
    }
    return view(station);
  }

  public PolicyView getPolicy(long stationId) {
    requireStation(stationId);
    StationPolicyEntity policy = policies.findByStationId(stationId);
    if (policy == null) {
      throw new ApiException(ErrorCode.NOT_FOUND, "站点策略不存在");
    }
    return policyView(policy);
  }

  /** 修改站名或容量；禁止触碰实物库存字段，缩容必须同步复核库存、阈值与事件目标。 */
  @Transactional
  public StationView updateStation(
      long adminId,
      String requestId,
      long stationId,
      long expectedVersion,
      UpdateStationCommand command) {
    validateStationCommand(command);
    SimulationRunEntity active = requireActiveRun();
    StationEntity station = lockStation(stationId);
    IfMatchHeader.requireCurrent(expectedVersion, station.version());
    StationPolicyEntity policy = policies.findByStationIdForUpdate(stationId);
    if (policy == null) {
      throw new ApiException(ErrorCode.STATE_CONFLICT, "站点缺少策略配置，无法校验容量与阈值");
    }

    int capacity = command.capacitySpecified() ? command.capacity() : station.capacity();
    if (capacity < 1) {
      throw new ApiException(ErrorCode.INVALID_ARGUMENT, "capacity 必须为正整数");
    }
    if (command.capacitySpecified()) {
      StationInventoryEntity inventory =
          inventories.findByRunIdAndStationIdsForUpdate(active.id(), List.of(stationId)).stream()
              .findFirst()
              .orElse(null);
      if (inventory != null) {
        long occupied = (long) inventory.onHand() + inventory.reservedIn();
        if (occupied > capacity) {
          throw new ApiException(
              ErrorCode.INVALID_ARGUMENT, "站内车辆与在途送入合计 " + occupied + " 超过新容量 " + capacity);
        }
      }
      validatePolicyThresholds(
          capacity,
          policy.baseTarget(),
          policy.urgentPct(),
          policy.triggerPct(),
          policy.clearPct());
      validateEventTargets(stationId, policy.baseTarget(), capacity);
    }

    String name = command.nameSpecified() ? command.name() : station.name();
    int updated =
        stations.updateDetails(
            stationId,
            command.nameSpecified() ? name : null,
            command.capacitySpecified() ? capacity : null,
            expectedVersion);
    if (updated == 0) {
      StationEntity current = stations.findById(stationId);
      throw new ApiException(
          ErrorCode.VERSION_CONFLICT,
          ErrorCode.VERSION_CONFLICT.message(),
          Map.of("currentVersion", current != null ? current.version() : station.version()));
    }

    Map<String, Object> detail = new LinkedHashMap<>();
    detail.put("actorType", "ADMIN");
    detail.put("stationId", Long.toString(stationId));
    detail.put("code", station.code());
    detail.put("previousName", station.name());
    detail.put("name", name);
    detail.put("previousCapacity", station.capacity());
    detail.put("capacity", capacity);
    detail.put("version", expectedVersion + 1);
    appendAuditLog(adminId, requestId, active.id(), stationId, "STATION_UPDATE", detail);
    return get(stationId);
  }

  /** 修改基础目标、阈值或冷却；换算辆数后的严格顺序与事件目标求值必须同时成立。 */
  @Transactional
  public PolicyView updatePolicy(
      long adminId,
      String requestId,
      long stationId,
      long expectedVersion,
      UpdatePolicyCommand command) {
    if (!command.baseTargetSpecified()
        && !command.urgentPctSpecified()
        && !command.triggerPctSpecified()
        && !command.clearPctSpecified()
        && !command.cooldownMinutesSpecified()) {
      throw new ApiException(ErrorCode.INVALID_ARGUMENT, "至少需要修改一个字段");
    }
    SimulationRunEntity active = requireActiveRun();
    StationEntity station = lockStation(stationId);
    StationPolicyEntity policy = policies.findByStationIdForUpdate(stationId);
    if (policy == null) {
      throw new ApiException(ErrorCode.NOT_FOUND, "站点策略不存在");
    }
    IfMatchHeader.requireCurrent(expectedVersion, policy.version());

    int baseTarget = command.baseTargetSpecified() ? command.baseTarget() : policy.baseTarget();
    int urgentPct = command.urgentPctSpecified() ? command.urgentPct() : policy.urgentPct();
    int triggerPct = command.triggerPctSpecified() ? command.triggerPct() : policy.triggerPct();
    int clearPct = command.clearPctSpecified() ? command.clearPct() : policy.clearPct();
    int cooldownMinutes =
        command.cooldownMinutesSpecified() ? command.cooldownMinutes() : policy.cooldownMinutes();

    validatePolicyThresholds(station.capacity(), baseTarget, urgentPct, triggerPct, clearPct);
    if (cooldownMinutes < 1) {
      throw new ApiException(ErrorCode.INVALID_ARGUMENT, "cooldownMinutes 必须为正整数");
    }
    validateEventTargets(stationId, baseTarget, station.capacity());

    int updated =
        policies.updatePolicy(
            stationId,
            baseTarget,
            urgentPct,
            triggerPct,
            clearPct,
            cooldownMinutes,
            expectedVersion);
    if (updated == 0) {
      throw new ApiException(
          ErrorCode.VERSION_CONFLICT,
          ErrorCode.VERSION_CONFLICT.message(),
          Map.of("currentVersion", policy.version()));
    }

    Map<String, Object> detail = new LinkedHashMap<>();
    detail.put("actorType", "ADMIN");
    detail.put("stationId", Long.toString(stationId));
    detail.put("code", station.code());
    detail.put("baseTarget", baseTarget);
    detail.put("urgentPct", urgentPct);
    detail.put("triggerPct", triggerPct);
    detail.put("clearPct", clearPct);
    detail.put("cooldownMinutes", cooldownMinutes);
    detail.put("version", expectedVersion + 1);
    appendAuditLog(adminId, requestId, active.id(), stationId, "STATION_POLICY_UPDATE", detail);
    return policyView(
        new StationPolicyEntity(
            policy.id(),
            stationId,
            baseTarget,
            urgentPct,
            triggerPct,
            clearPct,
            cooldownMinutes,
            policy.createdAt(),
            null,
            expectedVersion + 1));
  }

  private SimulationRunEntity requireActiveRun() {
    SimulationRunEntity active = runs.findActiveForUpdate();
    if (active == null) {
      throw new ApiException(ErrorCode.STATE_CONFLICT, "当前没有活动的仿真轮次");
    }
    return active;
  }

  private StationEntity lockStation(long stationId) {
    return stations.findByIdsForUpdate(List.of(stationId)).stream()
        .findFirst()
        .orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND, "站点不存在"));
  }

  private void requireStation(long stationId) {
    if (stations.findById(stationId) == null) {
      throw new ApiException(ErrorCode.NOT_FOUND, "站点不存在");
    }
  }

  private static void validateStationCommand(UpdateStationCommand command) {
    if (!command.nameSpecified() && !command.capacitySpecified()) {
      throw new ApiException(ErrorCode.INVALID_ARGUMENT, "至少需要修改一个字段");
    }
    if (command.nameSpecified()) {
      String name = command.name();
      if (name == null || name.isBlank() || name.length() > MAX_NAME_LENGTH) {
        throw new ApiException(ErrorCode.INVALID_ARGUMENT, "name 必须为非空白且不超过 64 个字符");
      }
    }
    if (command.capacitySpecified()) {
      if (command.capacity() == null
          || command.capacity() < 1
          || command.capacity() > MAX_CAPACITY) {
        throw new ApiException(ErrorCode.INVALID_ARGUMENT, "capacity 必须为正整数");
      }
    }
  }

  /**
   * 校验基础目标与百分比阈值，阈值辆数按容量向上取整。
   *
   * <p>不满足 {@code 0<触发辆数<解除辆数≤baseTarget≤capacity} 时返回 400/1001。
   */
  static void validatePolicyThresholds(
      int capacity, int baseTarget, int urgentPct, int triggerPct, int clearPct) {
    if (urgentPct < MIN_PERCENT || urgentPct > MAX_URGENT_PERCENT) {
      throw new ApiException(ErrorCode.INVALID_ARGUMENT, "urgentPct 必须为 1 到 98 的整数");
    }
    if (triggerPct < MIN_TRIGGER_PERCENT || triggerPct > MAX_TRIGGER_PERCENT) {
      throw new ApiException(ErrorCode.INVALID_ARGUMENT, "triggerPct 必须为 2 到 99 的整数");
    }
    if (clearPct < MIN_CLEAR_PERCENT || clearPct > MAX_CLEAR_PERCENT) {
      throw new ApiException(ErrorCode.INVALID_ARGUMENT, "clearPct 必须为 3 到 100 的整数");
    }
    if (!(urgentPct < triggerPct && triggerPct < clearPct)) {
      throw new ApiException(
          ErrorCode.INVALID_ARGUMENT, "阈值百分比必须满足 0 < urgentPct < triggerPct < clearPct <= 100");
    }
    if (baseTarget < 1 || baseTarget > capacity) {
      throw new ApiException(
          ErrorCode.INVALID_ARGUMENT, "baseTarget 必须满足 1 <= baseTarget <= capacity");
    }
    int triggerQuantity = ceilPercent(capacity, triggerPct);
    int clearQuantity = ceilPercent(capacity, clearPct);
    if (!(triggerQuantity > 0
        && triggerQuantity < clearQuantity
        && clearQuantity <= baseTarget
        && baseTarget <= capacity)) {
      throw new ApiException(
          ErrorCode.INVALID_ARGUMENT,
          "按容量换算后必须满足 0 < 触发量("
              + triggerQuantity
              + ") < 解除量("
              + clearQuantity
              + ") <= baseTarget("
              + baseTarget
              + ") <= capacity("
              + capacity
              + ")");
    }
  }

  private static int ceilPercent(int capacity, int percent) {
    return (int) (((long) capacity * percent + 99L) / 100L);
  }

  /** 站点所有事件目标的求值必须落在 {@code [0, capacity]} 内，DELTA 以新的基础目标求值。 */
  private void validateEventTargets(long stationId, int baseTarget, int capacity) {
    for (EventTargetEntity target : findStationTargets(stationId)) {
      long evaluated =
          "DELTA".equals(target.targetMode())
              ? (long) baseTarget + target.targetValue()
              : target.targetValue();
      if (evaluated < 0 || evaluated > capacity) {
        throw new ApiException(
            ErrorCode.INVALID_ARGUMENT,
            "事件 "
                + target.eventId()
                + " 在站点 "
                + stationId
                + " 的目标求值 "
                + evaluated
                + " 超出容量范围 [0, "
                + capacity
                + "]");
      }
    }
  }

  private List<EventTargetEntity> findStationTargets(long stationId) {
    List<CampusEventEntity> stationEvents =
        events.findPage(new CampusEventQuery(null, null, stationId, 0, Integer.MAX_VALUE));
    if (stationEvents.isEmpty()) {
      return List.of();
    }
    List<Long> eventIds = stationEvents.stream().map(CampusEventEntity::id).toList();
    return eventTargets.findByEventIds(eventIds).stream()
        .filter(target -> target.stationId() == stationId)
        .toList();
  }

  private void appendAuditLog(
      long adminId,
      String requestId,
      long runId,
      long stationId,
      String action,
      Map<String, Object> detail) {
    if (requestId == null || requestId.isBlank()) {
      return;
    }
    try {
      operationLogs.insert(
          new OperationLogEntity(
              0L,
              adminId,
              requestId,
              action,
              "SUCCEEDED",
              0,
              null,
              json.writeValueAsString(detail),
              null,
              runId,
              null,
              null,
              null,
              null,
              stationId,
              null,
              null,
              null));
    } catch (JsonProcessingException failure) {
      throw new IllegalStateException("无法序列化站点配置审计明细", failure);
    }
  }

  private static StationSortColumn sortColumn(PageRequest.Sort sort) {
    if (sort == null) {
      return StationSortColumn.CODE;
    }
    return switch (sort.field()) {
      case "code" -> StationSortColumn.CODE;
      case "name" -> StationSortColumn.NAME;
      case "area" -> StationSortColumn.AREA;
      case "capacity" -> StationSortColumn.CAPACITY;
      case "updatedAt" -> StationSortColumn.UPDATED_AT;
      case "id" -> StationSortColumn.ID;
      default -> throw new ApiException(ErrorCode.INVALID_ARGUMENT, "sort 使用了不支持的排序字段");
    };
  }

  private static StationView view(StationEntity station) {
    return new StationView(
        Long.toString(station.id()),
        station.code(),
        station.name(),
        station.area(),
        station.nodeCode(),
        station.capacity(),
        formatSimTime(station.updatedAt()),
        station.version());
  }

  private static PolicyView policyView(StationPolicyEntity policy) {
    return new PolicyView(
        Long.toString(policy.stationId()),
        policy.baseTarget(),
        policy.urgentPct(),
        policy.triggerPct(),
        policy.clearPct(),
        policy.cooldownMinutes(),
        policy.version());
  }

  private static String formatSimTime(LocalDateTime value) {
    return value == null ? null : OFFSET_TIME.format(value.atOffset(ZoneOffset.UTC));
  }

  public record StationsFilter(String keyword, String area) {}

  public record UpdateStationCommand(
      boolean nameSpecified, String name, boolean capacitySpecified, Integer capacity) {}

  public record UpdatePolicyCommand(
      boolean baseTargetSpecified,
      Integer baseTarget,
      boolean urgentPctSpecified,
      Integer urgentPct,
      boolean triggerPctSpecified,
      Integer triggerPct,
      boolean clearPctSpecified,
      Integer clearPct,
      boolean cooldownMinutesSpecified,
      Integer cooldownMinutes) {}

  public record StationView(
      String id,
      String code,
      String name,
      String area,
      String nodeCode,
      int capacity,
      String updatedAt,
      long version) {}

  public record PolicyView(
      String stationId,
      int baseTarget,
      int urgentPct,
      int triggerPct,
      int clearPct,
      int cooldownMinutes,
      long version) {}
}
