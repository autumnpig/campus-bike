package cn.campusbike.experiment;

import cn.campusbike.experiment.ExperimentComparisonService.ComparisonView;
import cn.campusbike.http.ApiException;
import cn.campusbike.http.ApiResponse;
import cn.campusbike.http.ErrorCode;
import cn.campusbike.http.RequestIdFilter;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.Iterator;
import java.util.Set;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 三组同条件对照实验接口。 */
@RestController
@RequestMapping("/api/v1/experiments")
public class ExperimentController {
  private static final Set<String> COMPARE_FIELDS = Set.of("seed", "windowStart", "windowEnd");

  private final ExperimentComparisonService experiments;

  public ExperimentController(ExperimentComparisonService experiments) {
    this.experiments = experiments;
  }

  @PostMapping("/compare")
  public ApiResponse<ComparisonView> compare(
      @RequestBody(required = false) JsonNode body,
      @RequestAttribute(RequestIdFilter.REQUEST_ID) String requestId) {
    Long seed = null;
    String windowStart = null;
    String windowEnd = null;
    if (body != null && !body.isNull()) {
      if (!body.isObject()) {
        throw new ApiException(ErrorCode.INVALID_ARGUMENT, "请求体必须为 JSON 对象");
      }
      Iterator<String> names = body.fieldNames();
      while (names.hasNext()) {
        if (!COMPARE_FIELDS.contains(names.next())) {
          throw new ApiException(ErrorCode.INVALID_ARGUMENT, "请求体包含未知字段");
        }
      }
      JsonNode seedNode = body.get("seed");
      if (seedNode != null && !seedNode.isNull()) {
        if (!seedNode.isIntegralNumber()
            || !seedNode.canConvertToLong()
            || seedNode.longValue() <= 0) {
          throw new ApiException(ErrorCode.INVALID_ARGUMENT, "seed 必须为正整数");
        }
        seed = seedNode.longValue();
      }
      windowStart = optionalText(body.get("windowStart"), "windowStart");
      windowEnd = optionalText(body.get("windowEnd"), "windowEnd");
    }
    return new ApiResponse<>(
        0, "已完成三组同条件对照实验", requestId, experiments.compare(seed, windowStart, windowEnd));
  }

  @GetMapping("/compare/latest")
  public ApiResponse<ComparisonView> latest(
      @RequestAttribute(RequestIdFilter.REQUEST_ID) String requestId) {
    return new ApiResponse<>(0, "已读取最近一次对照实验", requestId, experiments.latest());
  }

  private static String optionalText(JsonNode node, String field) {
    if (node == null || node.isNull()) {
      return null;
    }
    if (!node.isTextual() || node.asText().isBlank()) {
      throw new ApiException(ErrorCode.INVALID_ARGUMENT, field + " 必须为非空字符串");
    }
    return node.asText();
  }
}
