package cn.campusbike.config;

import cn.campusbike.common.Result;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

/** 基于 HttpSession 的轻量登录拦截器。 */
@Component
public class AuthInterceptor implements HandlerInterceptor {

  public static final String SESSION_ADMIN_KEY = "LOGIN_ADMIN";

  private final ObjectMapper objectMapper;

  public AuthInterceptor(ObjectMapper objectMapper) {
    this.objectMapper = objectMapper;
  }

  @Override
  public boolean preHandle(
      HttpServletRequest request, HttpServletResponse response, Object handler) throws Exception {
    if ("OPTIONS".equalsIgnoreCase(request.getMethod())) {
      return true;
    }
    HttpSession session = request.getSession(false);
    if (session != null && session.getAttribute(SESSION_ADMIN_KEY) != null) {
      return true;
    }
    response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
    response.setContentType("application/json;charset=UTF-8");
    response.getWriter().write(objectMapper.writeValueAsString(Result.error(401, "未登录或登录已过期")));
    return false;
  }
}
