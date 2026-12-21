package cn.campusbike.campus.application;

import cn.campusbike.campus.domain.ScenarioCatalog;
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
import cn.campusbike.inventory.persistence.DispatchTruckEntity;
import cn.campusbike.inventory.persistence.DispatchTruckMapper;
import cn.campusbike.inventory.persistence.DispatchTruckQuery;
import cn.campusbike.simulation.persistence.SimulationRunEntity;
import cn.campusbike.simulation.persistence.SimulationRunMapper;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpMethod;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 调度车队状态与配置服务。 */
@Service
public class TruckConfigService {
  private static final Set<String> TRUCK_STATES =
      Set.of("IDLE", "TO_PICKUP", "LOADING", "IN_TRANSIT", "UNLOADING", "BLOCKED");
  private static final Pattern CODE = Pattern.compile("^[A-Za-z0-9_-]+$");
  private static final int MAX_CODE_LENGTH = 16;
  private static final int MAX_AREA_LENGTH = 32;
  private static final int MAX_NODE_CODE_LENGTH = 32;
  private static final int MIN_CAPACITY = 1;
  private static final int MAX_CAPACITY = 30;
  private static final int DEFAULT_CAPACITY = 20;
  private static final String CREATE_PATH = "/api/v1/trucks";
  private static final DateTimeFormatter OFFSET_TIME = DateTimeFormatter.ISO_OFFSET_DATE_TIME;

  private final DispatchTruckMapper trucks;
  private final SimulationRunMapper runs;
  private final OperationLogMapper operationLogs;
  private final IdempotencyGuard idempotency;
  private final ObjectMapper json;
  private final Set<String> nodeCodes;

  public TruckConfigService(
      DispatchTruckMapper trucks,
      SimulationRunMapper runs,
      OperationLogMapper operationLogs,
      ScenarioCatalog catalog,
      ObjectProvider<IdempotencyGuard> idempotencyProvider,
      ObjectMapper json) {
    this.trucks = trucks;
    this.runs = runs;
    this.operationLogs = operationLogs;
    this.json = json;
    this.nodeCodes = collectNodeCodes(catalog);
    IdempotencyGuard provided = idempotencyProvider.getIfAvailable();
    this.idempotency =
        provided != null ? provided : new IdempotencyGuard(new InMemoryIdempotencyStore(), json);
  }

  public PageResult<TruckView> list(TrucksFilter filter, PageRequest page) {
    if (filter.state() != null && !TRUCK_STATES.contains(filter.state())) {
      throw new ApiException(ErrorCode.INVALID_ARGUMENT, "state 不是合法的 TruckState");
    }
    if (filter.area() != null) {
      if (filter.area().length() > MAX_AREA_LENGTH) {
        throw new ApiException(ErrorCode.INVALID_ARGUMENT, "area 长度不能超过 32");
      }
      if (!isPrintableAscii(filter.area())) {
        return PageResult.of(page, 0, List.of());
      }
    }
    Long runId = filter.roundId();
    if (runId == null) {
      SimulationRunEntity active = runs.findActive();
      if (active == null) {
        return PageResult.of(page, 0, List.of());
      }
      runId = active.id();
    }
    long total =
        trucks.count(
            new DispatchTruckQuery(runId, filter.area(), filter.enabled(), filter.state(), 0, 1));
    List<DispatchTruckEntity> slice;
    if (page.sort() == null) {
      long offset = page.offset();
      if (offset > Integer.MAX_VALUE) {
        slice = List.of();
      } else {
        slice =
            trucks.findPage(
                new DispatchTruckQuery(
                    runId,
                    filter.area(),
                    filter.enabled(),
                    filter.state(),
                    (int) offset,
                    page.size()));
      }
    } else {
      List<DispatchTruckEntity> all =
          new ArrayList<>(
              trucks.findPage(
                  new DispatchTruckQuery(
                      runId,
                      filter.area(),
                      filter.enabled(),
                      filter.state(),
                      0,
                      Integer.MAX_VALUE)));
      all.sort(truckComparator(page.sort()));
      slice = sliceOf(all, page);
    }
    return PageResult.of(page, total, slice.stream().map(TruckConfigService::view).toList());
  }

  @Transactional
  public TruckView create(
      long adminId, String requestId, String idempotencyKey, CreateCommand command) {
    NormalizedTruck normalized = validateCreate(command);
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
  public TruckView update(
      long adminId, String requestId, long id, long expectedVersion, UpdateCommand command) {
    validateUpdate(command);
    SimulationRunEntity active = runs.findActiveForUpdate();
    DispatchTruckEntity locked = trucks.findByIdForUpdate(id);
    if (locked == null) {
      throw new ApiException(ErrorCode.NOT_FOUND, "调度车不存在");
    }
    if (active == null || active.id() != locked.runId()) {
      throw new ApiException(ErrorCode.STATE_CONFLICT, "归档轮次的调度车只读，禁止修改配置");
    }
    IfMatchHeader.requireCurrent(expectedVersion, locked.version());
    if (!"IDLE".equals(locked.state()) || locked.cargo() != 0) {
      throw new ApiException(ErrorCode.STATE_CONFLICT, "仅空闲且空载的调度车允许修改配置");
    }

    int capacity = command.capacitySpecified() ? command.capacity() : locked.capacity();
    String area = command.areaSpecified() ? command.area() : locked.area();
    boolean enabled = command.enabledSpecified() ? command.enabled() : locked.enabled();
    if (locked.enabled() && !enabled && trucks.countEnabledByRunIdForShare(locked.runId()) <= 1) {
      throw new ApiException(ErrorCode.STATE_CONFLICT, "不能停用最后一辆已启用的调度车");
    }

    int updated = trucks.updateConfig(id, area, capacity, enabled, expectedVersion);
    if (updated == 0) {
      DispatchTruckEntity current = trucks.findByIdForShare(id);
      throw new ApiException(
          ErrorCode.VERSION_CONFLICT,
          ErrorCode.VERSION_CONFLICT.message(),
          Map.of("currentVersion", current != null ? current.version() : locked.version()));
    }
    Map<String, Object> detail = new LinkedHashMap<>();
    detail.put("actorType", "ADMIN");
    detail.put("truckId", Long.toString(id));
    detail.put("code", locked.code());
    detail.put("area", area);
    detail.put("capacity", capacity);
    detail.put("enabled", enabled);
    detail.put("version", expectedVersion + 1);
    appendAuditLog(adminId, requestId, locked.runId(), "TRUCK_UPDATE", detail);
    return getForShare(id);
  }

  private TruckView getForShare(long id) {
    DispatchTruckEntity truck = trucks.findByIdForShare(id);
    if (truck == null) {
      throw new ApiException(ErrorCode.NOT_FOUND, "调度车不存在");
    }
    return view(truck);
  }

  private long insert(long adminId, String requestId, NormalizedTruck truck) {
    SimulationRunEntity active = runs.findActiveForUpdate();
    if (active == null) {
      throw new ApiException(ErrorCode.STATE_CONFLICT, "当前没有活动的仿真轮次");
    }
    if (trucks.countByRunIdAndCodeForShare(active.id(), truck.code()) > 0) {
      throw new ApiException(ErrorCode.RESOURCE_CONFLICT, "当前轮次已存在相同车号");
    }
    long truckId;
    try {
      truckId =
          trucks.insert(
              new DispatchTruckEntity(
                  0L,
                  active.id(),
                  truck.code(),
                  truck.area(),
                  truck.capacity(),
                  true,
                  "IDLE",
                  truck.nodeCode(),
                  0,
                  active.simAt(),
                  null,
                  null,
                  0L));
    } catch (DuplicateKeyException failure) {
      throw new ApiException(ErrorCode.RESOURCE_CONFLICT, "当前轮次已存在相同车号");
    }
    Map<String, Object> detail = new LinkedHashMap<>();
    detail.put("actorType", "ADMIN");
    detail.put("truckId", Long.toString(truckId));
    detail.put("code", truck.code());
    detail.put("area", truck.area());
    detail.put("capacity", truck.capacity());
    detail.put("nodeCode", truck.nodeCode());
    appendAuditLog(adminId, requestId, active.id(), "TRUCK_CREATE", detail);
    return truckId;
  }

  private void appendAuditLog(
      long adminId, String requestId, long runId, String action, Map<String, Object> detail) {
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
              "MANUAL",
              null,
              null,
              null,
              null,
              null));
    } catch (JsonProcessingException failure) {
      throw new IllegalStateException("无法序列化调度车配置审计明细", failure);
    }
  }

  private NormalizedTruck validateCreate(CreateCommand command) {
    if (command == null) {
      throw new ApiException(ErrorCode.INVALID_ARGUMENT, "请求体不能为空");
    }
    if (command.code() == null
        || command.code().length() > MAX_CODE_LENGTH
        || !CODE.matcher(command.code()).matches()) {
      throw new ApiException(ErrorCode.INVALID_ARGUMENT, "code 必须为 1 到 16 位字母、数字、下划线或连字符");
    }
    if (command.nodeCode() == null
        || command.nodeCode().isBlank()
        || command.nodeCode().length() > MAX_NODE_CODE_LENGTH) {
      throw new ApiException(ErrorCode.INVALID_ARGUMENT, "nodeCode 必须为非空白且不超过 32 个字符");
    }
    if (!nodeCodes.contains(command.nodeCode())) {
      throw new ApiException(ErrorCode.INVALID_ARGUMENT, "nodeCode 不在标准场景路网节点中");
    }
    String area = command.area();
    if (area != null) {
      validateArea(area);
    }
    int capacity = command.capacity() == null ? DEFAULT_CAPACITY : command.capacity();
    validateCapacity(capacity);
    return new NormalizedTruck(command.code(), command.nodeCode(), area, capacity);
  }

  private static void validateUpdate(UpdateCommand command) {
    if (command == null
        || (!command.capacitySpecified()
            && !command.areaSpecified()
            && !command.enabledSpecified())) {
      throw new ApiException(ErrorCode.INVALID_ARGUMENT, "至少需要修改一个字段");
    }
    if (command.capacitySpecified()) {
      if (command.capacity() == null) {
        throw new ApiException(ErrorCode.INVALID_ARGUMENT, "capacity 不能为空");
      }
      validateCapacity(command.capacity());
    }
    if (command.areaSpecified() && command.area() != null) {
      validateArea(command.area());
    }
    if (command.enabledSpecified() && command.enabled() == null) {
      throw new ApiException(ErrorCode.INVALID_ARGUMENT, "enabled 不能为空");
    }
  }

  private static void validateCapacity(int capacity) {
    if (capacity < MIN_CAPACITY || capacity > MAX_CAPACITY) {
      throw new ApiException(ErrorCode.INVALID_ARGUMENT, "capacity 必须在 1 到 30 之间");
    }
  }

  private static void validateArea(String area) {
    if (area.isBlank() || area.length() > MAX_AREA_LENGTH || !isPrintableAscii(area)) {
      throw new ApiException(ErrorCode.INVALID_ARGUMENT, "area 必须为 1 到 32 位可见 ASCII 字符");
    }
  }

  private static boolean isPrintableAscii(String value) {
    return value.chars().allMatch(c -> c >= 33 && c <= 126);
  }

  private static TruckView view(DispatchTruckEntity truck) {
    return new TruckView(
        Long.toString(truck.id()),
        Long.toString(truck.runId()),
        truck.code(),
        truck.area(),
        truck.capacity(),
        truck.enabled(),
        truck.state(),
        truck.nodeCode(),
        truck.cargo(),
        formatSimTime(truck.availableAt()),
        null,
        truck.version());
  }

  private static String formatSimTime(LocalDateTime value) {
    return OFFSET_TIME.format(value.atOffset(ZoneOffset.UTC));
  }

  private static long parseReference(String responseReference) {
    try {
      return Long.parseLong(responseReference);
    } catch (NumberFormatException failure) {
      throw new IllegalStateException("幂等响应引用不是调度车编号", failure);
    }
  }

  private static Set<String> collectNodeCodes(ScenarioCatalog catalog) {
    Set<String> codes = new HashSet<>();
    catalog.junctions().forEach(junction -> codes.add(junction.code()));
    catalog.stations().forEach(station -> codes.add(station.code()));
    catalog.buildings().forEach(building -> codes.add(building.code()));
    catalog.depots().forEach(depot -> codes.add(depot.code()));
    return Set.copyOf(codes);
  }

  private static List<DispatchTruckEntity> sliceOf(
      List<DispatchTruckEntity> all, PageRequest page) {
    long offset = page.offset();
    if (offset >= all.size()) {
      return List.of();
    }
    int from = (int) offset;
    int to = (int) Math.min(all.size(), offset + page.size());
    return all.subList(from, to);
  }

  private static Comparator<DispatchTruckEntity> truckComparator(PageRequest.Sort sort) {
    Comparator<DispatchTruckEntity> primary =
        switch (sort.field()) {
          case "code" -> Comparator.comparing(DispatchTruckEntity::code);
          case "area" ->
              Comparator.comparing(
                  DispatchTruckEntity::area, Comparator.nullsLast(Comparator.naturalOrder()));
          case "capacity" -> Comparator.comparingInt(DispatchTruckEntity::capacity);
          case "enabled" -> Comparator.comparing(DispatchTruckEntity::enabled);
          case "state" -> Comparator.comparing(DispatchTruckEntity::state);
          case "cargo" -> Comparator.comparingInt(DispatchTruckEntity::cargo);
          case "availableAt" -> Comparator.comparing(DispatchTruckEntity::availableAt);
          case "createdAt" -> Comparator.comparing(DispatchTruckEntity::createdAt);
          case "updatedAt" -> Comparator.comparing(DispatchTruckEntity::updatedAt);
          case "id" -> Comparator.comparingLong(DispatchTruckEntity::id);
          default -> throw new ApiException(ErrorCode.INVALID_ARGUMENT, "sort 使用了不支持的排序字段");
        };
    if (sort.direction() == PageRequest.Direction.DESC) {
      primary = primary.reversed();
    }
    return primary.thenComparingLong(DispatchTruckEntity::id);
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

  public record TrucksFilter(String area, Boolean enabled, String state, Long roundId) {}

  public record CreateCommand(String code, String nodeCode, String area, Integer capacity) {}

  public record UpdateCommand(
      boolean capacitySpecified,
      Integer capacity,
      boolean areaSpecified,
      String area,
      boolean enabledSpecified,
      Boolean enabled) {}

  public record TruckView(
      String id,
      String roundId,
      String code,
      String area,
      int capacity,
      boolean enabled,
      String state,
      String nodeCode,
      int cargo,
      String availableAt,
      @JsonInclude(JsonInclude.Include.NON_NULL) String activeTripId,
      long version) {}

  private record NormalizedTruck(String code, String nodeCode, String area, int capacity) {}
}
