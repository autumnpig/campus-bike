package cn.campusbike.dispatch.api;

import cn.campusbike.dispatch.application.DispatchQueryService;
import cn.campusbike.dispatch.application.DispatchQueryService.ReversalDetailView;
import cn.campusbike.http.ApiResponse;
import cn.campusbike.http.RequestIdFilter;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 撤销与反向补偿请求追踪 HTTP 接口。 */
@RestController
@RequestMapping("/api/v1/reversals")
public class ReversalController {
  private final DispatchQueryService queries;

  public ReversalController(DispatchQueryService queries) {
    this.queries = queries;
  }

  @GetMapping("/{requestKey}")
  public ApiResponse<ReversalDetailView> get(
      @PathVariable("requestKey") String requestKey,
      @RequestAttribute(RequestIdFilter.REQUEST_ID) String requestId) {
    return new ApiResponse<>(0, "已读取撤销与补偿记录", requestId, queries.getReversal(requestKey));
  }
}
