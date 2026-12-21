package cn.campusbike.reporting.application;

import cn.campusbike.dispatch.persistence.DispatchPlanEntity;
import cn.campusbike.dispatch.persistence.DispatchPlanMapper;
import cn.campusbike.dispatch.persistence.DispatchTripEntity;
import cn.campusbike.dispatch.persistence.DispatchTripMapper;
import cn.campusbike.http.ApiException;
import cn.campusbike.http.ErrorCode;
import cn.campusbike.simulation.persistence.SimulationRunEntity;
import cn.campusbike.simulation.persistence.SimulationRunMapper;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.List;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 趟次路线回放只读查询。
 *
 * <p>节点序列、边长与停靠站名称快照直接读取 {@code dispatch_trip.route}，保证即使路网或站点配置后续变化，回放仍使用出发时的路网版本与原始 边长；{@code
 * edgeLengthsM} 之和即该趟总里程。
 */
@Service
public class TripRouteService {
  private final DispatchTripMapper trips;
  private final DispatchPlanMapper plans;
  private final SimulationRunMapper runs;
  private final ObjectMapper json;

  public TripRouteService(
      DispatchTripMapper trips,
      DispatchPlanMapper plans,
      SimulationRunMapper runs,
      ObjectMapper json) {
    this.trips = trips;
    this.plans = plans;
    this.runs = runs;
    this.json = json;
  }

  /** 读取单趟完整节点序列、边长与停靠站。 */
  @Transactional(readOnly = true)
  public TripRouteView route(long tripId) {
    DispatchTripEntity trip = trips.findById(tripId);
    if (trip == null) {
      throw new ApiException(ErrorCode.NOT_FOUND, "趟次不存在");
    }
    JsonNode route = readRoute(trip.route());
    JsonNode nodeIds = route.path("nodeIds");
    if (!nodeIds.isArray() || nodeIds.isEmpty()) {
      throw new ApiException(ErrorCode.INTERNAL_ERROR, "趟次路线缺少节点序列");
    }
    List<String> nodes = new ArrayList<>();
    for (JsonNode node : nodeIds) {
      nodes.add(node.asText());
    }
    JsonNode edgeNode = route.path("edgeLengthsM");
    if (!edgeNode.isArray()) {
      throw new ApiException(ErrorCode.INTERNAL_ERROR, "趟次路线缺少边长");
    }
    List<Integer> edgeLengths = new ArrayList<>();
    for (JsonNode edge : edgeNode) {
      edgeLengths.add(edge.asInt());
    }
    List<TripStopView> stops = new ArrayList<>();
    JsonNode stopNodes = route.path("stops");
    if (stopNodes.isArray()) {
      for (JsonNode stop : stopNodes) {
        stops.add(
            new TripStopView(
                stop.path("stopNo").asInt(),
                Long.toString(stop.path("stationId").asLong()),
                stop.path("stationName").asText(),
                stop.path("nodeId").asText(),
                stop.path("quantity").asInt()));
      }
    }
    Integer pickupNodeIndex =
        route.hasNonNull("pickupNodeIndex") ? route.path("pickupNodeIndex").asInt() : null;
    String scenarioVersion = route.path("scenarioVersion").asText(null);
    if (scenarioVersion == null || scenarioVersion.isBlank()) {
      scenarioVersion = resolveScenarioVersion(trip.planId());
    }
    return new TripRouteView(
        Long.toString(trip.id()),
        scenarioVersion,
        nodes,
        edgeLengths,
        trip.distanceM(),
        trip.traveledM(),
        pickupNodeIndex,
        stops);
  }

  private String resolveScenarioVersion(long planId) {
    DispatchPlanEntity plan = plans.findById(planId);
    if (plan == null) {
      throw new ApiException(ErrorCode.INTERNAL_ERROR, "趟次关联的方案不存在");
    }
    SimulationRunEntity run = runs.findById(plan.runId());
    if (run == null) {
      throw new ApiException(ErrorCode.INTERNAL_ERROR, "趟次关联的仿真轮次不存在");
    }
    return run.sceneVersion();
  }

  private JsonNode readRoute(String raw) {
    if (raw == null || raw.isBlank()) {
      throw new ApiException(ErrorCode.INTERNAL_ERROR, "趟次路线数据为空");
    }
    try {
      JsonNode route = json.readTree(raw);
      if (route == null || !route.isObject()) {
        throw new ApiException(ErrorCode.INTERNAL_ERROR, "趟次路线数据不是 JSON 对象");
      }
      return route;
    } catch (ApiException failure) {
      throw failure;
    } catch (Exception failure) {
      throw new ApiException(ErrorCode.INTERNAL_ERROR, "趟次路线数据无法解析");
    }
  }

  public record TripRouteView(
      String tripId,
      String scenarioVersion,
      List<String> nodeIds,
      List<Integer> edgeLengthsM,
      int distanceM,
      int traveledM,
      @JsonInclude(JsonInclude.Include.NON_NULL) Integer pickupNodeIndex,
      List<TripStopView> stops) {}

  public record TripStopView(
      int stopNo, String stationId, String stationName, String nodeId, int quantity) {}
}
