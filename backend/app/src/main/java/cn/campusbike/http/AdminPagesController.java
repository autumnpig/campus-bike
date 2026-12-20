package cn.campusbike.http;

import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;

@Controller
public class AdminPagesController {
  @GetMapping({"/stations", "/dispatch-records"})
  public String adminPage() {
    return "forward:/index.html";
  }
}
