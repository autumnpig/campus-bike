package cn.campusbike.campus.api;

import cn.campusbike.campus.application.EventConfigService;
import cn.campusbike.campus.application.EventConfigService.CreateCommand;
import cn.campusbike.campus.application.EventConfigService.EventDetailView;
import cn.campusbike.campus.application.EventConfigService.EventSummaryView;
import cn.campusbike.campus.application.EventConfigService.EventsFilter;
import cn.campusbike.campus.application.EventConfigService.TargetInput;
import cn.campusbike.campus.application.EventConfigService.UpdateCommand;
import cn.campusbike.http.ApiException;
import cn.campusbike.http.ApiResponse;
import cn.campusbike.http.ErrorCode;
import cn.campusbike.http.IfMatchHeader;
import cn.campusbike.http.PageRequest;
import cn.campusbike.http.PageResult;
import cn.campusbike.http.RequestIdFilter;
import cn.campusbike.identity.application.AdminPrincipal;
import java.util.List;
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

/** 校园作息事件 HTTP 接口。 */
@RestController
@RequestMapping("/api/v1/events")
public class EventController {
  private static final Set<String> SORT_FIELDS = Set.of("localTime", "createdAt", "updatedAt");
  private static final Pattern POSITIVE_ID = Pattern.compile("^[1-9][0-9]*$");

  private final EventConfigService events;

  public EventController(EventConfigService events) {
    this.events = events;
  }

  @GetMapping
  public ApiResponse<PageResult<EventSummaryView>> list(
      @RequestParam(name = "kind", required = false) String kind,
      @RequestParam(name = "enabled", required = false) Boolean enabled,
      @RequestParam(name = "stationId", required = false) String stationId,
      @RequestParam(name = "page", required = false) String page,
      @RequestParam(name = "size", required = false) String size,
      @RequestParam(name = "sort", required = false) String sort,
      @RequestAttribute(RequestIdFilter.REQUEST_ID) String requestId) {
    Long parsedStationId = stationId == null ? null : parseId(stationId, "stationId");
    PageRequest paging = PageRequest.parse(page, size, sort, SORT_FIELDS);
    return new ApiResponse<>(
        0,
        "已读取作息事件",
        requestId,
        events.list(new EventsFilter(kind, enabled, parsedStationId), paging));
  }

  @GetMapping("/{id}")
  public ApiResponse<EventDetailView> get(
      @PathVariable("id") String id,
      @RequestAttribute(RequestIdFilter.REQUEST_ID) String requestId) {
    return new ApiResponse<>(0, "已读取作息事件", requestId, events.get(parseId(id, "id")));
  }

  @PostMapping
  @ResponseStatus(HttpStatus.CREATED)
  public ApiResponse<EventDetailView> create(
      @AuthenticationPrincipal AdminPrincipal admin,
      @RequestHeader(name = "Idempotency-Key", required = false) String idempotencyKey,
      @RequestBody EventCreateRequest body,
      @RequestAttribute(RequestIdFilter.REQUEST_ID) String requestId) {
    return new ApiResponse<>(
        0,
        "已创建作息事件",
        requestId,
        events.create(
            admin.id(),
            requestId,
            idempotencyKey,
            new CreateCommand(
                body.name(),
                body.kind(),
                body.localTime(),
                body.weekdays(),
                body.enabled(),
                targets(body.targets()))));
  }

  @PatchMapping("/{id}")
  public ApiResponse<EventDetailView> update(
      @AuthenticationPrincipal AdminPrincipal admin,
      @PathVariable("id") String id,
      @RequestHeader(name = "If-Match", required = false) String ifMatch,
      @RequestBody EventUpdateRequest body,
      @RequestAttribute(RequestIdFilter.REQUEST_ID) String requestId) {
    long eventId = parseId(id, "id");
    long version = IfMatchHeader.parse(ifMatch);
    return new ApiResponse<>(
        0,
        "已更新作息事件",
        requestId,
        events.update(
            admin.id(),
            requestId,
            eventId,
            version,
            new UpdateCommand(
                body.name(),
                body.kind(),
                body.localTime(),
                body.weekdays(),
                body.enabled(),
                targets(body.targets()))));
  }

  private static List<TargetInput> targets(List<TargetRequest> targets) {
    if (targets == null) {
      return null;
    }
    return targets.stream()
        .map(
            target ->
                target == null
                    ? null
                    : new TargetInput(
                        target.stationId(),
                        target.targetMode(),
                        target.targetValue(),
                        target.direction(),
                        target.rationale()))
        .toList();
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

  public record TargetRequest(
      String stationId,
      String targetMode,
      Integer targetValue,
      String direction,
      String rationale) {}

  public record EventCreateRequest(
      String name,
      String kind,
      String localTime,
      List<Integer> weekdays,
      Boolean enabled,
      List<TargetRequest> targets) {}

  public record EventUpdateRequest(
      String name,
      String kind,
      String localTime,
      List<Integer> weekdays,
      Boolean enabled,
      List<TargetRequest> targets) {}
}
