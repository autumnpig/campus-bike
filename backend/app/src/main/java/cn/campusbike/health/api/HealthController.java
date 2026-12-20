package cn.campusbike.health.api;

import cn.campusbike.health.application.HealthService;
import cn.campusbike.http.ApiResponse;
import cn.campusbike.http.RequestIdFilter;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class HealthController {
  private final HealthService health;

  public HealthController(HealthService health) {
    this.health = health;
  }

  @GetMapping("/api/v1/health")
  public ApiResponse<Status> getHealth(
      @RequestAttribute(RequestIdFilter.REQUEST_ID) String requestId) {
    health.requireReady();
    return new ApiResponse<>(0, "服务已就绪", requestId, new Status(true));
  }

  record Status(boolean ready) {}
}
