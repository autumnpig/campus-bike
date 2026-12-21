package cn.campusbike.simulation.api;

import cn.campusbike.http.ApiException;
import cn.campusbike.http.ApiResponse;
import cn.campusbike.http.ErrorCode;
import cn.campusbike.http.IfMatchHeader;
import cn.campusbike.http.PageRequest;
import cn.campusbike.http.PageResult;
import cn.campusbike.http.RequestIdFilter;
import cn.campusbike.identity.application.AdminPrincipal;
import cn.campusbike.simulation.application.RoundRebuildService;
import cn.campusbike.simulation.application.RoundRebuildService.RebuildCommand;
import cn.campusbike.simulation.application.SimulationClockCoordinator;
import cn.campusbike.simulation.application.SimulationClockCoordinator.Command;
import cn.campusbike.simulation.application.SimulationClockCoordinator.Operator;
import cn.campusbike.simulation.application.SimulationQueryService;
import cn.campusbike.simulation.application.SimulationQueryService.SimulationRoundItemView;
import cn.campusbike.simulation.domain.SimulationState;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.JsonNode;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.Iterator;
import java.util.Set;
import java.util.regex.Pattern;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** 仿真时钟控制、倍速调整与轮次重建 HTTP 接口。 */
@RestController
@RequestMapping("/api/v1/simulation")
public class SimulationController {
  private static final Set<String> SPEED_FIELDS = Set.of("speed");
  private static final Set<String> REBUILD_FIELDS =
      Set.of("roundId", "transportVersion", "scenarioVersion", "startAt", "confirmed");
  private static final Pattern POSITIVE_ID = Pattern.compile("^[1-9][0-9]*$");
  private static final DateTimeFormatter OFFSET_TIME = DateTimeFormatter.ISO_OFFSET_DATE_TIME;

  private final SimulationClockCoordinator clock;
  private final RoundRebuildService rebuilds;
  private final SimulationQueryService queries;

  public SimulationController(
      SimulationClockCoordinator clock,
      RoundRebuildService rebuilds,
      SimulationQueryService queries) {
    this.clock = clock;
    this.rebuilds = rebuilds;
    this.queries = queries;
  }

  @GetMapping
  public ApiResponse<SimulationStateView> state(
      @RequestAttribute(RequestIdFilter.REQUEST_ID) String requestId) {
    return new ApiResponse<>(0, "已读取仿真状态", requestId, view(clock.state()));
  }

  @PatchMapping("/config")
  public ApiResponse<SimulationStateView> updateConfig(
      @AuthenticationPrincipal AdminPrincipal admin,
      @RequestHeader(name = "If-Match", required = false) String ifMatch,
      @RequestBody JsonNode body,
      @RequestAttribute(RequestIdFilter.REQUEST_ID) String requestId) {
    long expectedVersion = IfMatchHeader.parse(ifMatch);
    BigDecimal speed = parseSpeed(body);
    SimulationState state =
        clock.changeSpeed(speed, expectedVersion, new Operator(admin.id(), requestId));
    return new ApiResponse<>(0, "已更新仿真倍速", requestId, view(state));
  }

  @PostMapping("/start")
  public ApiResponse<SimulationStateView> start(
      @AuthenticationPrincipal AdminPrincipal admin,
      @RequestHeader(name = "If-Match", required = false) String ifMatch,
      @RequestHeader(name = "Idempotency-Key", required = false) String idempotencyKey,
      @RequestBody(required = false) String rawBody,
      @RequestAttribute(RequestIdFilter.REQUEST_ID) String requestId) {
    requireEmptyBody(rawBody);
    long expectedVersion = IfMatchHeader.parse(ifMatch);
    requireKey(idempotencyKey);
    SimulationState state =
        clock.start(
            expectedVersion, new Command(new Operator(admin.id(), requestId), idempotencyKey));
    return new ApiResponse<>(0, "已启动仿真", requestId, view(state));
  }

  @PostMapping("/pause")
  public ApiResponse<SimulationStateView> pause(
      @AuthenticationPrincipal AdminPrincipal admin,
      @RequestHeader(name = "If-Match", required = false) String ifMatch,
      @RequestHeader(name = "Idempotency-Key", required = false) String idempotencyKey,
      @RequestBody(required = false) String rawBody,
      @RequestAttribute(RequestIdFilter.REQUEST_ID) String requestId) {
    requireEmptyBody(rawBody);
    long expectedVersion = IfMatchHeader.parse(ifMatch);
    requireKey(idempotencyKey);
    SimulationState state =
        clock.pause(
            expectedVersion, new Command(new Operator(admin.id(), requestId), idempotencyKey));
    return new ApiResponse<>(0, "已暂停仿真", requestId, view(state));
  }

  @PostMapping("/stop")
  public ApiResponse<SimulationStateView> stop(
      @AuthenticationPrincipal AdminPrincipal admin,
      @RequestHeader(name = "If-Match", required = false) String ifMatch,
      @RequestHeader(name = "Idempotency-Key", required = false) String idempotencyKey,
      @RequestBody(required = false) String rawBody,
      @RequestAttribute(RequestIdFilter.REQUEST_ID) String requestId) {
    requireEmptyBody(rawBody);
    long expectedVersion = IfMatchHeader.parse(ifMatch);
    requireKey(idempotencyKey);
    SimulationState state =
        clock.stop(
            expectedVersion, new Command(new Operator(admin.id(), requestId), idempotencyKey));
    return new ApiResponse<>(0, "已停止仿真", requestId, view(state));
  }

  @PostMapping("/step")
  public ApiResponse<SimulationStateView> step(
      @AuthenticationPrincipal AdminPrincipal admin,
      @RequestHeader(name = "If-Match", required = false) String ifMatch,
      @RequestHeader(name = "Idempotency-Key", required = false) String idempotencyKey,
      @RequestBody(required = false) String rawBody,
      @RequestAttribute(RequestIdFilter.REQUEST_ID) String requestId) {
    requireEmptyBody(rawBody);
    long expectedVersion = IfMatchHeader.parse(ifMatch);
    requireKey(idempotencyKey);
    SimulationState state =
        clock.step(
            expectedVersion, new Command(new Operator(admin.id(), requestId), idempotencyKey));
    return new ApiResponse<>(0, "已单步推进仿真", requestId, view(state));
  }

  private static void requireEmptyBody(String rawBody) {
    if (rawBody != null && !rawBody.isBlank()) {
      throw new ApiException(ErrorCode.INVALID_ARGUMENT, "该仿真控制接口不接受请求体");
    }
  }

  @GetMapping("/rounds")
  public ApiResponse<PageResult<SimulationRoundItemView>> rounds(
      @RequestParam(name = "page", required = false) String page,
      @RequestParam(name = "size", required = false) String size,
      @RequestParam(name = "sort", required = false) String sort,
      @RequestAttribute(RequestIdFilter.REQUEST_ID) String requestId) {
    PageRequest paging = PageRequest.parse(page, size, sort, SimulationQueryService.SORT_FIELDS);
    return new ApiResponse<>(0, "已读取仿真轮次", requestId, queries.list(paging));
  }

  @PostMapping("/rounds")
  @ResponseStatus(HttpStatus.CREATED)
  public ApiResponse<SimulationStateView> rebuild(
      @AuthenticationPrincipal AdminPrincipal admin,
      @RequestHeader(name = "If-Match", required = false) String ifMatch,
      @RequestHeader(name = "Idempotency-Key", required = false) String idempotencyKey,
      @RequestBody JsonNode body,
      @RequestAttribute(RequestIdFilter.REQUEST_ID) String requestId) {
    long expectedVersion = IfMatchHeader.parse(ifMatch);
    requireKey(idempotencyKey);
    RebuildCommand command = parseRebuild(body, admin.id(), requestId, idempotencyKey);
    SimulationState state = rebuilds.rebuild(expectedVersion, command);
    return new ApiResponse<>(0, "已重建仿真轮次", requestId, view(state));
  }

  private static BigDecimal parseSpeed(JsonNode body) {
    if (body == null || !body.isObject()) {
      throw new ApiException(ErrorCode.INVALID_ARGUMENT, "请求体必须为 JSON 对象");
    }
    requireOnlyFields(body, SPEED_FIELDS);
    JsonNode node = body.get("speed");
    if (node == null || !node.isNumber()) {
      throw new ApiException(ErrorCode.INVALID_ARGUMENT, "speed 必须为数字");
    }
    BigDecimal speed;
    try {
      speed = new BigDecimal(node.asText());
    } catch (NumberFormatException failure) {
      throw new ApiException(ErrorCode.INVALID_ARGUMENT, "speed 必须为数字");
    }
    if (speed.signum() <= 0 || speed.compareTo(BigDecimal.valueOf(3600)) > 0) {
      throw new ApiException(ErrorCode.INVALID_ARGUMENT, "speed 必须大于 0 且不超过 3600");
    }
    if (speed.stripTrailingZeros().scale() > 2) {
      throw new ApiException(ErrorCode.INVALID_ARGUMENT, "speed 最多保留两位小数");
    }
    return speed;
  }

  private static RebuildCommand parseRebuild(
      JsonNode body, long adminId, String requestId, String idempotencyKey) {
    if (body == null || !body.isObject()) {
      throw new ApiException(ErrorCode.INVALID_ARGUMENT, "请求体必须为 JSON 对象");
    }
    requireOnlyFields(body, REBUILD_FIELDS);
    long roundId = parseId(body.get("roundId"), "roundId");
    String transportVersion = requireText(body.get("transportVersion"), "transportVersion", 128);
    String scenarioVersion = requireText(body.get("scenarioVersion"), "scenarioVersion", 64);
    JsonNode confirmedNode = body.get("confirmed");
    if (confirmedNode == null || !confirmedNode.isBoolean()) {
      throw new ApiException(ErrorCode.INVALID_ARGUMENT, "confirmed 必须为布尔值");
    }
    Instant startAt = parseStartAt(body.get("startAt"));
    return new RebuildCommand(
        roundId,
        transportVersion,
        scenarioVersion,
        startAt,
        confirmedNode.booleanValue(),
        adminId,
        requestId,
        idempotencyKey);
  }

  private static Instant parseStartAt(JsonNode node) {
    if (node == null || node.isNull()) {
      return null;
    }
    if (!node.isTextual()) {
      throw new ApiException(ErrorCode.INVALID_ARGUMENT, "startAt 必须为带偏移的 ISO 8601 时刻");
    }
    try {
      return OffsetDateTime.parse(node.asText(), DateTimeFormatter.ISO_OFFSET_DATE_TIME)
          .toInstant();
    } catch (DateTimeParseException failure) {
      throw new ApiException(ErrorCode.INVALID_ARGUMENT, "startAt 必须为带偏移的 ISO 8601 时刻");
    }
  }

  private static String requireText(JsonNode node, String field, int maxLength) {
    if (node == null
        || !node.isTextual()
        || node.asText().isBlank()
        || node.asText().length() > maxLength) {
      throw new ApiException(
          ErrorCode.INVALID_ARGUMENT, field + " 必须为 1 到 " + maxLength + " 个字符的字符串");
    }
    return node.asText();
  }

  private static long parseId(JsonNode node, String field) {
    if (node == null || !node.isTextual() || !POSITIVE_ID.matcher(node.asText()).matches()) {
      throw new ApiException(ErrorCode.INVALID_ARGUMENT, field + " 必须为正整数字符串");
    }
    try {
      return Long.parseLong(node.asText());
    } catch (NumberFormatException failure) {
      throw new ApiException(ErrorCode.INVALID_ARGUMENT, field + " 超出范围");
    }
  }

  private static void requireOnlyFields(JsonNode body, Set<String> allowed) {
    Iterator<String> names = body.fieldNames();
    while (names.hasNext()) {
      if (!allowed.contains(names.next())) {
        throw new ApiException(ErrorCode.INVALID_ARGUMENT, "请求体包含未知字段");
      }
    }
  }

  private static void requireKey(String idempotencyKey) {
    if (idempotencyKey == null || idempotencyKey.isBlank()) {
      throw new ApiException(ErrorCode.INVALID_ARGUMENT, "缺少 Idempotency-Key 请求头");
    }
  }

  private static SimulationStateView view(SimulationState state) {
    return new SimulationStateView(
        Long.toString(state.roundId()),
        state.scenarioVersion(),
        state.seed(),
        state.clock().name(),
        state.mode().name(),
        state.modeEpoch(),
        formatTime(state.simAt()),
        formatTime(state.startAt()),
        state.speed(),
        state.tickSeconds(),
        state.cursorNo(),
        state.phase().name(),
        state.configVersion(),
        formatTime(state.stepTargetSimAt()),
        state.lastCode());
  }

  private static String formatTime(Instant value) {
    return value == null ? null : OFFSET_TIME.format(value.atOffset(ZoneOffset.UTC));
  }

  public record SimulationStateView(
      String roundId,
      String scenarioVersion,
      long seed,
      String clock,
      String mode,
      long modeEpoch,
      String simAt,
      String startAt,
      BigDecimal speed,
      int tickSeconds,
      long cursorNo,
      String phase,
      long configVersion,
      @JsonInclude(JsonInclude.Include.NON_NULL) String stepTargetSimAt,
      int lastCode) {}
}
