package cn.campusbike.simulation.application;

import static java.time.ZoneOffset.UTC;

import cn.campusbike.campus.domain.ScenarioCatalog;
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
import cn.campusbike.http.OperationLogEntity;
import cn.campusbike.http.OperationLogMapper;
import cn.campusbike.simulation.domain.InventorySource.Snapshot;
import cn.campusbike.simulation.domain.SimulationPhase;
import cn.campusbike.simulation.domain.SimulationState;
import cn.campusbike.simulation.domain.SimulationState.Clock;
import cn.campusbike.simulation.domain.SimulationState.Mode;
import cn.campusbike.simulation.persistence.SimulationRunEntity;
import cn.campusbike.simulation.persistence.SimulationRunMapper;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.time.Instant;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.springframework.http.HttpMethod;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 场景重建与轮次归档服务。
 *
 * <p>遵循架构红线：先在事务外通过 {@link ScenarioBootstrapService#prepareStandardRound(Instant)}
 * 生成确定性初始库存快照，再在短事务内锁定当前轮次、核对 {@code roundId}/{@code configVersion}/{@code
 * transportVersion}、冻结归档原轮次、恢复共享标准配置并切换 {@code active_slot} 到新的 {@code PAUSED} 轮次。
 */
@Service
public class RoundRebuildService {
  private static final int DEFAULT_URGENT_PCT = 10;
  private static final int DEFAULT_TRIGGER_PCT = 20;
  private static final int DEFAULT_CLEAR_PCT = 40;
  private static final int DEFAULT_COOLDOWN_MINUTES = 10;
  private static final String REBUILD_ACTION = "SIMULATION_REBUILD";

  private final ScenarioCatalog catalog;
  private final ScenarioBootstrapService bootstrap;
  private final TransportVersionCalculator transportVersions;
  private final SimulationRunMapper runs;
  private final StationMapper stations;
  private final StationPolicyMapper policies;
  private final CampusEventMapper events;
  private final EventTargetMapper eventTargets;
  private final OperationLogMapper logs;
  private final IdempotencyGuard idempotency;
  private final ObjectMapper json;
  private final TransactionTemplate shortTx;

  public RoundRebuildService(
      ScenarioCatalog catalog,
      ScenarioBootstrapService bootstrap,
      TransportVersionCalculator transportVersions,
      SimulationRunMapper runs,
      StationMapper stations,
      StationPolicyMapper policies,
      CampusEventMapper events,
      EventTargetMapper eventTargets,
      OperationLogMapper logs,
      IdempotencyGuard idempotency,
      ObjectMapper json,
      PlatformTransactionManager transactions) {
    this.catalog = catalog;
    this.bootstrap = bootstrap;
    this.transportVersions = transportVersions;
    this.runs = runs;
    this.stations = stations;
    this.policies = policies;
    this.events = events;
    this.eventTargets = eventTargets;
    this.logs = logs;
    this.idempotency = idempotency;
    this.json = json;
    this.shortTx = new TransactionTemplate(transactions);
    this.shortTx.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
  }

  /**
   * 校验在途摘要并重建新仿真轮次。
   *
   * <p>必须在事务外调用；同管理员同 {@code Idempotency-Key} 同参数重放直接返回同一新建轮次，异参返回 {@code 409/2002}。
   */
  public SimulationState rebuild(long expectedConfigVersion, RebuildCommand command) {
    if (TransactionSynchronizationManager.isActualTransactionActive()) {
      throw new IllegalStateException("场景重建必须在调用方事务之外执行，确保起点快照计算不占用数据库锁");
    }
    validateCommand(command);

    Instant effectiveStartAt =
        command.startAt() != null
            ? command.startAt()
            : OffsetDateTime.parse(catalog.defaultStartAt()).toInstant();
    // 事务外生成独立起点快照，不占用任何数据库行锁。
    Snapshot prepared;
    try {
      prepared = bootstrap.prepareStandardRound(effectiveStartAt);
    } catch (IllegalArgumentException failure) {
      throw new ApiException(ErrorCode.INVALID_ARGUMENT, failure.getMessage());
    }

    ObjectNode payload =
        json.createObjectNode()
            .put("roundId", command.roundId())
            .put("transportVersion", command.transportVersion())
            .put("scenarioVersion", command.scenarioVersion())
            .put("confirmed", command.confirmed());
    if (command.startAt() != null) {
      payload.put("startAt", command.startAt().toString());
    } else {
      payload.putNull("startAt");
    }

    String newRoundIdText =
        shortTx.execute(
            status ->
                idempotency
                    .execute(
                        command.adminId(),
                        command.idempotencyKey(),
                        HttpMethod.POST,
                        "/api/v1/simulation/rounds",
                        expectedConfigVersion,
                        payload,
                        () -> executeRebuildInTx(expectedConfigVersion, command, prepared))
                    .responseReference());

    long newRoundId = Long.parseLong(newRoundIdText);
    SimulationRunEntity created = runs.findById(newRoundId);
    if (created == null) {
      throw new IllegalStateException("重建轮次不存在: " + newRoundId);
    }
    return stateOf(created);
  }

  private String executeRebuildInTx(
      long expectedConfigVersion, RebuildCommand command, Snapshot prepared) {
    SimulationRunEntity active = runs.findActiveForUpdate();
    if (active == null) {
      throw new ApiException(ErrorCode.SERVICE_NOT_READY, "当前无活动仿真轮次");
    }
    if (active.id() != command.roundId()) {
      throw new ApiException(ErrorCode.STATE_CONFLICT, "当前活动轮次已变更，请重新读取首页摘要");
    }
    if (active.configVersion() != expectedConfigVersion) {
      throw new ApiException(
          ErrorCode.VERSION_CONFLICT,
          ErrorCode.VERSION_CONFLICT.message(),
          Map.of("currentVersion", active.configVersion()));
    }
    TransportVersionCalculator.TransportSnapshot currentTransport =
        transportVersions.snapshot(active.id());
    if (!currentTransport.transportVersion().equals(command.transportVersion())) {
      throw new ApiException(
          ErrorCode.RESOURCE_CONFLICT,
          "在途趟次、载货、预留或冻结状态已变化，请重新核对在途摘要后再确认重建",
          Map.of("currentTransportVersion", currentTransport.transportVersion()));
    }

    // 先按 station.id 升序加锁，与 EventConfigService / StationConfigService 串行化，防止冻结快照与恢复之间漏掉已提交配置。
    Map<Long, StationEntity> lockedStations = lockStandardStationsInOrder();
    String frozenSnapshot = buildFrozenArchiveSnapshot(active);
    if (runs.archiveActive(active.id(), frozenSnapshot, active.version()) != 1) {
      throw new ApiException(ErrorCode.VERSION_CONFLICT, "轮次状态已变更，请重试");
    }

    // 归档旧轮次已冻结原配置快照，恢复共享站点、阈值策略与标准作息事件供新轮次使用。
    restoreStandardCampusConfig(lockedStations);

    long newRoundId = bootstrap.initializeStandardRound(prepared);
    SimulationRunEntity created = runs.findById(newRoundId);

    ObjectNode detail =
        json.createObjectNode()
            .put("actorType", "ADMIN")
            .put("archivedRoundId", active.id())
            .put("newRoundId", newRoundId)
            .put("scenarioVersion", command.scenarioVersion())
            .put("startAt", prepared.startAt().toString())
            .put("archivedTransportVersion", currentTransport.transportVersion())
            .put("archivedActiveTrips", currentTransport.activeTrips())
            .put("archivedBlockedTrips", currentTransport.blockedTrips())
            .put("archivedInTransitBikes", currentTransport.inTransitBikes())
            .put("archivedBlockedBikes", currentTransport.blockedBikes())
            .put("archivedActiveReservations", currentTransport.activeReservations());

    logs.insert(
        new OperationLogEntity(
            0L,
            command.adminId(),
            command.requestId(),
            REBUILD_ACTION,
            "SUCCEEDED",
            0,
            created.simAt(),
            detail.toString(),
            null,
            newRoundId,
            null,
            null,
            "MANUAL",
            null,
            null,
            null,
            null,
            null));
    return Long.toString(newRoundId);
  }

  private String buildFrozenArchiveSnapshot(SimulationRunEntity active) {
    ObjectNode frozen = bootstrap.captureConfigSnapshot();
    JsonNode previous = readJson(active.sceneSnapshot());
    if (previous != null) {
      if (previous.has("catalog")) {
        frozen.set("catalog", previous.get("catalog"));
      }
      if (previous.has("initialOnHandByStationCode")) {
        frozen.set("initialOnHandByStationCode", previous.get("initialOnHandByStationCode"));
      }
    }
    return frozen.toString();
  }

  private Map<Long, StationEntity> lockStandardStationsInOrder() {
    List<Long> allStationIds =
        catalog.stations().stream()
            .map(s -> stations.findByCode(s.code()))
            .filter(Objects::nonNull)
            .map(StationEntity::id)
            .sorted()
            .toList();
    Map<Long, StationEntity> lockedById = new HashMap<>();
    if (!allStationIds.isEmpty()) {
      for (StationEntity entity : stations.findByIdsForUpdate(allStationIds)) {
        lockedById.put(entity.id(), entity);
      }
    }
    return lockedById;
  }

  private void restoreStandardCampusConfig(Map<Long, StationEntity> lockedById) {
    Map<String, Long> stationIdByCode = new HashMap<>();
    for (ScenarioCatalog.Station spec : catalog.stations()) {
      StationEntity existing = stations.findByCode(spec.code());
      if (existing == null) {
        throw new IllegalStateException("标准场景站点缺失: " + spec.code());
      }
      StationEntity locked = lockedById.getOrDefault(existing.id(), existing);
      stationIdByCode.put(spec.code(), locked.id());
      if (!locked.name().equals(spec.name()) || locked.capacity() != spec.capacity()) {
        if (stations.updateDetails(locked.id(), spec.name(), spec.capacity(), locked.version())
            != 1) {
          throw new ApiException(ErrorCode.VERSION_CONFLICT, "重建期间站点配置并发变更");
        }
      }
      StationPolicyEntity policy = policies.findByStationIdForUpdate(locked.id());
      if (policy != null
          && (policy.baseTarget() != spec.baseTarget()
              || policy.urgentPct() != DEFAULT_URGENT_PCT
              || policy.triggerPct() != DEFAULT_TRIGGER_PCT
              || policy.clearPct() != DEFAULT_CLEAR_PCT
              || policy.cooldownMinutes() != DEFAULT_COOLDOWN_MINUTES)) {
        if (policies.updatePolicy(
                locked.id(),
                spec.baseTarget(),
                DEFAULT_URGENT_PCT,
                DEFAULT_TRIGGER_PCT,
                DEFAULT_CLEAR_PCT,
                DEFAULT_COOLDOWN_MINUTES,
                policy.version())
            != 1) {
          throw new ApiException(ErrorCode.VERSION_CONFLICT, "重建期间站点策略并发变更");
        }
      }
    }

    // 保留所有历史事件主键（避免破坏 ON DELETE RESTRICT），将非标准事件停用，并恢复标准事件配置。
    List<CampusEventEntity> existingEvents =
        events.findPage(new CampusEventQuery(null, null, null, 0, Integer.MAX_VALUE));
    Map<String, CampusEventEntity> matchedByStandardKey = new HashMap<>();
    for (CampusEventEntity existing : existingEvents) {
      CampusEventEntity locked = events.findByIdForUpdate(existing.id());
      if (locked == null) {
        continue;
      }
      String key = locked.name() + "|" + locked.kind();
      if (isStandardEventKey(key) && !matchedByStandardKey.containsKey(key)) {
        matchedByStandardKey.put(key, locked);
      } else if (locked.enabled()) {
        events.updateEvent(locked.id(), null, null, null, null, false, locked.version());
      }
    }

    for (ScenarioCatalog.CampusEvent spec : catalog.events()) {
      int weekdays =
          spec.weekdays().stream().mapToInt(day -> 1 << (day - 1)).reduce(0, (a, b) -> a | b);
      LocalTime deadline = LocalTime.parse(spec.deadlineLocalTime());
      String key = spec.name() + "|" + spec.kind();
      CampusEventEntity existing = matchedByStandardKey.get(key);
      long eventId;
      if (existing != null) {
        eventId = existing.id();
        events.updateEvent(
            existing.id(), spec.name(), spec.kind(), deadline, weekdays, true, existing.version());
        eventTargets.deleteByEventId(eventId);
      } else {
        eventId =
            events.insert(
                new CampusEventEntity(
                    0L, spec.name(), spec.kind(), deadline, weekdays, true, null, null, 0L));
      }
      eventTargets.insertBatch(
          spec.targets().stream()
              .map(
                  target ->
                      new EventTargetEntity(
                          0L,
                          eventId,
                          stationIdByCode.get(target.stationCode()),
                          target.targetMode(),
                          target.targetValue(),
                          target.direction(),
                          target.rationale(),
                          null))
              .toList());
    }
  }

  private boolean isStandardEventKey(String key) {
    for (ScenarioCatalog.CampusEvent spec : catalog.events()) {
      if ((spec.name() + "|" + spec.kind()).equals(key)) {
        return true;
      }
    }
    return false;
  }

  private void validateCommand(RebuildCommand command) {
    if (command == null
        || command.roundId() <= 0
        || command.transportVersion() == null
        || command.transportVersion().isBlank()
        || command.transportVersion().length() > 128
        || command.scenarioVersion() == null
        || command.scenarioVersion().isBlank()
        || command.scenarioVersion().length() > 64
        || command.requestId() == null
        || command.requestId().isBlank()
        || command.requestId().length() > 64) {
      throw new ApiException(ErrorCode.INVALID_ARGUMENT, "场景重建参数无效");
    }
    if (!command.confirmed()) {
      throw new ApiException(ErrorCode.INVALID_ARGUMENT, "重建场景前必须确认在途摘要与旧轮次归档影响");
    }
    if (!ScenarioCatalog.STANDARD_SCENARIO_VERSION.equals(command.scenarioVersion())) {
      throw new ApiException(
          ErrorCode.INVALID_ARGUMENT, "仅支持重建标准场景 " + ScenarioCatalog.STANDARD_SCENARIO_VERSION);
    }
    if (command.startAt() != null
        && !command.startAt().equals(command.startAt().truncatedTo(ChronoUnit.MINUTES))) {
      throw new ApiException(ErrorCode.INVALID_ARGUMENT, "仿真起点必须为整分钟");
    }
  }

  private JsonNode readJson(String raw) {
    if (raw == null || raw.isBlank()) {
      return null;
    }
    try {
      return json.readTree(raw);
    } catch (JsonProcessingException ignored) {
      return null;
    }
  }

  private static SimulationState stateOf(SimulationRunEntity run) {
    return new SimulationState(
        run.id(),
        run.sceneVersion(),
        run.seed(),
        Clock.valueOf(run.clock()),
        Mode.valueOf(run.mode()),
        run.modeEpoch(),
        run.simAt().toInstant(UTC),
        run.startAt().toInstant(UTC),
        run.speed(),
        run.tickSeconds(),
        run.cursorNo(),
        SimulationPhase.valueOf(run.phase()),
        run.configVersion(),
        run.stepTargetSimAt() == null ? null : run.stepTargetSimAt().toInstant(UTC),
        run.lastCode());
  }

  public record RebuildCommand(
      long roundId,
      String transportVersion,
      String scenarioVersion,
      Instant startAt,
      boolean confirmed,
      long adminId,
      String requestId,
      String idempotencyKey) {}
}
