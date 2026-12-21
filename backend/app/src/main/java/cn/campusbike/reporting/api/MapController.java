package cn.campusbike.reporting.api;

import cn.campusbike.http.ApiException;
import cn.campusbike.http.ApiResponse;
import cn.campusbike.http.ErrorCode;
import cn.campusbike.http.RequestIdFilter;
import cn.campusbike.reporting.application.MapQueryService;
import cn.campusbike.reporting.application.MapQueryService.CampusMapView;
import java.util.regex.Pattern;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 离线校园地图只读 HTTP 接口。 */
@RestController
@RequestMapping("/api/v1")
public class MapController {
  private static final Pattern POSITIVE_ID = Pattern.compile("^[1-9][0-9]*$");

  private final MapQueryService maps;

  public MapController(MapQueryService maps) {
    this.maps = maps;
  }

  @GetMapping("/map")
  public ApiResponse<CampusMapView> map(
      @RequestParam(name = "roundId", required = false) String roundId,
      @RequestAttribute(RequestIdFilter.REQUEST_ID) String requestId) {
    Long parsedRoundId = roundId == null ? null : parseId(roundId, "roundId");
    return new ApiResponse<>(0, "已读取校园地图", requestId, maps.campusMap(parsedRoundId));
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
