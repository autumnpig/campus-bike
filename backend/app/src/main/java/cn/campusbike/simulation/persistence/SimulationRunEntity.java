package cn.campusbike.simulation.persistence;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/** {@code simulation_run} 表持久化实体。 */
public record SimulationRunEntity(
    long id,
    Integer activeSlot,
    String clock,
    String mode,
    long modeEpoch,
    LocalDateTime simAt,
    BigDecimal speed,
    int tickSeconds,
    long seed,
    String sceneVersion,
    LocalDateTime startAt,
    String sceneSnapshot,
    long cursorNo,
    String phase,
    long configVersion,
    LocalDateTime stepTargetSimAt,
    String stepRequestId,
    int lastCode,
    LocalDateTime createdAt,
    LocalDateTime updatedAt,
    long version) {}
