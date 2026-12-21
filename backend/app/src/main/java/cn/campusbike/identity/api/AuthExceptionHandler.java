package cn.campusbike.identity.api;

import cn.campusbike.http.ApiResponse;
import cn.campusbike.http.RequestIdFilter;
import cn.campusbike.identity.application.LoginRateLimitException;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.authentication.AuthenticationServiceException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@RestControllerAdvice(assignableTypes = AuthController.class)
public class AuthExceptionHandler {
  private static final Logger LOG = LoggerFactory.getLogger(AuthExceptionHandler.class);

  @ExceptionHandler(AuthController.InvalidCredentialsInputException.class)
  public ResponseEntity<ApiResponse<Void>> blankCredentials(HttpServletRequest request) {
    return error(request, 400, 1001, "请输入账号和密码");
  }

  @ExceptionHandler({
    HttpMessageNotReadableException.class,
    HttpMediaTypeNotSupportedException.class
  })
  public ResponseEntity<ApiResponse<Void>> invalidInput(HttpServletRequest request) {
    return error(request, 400, 1001, "登录请求格式无效");
  }

  @ExceptionHandler(AuthenticationException.class)
  public ResponseEntity<ApiResponse<Void>> rejected(HttpServletRequest request) {
    return error(request, 401, 1002, "账号或密码错误");
  }

  @ExceptionHandler(LoginRateLimitException.class)
  public ResponseEntity<ApiResponse<Void>> rateLimited(HttpServletRequest request) {
    return error(request, 429, 1005, "登录请求过于频繁，请稍后重试");
  }

  @ExceptionHandler({DataAccessException.class, AuthenticationServiceException.class})
  public ResponseEntity<ApiResponse<Void>> unavailable(
      HttpServletRequest request, RuntimeException failure) {
    LOG.warn(
        "认证服务不可用，requestId={}，原因={}",
        request.getAttribute(RequestIdFilter.REQUEST_ID),
        failure.getClass().getSimpleName());
    return error(request, 503, 5001, "认证服务暂不可用");
  }

  private ResponseEntity<ApiResponse<Void>> error(
      HttpServletRequest request, int status, int code, String message) {
    return ResponseEntity.status(status)
        .body(
            new ApiResponse<>(
                code, message, (String) request.getAttribute(RequestIdFilter.REQUEST_ID), null));
  }
}
