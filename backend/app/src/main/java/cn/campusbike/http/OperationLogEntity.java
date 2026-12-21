package cn.campusbike.http;

import java.time.LocalDateTime;

/**
 * {@code operation_log} 表持久化实体，覆盖 V3 基础列与 V7 扩展列，只追加不修改。
 *
 * <p>{@code detail} 保留原始 JSON 文本，由持久化层原样写入；业务列含义见 {@code docs/DATABASE.md} 4.17。
 */
public record OperationLogEntity(
    long id,
    Long adminId,
    String requestId,
    String action,
    String state,
    int resultCode,
    LocalDateTime simAt,
    String detail,
    LocalDateTime createdAt,
    Long runId,
    String dedupKey,
    String payloadHash,
    String source,
    String reason,
    Long stationId,
    Long taskId,
    Long planId,
    Long batchId) {}
