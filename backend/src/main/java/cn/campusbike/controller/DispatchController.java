package cn.campusbike.controller;

import cn.campusbike.common.Result;
import cn.campusbike.dto.ApiRequests.ExecuteDispatchRequest;
import cn.campusbike.dto.ApiRequests.ReportTaskRequest;
import cn.campusbike.dto.ApiResponses.PlanItem;
import cn.campusbike.dto.ApiResponses.TaskItem;
import cn.campusbike.service.DispatchService;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 调度任务上报、执行派车与调度记录查询接口。 */
@RestController
@RequestMapping("/api/dispatch")
public class DispatchController {

  private final DispatchService dispatchService;

  public DispatchController(DispatchService dispatchService) {
    this.dispatchService = dispatchService;
  }

  @PostMapping("/report")
  public Result<TaskItem> report(@RequestBody ReportTaskRequest req) {
    return Result.ok(dispatchService.reportTask(req));
  }

  @PostMapping("/execute")
  public Result<PlanItem> execute(@RequestBody(required = false) ExecuteDispatchRequest req) {
    return Result.ok(dispatchService.executeDispatch(req, "MANUAL"));
  }

  @GetMapping("/plans")
  public Result<List<PlanItem>> plans(
      @RequestParam(required = false) String source,
      @RequestParam(required = false) String state,
      @RequestParam(required = false) String keyword) {
    return Result.ok(dispatchService.listPlans(source, state, keyword));
  }
}
