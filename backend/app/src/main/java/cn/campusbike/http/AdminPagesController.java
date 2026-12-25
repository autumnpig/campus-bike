package cn.campusbike.http;

import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.stereotype.Controller;
import org.springframework.web.HttpRequestHandler;

/**
 * 管理页面控制器。具体路径由 {@link AdminPageRouteRegistry} 自动发现后通过 {@link AdminPageHandlerMapping} 注册，统一内部转发到
 * {@code /index.html}，保持原 {@code forward:/index.html} 的响应、Content-Type 与转发行为不变。
 */
@Controller
public class AdminPagesController implements HttpRequestHandler {
  public static final String FORWARD_TARGET = "/index.html";

  @Override
  public void handleRequest(HttpServletRequest request, HttpServletResponse response)
      throws IOException, ServletException {
    request.getRequestDispatcher(FORWARD_TARGET).forward(request, response);
  }
}
