package cn.campusbike.inventory.api;

import cn.campusbike.http.ApiException;
import cn.campusbike.http.ApiResponse;
import cn.campusbike.http.ErrorCode;
import cn.campusbike.http.RequestIdFilter;
import cn.campusbike.inventory.application.InventoryQueryService;
import cn.campusbike.inventory.application.InventoryQueryService.InventorySnapshotView;
import cn.campusbike.inventory.application.InventoryQueryService.StationRidesView;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.regex.Pattern;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 库存一致快照与站点骑行曲线只读 HTTP 接口。 */
@RestController
@RequestMapping("/api/v1")
public class InventoryController {
  private static final Pattern POSITIVE_ID = Pattern.compile("^[1-9][0-9]*$");

  private final InventoryQueryService inventory;

  public InventoryController(InventoryQueryService inventory) {
    this.inventory = inventory;
  }

  @GetMapping("/inventory")
  public ApiResponse<InventorySnapshotView> inventory(
      @RequestParam(name = "stationId", required = false) String stationId,
      @RequestParam(name = "roundId", required = false) String roundId,
      @RequestAttribute(RequestIdFilter.REQUEST_ID) String requestId) {
    Long parsedStationId = stationId == null ? null : parseId(stationId, "stationId");
    Long parsedRoundId = roundId == null ? null : parseId(roundId, "roundId");
    return new ApiResponse<>(
        0, "已读取库存快照", requestId, inventory.inventory(parsedRoundId, parsedStationId));
  }

  @GetMapping("/stations/{id}/rides")
  public ApiResponse<StationRidesView> rides(
      @PathVariable("id") String id,
      @RequestParam(name = "simFrom", required = false) String simFrom,
      @RequestParam(name = "simTo", required = false) String simTo,
      @RequestParam(name = "roundId", required = false) String roundId,
      @RequestAttribute(RequestIdFilter.REQUEST_ID) String requestId) {
    long stationId = parseId(id, "id");
    LocalDateTime parsedFrom = parseSimTime(simFrom, "simFrom");
    LocalDateTime parsedTo = parseSimTime(simTo, "simTo");
    if (parsedFrom.isAfter(parsedTo)) {
      throw new ApiException(ErrorCode.INVALID_ARGUMENT, "simFrom 不能晚于 simTo");
    }
    Long parsedRoundId = roundId == null ? null : parseId(roundId, "roundId");
    return new ApiResponse<>(
        0, "已读取站点骑行曲线", requestId, inventory.rides(stationId, parsedFrom, parsedTo, parsedRoundId));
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

  private static LocalDateTime parseSimTime(String value, String field) {
    if (value == null || value.isBlank()) {
      throw new ApiException(ErrorCode.INVALID_ARGUMENT, field + " 不能为空");
    }
    try {
      return OffsetDateTime.parse(value, DateTimeFormatter.ISO_OFFSET_DATE_TIME)
          .withOffsetSameInstant(ZoneOffset.UTC)
          .toLocalDateTime();
    } catch (DateTimeParseException failure) {
      throw new ApiException(ErrorCode.INVALID_ARGUMENT, field + " 必须为带偏移的 ISO 8601 时刻");
    }
  }
}
