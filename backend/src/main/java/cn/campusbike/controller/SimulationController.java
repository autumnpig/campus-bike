package cn.campusbike.controller;

import cn.campusbike.common.Result;
import cn.campusbike.dto.ApiRequests.SimulationControlRequest;
import cn.campusbike.dto.ApiResponses.SimulationControlResponse;
import cn.campusbike.service.SimulationService;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 仿真时钟与模式控制接口。 */
@RestController
@RequestMapping("/api/simulation")
public class SimulationController {

  private final SimulationService simulationService;

  public SimulationController(SimulationService simulationService) {
    this.simulationService = simulationService;
  }

  @PostMapping("/control")
  public Result<SimulationControlResponse> control(@RequestBody SimulationControlRequest req) {
    return Result.ok(simulationService.control(req));
  }
}
