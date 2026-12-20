package cn.campusbike.identity.api;

import cn.campusbike.http.ApiResponse;
import cn.campusbike.http.RequestIdFilter;
import cn.campusbike.identity.application.AdminPrincipal;
import cn.campusbike.identity.application.IdentityService;
import com.fasterxml.jackson.databind.JsonNode;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.MediaType;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.authentication.logout.SecurityContextLogoutHandler;
import org.springframework.security.web.authentication.session.SessionAuthenticationStrategy;
import org.springframework.security.web.context.SecurityContextRepository;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/auth")
public class AuthController {
  private final IdentityService identity;
  private final SessionAuthenticationStrategy sessions;
  private final SecurityContextRepository contexts;
  private final SecurityContextLogoutHandler logoutHandler;

  public AuthController(
      IdentityService identity,
      SessionAuthenticationStrategy sessions,
      SecurityContextRepository contexts,
      SecurityContextLogoutHandler logoutHandler) {
    this.identity = identity;
    this.sessions = sessions;
    this.contexts = contexts;
    this.logoutHandler = logoutHandler;
  }

  @GetMapping("/csrf")
  public ApiResponse<Csrf> csrf(
      @RequestAttribute(name = "org.springframework.security.web.csrf.CsrfToken") CsrfToken token,
      @RequestAttribute(RequestIdFilter.REQUEST_ID) String requestId) {
    return new ApiResponse<>(
        0, "已获取写入凭据", requestId, new Csrf(token.getHeaderName(), token.getToken()));
  }

  @PostMapping(value = "/login", consumes = MediaType.APPLICATION_JSON_VALUE)
  public ApiResponse<Login> login(
      @RequestBody Credentials credentials,
      HttpServletRequest request,
      HttpServletResponse response,
      @RequestAttribute(RequestIdFilter.REQUEST_ID) String requestId) {
    var authentication =
        identity.login(
            requireText(credentials.username()),
            requireText(credentials.password()),
            request.getRemoteAddr(),
            requestId);
    sessions.onAuthentication(authentication, request, response);
    var context = SecurityContextHolder.createEmptyContext();
    context.setAuthentication(authentication);
    SecurityContextHolder.setContext(context);
    contexts.saveContext(context, request, response);
    var admin = (AdminPrincipal) authentication.getPrincipal();
    return new ApiResponse<>(
        0, "已登录", requestId, new Login(Long.toString(admin.id()), admin.role()));
  }

  @GetMapping("/me")
  public ApiResponse<CurrentAdmin> me(
      @AuthenticationPrincipal AdminPrincipal admin,
      @RequestAttribute(RequestIdFilter.REQUEST_ID) String requestId) {
    return new ApiResponse<>(
        0,
        "已读取当前身份",
        requestId,
        new CurrentAdmin(Long.toString(admin.id()), admin.getUsername(), admin.role()));
  }

  @PostMapping("/logout")
  public ApiResponse<Logout> logout(
      @AuthenticationPrincipal AdminPrincipal admin,
      Authentication authentication,
      HttpServletRequest request,
      HttpServletResponse response,
      @RequestAttribute(RequestIdFilter.REQUEST_ID) String requestId) {
    logoutHandler.logout(request, response, authentication);
    identity.logout(admin, requestId);
    return new ApiResponse<>(0, "已退出", requestId, new Logout(true));
  }

  private String requireText(JsonNode field) {
    if (field == null || !field.isTextual() || field.textValue().isBlank()) {
      throw new InvalidCredentialsInputException();
    }
    return field.textValue();
  }

  record Credentials(JsonNode username, JsonNode password) {}

  record Csrf(String header, String token) {}

  record Login(String id, String role) {}

  record CurrentAdmin(String id, String username, String role) {}

  record Logout(boolean loggedOut) {}

  static final class InvalidCredentialsInputException extends RuntimeException {}
}
