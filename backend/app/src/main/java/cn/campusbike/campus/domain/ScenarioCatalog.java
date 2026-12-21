package cn.campusbike.campus.domain;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.InputStream;
import java.time.LocalTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.Set;

/**
 * 版本化校园场景目录，包含站点、建筑、路网、调度车、作息事件与骑行生成参数。
 *
 * <p>实例不可变，仅可通过 {@link #load(String)}、{@link #loadStandard()} 或 {@link #parse(String)} 创建；
 * 加载时执行严格校验，任何非法配置立即抛出 {@link ScenarioValidationException}。
 */
public record ScenarioCatalog(
    String scenarioVersion,
    long seed,
    String timezone,
    String defaultStartAt,
    int widthM,
    int heightM,
    List<Area> areas,
    List<Station> stations,
    List<Building> buildings,
    List<Junction> junctions,
    List<Depot> depots,
    List<Truck> trucks,
    List<Edge> edges,
    List<CampusEvent> events,
    List<RideProfile> rideProfiles) {

  /** 标准校园场景版本号。 */
  public static final String STANDARD_SCENARIO_VERSION = "nuist-pukou-v1";

  /** 标准场景站点总数。 */
  public static final int STANDARD_STATION_COUNT = 24;

  /** 标准场景车位总容量。 */
  public static final int STANDARD_TOTAL_CAPACITY = 1440;

  /** 标准场景初始车辆总数，必须与容量口径共同满足守恒。 */
  public static final int STANDARD_TOTAL_INITIAL_BIKES = 720;

  private static final String STANDARD_RESOURCE = "/scenarios/nuist-pukou-v1.json";
  private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();
  private static final Set<String> EVENT_KINDS =
      Set.of("CLASS_START", "CLASS_END", "MEAL", "LIBRARY_OPEN", "LIBRARY_CLOSE");
  private static final Set<String> TARGET_MODES = Set.of("ABSOLUTE", "DELTA");
  private static final Set<String> TARGET_DIRECTIONS = Set.of("SUPPLY", "DEMAND");
  private static final int RIDE_SEQUENCE_LENGTH = 10;
  private static final int MIN_TRUCK_CAPACITY = 1;
  private static final int MAX_TRUCK_CAPACITY = 30;

  public ScenarioCatalog {
    areas = immutableCopy(areas);
    stations = immutableCopy(stations);
    buildings = immutableCopy(buildings);
    junctions = immutableCopy(junctions);
    depots = immutableCopy(depots);
    trucks = immutableCopy(trucks);
    edges = immutableCopy(edges);
    events = immutableCopy(events);
    rideProfiles = immutableCopy(rideProfiles);
  }

  /** 从 classpath 加载标准场景 {@code nuist-pukou-v1} 并校验版本号。 */
  public static ScenarioCatalog loadStandard() {
    ScenarioCatalog catalog = load(STANDARD_RESOURCE);
    if (!STANDARD_SCENARIO_VERSION.equals(catalog.scenarioVersion())) {
      throw invalid("标准场景版本号必须为 " + STANDARD_SCENARIO_VERSION + "，实际 " + catalog.scenarioVersion());
    }
    return catalog;
  }

  /** 从 classpath 加载指定路径的 JSON 场景资源并执行严格校验。 */
  public static ScenarioCatalog load(String resourcePath) {
    requireText(resourcePath, "resourcePath");
    try (InputStream input = ScenarioCatalog.class.getResourceAsStream(resourcePath)) {
      if (input == null) {
        throw invalid("场景资源不存在: " + resourcePath);
      }
      ScenarioCatalog catalog = OBJECT_MAPPER.readValue(input, ScenarioCatalog.class);
      return validateCatalog(catalog);
    } catch (IOException exception) {
      throw invalid("场景资源解析失败: " + resourcePath, exception);
    }
  }

  /** 解析 JSON 文本并执行严格校验，供测试与自定义资源使用。 */
  public static ScenarioCatalog parse(String json) {
    requireText(json, "json");
    ScenarioCatalog catalog;
    try {
      catalog = OBJECT_MAPPER.readValue(json, ScenarioCatalog.class);
    } catch (JsonProcessingException exception) {
      throw invalid("场景 JSON 解析失败", exception);
    }
    if (catalog == null) {
      throw invalid("场景 JSON 不能为空");
    }
    return validateCatalog(catalog);
  }

  private static ScenarioCatalog validateCatalog(ScenarioCatalog catalog) {
    if (catalog == null) {
      throw invalid("场景 JSON 不能为空");
    }
    catalog.validate();
    return catalog;
  }

  /** 标准场景总车位容量，初始化时须等于 {@link #STANDARD_TOTAL_CAPACITY}。 */
  public int totalCapacity() {
    return stations.stream().mapToInt(Station::capacity).sum();
  }

  /** 标准场景初始车辆总数，初始化时须等于 {@link #STANDARD_TOTAL_INITIAL_BIKES}。 */
  public int totalInitialBikes() {
    return stations.stream().mapToInt(Station::initialBikes).sum();
  }

  /** 严格校验场景数据的完整性与业务不变量。 */
  public void validate() {
    requireText(defaultStartAt, "defaultStartAt");
    if (seed <= 0) {
      throw invalid("seed 必须为正整数");
    }
    if (widthM <= 0 || heightM <= 0) {
      throw invalid("场景宽高必须为正整数");
    }
    Set<String> areaCodes = validateAreas();
    Set<String> junctionCodes = validateJunctions();
    Map<String, Station> stationIndex = validateStations(areaCodes, junctionCodes);
    Set<String> nodeCodes = new HashSet<>(junctionCodes);
    nodeCodes.addAll(stationIndex.keySet());
    validateBuildings(stationIndex, nodeCodes);
    Set<String> depotCodes = validateDepots(junctionCodes, nodeCodes);
    validateTrucks(areaCodes, depotCodes);
    Map<String, int[]> coordinates = collectCoordinates();
    validateEdges(nodeCodes, coordinates, stationIndex);
    validateEvents(stationIndex);
    validateRideProfiles();
  }

  private Set<String> validateAreas() {
    if (areas.isEmpty()) {
      throw invalid("场景必须至少包含一个区域");
    }
    Set<String> codes = new HashSet<>();
    for (Area area : areas) {
      requireText(area.code(), "areas[].code");
      requireText(area.name(), "areas[].name");
      if (!codes.add(area.code())) {
        throw invalid("区域代码重复: " + area.code());
      }
      if (area.xMinM() < 0
          || area.xMaxExclusiveM() <= area.xMinM()
          || area.xMaxExclusiveM() > widthM
          || area.yMinM() < 0
          || area.yMaxM() <= area.yMinM()
          || area.yMaxM() > heightM) {
        throw invalid("区域边界非法: " + area.code());
      }
    }
    return codes;
  }

  private Set<String> validateJunctions() {
    Set<String> codes = new HashSet<>();
    for (Junction junction : junctions) {
      requireText(junction.code(), "junctions[].code");
      requireText(junction.name(), "junctions[].name");
      if (!codes.add(junction.code())) {
        throw invalid("路口代码重复: " + junction.code());
      }
    }
    return codes;
  }

  private Map<String, Station> validateStations(Set<String> areaCodes, Set<String> junctionCodes) {
    if (stations.size() != STANDARD_STATION_COUNT) {
      throw invalid("标准场景站点数量必须为 " + STANDARD_STATION_COUNT + "，实际 " + stations.size());
    }
    Map<String, Station> index = new LinkedHashMap<>();
    Set<String> nodeCodes = new HashSet<>();
    int totalCapacity = 0;
    int totalInitialBikes = 0;
    for (Station station : stations) {
      requireText(station.code(), "stations[].code");
      requireText(station.name(), "stations[].name");
      if (!index.containsKey(station.code())) {
        index.put(station.code(), station);
      } else {
        throw invalid("站点编号重复: " + station.code());
      }
      if (!nodeCodes.add(station.code())) {
        throw invalid("路网节点代码重复: " + station.code());
      }
      if (!areaCodes.contains(station.area())) {
        throw invalid("站点 " + station.code() + " 引用未知区域: " + station.area());
      }
      if (!junctionCodes.contains(station.junctionCode())) {
        throw invalid("站点 " + station.code() + " 引用未知路口: " + station.junctionCode());
      }
      if (station.k() <= 0) {
        throw invalid("站点 " + station.code() + " 的区域序位 k 必须为正整数");
      }
      if (station.capacity() <= 0) {
        throw invalid("站点 " + station.code() + " 的容量必须为正整数");
      }
      if (station.baseTarget() < 0 || station.baseTarget() > station.capacity()) {
        throw invalid("站点 " + station.code() + " 的基础目标超出容量范围");
      }
      if (station.initialBikes() < 0 || station.initialBikes() > station.capacity()) {
        throw invalid("站点 " + station.code() + " 的初始辆数超出容量范围");
      }
      totalCapacity += station.capacity();
      totalInitialBikes += station.initialBikes();
    }
    if (totalCapacity != STANDARD_TOTAL_CAPACITY) {
      throw invalid("站点总容量必须为 " + STANDARD_TOTAL_CAPACITY + "，实际 " + totalCapacity);
    }
    if (totalInitialBikes != STANDARD_TOTAL_INITIAL_BIKES) {
      throw invalid("站点初始辆数合计必须为 " + STANDARD_TOTAL_INITIAL_BIKES + "，实际 " + totalInitialBikes);
    }
    return index;
  }

  private void validateBuildings(Map<String, Station> stationIndex, Set<String> nodeCodes) {
    for (Building building : buildings) {
      requireText(building.code(), "buildings[].code");
      requireText(building.name(), "buildings[].name");
      if (!stationIndex.containsKey(building.stationCode())) {
        throw invalid("建筑 " + building.code() + " 引用未知站点: " + building.stationCode());
      }
      if (!nodeCodes.add(building.code())) {
        throw invalid("路网节点代码重复: " + building.code());
      }
    }
  }

  private Set<String> validateDepots(Set<String> junctionCodes, Set<String> nodeCodes) {
    Set<String> depotCodes = new HashSet<>();
    for (Depot depot : depots) {
      requireText(depot.code(), "depots[].code");
      requireText(depot.name(), "depots[].name");
      if (!depotCodes.add(depot.code())) {
        throw invalid("车库代码重复: " + depot.code());
      }
      if (!nodeCodes.add(depot.code())) {
        throw invalid("路网节点代码重复: " + depot.code());
      }
      if (!junctionCodes.contains(depot.junctionCode())) {
        throw invalid("车库 " + depot.code() + " 引用未知路口: " + depot.junctionCode());
      }
    }
    return depotCodes;
  }

  private void validateTrucks(Set<String> areaCodes, Set<String> depotCodes) {
    Set<String> truckCodes = new HashSet<>();
    for (Truck truck : trucks) {
      requireText(truck.code(), "trucks[].code");
      if (!truckCodes.add(truck.code())) {
        throw invalid("调度车车号重复: " + truck.code());
      }
      if (!areaCodes.contains(truck.area())) {
        throw invalid("调度车 " + truck.code() + " 引用未知区域: " + truck.area());
      }
      if (!depotCodes.contains(truck.depotCode())) {
        throw invalid("调度车 " + truck.code() + " 引用未知车库: " + truck.depotCode());
      }
      if (truck.capacity() < MIN_TRUCK_CAPACITY || truck.capacity() > MAX_TRUCK_CAPACITY) {
        throw invalid("调度车 " + truck.code() + " 的容量超出允许范围");
      }
    }
  }

  private Map<String, int[]> collectCoordinates() {
    Map<String, int[]> coordinates = new HashMap<>();
    for (Junction junction : junctions) {
      coordinates.put(junction.code(), new int[] {junction.x(), junction.y()});
    }
    for (Station station : stations) {
      coordinates.put(station.code(), new int[] {station.x(), station.y()});
    }
    for (Building building : buildings) {
      coordinates.put(building.code(), new int[] {building.x(), building.y()});
    }
    for (Depot depot : depots) {
      coordinates.put(depot.code(), new int[] {depot.x(), depot.y()});
    }
    return coordinates;
  }

  private void validateEdges(
      Set<String> nodeCodes, Map<String, int[]> coordinates, Map<String, Station> stationIndex) {
    if (edges.isEmpty()) {
      throw invalid("路网边列表不能为空");
    }
    Map<String, Edge> directed = new LinkedHashMap<>();
    Map<String, List<String>> adjacency = new HashMap<>();
    for (Edge edge : edges) {
      requireText(edge.from(), "edges[].from");
      requireText(edge.to(), "edges[].to");
      requireText(edge.kind(), "edges[].kind");
      if (!nodeCodes.contains(edge.from())) {
        throw invalid("边起点不存在: " + edge.from());
      }
      if (!nodeCodes.contains(edge.to())) {
        throw invalid("边终点不存在: " + edge.to());
      }
      if (edge.from().equals(edge.to())) {
        throw invalid("边不能自环: " + edge.from());
      }
      if (edge.lengthM() <= 0) {
        throw invalid("边长必须为正整数: " + edge.from() + "->" + edge.to());
      }
      int[] fromCoord = coordinates.get(edge.from());
      int[] toCoord = coordinates.get(edge.to());
      int expectedLength =
          (int) Math.round(Math.hypot(fromCoord[0] - toCoord[0], fromCoord[1] - toCoord[1]));
      if (edge.lengthM() != expectedLength) {
        throw invalid(
            "边长与两点欧氏距离四舍五入值不符: "
                + edge.from()
                + "->"
                + edge.to()
                + " 期望 "
                + expectedLength
                + "，实际 "
                + edge.lengthM());
      }
      String key = edgeKey(edge.from(), edge.to());
      if (directed.putIfAbsent(key, edge) != null) {
        throw invalid("有向边重复: " + edge.from() + "->" + edge.to());
      }
      adjacency.computeIfAbsent(edge.from(), ignored -> new ArrayList<>()).add(edge.to());
    }
    for (Edge edge : edges) {
      Edge reverse = directed.get(edgeKey(edge.to(), edge.from()));
      if (reverse == null) {
        throw invalid("缺少反向边: " + edge.to() + "->" + edge.from());
      }
      if (reverse.lengthM() != edge.lengthM()) {
        throw invalid("正反边长不一致: " + edge.from() + "<->" + edge.to());
      }
    }
    for (Building building : buildings) {
      Station station = stationIndex.get(building.stationCode());
      if (!directed.containsKey(edgeKey(station.code(), building.code()))) {
        throw invalid("缺少站点与建筑接入边: " + station.code() + "<->" + building.code());
      }
      if (!directed.containsKey(edgeKey(building.code(), station.junctionCode()))) {
        throw invalid("缺少建筑与路口接入边: " + building.code() + "<->" + station.junctionCode());
      }
    }
    for (Depot depot : depots) {
      if (!directed.containsKey(edgeKey(depot.code(), depot.junctionCode()))) {
        throw invalid("缺少车库与路口接入边: " + depot.code() + "<->" + depot.junctionCode());
      }
    }
    String startNode = nodeCodes.iterator().next();
    Set<String> visited = new HashSet<>();
    Queue<String> queue = new ArrayDeque<>();
    visited.add(startNode);
    queue.add(startNode);
    while (!queue.isEmpty()) {
      String current = queue.poll();
      for (String neighbor : adjacency.getOrDefault(current, List.of())) {
        if (visited.add(neighbor)) {
          queue.add(neighbor);
        }
      }
    }
    if (visited.size() != nodeCodes.size()) {
      Set<String> unreachable = new HashSet<>(nodeCodes);
      unreachable.removeAll(visited);
      throw invalid("路网不连通，无法到达节点: " + new ArrayList<>(unreachable));
    }
  }

  private void validateEvents(Map<String, Station> stationIndex) {
    if (events.isEmpty()) {
      throw invalid("作息事件列表不能为空");
    }
    Set<String> eventCodes = new HashSet<>();
    for (CampusEvent event : events) {
      requireText(event.code(), "events[].code");
      requireText(event.name(), "events[].name");
      if (!eventCodes.add(event.code())) {
        throw invalid("事件编号重复: " + event.code());
      }
      if (!EVENT_KINDS.contains(event.kind())) {
        throw invalid("事件 " + event.code() + " 的 EventKind 非法: " + event.kind());
      }
      validateLocalTime(event.deadlineLocalTime(), "events[].deadlineLocalTime");
      if (event.effectiveLeadMinutes() < 0) {
        throw invalid("事件 " + event.code() + " 的生效提前量不能为负");
      }
      if (event.weekdays() == null || event.weekdays().isEmpty()) {
        throw invalid("事件 " + event.code() + " 必须指定生效星期");
      }
      for (Integer weekday : event.weekdays()) {
        if (weekday == null || weekday < 1 || weekday > 7) {
          throw invalid("事件 " + event.code() + " 的星期取值必须在 1 到 7 之间");
        }
      }
      if (event.targets() == null || event.targets().isEmpty()) {
        throw invalid("事件 " + event.code() + " 必须至少包含一个站点目标");
      }
      Set<String> targetStations = new HashSet<>();
      for (EventTarget target : event.targets()) {
        requireText(target.stationCode(), "events[].targets[].stationCode");
        Station station = stationIndex.get(target.stationCode());
        if (station == null) {
          throw invalid("事件 " + event.code() + " 引用未知站点: " + target.stationCode());
        }
        if (!targetStations.add(target.stationCode())) {
          throw invalid("事件 " + event.code() + " 的站点目标重复: " + target.stationCode());
        }
        if (!TARGET_MODES.contains(target.targetMode())) {
          throw invalid("事件 " + event.code() + " 的 TargetMode 非法: " + target.targetMode());
        }
        if (!TARGET_DIRECTIONS.contains(target.direction())) {
          throw invalid("事件 " + event.code() + " 的 direction 非法: " + target.direction());
        }
        requireText(target.rationale(), "events[].targets[].rationale");
        int evaluated =
            "DELTA".equals(target.targetMode())
                ? station.baseTarget() + target.targetValue()
                : target.targetValue();
        if (evaluated < 0 || evaluated > station.capacity()) {
          throw invalid(
              "事件 "
                  + event.code()
                  + " 在站点 "
                  + target.stationCode()
                  + " 的目标求值 "
                  + evaluated
                  + " 超出 [0, "
                  + station.capacity()
                  + "]");
        }
      }
    }
  }

  private void validateRideProfiles() {
    if (rideProfiles.isEmpty()) {
      throw invalid("骑行时段配置不能为空");
    }
    Set<Integer> indexes = new HashSet<>();
    for (RideProfile profile : rideProfiles) {
      if (profile.index() < 0) {
        throw invalid("骑行时段序号不能为负");
      }
      if (!indexes.add(profile.index())) {
        throw invalid("骑行时段序号重复: " + profile.index());
      }
      LocalTime start =
          validateLocalTime(profile.startLocalTime(), "rideProfiles[].startLocalTime");
      LocalTime end = validateLocalTime(profile.endLocalTime(), "rideProfiles[].endLocalTime");
      if (!end.isAfter(start)) {
        throw invalid("骑行时段 " + profile.index() + " 的结束时间必须晚于开始时间");
      }
      if (profile.requestsPerArea() <= 0) {
        throw invalid("骑行时段 " + profile.index() + " 的每苑请求数必须为正整数");
      }
      validateRideSequence(profile.originSequence(), "originSequence", profile.index());
      validateRideSequence(profile.destinationSequence(), "destinationSequence", profile.index());
    }
  }

  private void validateRideSequence(String sequence, String field, int index) {
    requireText(sequence, "rideProfiles[]." + field);
    if (sequence.length() != RIDE_SEQUENCE_LENGTH) {
      throw invalid("骑行时段 " + index + " 的 " + field + " 长度必须为 " + RIDE_SEQUENCE_LENGTH);
    }
    for (int position = 0; position < sequence.length(); position++) {
      char digit = sequence.charAt(position);
      if (digit < '1' || digit > '8') {
        throw invalid("骑行时段 " + index + " 的 " + field + " 只能包含 1 到 8 的字符");
      }
    }
  }

  private static LocalTime validateLocalTime(String value, String field) {
    requireText(value, field);
    try {
      return LocalTime.parse(value);
    } catch (DateTimeParseException exception) {
      throw invalid(field + " 不是合法的本地时间: " + value, exception);
    }
  }

  private static void requireText(String value, String field) {
    if (value == null || value.isBlank()) {
      throw invalid(field + " 不能为空");
    }
  }

  private static String edgeKey(String from, String to) {
    return from + "->" + to;
  }

  private static ScenarioValidationException invalid(String message) {
    return new ScenarioValidationException(message);
  }

  private static ScenarioValidationException invalid(String message, Throwable cause) {
    return new ScenarioValidationException(message, cause);
  }

  private static <T> List<T> immutableCopy(List<T> values) {
    return values == null ? List.of() : List.copyOf(values);
  }

  /** 区域横向与纵向边界，单位米。 */
  public record Area(
      String code, String name, int xMinM, int xMaxExclusiveM, int yMinM, int yMaxM) {}

  /** 站点节点，绑定同号建筑与接入路口。 */
  public record Station(
      String code,
      String area,
      int k,
      String name,
      int x,
      int y,
      int capacity,
      int baseTarget,
      int initialBikes,
      String junctionCode) {}

  /** 建筑节点，坐标为站点坐标向北偏移 10 米。 */
  public record Building(String code, String stationCode, String name, int x, int y) {}

  /** 路口节点。 */
  public record Junction(String code, String name, int x, int y) {}

  /** 车库节点，位于接入路口以南 20 米。 */
  public record Depot(String code, String name, String junctionCode, int x, int y) {}

  /** 初始调度车。 */
  public record Truck(String code, String area, String depotCode, int capacity) {}

  /** 双向道路拆出的单条有向边，长度单位为米。 */
  public record Edge(String from, String to, String kind, String name, int lengthM) {}

  /** 工作日作息事件。 */
  public record CampusEvent(
      String code,
      String name,
      String kind,
      String deadlineLocalTime,
      int effectiveLeadMinutes,
      List<Integer> weekdays,
      List<EventTarget> targets) {
    public CampusEvent {
      weekdays = immutableCopy(weekdays);
      targets = immutableCopy(targets);
    }
  }

  /** 事件站点目标，DELTA 相对基础目标求值。 */
  public record EventTarget(
      String stationCode, String targetMode, int targetValue, String direction, String rationale) {}

  /** 骑行生成时段，OD 序列按苑内序位 k 引用，长度为 10。 */
  public record RideProfile(
      int index,
      String startLocalTime,
      String endLocalTime,
      int requestsPerArea,
      String originSequence,
      String destinationSequence,
      String mainDirection) {}

  /** 场景配置非法时抛出的检查异常，阻止应用使用错误数据启动。 */
  public static final class ScenarioValidationException extends IllegalArgumentException {

    public ScenarioValidationException(String message) {
      super(message);
    }

    public ScenarioValidationException(String message, Throwable cause) {
      super(message, cause);
    }
  }
}
