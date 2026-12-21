package cn.campusbike.dispatch.application;

import static java.time.ZoneOffset.UTC;

import cn.campusbike.dispatch.application.BatchExecutionService.ClaimedBatch;
import cn.campusbike.dispatch.application.BatchExecutionService.ExecutionOutcome;
import cn.campusbike.dispatch.persistence.DispatchPlanEntity;
import cn.campusbike.dispatch.persistence.DispatchPlanMapper;
import cn.campusbike.dispatch.persistence.DispatchTripEntity;
import cn.campusbike.dispatch.persistence.DispatchTripMapper;
import cn.campusbike.dispatch.persistence.ExecutionBatchEntity;
import cn.campusbike.dispatch.persistence.ExecutionBatchMapper;
import cn.campusbike.http.ApiException;
import cn.campusbike.http.ErrorCode;
import cn.campusbike.http.IdempotencyGuard;
import cn.campusbike.http.IdempotencyRecord;
import cn.campusbike.http.OperationLogEntity;
import cn.campusbike.http.OperationLogMapper;
import cn.campusbike.simulation.persistence.SimulationRunEntity;
import cn.campusbike.simulation.persistence.SimulationRunMapper;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PreDestroy;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpMethod;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 批次自动退避重试与人工重试服务。
 *
 * <p>自动重试与人工重试共享唯一条件领取（{@code ExecutionBatchMapper.claimRetry}）与总额度上限（首次之外合计最多 3 次，尝试序号仅 0、1、2、3），
 * 确保并发竞争下仅一方领取成功且 {@code retryCount} 仅增加 1。
 */
@Service
public class BatchRetryService {
  private static final Logger LOGGER = LoggerFactory.getLogger(BatchRetryService.class);
  private static final int MAX_RETRIES_AFTER_INITIAL = 3;
  private static final String MANUAL_RETRY_ACTION = "BATCH_MANUAL_RETRY";

  private final SimulationRunMapper runs;
  private final DispatchPlanMapper plans;
  private final DispatchTripMapper trips;
  private final ExecutionBatchMapper batches;
  private final OperationLogMapper logs;
  private final IdempotencyGuard idempotency;
  private final BatchExecutionService executor;
  private final ObjectMapper json;
  private final TransactionTemplate shortTx;
  private final ExecutorService asyncRetryExecutor;

  public BatchRetryService(
      SimulationRunMapper runs,
      DispatchPlanMapper plans,
      DispatchTripMapper trips,
      ExecutionBatchMapper batches,
      OperationLogMapper logs,
      IdempotencyGuard idempotency,
      BatchExecutionService executor,
      ObjectMapper json,
      PlatformTransactionManager transactions) {
    this.runs = runs;
    this.plans = plans;
    this.trips = trips;
    this.batches = batches;
    this.logs = logs;
    this.idempotency = idempotency;
    this.executor = executor;
    this.json = json;
    shortTx = new TransactionTemplate(transactions);
    shortTx.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    asyncRetryExecutor =
        Executors.newSingleThreadExecutor(
            runnable -> {
              Thread thread = new Thread(runnable, "campus-bike-manual-retry");
              thread.setDaemon(true);
              return thread;
            });
  }

  @PreDestroy
  void shutdownAsyncExecutor() {
    asyncRetryExecutor.shutdown();
    try {
      asyncRetryExecutor.awaitTermination(5, TimeUnit.SECONDS);
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
    }
  }

  /** 在 RETRY 阶段与恢复瞬间按真实时间处理到期的 {@code RETRY_WAIT} 批次。 */
  public int processDueRetries(long runId, LocalDateTime simAt, Instant realAt) {
    LocalDateTime realUtc = LocalDateTime.ofInstant(realAt, UTC);
    List<ExecutionBatchEntity> due = batches.findDueRetries(realUtc);
    int claimedCount = 0;
    for (ExecutionBatchEntity candidate : due) {
      DispatchTripEntity trip = trips.findById(candidate.tripId());
      if (trip == null || "BLOCKED".equals(trip.state()) || "CANCELLED".equals(trip.state())) {
        continue;
      }
      DispatchPlanEntity plan = plans.findById(trip.planId());
      if (plan == null || plan.runId() != runId) {
        continue;
      }
      ClaimedBatch claimed = claimRetryBatch(runId, candidate.id(), candidate.version(), false);
      if (claimed == null) {
        continue;
      }
      claimedCount++;
      executor.executeClaimedBatch(
          claimed, simAt, realAt, null, "retry-" + candidate.id() + "-a" + claimed.attemptNo());
    }
    return claimedCount;
  }

  /** 暂停期间仅核实已提交批次流水，不发起新的业务写入。 */
  public void verifyPaused(long runId) {
    executor.verifyPausedProcessingBatches(runId);
  }

  /**
   * HTTP 202 异步受理人工重试：在短事务内原子领取批次为 {@code PROCESSING} 并落盘固定受理记录，提交后交由后台执行器推进； 同键重放始终返回原始受理快照（{@code
   * PROCESSING} 与原尝试序号），不因后续执行或再次重试而变化。
   */
  public AcceptedRetry acceptManualRetry(
      long batchId, long adminId, String requestId, String idempotencyKey, Instant realAt) {
    Objects.requireNonNull(realAt, "realAt");
    String path = "/api/v1/batches/" + batchId + "/retry";
    var holder = new ClaimHolder();

    IdempotencyRecord record =
        shortTx.execute(
            status ->
                idempotency.execute(
                    adminId,
                    idempotencyKey,
                    HttpMethod.POST,
                    path,
                    null,
                    null,
                    () -> claimManualRetryInTx(batchId, adminId, requestId, realAt, holder)));

    if (holder.claimed != null) {
      ClaimedBatch claimed = holder.claimed;
      LocalDateTime simAt = holder.simAt;
      asyncRetryExecutor.submit(
          () -> {
            try {
              executor.executeClaimedBatch(claimed, simAt, realAt, adminId, requestId);
            } catch (RuntimeException failure) {
              LOGGER.error("异步执行人工重试批次失败 batchId={}", claimed.batchId(), failure);
            }
          });
      return new AcceptedRetry(claimed.batchId(), "PROCESSING", claimed.retryCountAfterClaim());
    }

    return loadAcceptedRetry(record.responseReference(), batchId);
  }

  /**
   * 管理员人工重试 {@code RETRY_WAIT} 批次（同步执行版本，供内部服务与同步并发测试调用）。
   *
   * <p>支持 {@code Idempotency-Key} 幂等受理：同键重放返回同次受理结果；成功批次返回 {@code 409/2003}； 额度已耗尽或已失败批次返回 {@code
   * 409/4001}；与自动重试并发冲突时返回 {@code 409/2003}，确保 {@code retryCount} 仅加 1。
   */
  public ExecutionOutcome retryManually(
      long batchId, long adminId, String requestId, String idempotencyKey, Instant realAt) {
    Objects.requireNonNull(realAt, "realAt");
    String path = "/api/v1/batches/" + batchId + "/retry";
    var holder = new ClaimHolder();

    IdempotencyRecord record =
        shortTx.execute(
            status ->
                idempotency.execute(
                    adminId,
                    idempotencyKey,
                    HttpMethod.POST,
                    path,
                    null,
                    null,
                    () -> claimManualRetryInTx(batchId, adminId, requestId, realAt, holder)));

    if (holder.claimed != null) {
      return executor.executeClaimedBatch(holder.claimed, holder.simAt, realAt, adminId, requestId);
    }

    // 幂等重放：返回当前持久化批次状态，不重复执行。
    AcceptedRetry original = loadAcceptedRetry(record.responseReference(), batchId);
    ExecutionBatchEntity current = batches.findById(original.batchId());
    if (current == null) {
      throw new ApiException(ErrorCode.NOT_FOUND, "执行批次不存在");
    }
    DispatchTripEntity trip = trips.findById(current.tripId());
    DispatchPlanEntity plan = trip == null ? null : plans.findById(trip.planId());
    return new ExecutionOutcome(
        current.id(),
        current.state(),
        current.retryCount(),
        current.resultCode(),
        plan == null ? "PENDING" : plan.state());
  }

  private String claimManualRetryInTx(
      long batchId, long adminId, String requestId, Instant realAt, ClaimHolder holder) {
    SimulationRunEntity run = runs.findActiveForUpdate();
    if (run == null) {
      throw new ApiException(ErrorCode.STATE_CONFLICT, "当前没有活动仿真轮次");
    }
    if ("FAULTED".equals(run.clock())) {
      throw new ApiException(ErrorCode.INVARIANT_VIOLATION);
    }
    if (!"RUNNING".equals(run.clock())) {
      throw new ApiException(ErrorCode.STATE_CONFLICT, "仅运行中允许人工重试批次");
    }
    ExecutionBatchEntity batch = batches.findByIdForUpdate(batchId);
    if (batch == null) {
      throw new ApiException(ErrorCode.NOT_FOUND, "执行批次不存在");
    }
    DispatchTripEntity trip = trips.findByIdForUpdate(batch.tripId());
    DispatchPlanEntity plan = trip == null ? null : plans.findByIdForUpdate(trip.planId());
    if (trip == null || plan == null || plan.runId() != run.id()) {
      throw new ApiException(ErrorCode.STATE_CONFLICT, "归档轮次批次只读，禁止重试");
    }
    if ("SUCCESS".equals(batch.state()) || "CANCELLED".equals(batch.state())) {
      throw new ApiException(ErrorCode.STATE_CONFLICT, "已完成或已取消的批次禁止重试");
    }
    if ("FAILED".equals(batch.state()) || batch.retryCount() >= MAX_RETRIES_AFTER_INITIAL) {
      throw new ApiException(ErrorCode.BATCH_NOT_RETRYABLE, "批次重试次数已耗尽，禁止继续重试");
    }
    if ("BLOCKED".equals(trip.state()) || "CANCELLED".equals(trip.state())) {
      throw new ApiException(ErrorCode.STATE_CONFLICT, "趟次已冻结或已取消，禁止重试");
    }
    if (!"RETRY_WAIT".equals(batch.state())) {
      throw new ApiException(ErrorCode.STATE_CONFLICT, "仅等待重试中的批次允许人工重试");
    }
    LocalDateTime realUtc = LocalDateTime.ofInstant(realAt, UTC);
    if (batch.retryAt() != null && realUtc.isBefore(batch.retryAt())) {
      throw new ApiException(ErrorCode.STATE_CONFLICT, "批次尚未到达允许重试时间");
    }
    if (batches.claimRetry(batch.id(), batch.version()) != 1) {
      throw new ApiException(ErrorCode.STATE_CONFLICT, "批次已被其他执行器领取");
    }
    int nextRetryCount = batch.retryCount() + 1;
    holder.claimed =
        new ClaimedBatch(
            run.id(),
            plan.id(),
            trip.id(),
            batch.id(),
            batch.stage(),
            batch.stopNo(),
            batch.stationId(),
            trip.truckId(),
            batch.quantity(),
            nextRetryCount,
            nextRetryCount);
    holder.simAt = run.simAt();
    logs.insert(
        new OperationLogEntity(
            0L,
            adminId,
            requestId,
            MANUAL_RETRY_ACTION,
            "ACCEPTED",
            0,
            run.simAt(),
            json.createObjectNode()
                .put("actorType", "ADMIN")
                .put("batchId", batch.id())
                .put("state", "PROCESSING")
                .put("retryCount", nextRetryCount)
                .put("attemptNo", nextRetryCount)
                .toString(),
            null,
            run.id(),
            null,
            null,
            "MANUAL",
            null,
            batch.stationId(),
            null,
            plan.id(),
            batch.id()));
    return requestId;
  }

  private AcceptedRetry loadAcceptedRetry(String reference, long fallbackBatchId) {
    List<OperationLogEntity> entries = logs.findAllByRequestId(reference);
    for (OperationLogEntity entry : entries) {
      if (MANUAL_RETRY_ACTION.equals(entry.action()) && "ACCEPTED".equals(entry.state())) {
        try {
          JsonNode detail = json.readTree(entry.detail());
          long originalBatchId = detail.path("batchId").asLong(fallbackBatchId);
          int originalRetryCount =
              detail.path("retryCount").asInt(detail.path("attemptNo").asInt(1));
          return new AcceptedRetry(originalBatchId, "PROCESSING", originalRetryCount);
        } catch (JsonProcessingException failure) {
          throw new IllegalStateException("无法解析批次重试受理记录", failure);
        }
      }
    }
    // 兼容历史仅存储数字 batchId 的引用。
    long resolvedBatchId = Long.parseLong(reference);
    ExecutionBatchEntity current = batches.findById(resolvedBatchId);
    if (current == null) {
      throw new ApiException(ErrorCode.NOT_FOUND, "执行批次不存在");
    }
    return new AcceptedRetry(current.id(), "PROCESSING", Math.max(1, current.retryCount()));
  }

  public record AcceptedRetry(long batchId, String state, int retryCount) {}

  private ClaimedBatch claimRetryBatch(
      long runId, long batchId, long expectedVersion, boolean allowPaused) {
    return shortTx.execute(
        status -> {
          SimulationRunEntity run = runs.findActiveForUpdate();
          if (run == null || run.id() != runId || "FAULTED".equals(run.clock())) {
            return null;
          }
          if (!allowPaused
              && !("RUNNING".equals(run.clock())
                  || ("PAUSED".equals(run.clock()) && run.stepTargetSimAt() != null))) {
            return null;
          }
          ExecutionBatchEntity current = batches.findByIdForUpdate(batchId);
          if (current == null
              || !"RETRY_WAIT".equals(current.state())
              || current.retryCount() >= MAX_RETRIES_AFTER_INITIAL
              || current.version() != expectedVersion) {
            return null;
          }
          DispatchTripEntity trip = trips.findByIdForUpdate(current.tripId());
          if (trip == null || "BLOCKED".equals(trip.state()) || "CANCELLED".equals(trip.state())) {
            return null;
          }
          DispatchPlanEntity plan = plans.findByIdForUpdate(trip.planId());
          if (plan == null || plan.runId() != runId) {
            return null;
          }
          if (batches.claimRetry(batchId, expectedVersion) != 1) {
            return null;
          }
          int nextRetryCount = current.retryCount() + 1;
          return new ClaimedBatch(
              runId,
              plan.id(),
              trip.id(),
              batchId,
              current.stage(),
              current.stopNo(),
              current.stationId(),
              trip.truckId(),
              current.quantity(),
              nextRetryCount,
              nextRetryCount);
        });
  }

  private static final class ClaimHolder {
    ClaimedBatch claimed;
    LocalDateTime simAt;
  }
}
