package cn.campusbike.controller;

import cn.campusbike.common.Result;
import cn.campusbike.dto.ApiResponses.DashboardView;
import cn.campusbike.dto.ApiResponses.MapView;
import cn.campusbike.service.DashboardService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 静态路网与首页总控快照接口。 */
@RestController
@RequestMapping("/api")
public class DashboardController {

  private final DashboardService dashboardService;

  public DashboardController(DashboardService dashboardService) {
    this.dashboardService = dashboardService;
  }

  @GetMapping("/map")
  public Result<MapView> map() {
    return Result.ok(dashboardService.getMap());
  }

  @GetMapping("/dashboard")
  public Result<DashboardView> dashboard() {
    return Result.ok(dashboardService.getDashboard());
  }
}
