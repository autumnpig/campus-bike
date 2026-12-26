package cn.campusbike.controller;

import cn.campusbike.common.Result;
import cn.campusbike.dto.ApiRequests.EventUpsertRequest;
import cn.campusbike.dto.ApiResponses.EventItem;
import cn.campusbike.service.CampusConfigService;
import java.util.List;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 作息事件管理接口。 */
@RestController
@RequestMapping("/api/events")
public class EventController {

  private final CampusConfigService configService;

  public EventController(CampusConfigService configService) {
    this.configService = configService;
  }

  @GetMapping
  public Result<List<EventItem>> list() {
    return Result.ok(configService.listEvents());
  }

  @PostMapping
  public Result<EventItem> create(@RequestBody EventUpsertRequest req) {
    return Result.ok(configService.createEvent(req));
  }

  @PutMapping("/{id}")
  public Result<EventItem> update(@PathVariable Long id, @RequestBody EventUpsertRequest req) {
    return Result.ok(configService.updateEvent(id, req));
  }

  @DeleteMapping("/{id}")
  public Result<Void> delete(@PathVariable Long id) {
    configService.deleteEvent(id);
    return Result.ok();
  }
}
