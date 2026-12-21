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
import cn.campusbike.http.ApiException;
import cn.campusbike.http.ErrorCode;
import cn.campusbike.http.IdempotencyGuard;
import cn.campusbike.http.IdempotencyRecord;
import cn.campusbike.http.IdempotencyStore;
import cn.campusbike.http.IfMatchHeader;
import cn.campusbike.http.OperationLogEntity;
import cn.campusbike.http.OperationLogMapper;
import cn.campusbike.http.PageRequest;
import cn.campusbike.http.PageResult;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpMethod;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 校园作息事件与站点目标配置服务。 */
@Service
public class EventConfigService {
  private static final Set<String> EVENT_KINDS =
      Set.of("CLASS_START", "CLASS_END", "MEAL", "LIBRARY_OPEN", "LIBRARY_CLOSE");
  private static final Set<String> TARGET_MODES = Set.of("ABSOLUTE", "DELTA");
  private static final Set<String> DIRECTIONS = Set.of("SUPPLY", "DEMAND");
  private static final Pattern LOCAL_TIME =
      Pattern.compile("^([01][0-9]|2[0-3]):[0-5][0-9]:[0-5][0-9]$");
  private static final Pattern POSITIVE_ID = Pattern.compile("^[1-9][0-9]*$");
  private static final int MAX_NAME_LENGTH = 80;
  private static final int MAX_RATIONALE_LENGTH = 256;
  private static final int MIN_WEEKDAY = 1;
  private static final int MAX_WEEKDAY = 7;
  private static final String CREATE_PATH = "/api/v1/events";
  private static final DateTimeFormatter LOCAL_TIME_FORMAT =
      DateTimeFormatter.ofPattern("HH:mm:ss");

  private final CampusEventMapper events;
  private final EventTargetMapper targets;
  private final StationMapper stations;
  private final StationPolicyMapper policies;
  private final OperationLogMapper operationLogs;
  private final IdempotencyGuard idempotency;
  private final ObjectMapper json;

  public EventConfigService(
      CampusEventMapper events,
      EventTargetMapper targets,
      StationMapper stations,
      StationPolicyMapper policies,
      OperationLogMapper operationLogs,
      ObjectProvider<IdempotencyGuard> idempotencyProvider,
      ObjectMapper json) {
    this.events = events;
    this.targets = targets;
    this.stations = stations;
    this.policies = policies;
    this.operationLogs = operationLogs;
    this.json = json;
    IdempotencyGuard provided = idempotencyProvider.getIfAvailable();
    this.idempotency =
        provided != null ? provided : new IdempotencyGuard(new InMemoryIdempotencyStore(), json);
  }

  public PageResult<EventSummaryView> list(EventsFilter filter, PageRequest page) {
    String kind = filter.kind();
    if (kind != null && !EVENT_KINDS.contains(kind)) {
      throw new ApiException(ErrorCode.INVALID_ARGUMENT, "kind 不是合法的 EventKind");
    }
    long total =
        events.count(new CampusEventQuery(kind, filter.enabled(), filter.stationId(), 0, 1));
    List<CampusEventEntity> slice;
    if (page.sort() == null) {
      long offset = page.offset();
      if (offset > Integer.MAX_VALUE) {
        slice = List.of();
      } else {
        slice =
            events.findPage(
                new CampusEventQuery(
                    kind, filter.enabled(), filter.stationId(), (int) offset, page.size()));
      }
    } else {
      List<CampusEventEntity> all =
          new ArrayList<>(
              events.findPage(
                  new CampusEventQuery(
                      kind, filter.enabled(), filter.stationId(), 0, Integer.MAX_VALUE)));
      all.sort(eventComparator(page.sort()));
      slice = sliceOf(all, page);
    }
    Map<Long, Integer> targetCounts = targetCounts(slice);
    List<EventSummaryView> items =
        slice.stream()
            .map(
                event ->
                    new EventSummaryView(
                        Long.toString(event.id()),
                        event.name(),
                        event.kind(),
                        formatLocalTime(event.localTime()),
                        weekdays(event.weekdays()),
                        event.enabled(),
                        targetCounts.getOrDefault(event.id(), 0),
                        event.version()))
            .toList();
    return PageResult.of(page, total, items);
  }

  public EventDetailView get(long id) {
    CampusEventEntity event = events.findById(id);
    if (event == null) {
      throw new ApiException(ErrorCode.NOT_FOUND, "作息事件不存在");
    }
    return detail(event);
  }

  @Transactional
  public EventDetailView create(
      long adminId, String requestId, String idempotencyKey, CreateCommand command) {
    NormalizedEvent normalized = validateCreateSyntax(command);
    JsonNode body = json.valueToTree(command);
    IdempotencyRecord record =
        idempotency.execute(
            adminId,
            idempotencyKey,
            HttpMethod.POST,
            CREATE_PATH,
            null,
            body,
            () -> Long.toString(insert(adminId, requestId, normalized)));
    return getForShare(parseReference(record.responseReference()));
  }

  @Transactional
  public EventDetailView update(
      long adminId, String requestId, long id, long expectedVersion, UpdateCommand command) {
    List<TargetInput> requestedTargets = command.targets();
    boolean targetsSupplied = requestedTargets != null;
    if (command.name() == null
        && command.kind() == null
        && command.localTime() == null
        && command.weekdays() == null
        && command.enabled() == null
        && !targetsSupplied) {
      throw new ApiException(ErrorCode.INVALID_ARGUMENT, "至少需要修改一个字段");
    }

    String parsedName = command.name() != null ? validateName(command.name()) : null;
    String parsedKind = command.kind() != null ? validateKind(command.kind()) : null;
    LocalTime parsedLocalTime =
        command.localTime() != null ? validateLocalTime(command.localTime()) : null;
    Integer parsedWeekdaysMask = command.weekdays() != null ? toMask(command.weekdays()) : null;
    List<NormalizedTarget> suppliedTargets =
        targetsSupplied ? validateTargetsSyntax(requestedTargets) : null;

    // 按 station ASC -> campus_event 固定加锁顺序，消除并发 create/update 死锁风险。
    List<Long> lockStationIds;
    if (targetsSupplied) {
      lockStationIds =
          suppliedTargets.stream().map(NormalizedTarget::stationId).distinct().sorted().toList();
    } else {
      lockStationIds =
          targets.findByEventIdForShare(id).stream()
              .map(EventTargetEntity::stationId)
              .distinct()
              .sorted()
              .toList();
    }
    Map<Long, StationEntity> lockedStations = lockStationsByIds(lockStationIds);

    CampusEventEntity existing = events.findByIdForUpdate(id);
    if (existing == null) {
      throw new ApiException(ErrorCode.NOT_FOUND, "作息事件不存在");
    }
    IfMatchHeader.requireCurrent(expectedVersion, existing.version());

    String name = parsedName != null ? parsedName : existing.name();
    String kind = parsedKind != null ? parsedKind : existing.kind();
    LocalTime localTime = parsedLocalTime != null ? parsedLocalTime : existing.localTime();
    int weekdaysMask = parsedWeekdaysMask != null ? parsedWeekdaysMask : existing.weekdays();
    boolean enabled = command.enabled() != null ? command.enabled() : existing.enabled();

    List<NormalizedTarget> finalTargets;
    if (targetsSupplied) {
      validateTargetsAgainstStations(suppliedTargets, lockedStations);
      finalTargets = suppliedTargets;
    } else {
      List<EventTargetEntity> existingTargets = targets.findByEventIdForShare(id);
      List<Long> missingStationIds =
          existingTargets.stream()
              .map(EventTargetEntity::stationId)
              .filter(stationId -> !lockedStations.containsKey(stationId))
              .distinct()
              .sorted()
              .toList();
      if (!missingStationIds.isEmpty()) {
        lockedStations.putAll(lockStationsByIds(missingStationIds));
      }
      finalTargets = new ArrayList<>();
      for (EventTargetEntity target : existingTargets) {
        finalTargets.add(
            new NormalizedTarget(
                target.stationId(),
                target.targetMode(),
                target.targetValue(),
                target.direction(),
                target.rationale()));
      }
      validateTargetsAgainstStations(finalTargets, lockedStations);
    }

    if (enabled) {
      ensureNoConflict(finalTargets, localTime, weekdaysMask, id);
    }

    int updated =
        events.updateEvent(
            id,
            command.name() != null ? name : null,
            command.kind() != null ? kind : null,
            command.localTime() != null ? localTime : null,
            command.weekdays() != null ? weekdaysMask : null,
            command.enabled(),
            expectedVersion);
    if (updated == 0) {
      CampusEventEntity current = events.findByIdForShare(id);
      throw new ApiException(
          ErrorCode.VERSION_CONFLICT,
          ErrorCode.VERSION_CONFLICT.message(),
          Map.of("currentVersion", current != null ? current.version() : existing.version()));
    }
    if (targetsSupplied) {
      targets.deleteByEventId(id);
      targets.insertBatch(toTargetEntities(id, finalTargets));
    }
    appendAuditLog(
        adminId,
        requestId,
        "EVENT_UPDATE",
        Map.of(
            "actorType",
            "ADMIN",
            "eventId",
            Long.toString(id),
            "name",
            name,
            "kind",
            kind,
            "enabled",
            enabled,
            "version",
            expectedVersion + 1));
    return getForShare(id);
  }

  private long insert(long adminId, String requestId, NormalizedEvent event) {
    List<Long> stationIds =
        event.targets().stream().map(NormalizedTarget::stationId).distinct().sorted().toList();
    Map<Long, StationEntity> lockedStations = lockStationsByIds(stationIds);
    validateTargetsAgainstStations(event.targets(), lockedStations);
    if (event.enabled()) {
      ensureNoConflict(event.targets(), event.localTime(), event.weekdaysMask(), null);
    }
    long eventId =
        events.insert(
            new CampusEventEntity(
                0L,
                event.name(),
                event.kind(),
                event.localTime(),
                event.weekdaysMask(),
                event.enabled(),
                null,
                null,
                0L));
    targets.insertBatch(toTargetEntities(eventId, event.targets()));
    appendAuditLog(
        adminId,
        requestId,
        "EVENT_CREATE",
        Map.of(
            "actorType",
            "ADMIN",
            "eventId",
            Long.toString(eventId),
            "name",
            event.name(),
            "kind",
            event.kind(),
            "enabled",
            event.enabled()));
    return eventId;
  }

  private EventDetailView getForShare(long id) {
    CampusEventEntity event = events.findByIdForShare(id);
    if (event == null) {
      throw new ApiException(ErrorCode.NOT_FOUND, "作息事件不存在");
    }
    List<TargetView> views =
        targets.findByEventIdForShare(event.id()).stream()
            .map(
                target ->
                    new TargetView(
                        Long.toString(target.stationId()),
                        target.targetMode(),
                        target.targetValue(),
                        target.direction(),
                        target.rationale()))
            .toList();
    return new EventDetailView(
        Long.toString(event.id()),
        event.name(),
        event.kind(),
        formatLocalTime(event.localTime()),
        weekdays(event.weekdays()),
        event.enabled(),
        views,
        event.version());
  }

  private void appendAuditLog(
      long adminId, String requestId, String action, Map<String, Object> detail) {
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
              null,
              null,
              null,
              "MANUAL",
              null,
              null,
              null,
              null,
              null));
    } catch (JsonProcessingException failure) {
      throw new IllegalStateException("无法序列化作息事件配置审计明细", failure);
    }
  }

  private EventDetailView detail(CampusEventEntity event) {
    List<TargetView> views =
        targets.findByEventId(event.id()).stream()
            .map(
                target ->
                    new TargetView(
                        Long.toString(target.stationId()),
                        target.targetMode(),
                        target.targetValue(),
                        target.direction(),
                        target.rationale()))
            .toList();
    return new EventDetailView(
        Long.toString(event.id()),
        event.name(),
        event.kind(),
        formatLocalTime(event.localTime()),
        weekdays(event.weekdays()),
        event.enabled(),
        views,
        event.version());
  }

  private Map<Long, Integer> targetCounts(List<CampusEventEntity> slice) {
    if (slice.isEmpty()) {
      return Map.of();
    }
    List<Long> ids = slice.stream().map(CampusEventEntity::id).toList();
    Map<Long, Integer> counts = new HashMap<>();
    for (EventTargetEntity target : targets.findByEventIds(ids)) {
      counts.merge(target.eventId(), 1, Integer::sum);
    }
    return counts;
  }

  private NormalizedEvent validateCreateSyntax(CreateCommand command) {
    if (command == null) {
      throw new ApiException(ErrorCode.INVALID_ARGUMENT, "请求体不能为空");
    }
    String name = validateName(command.name());
    String kind = validateKind(command.kind());
    LocalTime localTime = validateLocalTime(command.localTime());
    int weekdaysMask = toMask(command.weekdays());
    boolean enabled = command.enabled() == null || command.enabled();
    List<NormalizedTarget> targets = validateTargetsSyntax(command.targets());
    return new NormalizedEvent(name, kind, localTime, weekdaysMask, enabled, targets);
  }

  private static String validateName(String value) {
    if (value == null || value.isBlank() || value.length() > MAX_NAME_LENGTH) {
      throw new ApiException(ErrorCode.INVALID_ARGUMENT, "name 必须为非空白且不超过 80 个字符");
    }
    return value;
  }

  private static String validateKind(String value) {
    if (value == null || !EVENT_KINDS.contains(value)) {
      throw new ApiException(ErrorCode.INVALID_ARGUMENT, "kind 不是合法的 EventKind");
    }
    return value;
  }

  private static LocalTime validateLocalTime(String value) {
    if (value == null || !LOCAL_TIME.matcher(value).matches()) {
      throw new ApiException(ErrorCode.INVALID_ARGUMENT, "localTime 必须为 HH:mm:ss 格式");
    }
    try {
      return LocalTime.parse(value);
    } catch (DateTimeParseException failure) {
      throw new ApiException(ErrorCode.INVALID_ARGUMENT, "localTime 不是合法时间");
    }
  }

  private static int toMask(List<Integer> weekdays) {
    if (weekdays == null || weekdays.isEmpty() || weekdays.size() > MAX_WEEKDAY) {
      throw new ApiException(ErrorCode.INVALID_ARGUMENT, "weekdays 必须包含 1 到 7 个星期值");
    }
    int mask = 0;
    Set<Integer> seen = new HashSet<>();
    for (Integer weekday : weekdays) {
      if (weekday == null || weekday < MIN_WEEKDAY || weekday > MAX_WEEKDAY) {
        throw new ApiException(ErrorCode.INVALID_ARGUMENT, "weekdays 取值必须在 1 到 7 之间");
      }
      if (!seen.add(weekday)) {
        throw new ApiException(ErrorCode.INVALID_ARGUMENT, "weekdays 不能包含重复星期");
      }
      mask |= 1 << (weekday - 1);
    }
    return mask;
  }

  private static List<Integer> weekdays(int mask) {
    List<Integer> result = new ArrayList<>();
    for (int bit = 0; bit < MAX_WEEKDAY; bit++) {
      if ((mask & (1 << bit)) != 0) {
        result.add(bit + 1);
      }
    }
    return result;
  }

  private static String formatLocalTime(LocalTime time) {
    return LOCAL_TIME_FORMAT.format(time);
  }

  private List<NormalizedTarget> validateTargetsSyntax(List<TargetInput> inputs) {
    if (inputs == null || inputs.isEmpty()) {
      throw new ApiException(ErrorCode.INVALID_ARGUMENT, "targets 至少包含一个站点目标");
    }
    Set<Long> stationIds = new HashSet<>();
    List<NormalizedTarget> normalized = new ArrayList<>();
    for (TargetInput input : inputs) {
      if (input == null) {
        throw new ApiException(ErrorCode.INVALID_ARGUMENT, "站点目标不能为空");
      }
      if (input.stationId() == null || !POSITIVE_ID.matcher(input.stationId()).matches()) {
        throw new ApiException(ErrorCode.INVALID_ARGUMENT, "stationId 必须为正整数字符串");
      }
      long stationId;
      try {
        stationId = Long.parseLong(input.stationId());
      } catch (NumberFormatException failure) {
        throw new ApiException(ErrorCode.INVALID_ARGUMENT, "stationId 超出范围");
      }
      if (!stationIds.add(stationId)) {
        throw new ApiException(ErrorCode.INVALID_ARGUMENT, "targets 不能包含重复站点");
      }
      if (input.targetMode() == null || !TARGET_MODES.contains(input.targetMode())) {
        throw new ApiException(ErrorCode.INVALID_ARGUMENT, "targetMode 必须为 ABSOLUTE 或 DELTA");
      }
      if (input.targetValue() == null) {
        throw new ApiException(ErrorCode.INVALID_ARGUMENT, "targetValue 不能为空");
      }
      if (input.direction() == null || !DIRECTIONS.contains(input.direction())) {
        throw new ApiException(ErrorCode.INVALID_ARGUMENT, "direction 必须为 SUPPLY 或 DEMAND");
      }
      if (input.rationale() == null
          || input.rationale().isBlank()
          || input.rationale().length() > MAX_RATIONALE_LENGTH) {
        throw new ApiException(ErrorCode.INVALID_ARGUMENT, "rationale 必须为非空白且不超过 256 个字符");
      }
      normalized.add(
          new NormalizedTarget(
              stationId,
              input.targetMode(),
              input.targetValue(),
              input.direction(),
              input.rationale()));
    }
    return normalized;
  }

  private void validateTargetsAgainstStations(
      List<NormalizedTarget> targets, Map<Long, StationEntity> lockedStations) {
    for (NormalizedTarget target : targets) {
      StationEntity station = lockedStations.get(target.stationId());
      if (station == null) {
        throw new ApiException(ErrorCode.INVALID_ARGUMENT, "目标站点不存在: " + target.stationId());
      }
      long evaluated;
      if ("DELTA".equals(target.targetMode())) {
        StationPolicyEntity policy = policies.findByStationIdForUpdate(target.stationId());
        if (policy == null) {
          throw new ApiException(ErrorCode.INVALID_ARGUMENT, "站点缺少基础目标配置: " + target.stationId());
        }
        evaluated = (long) policy.baseTarget() + target.targetValue();
      } else {
        evaluated = target.targetValue();
      }
      if (evaluated < 0 || evaluated > station.capacity()) {
        throw new ApiException(
            ErrorCode.INVALID_ARGUMENT,
            "站点 "
                + target.stationId()
                + " 的目标求值 "
                + evaluated
                + " 超出容量范围 [0, "
                + station.capacity()
                + "]");
      }
    }
  }

  private Map<Long, StationEntity> lockStationsByIds(List<Long> sortedIds) {
    Map<Long, StationEntity> locked = new HashMap<>();
    if (sortedIds.isEmpty()) {
      return locked;
    }
    for (StationEntity station : stations.findByIdsForUpdate(sortedIds)) {
      locked.put(station.id(), station);
    }
    return locked;
  }

  private void ensureNoConflict(
      List<NormalizedTarget> targets, LocalTime localTime, int weekdaysMask, Long excludeEventId) {
    for (NormalizedTarget target : targets) {
      if (events.countConflicts(target.stationId(), localTime, weekdaysMask, excludeEventId) > 0) {
        throw new ApiException(ErrorCode.RESOURCE_CONFLICT, "同站点同星期同截止时间已存在启用中的作息事件");
      }
    }
  }

  private static List<EventTargetEntity> toTargetEntities(
      long eventId, List<NormalizedTarget> targets) {
    return targets.stream()
        .map(
            target ->
                new EventTargetEntity(
                    0L,
                    eventId,
                    target.stationId(),
                    target.targetMode(),
                    target.targetValue(),
                    target.direction(),
                    target.rationale(),
                    null))
        .toList();
  }

  private static long parseReference(String responseReference) {
    try {
      return Long.parseLong(responseReference);
    } catch (NumberFormatException failure) {
      throw new IllegalStateException("幂等响应引用不是作息事件编号", failure);
    }
  }

  private static List<CampusEventEntity> sliceOf(List<CampusEventEntity> all, PageRequest page) {
    long offset = page.offset();
    if (offset >= all.size()) {
      return List.of();
    }
    int from = (int) offset;
    int to = (int) Math.min(all.size(), offset + page.size());
    return all.subList(from, to);
  }

  private static Comparator<CampusEventEntity> eventComparator(PageRequest.Sort sort) {
    Comparator<CampusEventEntity> primary =
        switch (sort.field()) {
          case "localTime" -> Comparator.comparing(CampusEventEntity::localTime);
          case "createdAt" -> Comparator.comparing(CampusEventEntity::createdAt);
          case "updatedAt" -> Comparator.comparing(CampusEventEntity::updatedAt);
          case "id" -> Comparator.comparingLong(CampusEventEntity::id);
          default -> throw new ApiException(ErrorCode.INVALID_ARGUMENT, "sort 使用了不支持的排序字段");
        };
    if (sort.direction() == PageRequest.Direction.DESC) {
      primary = primary.reversed();
    }
    return primary.thenComparingLong(CampusEventEntity::id);
  }

  private static final class InMemoryIdempotencyStore implements IdempotencyStore {
    private final ConcurrentHashMap<String, IdempotencyRecord> records = new ConcurrentHashMap<>();

    @Override
    public IdempotencyRecord getOrCreate(
        String dedupKey, String payloadHash, Supplier<String> accept) {
      return records.computeIfAbsent(
          dedupKey, key -> new IdempotencyRecord(key, payloadHash, accept.get()));
    }
  }

  public record EventsFilter(String kind, Boolean enabled, Long stationId) {}

  public record TargetInput(
      String stationId,
      String targetMode,
      Integer targetValue,
      String direction,
      String rationale) {}

  public record CreateCommand(
      String name,
      String kind,
      String localTime,
      List<Integer> weekdays,
      Boolean enabled,
      List<TargetInput> targets) {}

  public record UpdateCommand(
      String name,
      String kind,
      String localTime,
      List<Integer> weekdays,
      Boolean enabled,
      List<TargetInput> targets) {}

  public record TargetView(
      String stationId, String targetMode, int targetValue, String direction, String rationale) {}

  public record EventSummaryView(
      String id,
      String name,
      String kind,
      String localTime,
      List<Integer> weekdays,
      boolean enabled,
      int targetCount,
      long version) {}

  public record EventDetailView(
      String id,
      String name,
      String kind,
      String localTime,
      List<Integer> weekdays,
      boolean enabled,
      List<TargetView> targets,
      long version) {}

  private record NormalizedEvent(
      String name,
      String kind,
      LocalTime localTime,
      int weekdaysMask,
      boolean enabled,
      List<NormalizedTarget> targets) {}

  private record NormalizedTarget(
      long stationId, String targetMode, int targetValue, String direction, String rationale) {}
}
