package cn.campusbike.dispatch.api;

import cn.campusbike.dispatch.application.BatchRetryService;
import cn.campusbike.dispatch.application.DispatchQueryService;
import cn.campusbike.dispatch.application.DispatchQueryService.BatchDetailView;
import cn.campusbike.http.ApiException;
import cn.campusbike.http.ApiResponse;
import cn.campusbike.http.ErrorCode;
import cn.campusbike.http.RequestIdFilter;
import cn.campusbike.identity.application.AdminPrincipal;
import java.time.Instant;
import java.util.regex.Pattern;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** 执行批次查询与人工重试 HTTP 接口。 */
@RestController
@RequestMapping("/api/v1/batches")
public class BatchController {
  private static final Pattern POSITIVE_ID = Pattern.compile("^[1-9][0-9]*$");

  private final DispatchQueryService queries;
  private final BatchRetryService retries;

  public BatchController(DispatchQueryService queries, BatchRetryService retries) {
    this.queries = queries;
    this.retries = retries;
  }

  @GetMapping("/{id}")
  public ApiResponse<BatchDetailView> get(
      @PathVariable("id") String id,
      @RequestAttribute(RequestIdFilter.REQUEST_ID) String requestId) {
    return new ApiResponse<>(0, "已读取执行批次", requestId, queries.getBatch(parseId(id, "id")));
  }

  @PostMapping("/{id}/retry")
  @ResponseStatus(HttpStatus.ACCEPTED)
  public ApiResponse<BatchRetryAcceptedView> retry(
      @AuthenticationPrincipal AdminPrincipal admin,
      @PathVariable("id") String id,
      @RequestHeader(name = "Idempotency-Key", required = false) String idempotencyKey,
      @RequestBody(required = false) String rawBody,
      @RequestAttribute(RequestIdFilter.REQUEST_ID) String requestId) {
    if (rawBody != null && !rawBody.isBlank()) {
      throw new ApiException(ErrorCode.INVALID_ARGUMENT, "批次重试接口不接受请求体");
    }
    long batchId = parseId(id, "id");
    var accepted =
        retries.acceptManualRetry(batchId, admin.id(), requestId, idempotencyKey, Instant.now());
    return new ApiResponse<>(
        0,
        "已受理批次重试",
        requestId,
        new BatchRetryAcceptedView(
            Long.toString(accepted.batchId()), accepted.state(), accepted.retryCount()));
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

  public record BatchRetryAcceptedView(String id, String state, int retryCount) {}
}
