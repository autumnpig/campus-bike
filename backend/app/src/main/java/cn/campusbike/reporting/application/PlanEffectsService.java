package cn.campusbike.reporting.application;

import cn.campusbike.dispatch.persistence.DispatchPlanEntity;
import cn.campusbike.dispatch.persistence.DispatchPlanMapper;
import cn.campusbike.dispatch.persistence.DispatchTripEntity;
import cn.campusbike.dispatch.persistence.DispatchTripMapper;
import cn.campusbike.http.ApiException;
import cn.campusbike.http.ErrorCode;
import cn.campusbike.reporting.persistence.PlanMovementSummary;
import cn.campusbike.reporting.persistence.ReportingQueryMapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 方案效果四项归因只读对比。
 *
 * <p>基线取认领时写入 {@code dispatch_plan.snapshot.stations[]} 的逐站实物、目标、缺口与流水位置，终态取结算时写入的 {@code
 * finalStations[]}、{@code finalAt} 与 {@code throughMovementId}。逐站以该站自己的 {@code afterMovementId}
 * 为左开边界调用 {@link
 * ReportingQueryMapper#summarizePlanStationMovements}，把本方案装卸、其他方案装卸与自然骑行分开，避免遗漏需求生成到认领之间的自然流动。
 */
@Service
public class PlanEffectsService {
  private static final Set<String> SETTLED_STATES = Set.of("SUCCESS", "PARTIAL_SUCCESS", "FAILED");

  private final DispatchPlanMapper plans;
  private final DispatchTripMapper trips;
  private final ReportingQueryMapper reporting;
  private final ObjectMapper json;

  public PlanEffectsService(
      DispatchPlanMapper plans,
      DispatchTripMapper trips,
      ReportingQueryMapper reporting,
      ObjectMapper json) {
    this.plans = plans;
    this.trips = trips;
    this.reporting = reporting;
    this.json = json;
  }

  /** 读取已结算方案的四项指标与逐站归因；未结算或缺少结算快照返回 2003。 */
  @Transactional(readOnly = true)
  public PlanEffectsView effects(long planId) {
    DispatchPlanEntity plan = plans.findById(planId);
    if (plan == null) {
      throw new ApiException(ErrorCode.NOT_FOUND, "方案不存在");
    }
    JsonNode root = readSnapshot(plan.snapshot());
    JsonNode baselineStations = root.path("stations");
    JsonNode finalStations = root.path("finalStations");
    if (!SETTLED_STATES.contains(plan.state())
        || !baselineStations.isArray()
        || !finalStations.isArray()
        || !root.hasNonNull("baselineAt")
        || !root.hasNonNull("finalAt")
        || !root.hasNonNull("throughMovementId")) {
      throw new ApiException(ErrorCode.STATE_CONFLICT, "方案尚未结算，无法生成效果归因");
    }

    long throughMovementId = root.path("throughMovementId").asLong();
    String baselineAt = root.path("baselineAt").asText();
    String finalAt = root.path("finalAt").asText();
    Map<Long, JsonNode> finalByStation = new HashMap<>();
    for (JsonNode node : finalStations) {
      finalByStation.put(node.path("stationId").asLong(), node);
    }

    List<JsonNode> baselineSorted = new ArrayList<>();
    for (JsonNode node : baselineStations) {
      baselineSorted.add(node);
    }
    baselineSorted.sort(Comparator.comparingLong(node -> node.path("stationId").asLong()));

    long baselineShortageStations = 0;
    long finalShortageStations = 0;
    long attributableShortageStations = 0;
    long baselineTotalGap = 0;
    long finalTotalGap = 0;
    long attributableTotalGap = 0;
    List<PlanStationEffectView> stationViews = new ArrayList<>();
    for (JsonNode baseline : baselineSorted) {
      long stationId = baseline.path("stationId").asLong();
      String stationName = baseline.path("stationName").asText();
      JsonNode settled = finalByStation.get(stationId);
      String stationBaselineAt =
          baseline.hasNonNull("baselineAt") ? baseline.path("baselineAt").asText() : baselineAt;
      long afterMovementId = baseline.path("afterMovementId").asLong(0L);
      int baselineOnHand = baseline.path("onHand").asInt();
      int finalOnHand = settled == null ? baselineOnHand : settled.path("onHand").asInt();
      int target =
          baseline.hasNonNull("effectiveTarget")
              ? baseline.path("effectiveTarget").asInt()
              : settled == null ? 0 : settled.path("effectiveTarget").asInt();
      long baselineGap =
          baseline.hasNonNull("gap")
              ? Math.max(0L, baseline.path("gap").asLong())
              : Math.max(0L, (long) target - baselineOnHand);
      long finalGap =
          settled == null
              ? baselineGap
              : settled.hasNonNull("gap")
                  ? Math.max(0L, settled.path("gap").asLong())
                  : Math.max(0L, (long) target - finalOnHand);

      PlanMovementSummary movement =
          reporting
              .summarizePlanStationMovements(
                  plan.runId(), plan.id(), afterMovementId, throughMovementId)
              .stream()
              .filter(summary -> summary.stationId() == stationId)
              .findFirst()
              .orElse(new PlanMovementSummary(stationId, 0, 0, 0, 0, 0));
      long planLoadDelta = movement.planLoadDelta();
      long planUnloadDelta = movement.planUnloadDelta();
      long planNetDelta = movement.planNetDelta();
      long otherPlansNetDelta = movement.otherPlansNetDelta();
      long rideNetDelta = movement.rideNetDelta();
      long attributableFinalOnHand = Math.max(0L, baselineOnHand + planNetDelta);
      long attributableFinalGap = Math.max(0L, (long) target - attributableFinalOnHand);

      baselineShortageStations += baselineGap > 0 ? 1 : 0;
      finalShortageStations += finalGap > 0 ? 1 : 0;
      attributableShortageStations += attributableFinalGap > 0 ? 1 : 0;
      baselineTotalGap += baselineGap;
      finalTotalGap += finalGap;
      attributableTotalGap += attributableFinalGap;

      stationViews.add(
          new PlanStationEffectView(
              Long.toString(stationId),
              stationName,
              stationBaselineAt,
              finalAt,
              target,
              baselineOnHand,
              finalOnHand,
              baselineGap,
              finalGap,
              planLoadDelta,
              planUnloadDelta,
              planNetDelta,
              attributableFinalOnHand,
              attributableFinalGap,
              otherPlansNetDelta,
              rideNetDelta));
    }

    double completionRate =
        plan.claimed() <= 0
            ? 0.0
            : Math.clamp((double) plan.delivered() / plan.claimed(), 0.0, 1.0);
    long traveledM =
        trips.findByPlanId(plan.id()).stream()
            .map(DispatchTripEntity::traveledM)
            .mapToLong(Integer::longValue)
            .sum();

    return new PlanEffectsView(
        Long.toString(plan.id()),
        baselineAt,
        finalAt,
        baselineShortageStations,
        finalShortageStations,
        attributableShortageStations,
        baselineTotalGap,
        finalTotalGap,
        attributableTotalGap,
        completionRate,
        traveledM,
        stationViews);
  }

  private JsonNode readSnapshot(String raw) {
    if (raw == null || raw.isBlank()) {
      throw new ApiException(ErrorCode.STATE_CONFLICT, "方案快照为空");
    }
    try {
      JsonNode node = json.readTree(raw);
      if (node == null || !node.isObject()) {
        throw new ApiException(ErrorCode.STATE_CONFLICT, "方案快照格式无效");
      }
      return node;
    } catch (ApiException failure) {
      throw failure;
    } catch (Exception failure) {
      throw new ApiException(ErrorCode.STATE_CONFLICT, "方案快照无法解析");
    }
  }

  public record PlanEffectsView(
      String planId,
      String baselineAt,
      String finalAt,
      long baselineShortageStations,
      long finalShortageStations,
      long attributableShortageStations,
      long baselineTotalGap,
      long finalTotalGap,
      long attributableTotalGap,
      double completionRate,
      long traveledM,
      List<PlanStationEffectView> stations) {}

  public record PlanStationEffectView(
      String stationId,
      String stationName,
      String baselineAt,
      String finalAt,
      int target,
      int baselineOnHand,
      int finalOnHand,
      long baselineGap,
      long finalGap,
      long planLoadDelta,
      long planUnloadDelta,
      long planNetDelta,
      long attributableFinalOnHand,
      long attributableFinalGap,
      long otherPlansNetDelta,
      long rideNetDelta) {}
}
