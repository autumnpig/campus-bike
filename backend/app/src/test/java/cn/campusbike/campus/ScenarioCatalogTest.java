package cn.campusbike.campus;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import cn.campusbike.campus.domain.ScenarioCatalog;
import cn.campusbike.campus.domain.ScenarioCatalog.CampusEvent;
import cn.campusbike.campus.domain.ScenarioCatalog.Edge;
import cn.campusbike.campus.domain.ScenarioCatalog.EventTarget;
import cn.campusbike.campus.domain.ScenarioCatalog.RideProfile;
import cn.campusbike.campus.domain.ScenarioCatalog.Station;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class ScenarioCatalogTest {

  private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();
  private static String standardJson;

  @BeforeAll
  static void readStandardJson() throws IOException {
    try (InputStream input =
        ScenarioCatalogTest.class.getResourceAsStream("/scenarios/nuist-pukou-v1.json")) {
      assertNotNull(input, "标准场景资源必须随 classpath 发布");
      standardJson = new String(input.readAllBytes(), StandardCharsets.UTF_8);
    }
  }

  @Test
  void loadsStandardScenarioFromClasspath() {
    ScenarioCatalog catalog = ScenarioCatalog.loadStandard();

    assertEquals("nuist-pukou-v1", catalog.scenarioVersion());
    assertEquals(20261219L, catalog.seed());
    assertEquals("Asia/Shanghai", catalog.timezone());
    assertEquals("2026-12-21T07:29:00+08:00", catalog.defaultStartAt());
    assertEquals(2440, catalog.widthM());
    assertEquals(760, catalog.heightM());

    assertEquals(3, catalog.areas().size());
    assertEquals(
        List.of("WEST", "CENTRAL", "EAST"),
        catalog.areas().stream().map(ScenarioCatalog.Area::code).toList());
    assertEquals(0, catalog.areas().get(0).xMinM());
    assertEquals(740, catalog.areas().get(0).xMaxExclusiveM());
    assertEquals(740, catalog.areas().get(1).xMinM());
    assertEquals(1550, catalog.areas().get(1).xMaxExclusiveM());
    assertEquals(1550, catalog.areas().get(2).xMinM());
    assertEquals(2440, catalog.areas().get(2).xMaxExclusiveM());

    assertEquals(24, catalog.stations().size());
    assertEquals(1440, catalog.totalCapacity());
    assertEquals(ScenarioCatalog.STANDARD_TOTAL_CAPACITY, catalog.totalCapacity());
    assertEquals(720, catalog.totalInitialBikes());
    assertEquals(ScenarioCatalog.STANDARD_TOTAL_INITIAL_BIKES, catalog.totalInitialBikes());
    for (Station station : catalog.stations()) {
      assertEquals(60, station.capacity(), station.code() + " 容量");
      assertEquals(24, station.baseTarget(), station.code() + " 基础目标");
    }

    assertEquals(24, catalog.buildings().size());
    Map<String, Station> stationsByCode =
        catalog.stations().stream().collect(Collectors.toMap(Station::code, station -> station));
    for (ScenarioCatalog.Building building : catalog.buildings()) {
      Station station = stationsByCode.get(building.stationCode());
      assertNotNull(station, building.code() + " 必须绑定同号站点");
      assertEquals(station.x(), building.x(), building.code() + " 建筑 x 与站点一致");
      assertEquals(station.y() + 10, building.y(), building.code() + " 建筑位于站点以北 10 米");
    }

    assertEquals(15, catalog.junctions().size());
    assertEquals(3, catalog.depots().size());
    Map<String, ScenarioCatalog.Junction> junctionsByCode =
        catalog.junctions().stream()
            .collect(Collectors.toMap(ScenarioCatalog.Junction::code, junction -> junction));
    for (ScenarioCatalog.Depot depot : catalog.depots()) {
      ScenarioCatalog.Junction junction = junctionsByCode.get(depot.junctionCode());
      assertNotNull(junction, depot.code() + " 必须绑定路口");
      assertEquals(junction.x(), depot.x());
      assertEquals(junction.y() - 20, depot.y(), depot.code() + " 位于路口以南 20 米");
    }

    assertEquals(3, catalog.trucks().size());
    assertEquals(
        List.of("T01", "T02", "T03"),
        catalog.trucks().stream().map(ScenarioCatalog.Truck::code).toList());
    assertEquals(
        List.of("WEST", "CENTRAL", "EAST"),
        catalog.trucks().stream().map(ScenarioCatalog.Truck::area).toList());
    assertEquals(
        List.of("D01", "D02", "D03"),
        catalog.trucks().stream().map(ScenarioCatalog.Truck::depotCode).toList());
    for (ScenarioCatalog.Truck truck : catalog.trucks()) {
      assertEquals(20, truck.capacity());
    }
  }

  @Test
  void roundsEuclideanEdgeLengthsToWholeMetersAndKeepsBothDirections() {
    ScenarioCatalog catalog = ScenarioCatalog.loadStandard();
    Map<String, int[]> coordinates = nodeCoordinates(catalog);
    Map<String, Edge> directed =
        catalog.edges().stream()
            .collect(Collectors.toMap(edge -> edge.from() + "->" + edge.to(), edge -> edge));

    assertEquals(140, catalog.edges().size());
    assertEquals(70, catalog.edges().size() / 2, "每条道路必须拆为正反两条有向边");

    for (Edge edge : catalog.edges()) {
      int[] from = coordinates.get(edge.from());
      int[] to = coordinates.get(edge.to());
      assertNotNull(from, "缺少起点坐标: " + edge.from());
      assertNotNull(to, "缺少终点坐标: " + edge.to());
      int expected =
          (int) Math.round(Math.hypot((double) from[0] - to[0], (double) from[1] - to[1]));
      assertEquals(expected, edge.lengthM(), edge.from() + "->" + edge.to() + " 边长必须四舍五入");
      assertTrue(edge.lengthM() > 0, edge.from() + "->" + edge.to() + " 边长必须为正数");

      Edge reverse = directed.get(edge.to() + "->" + edge.from());
      assertNotNull(reverse, "缺少反向边: " + edge.to() + "->" + edge.from());
      assertEquals(edge.lengthM(), reverse.lengthM(), "正反边长必须一致");
    }

    assertEquals(10, directed.get("S01->B01").lengthM(), "站点到建筑 10 米");
    assertEquals(10, directed.get("B01->S01").lengthM(), "建筑到站点 10 米");
    assertEquals(20, directed.get("D01->J01").lengthM(), "车库到路口 20 米");
    assertEquals(106, directed.get("B01->J01").lengthM(), "B01 到 J01 的欧氏距离四舍五入");
    assertEquals(386, directed.get("J01->J04").lengthM(), "J01 到 J04 的欧氏距离四舍五入");
  }

  @Test
  void expandsWorkdayEventsPerAreaAndSequence() {
    ScenarioCatalog catalog = ScenarioCatalog.loadStandard();

    Map<String, CampusEvent> events =
        catalog.events().stream().collect(Collectors.toMap(CampusEvent::code, event -> event));
    assertEquals(Set.of("E1", "E2", "E3", "E4", "E5", "E6"), events.keySet());
    assertEquals(12, events.get("E1").targets().size(), "E1 按三苑展开 3 供给 + 1 需求");
    assertEquals(9, events.get("E3").targets().size());
    assertEquals(9, events.get("E4").targets().size());
    assertEquals(12, events.get("E5").targets().size());
    assertEquals(12, events.get("E6").targets().size());

    CampusEvent libraryOpen = events.get("E2");
    assertEquals("LIBRARY_OPEN", libraryOpen.kind());
    assertEquals("09:00", libraryOpen.deadlineLocalTime());
    assertEquals(List.of(1, 2, 3, 4, 5), libraryOpen.weekdays());
    assertEquals(30, libraryOpen.effectiveLeadMinutes());
    assertEquals(2, libraryOpen.targets().size(), "E2 仅展开中苑");
    Map<String, EventTarget> libraryTargets =
        libraryOpen.targets().stream()
            .collect(Collectors.toMap(EventTarget::stationCode, target -> target));
    assertEquals(Set.of("S13", "S10"), libraryTargets.keySet());
    assertEquals("SUPPLY", libraryTargets.get("S13").direction());
    assertEquals("ABSOLUTE", libraryTargets.get("S13").targetMode());
    assertEquals(20, libraryTargets.get("S13").targetValue());
    assertEquals("DEMAND", libraryTargets.get("S10").direction());
    assertEquals("DELTA", libraryTargets.get("S10").targetMode());
    assertEquals(2, libraryTargets.get("S10").targetValue());

    CampusEvent classStart = events.get("E1");
    assertEquals("CLASS_START", classStart.kind());
    assertEquals("08:00", classStart.deadlineLocalTime());
    List<EventTarget> westTargets =
        classStart.targets().stream()
            .filter(target -> Set.of("S01", "S02", "S03", "S04").contains(target.stationCode()))
            .toList();
    assertEquals(4, westTargets.size());
    assertTrue(
        westTargets.stream()
            .allMatch(target -> target.rationale() != null && !target.rationale().isBlank()),
        "每个目标必须写明方向依据");
  }

  @Test
  void validatesWorkdayRideProfiles() {
    ScenarioCatalog catalog = ScenarioCatalog.loadStandard();

    assertEquals(6, catalog.rideProfiles().size());
    assertEquals(
        List.of(0, 1, 2, 3, 4, 5),
        catalog.rideProfiles().stream().map(RideProfile::index).toList());
    assertEquals("07:40", catalog.rideProfiles().get(0).startLocalTime());
    assertEquals("08:10", catalog.rideProfiles().get(0).endLocalTime());
    assertEquals(30, catalog.rideProfiles().get(0).requestsPerArea());
    assertEquals("2222222111", catalog.rideProfiles().get(0).originSequence());
    assertEquals("3333333344", catalog.rideProfiles().get(0).destinationSequence());

    for (RideProfile profile : catalog.rideProfiles()) {
      assertTrue(profile.requestsPerArea() > 0);
      assertTrue(profile.endLocalTime().compareTo(profile.startLocalTime()) > 0);
      assertSequence(profile.originSequence(), profile.index(), "起点序列");
      assertSequence(profile.destinationSequence(), profile.index(), "目的序列");
    }
  }

  @Test
  void rejectsTamperedCapacityTotal() throws JsonProcessingException {
    String tampered = tamper(root -> firstStation(root).put("capacity", 61));
    ScenarioCatalog.ScenarioValidationException exception =
        assertThrows(
            ScenarioCatalog.ScenarioValidationException.class,
            () -> ScenarioCatalog.parse(tampered));
    assertTrue(exception.getMessage().contains("1440"), exception.getMessage());
  }

  @Test
  void rejectsTamperedInitialBikeTotal() throws JsonProcessingException {
    String tampered = tamper(root -> firstStation(root).put("initialBikes", 45));
    ScenarioCatalog.ScenarioValidationException exception =
        assertThrows(
            ScenarioCatalog.ScenarioValidationException.class,
            () -> ScenarioCatalog.parse(tampered));
    assertTrue(exception.getMessage().contains("720"), exception.getMessage());
  }

  @Test
  void rejectsNonPositiveEdgeLength() throws JsonProcessingException {
    String tampered = tamper(root -> firstEdge(root).put("lengthM", -5));
    ScenarioCatalog.ScenarioValidationException exception =
        assertThrows(
            ScenarioCatalog.ScenarioValidationException.class,
            () -> ScenarioCatalog.parse(tampered));
    assertTrue(exception.getMessage().contains("边长"), exception.getMessage());
  }

  @Test
  void rejectsEdgeWithMissingEndpoint() throws JsonProcessingException {
    String tampered = tamper(root -> firstEdge(root).put("to", "J99"));
    ScenarioCatalog.ScenarioValidationException exception =
        assertThrows(
            ScenarioCatalog.ScenarioValidationException.class,
            () -> ScenarioCatalog.parse(tampered));
    assertTrue(exception.getMessage().contains("J99"), exception.getMessage());
  }

  @Test
  void rejectsEventTargetOutsideStationCapacity() throws JsonProcessingException {
    String tampered =
        tamper(
            root -> {
              Map<String, Object> firstEvent = firstEvent(root);
              @SuppressWarnings("unchecked")
              List<Map<String, Object>> targets =
                  (List<Map<String, Object>>) firstEvent.get("targets");
              targets.get(0).put("targetValue", 100);
            });
    ScenarioCatalog.ScenarioValidationException exception =
        assertThrows(
            ScenarioCatalog.ScenarioValidationException.class,
            () -> ScenarioCatalog.parse(tampered));
    assertTrue(exception.getMessage().contains("超出"), exception.getMessage());
  }

  @Test
  void rejectsDuplicateStationCode() throws JsonProcessingException {
    String tampered =
        tamper(
            root -> {
              @SuppressWarnings("unchecked")
              List<Map<String, Object>> stations = (List<Map<String, Object>>) root.get("stations");
              stations.get(1).put("code", "S01");
            });
    assertThrows(
        ScenarioCatalog.ScenarioValidationException.class, () -> ScenarioCatalog.parse(tampered));
  }

  @Test
  void rejectsMissingRideProfiles() throws JsonProcessingException {
    String tampered = tamper(root -> root.remove("rideProfiles"));
    ScenarioCatalog.ScenarioValidationException exception =
        assertThrows(
            ScenarioCatalog.ScenarioValidationException.class,
            () -> ScenarioCatalog.parse(tampered));
    assertTrue(exception.getMessage().contains("骑行时段"), exception.getMessage());
  }

  @Test
  void rejectsEdgeLengthMismatchEvenWhenBothDirectionsMatch() throws JsonProcessingException {
    String tampered =
        tamper(
            root -> {
              @SuppressWarnings("unchecked")
              List<Map<String, Object>> edges = (List<Map<String, Object>>) root.get("edges");
              for (Map<String, Object> edge : edges) {
                String from = String.valueOf(edge.get("from"));
                String to = String.valueOf(edge.get("to"));
                if (("J01".equals(from) && "J04".equals(to))
                    || ("J04".equals(from) && "J01".equals(to))) {
                  edge.put("lengthM", 1);
                }
              }
            });
    ScenarioCatalog.ScenarioValidationException exception =
        assertThrows(
            ScenarioCatalog.ScenarioValidationException.class,
            () -> ScenarioCatalog.parse(tampered));
    assertTrue(exception.getMessage().contains("欧氏距离"), exception.getMessage());
  }

  @Test
  void rejectsDisconnectedRoadNetwork() throws JsonProcessingException {
    String tampered =
        tamper(
            root -> {
              @SuppressWarnings("unchecked")
              List<Map<String, Object>> edges = (List<Map<String, Object>>) root.get("edges");
              edges.removeIf(
                  edge -> {
                    String from = String.valueOf(edge.get("from"));
                    String to = String.valueOf(edge.get("to"));
                    return ("J05".equals(from) && "J06".equals(to))
                        || ("J06".equals(from) && "J05".equals(to))
                        || ("J02".equals(from) && "J05".equals(to))
                        || ("J05".equals(from) && "J02".equals(to));
                  });
            });
    ScenarioCatalog.ScenarioValidationException exception =
        assertThrows(
            ScenarioCatalog.ScenarioValidationException.class,
            () -> ScenarioCatalog.parse(tampered));
    assertTrue(exception.getMessage().contains("不连通"), exception.getMessage());
  }

  private static void assertSequence(String sequence, int index, String field) {
    assertEquals(10, sequence.length(), "骑行时段 " + index + " 的" + field + "长度必须为 10");
    for (char digit : sequence.toCharArray()) {
      assertTrue(digit >= '1' && digit <= '8', "骑行时段 " + index + " 的" + field + "只能使用 1 到 8");
    }
  }

  private static Map<String, int[]> nodeCoordinates(ScenarioCatalog catalog) {
    Map<String, int[]> coordinates = new HashMap<>();
    catalog
        .junctions()
        .forEach(node -> coordinates.put(node.code(), new int[] {node.x(), node.y()}));
    catalog.depots().forEach(node -> coordinates.put(node.code(), new int[] {node.x(), node.y()}));
    catalog
        .stations()
        .forEach(node -> coordinates.put(node.code(), new int[] {node.x(), node.y()}));
    catalog
        .buildings()
        .forEach(node -> coordinates.put(node.code(), new int[] {node.x(), node.y()}));
    return coordinates;
  }

  private static String tamper(java.util.function.Consumer<Map<String, Object>> mutation)
      throws JsonProcessingException {
    Map<String, Object> root =
        OBJECT_MAPPER.readValue(
            standardJson, new TypeReference<LinkedHashMap<String, Object>>() {});
    mutation.accept(root);
    return OBJECT_MAPPER.writeValueAsString(root);
  }

  @SuppressWarnings("unchecked")
  private static Map<String, Object> firstStation(Map<String, Object> root) {
    return ((List<Map<String, Object>>) root.get("stations")).get(0);
  }

  @SuppressWarnings("unchecked")
  private static Map<String, Object> firstEdge(Map<String, Object> root) {
    return ((List<Map<String, Object>>) root.get("edges")).get(0);
  }

  @SuppressWarnings("unchecked")
  private static Map<String, Object> firstEvent(Map<String, Object> root) {
    return ((List<Map<String, Object>>) root.get("events")).get(0);
  }
}
