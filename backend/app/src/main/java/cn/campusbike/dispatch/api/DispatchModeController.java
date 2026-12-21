package cn.campusbike.dispatch.api;

import cn.campusbike.http.ApiException;
import cn.campusbike.http.ApiResponse;
import cn.campusbike.http.ErrorCode;
import cn.campusbike.http.IfMatchHeader;
import cn.campusbike.http.RequestIdFilter;
import cn.campusbike.identity.application.AdminPrincipal;
import cn.campusbike.simulation.application.SimulationClockCoordinator;
import cn.campusbike.simulation.domain.SimulationState;
import cn.campusbike.simulation.domain.SimulationState.Mode;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.Iterator;
import java.util.Set;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 自动／手动派车总开关 HTTP 接口。 */
@RestController
@RequestMapping("/api/v1/dispatch-mode")
public class DispatchModeController {
  private static final Set<String> MODE_FIELDS = Set.of("mode");

  private final SimulationClockCoordinator clock;

  public DispatchModeController(SimulationClockCoordinator clock) {
    this.clock = clock;
  }

  @GetMapping
  public ApiResponse<DispatchModeStateView> get(
      @RequestAttribute(RequestIdFilter.REQUEST_ID) String requestId) {
    return new ApiResponse<>(0, "已读取派车模式", requestId, view(clock.state()));
  }

  @PatchMapping
  public ApiResponse<DispatchModeStateView> update(
      @AuthenticationPrincipal AdminPrincipal admin,
      @RequestHeader(name = "If-Match", required = false) String ifMatch,
      @RequestBody JsonNode body,
      @RequestAttribute(RequestIdFilter.REQUEST_ID) String requestId) {
    long expectedVersion = IfMatchHeader.parse(ifMatch);
    Mode mode = parseMode(body);
    SimulationState state =
        clock.changeMode(
            mode, expectedVersion, new SimulationClockCoordinator.Operator(admin.id(), requestId));
    return new ApiResponse<>(0, "已切换派车模式", requestId, view(state));
  }

  private static Mode parseMode(JsonNode body) {
    if (body == null || !body.isObject()) {
      throw new ApiException(ErrorCode.INVALID_ARGUMENT, "请求体必须为 JSON 对象");
    }
    Iterator<String> names = body.fieldNames();
    while (names.hasNext()) {
      if (!MODE_FIELDS.contains(names.next())) {
        throw new ApiException(ErrorCode.INVALID_ARGUMENT, "请求体包含未知字段");
      }
    }
    JsonNode node = body.get("mode");
    if (node == null || !node.isTextual()) {
      throw new ApiException(ErrorCode.INVALID_ARGUMENT, "mode 必须为 AUTO 或 MANUAL");
    }
    String value = node.asText();
    if (!Mode.AUTO.name().equals(value) && !Mode.MANUAL.name().equals(value)) {
      throw new ApiException(ErrorCode.INVALID_ARGUMENT, "mode 必须为 AUTO 或 MANUAL");
    }
    return Mode.valueOf(value);
  }

  private static DispatchModeStateView view(SimulationState state) {
    return new DispatchModeStateView(state.mode().name(), state.modeEpoch(), state.configVersion());
  }

  public record DispatchModeStateView(String mode, long modeEpoch, long configVersion) {}
}
