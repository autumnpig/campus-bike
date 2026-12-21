package cn.campusbike.campus.api;

import cn.campusbike.campus.application.StationConfigService;
import cn.campusbike.campus.application.StationConfigService.PolicyView;
import cn.campusbike.campus.application.StationConfigService.StationView;
import cn.campusbike.campus.application.StationConfigService.StationsFilter;
import cn.campusbike.campus.application.StationConfigService.UpdatePolicyCommand;
import cn.campusbike.campus.application.StationConfigService.UpdateStationCommand;
import cn.campusbike.http.ApiException;
import cn.campusbike.http.ApiResponse;
import cn.campusbike.http.ErrorCode;
import cn.campusbike.http.IfMatchHeader;
import cn.campusbike.http.PageRequest;
import cn.campusbike.http.PageResult;
import cn.campusbike.http.RequestIdFilter;
import cn.campusbike.identity.application.AdminPrincipal;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.Iterator;
import java.util.Set;
import java.util.regex.Pattern;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 站点、阈值策略 HTTP 接口。 */
@RestController
@RequestMapping("/api/v1/stations")
public class StationController {
  private static final Set<String> SORT_FIELDS =
      Set.of("code", "name", "area", "capacity", "updatedAt");
  private static final Set<String> STATION_UPDATE_FIELDS = Set.of("name", "capacity");
  private static final Set<String> POLICY_UPDATE_FIELDS =
      Set.of("baseTarget", "urgentPct", "triggerPct", "clearPct", "cooldownMinutes");
  private static final Pattern POSITIVE_ID = Pattern.compile("^[1-9][0-9]*$");

  private final StationConfigService stations;

  public StationController(StationConfigService stations) {
    this.stations = stations;
  }

  @GetMapping
  public ApiResponse<PageResult<StationView>> list(
      @RequestParam(name = "keyword", required = false) String keyword,
      @RequestParam(name = "area", required = false) String area,
      @RequestParam(name = "page", required = false) String page,
      @RequestParam(name = "size", required = false) String size,
      @RequestParam(name = "sort", required = false) String sort,
      @RequestAttribute(RequestIdFilter.REQUEST_ID) String requestId) {
    PageRequest paging = PageRequest.parse(page, size, sort, SORT_FIELDS);
    return new ApiResponse<>(
        0, "已读取站点列表", requestId, stations.list(new StationsFilter(keyword, area), paging));
  }

  @GetMapping("/{id}")
  public ApiResponse<StationView> get(
      @PathVariable("id") String id,
      @RequestAttribute(RequestIdFilter.REQUEST_ID) String requestId) {
    return new ApiResponse<>(0, "已读取站点详情", requestId, stations.get(parseId(id, "id")));
  }

  @PatchMapping("/{id}")
  public ApiResponse<StationView> update(
      @AuthenticationPrincipal AdminPrincipal admin,
      @PathVariable("id") String id,
      @RequestHeader(name = "If-Match", required = false) String ifMatch,
      @RequestBody JsonNode body,
      @RequestAttribute(RequestIdFilter.REQUEST_ID) String requestId) {
    long stationId = parseId(id, "id");
    long version = IfMatchHeader.parse(ifMatch);
    return new ApiResponse<>(
        0,
        "已更新站点",
        requestId,
        stations.updateStation(
            admin.id(), requestId, stationId, version, stationUpdateCommand(body)));
  }

  @GetMapping("/{id}/policy")
  public ApiResponse<PolicyView> getPolicy(
      @PathVariable("id") String id,
      @RequestAttribute(RequestIdFilter.REQUEST_ID) String requestId) {
    return new ApiResponse<>(0, "已读取站点策略", requestId, stations.getPolicy(parseId(id, "id")));
  }

  @PatchMapping("/{id}/policy")
  public ApiResponse<PolicyView> updatePolicy(
      @AuthenticationPrincipal AdminPrincipal admin,
      @PathVariable("id") String id,
      @RequestHeader(name = "If-Match", required = false) String ifMatch,
      @RequestBody JsonNode body,
      @RequestAttribute(RequestIdFilter.REQUEST_ID) String requestId) {
    long stationId = parseId(id, "id");
    long version = IfMatchHeader.parse(ifMatch);
    return new ApiResponse<>(
        0,
        "已更新站点策略",
        requestId,
        stations.updatePolicy(
            admin.id(), requestId, stationId, version, policyUpdateCommand(body)));
  }

  private static UpdateStationCommand stationUpdateCommand(JsonNode body) {
    requireKnownFields(body, STATION_UPDATE_FIELDS);
    boolean nameSpecified = body.has("name");
    String name = null;
    if (nameSpecified) {
      JsonNode node = body.get("name");
      if (node == null || !node.isTextual()) {
        throw new ApiException(ErrorCode.INVALID_ARGUMENT, "name 必须为字符串");
      }
      name = node.textValue();
    }
    boolean capacitySpecified = body.has("capacity");
    Integer capacity = null;
    if (capacitySpecified) {
      capacity = requireInteger(body.get("capacity"), "capacity");
    }
    return new UpdateStationCommand(nameSpecified, name, capacitySpecified, capacity);
  }

  private static UpdatePolicyCommand policyUpdateCommand(JsonNode body) {
    requireKnownFields(body, POLICY_UPDATE_FIELDS);
    boolean baseTargetSpecified = body.has("baseTarget");
    boolean urgentPctSpecified = body.has("urgentPct");
    boolean triggerPctSpecified = body.has("triggerPct");
    boolean clearPctSpecified = body.has("clearPct");
    boolean cooldownMinutesSpecified = body.has("cooldownMinutes");
    return new UpdatePolicyCommand(
        baseTargetSpecified,
        baseTargetSpecified ? requireInteger(body.get("baseTarget"), "baseTarget") : null,
        urgentPctSpecified,
        urgentPctSpecified ? requireInteger(body.get("urgentPct"), "urgentPct") : null,
        triggerPctSpecified,
        triggerPctSpecified ? requireInteger(body.get("triggerPct"), "triggerPct") : null,
        clearPctSpecified,
        clearPctSpecified ? requireInteger(body.get("clearPct"), "clearPct") : null,
        cooldownMinutesSpecified,
        cooldownMinutesSpecified
            ? requireInteger(body.get("cooldownMinutes"), "cooldownMinutes")
            : null);
  }

  private static void requireKnownFields(JsonNode body, Set<String> allowed) {
    if (body == null || !body.isObject()) {
      throw new ApiException(ErrorCode.INVALID_ARGUMENT, "请求体必须为 JSON 对象");
    }
    Iterator<String> names = body.fieldNames();
    while (names.hasNext()) {
      if (!allowed.contains(names.next())) {
        throw new ApiException(ErrorCode.INVALID_ARGUMENT, "请求体包含未知字段");
      }
    }
    if (body.isEmpty()) {
      throw new ApiException(ErrorCode.INVALID_ARGUMENT, "至少需要修改一个字段");
    }
  }

  private static int requireInteger(JsonNode node, String field) {
    if (node == null || !node.isIntegralNumber() || !node.canConvertToInt()) {
      throw new ApiException(ErrorCode.INVALID_ARGUMENT, field + " 必须为整数");
    }
    return node.intValue();
  }

  private static long parseId(String value, String field) {
    if (value == null || !POSITIVE_ID.matcher(value).matches()) {
      throw new ApiException(ErrorCode.INVALID_ARGUMENT, field + " 必须为正整数字符串");
    }
    try {
      return Long.parseLong(value);
    } catch (NumberFormatException failure) {
      throw new ApiException(ErrorCode.INVALID_ARGUMENT, field + " 超出范围");
    }
  }
}
