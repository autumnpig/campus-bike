package cn.campusbike.controller;

import cn.campusbike.common.Result;
import cn.campusbike.dto.ApiRequests.TruckUpdateRequest;
import cn.campusbike.dto.ApiResponses.TruckItem;
import cn.campusbike.service.CampusConfigService;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 调度车列表与配置管理接口。 */
@RestController
@RequestMapping("/api/trucks")
public class TruckController {

  private final CampusConfigService configService;

  public TruckController(CampusConfigService configService) {
    this.configService = configService;
  }

  @GetMapping
  public Result<List<TruckItem>> list() {
    return Result.ok(configService.listTrucks());
  }

  @PutMapping("/{id}")
  public Result<TruckItem> update(@PathVariable Long id, @RequestBody TruckUpdateRequest req) {
    return Result.ok(configService.updateTruck(id, req));
  }
}
