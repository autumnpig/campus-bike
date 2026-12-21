package cn.campusbike.campus.api;

import cn.campusbike.campus.application.TruckConfigService;
import cn.campusbike.campus.application.TruckConfigService.CreateCommand;
import cn.campusbike.campus.application.TruckConfigService.TruckView;
import cn.campusbike.campus.application.TruckConfigService.TrucksFilter;
import cn.campusbike.campus.application.TruckConfigService.UpdateCommand;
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
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** 调度车队 HTTP 接口。 */
@RestController
@RequestMapping("/api/v1/trucks")
public class TruckController {
  private static final Set<String> SORT_FIELDS =
      Set.of(
          "code",
          "area",
          "capacity",
          "enabled",
          "state",
          "cargo",
          "availableAt",
          "createdAt",
          "updatedAt");
  private static final Set<String> UPDATE_FIELDS = Set.of("capacity", "area", "enabled");
  private static final Pattern POSITIVE_ID = Pattern.compile("^[1-9][0-9]*$");

  private final TruckConfigService trucks;

  public TruckController(TruckConfigService trucks) {
    this.trucks = trucks;
  }

  @GetMapping
  public ApiResponse<PageResult<TruckView>> list(
      @RequestParam(name = "area", required = false) String area,
      @RequestParam(name = "enabled", required = false) Boolean enabled,
      @RequestParam(name = "state", required = false) String state,
      @RequestParam(name = "roundId", required = false) String roundId,
      @RequestParam(name = "page", required = false) String page,
      @RequestParam(name = "size", required = false) String size,
      @RequestParam(name = "sort", required = false) String sort,
      @RequestAttribute(RequestIdFilter.REQUEST_ID) String requestId) {
    Long parsedRoundId = roundId == null ? null : parseId(roundId, "roundId");
    PageRequest paging = PageRequest.parse(page, size, sort, SORT_FIELDS);
    return new ApiResponse<>(
        0,
        "已读取调度车队",
        requestId,
        trucks.list(new TrucksFilter(area, enabled, state, parsedRoundId), paging));
  }

  @PostMapping
  @ResponseStatus(HttpStatus.CREATED)
  public ApiResponse<TruckView> create(
      @AuthenticationPrincipal AdminPrincipal admin,
      @RequestHeader(name = "Idempotency-Key", required = false) String idempotencyKey,
      @RequestBody TruckCreateRequest body,
      @RequestAttribute(RequestIdFilter.REQUEST_ID) String requestId) {
    return new ApiResponse<>(
        0,
        "已创建调度车",
        requestId,
        trucks.create(
            admin.id(),
            requestId,
            idempotencyKey,
            new CreateCommand(body.code(), body.nodeCode(), body.area(), body.capacity())));
  }

  @PatchMapping("/{id}")
  public ApiResponse<TruckView> update(
      @AuthenticationPrincipal AdminPrincipal admin,
      @PathVariable("id") String id,
      @RequestHeader(name = "If-Match", required = false) String ifMatch,
      @RequestBody JsonNode body,
      @RequestAttribute(RequestIdFilter.REQUEST_ID) String requestId) {
    long truckId = parseId(id, "id");
    long version = IfMatchHeader.parse(ifMatch);
    return new ApiResponse<>(
        0,
        "已更新调度车",
        requestId,
        trucks.update(admin.id(), requestId, truckId, version, updateCommand(body)));
  }

  private static UpdateCommand updateCommand(JsonNode body) {
    if (body == null || !body.isObject()) {
      throw new ApiException(ErrorCode.INVALID_ARGUMENT, "请求体必须为 JSON 对象");
    }
    Iterator<String> names = body.fieldNames();
    while (names.hasNext()) {
      if (!UPDATE_FIELDS.contains(names.next())) {
        throw new ApiException(ErrorCode.INVALID_ARGUMENT, "请求体包含未知字段");
      }
    }
    if (body.isEmpty()) {
      throw new ApiException(ErrorCode.INVALID_ARGUMENT, "至少需要修改一个字段");
    }

    boolean capacitySpecified = body.has("capacity");
    Integer capacity = null;
    if (capacitySpecified) {
      JsonNode node = body.get("capacity");
      if (node == null || !node.isIntegralNumber() || !node.canConvertToInt()) {
        throw new ApiException(ErrorCode.INVALID_ARGUMENT, "capacity 必须为 1 到 30 的整数");
      }
      capacity = node.intValue();
    }

    boolean areaSpecified = body.has("area");
    String area = null;
    if (areaSpecified) {
      JsonNode node = body.get("area");
      if (node != null && !node.isNull()) {
        if (!node.isTextual()) {
          throw new ApiException(ErrorCode.INVALID_ARGUMENT, "area 必须为字符串或空");
        }
        area = node.textValue();
      }
    }

    boolean enabledSpecified = body.has("enabled");
    Boolean enabled = null;
    if (enabledSpecified) {
      JsonNode node = body.get("enabled");
      if (node == null || !node.isBoolean()) {
        throw new ApiException(ErrorCode.INVALID_ARGUMENT, "enabled 必须为布尔值");
      }
      enabled = node.booleanValue();
    }

    return new UpdateCommand(
        capacitySpecified, capacity, areaSpecified, area, enabledSpecified, enabled);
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

  public record TruckCreateRequest(String code, String nodeCode, String area, Integer capacity) {}
}
