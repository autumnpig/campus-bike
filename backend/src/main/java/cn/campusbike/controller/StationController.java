package cn.campusbike.controller;

import cn.campusbike.common.Result;
import cn.campusbike.dto.ApiRequests.StationUpdateRequest;
import cn.campusbike.dto.ApiResponses.StationItem;
import cn.campusbike.dto.ApiResponses.StationRidesView;
import cn.campusbike.service.CampusConfigService;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 站点查询、配置编辑与借还曲线接口。 */
@RestController
@RequestMapping("/api/stations")
public class StationController {

  private final CampusConfigService configService;

  public StationController(CampusConfigService configService) {
    this.configService = configService;
  }

  @GetMapping
  public Result<List<StationItem>> list(
      @RequestParam(required = false) String area, @RequestParam(required = false) String keyword) {
    return Result.ok(configService.listStations(area, keyword));
  }

  @PutMapping("/{id}")
  public Result<StationItem> update(
      @PathVariable Long id, @RequestBody StationUpdateRequest req) {
    return Result.ok(configService.updateStation(id, req));
  }

  @GetMapping("/{id}/rides")
  public Result<StationRidesView> rides(@PathVariable Long id) {
    return Result.ok(configService.getStationRides(id));
  }
}
