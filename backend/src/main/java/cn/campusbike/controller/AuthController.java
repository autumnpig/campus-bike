package cn.campusbike.controller;

import cn.campusbike.common.BusinessException;
import cn.campusbike.common.PasswordUtil;
import cn.campusbike.common.Result;
import cn.campusbike.config.AuthInterceptor;
import cn.campusbike.dto.ApiRequests.LoginRequest;
import cn.campusbike.dto.ApiResponses.AdminUser;
import cn.campusbike.entity.SysAdmin;
import cn.campusbike.mapper.SysAdminMapper;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 管理员会话认证与健康检查接口。 */
@RestController
@RequestMapping("/api")
public class AuthController {

  private final SysAdminMapper adminMapper;

  public AuthController(SysAdminMapper adminMapper) {
    this.adminMapper = adminMapper;
  }

  @GetMapping("/health")
  public Result<Map<String, Object>> health() {
    return Result.ok(Map.of("ready", true));
  }

  @PostMapping("/auth/login")
  public Result<AdminUser> login(@RequestBody LoginRequest req, HttpServletRequest request) {
    if (req == null
        || req.username() == null
        || req.username().isBlank()
        || req.password() == null
        || req.password().isBlank()) {
      throw BusinessException.badRequest("请输入用户名和密码");
    }
    SysAdmin admin =
        adminMapper.selectOne(
            new LambdaQueryWrapper<SysAdmin>().eq(SysAdmin::getUsername, req.username().trim()));
    if (admin == null || !PasswordUtil.matches(req.password(), admin.getPasswordHash())) {
      throw BusinessException.unauthorized("用户名或密码错误");
    }
    AdminUser user = new AdminUser(admin.getId(), admin.getUsername(), admin.getRole());
    HttpSession session = request.getSession(true);
    session.setAttribute(AuthInterceptor.SESSION_ADMIN_KEY, user);
    return Result.ok(user);
  }

  @PostMapping("/auth/logout")
  public Result<Void> logout(HttpServletRequest request) {
    HttpSession session = request.getSession(false);
    if (session != null) {
      session.invalidate();
    }
    return Result.ok();
  }

  @GetMapping("/auth/me")
  public Result<AdminUser> me(HttpServletRequest request) {
    HttpSession session = request.getSession(false);
    Object attr = session == null ? null : session.getAttribute(AuthInterceptor.SESSION_ADMIN_KEY);
    if (!(attr instanceof AdminUser user)) {
      throw BusinessException.unauthorized("未登录或登录已过期");
    }
    return Result.ok(user);
  }
}
