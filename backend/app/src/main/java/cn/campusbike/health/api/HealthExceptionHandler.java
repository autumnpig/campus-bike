package cn.campusbike.health.api;

import cn.campusbike.health.application.ServiceNotReadyException;
import cn.campusbike.http.ApiResponse;
import cn.campusbike.http.RequestIdFilter;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@RestControllerAdvice(assignableTypes = HealthController.class)
public class HealthExceptionHandler {
  private static final Logger LOG = LoggerFactory.getLogger(HealthExceptionHandler.class);

  @ExceptionHandler({DataAccessException.class, ServiceNotReadyException.class})
  public ResponseEntity<ApiResponse<HealthController.Status>> unavailable(
      RuntimeException failure, HttpServletRequest request) {
    String requestId = (String) request.getAttribute(RequestIdFilter.REQUEST_ID);
    LOG.warn("服务未就绪，requestId={}，原因={}", requestId, failure.getClass().getSimpleName());
    return ResponseEntity.status(503)
        .body(new ApiResponse<>(5001, "服务未就绪", requestId, new HealthController.Status(false)));
  }
}
