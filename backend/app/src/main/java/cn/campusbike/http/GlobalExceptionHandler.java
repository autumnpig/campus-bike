package cn.campusbike.http;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.exc.UnrecognizedPropertyException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.MediaType;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.web.ErrorResponse;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.servlet.HandlerExceptionResolver;
import org.springframework.web.servlet.ModelAndView;
import org.springframework.web.servlet.NoHandlerFoundException;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;
import org.springframework.web.servlet.mvc.method.annotation.ExceptionHandlerExceptionResolver;
import org.springframework.web.servlet.resource.NoResourceFoundException;

@Configuration(proxyBeanMethods = false)
@Order(Ordered.LOWEST_PRECEDENCE)
public class GlobalExceptionHandler implements WebMvcConfigurer {
  private static final Logger LOG = LoggerFactory.getLogger(GlobalExceptionHandler.class);
  private final ObjectMapper json;

  public GlobalExceptionHandler(ObjectMapper json) {
    this.json = json;
  }

  @Override
  public void extendHandlerExceptionResolvers(List<HandlerExceptionResolver> resolvers) {
    // 专用的 @ExceptionHandler 优先处理，随后统一生成 API 错误响应。
    for (int index = 0; index < resolvers.size(); index++) {
      if (resolvers.get(index) instanceof ExceptionHandlerExceptionResolver) {
        resolvers.add(index + 1, this::resolve);
        return;
      }
    }
    throw new IllegalStateException("Spring MVC 未注册注解异常处理器");
  }

  private ModelAndView resolve(
      HttpServletRequest request, HttpServletResponse response, Object handler, Exception failure) {
    String requestId = (String) request.getAttribute(RequestIdFilter.REQUEST_ID);
    if (requestId == null
        || response.isCommitted()
        || failure instanceof AuthenticationException
        || failure instanceof AccessDeniedException) {
      return null;
    }

    ApiException error =
        switch (failure) {
          case ApiException apiFailure -> apiFailure;
          case HttpMessageNotReadableException ignored ->
              new ApiException(ErrorCode.INVALID_ARGUMENT);
          case UnrecognizedPropertyException ignored ->
              new ApiException(ErrorCode.INVALID_ARGUMENT);
          case MethodArgumentTypeMismatchException ignored ->
              new ApiException(ErrorCode.INVALID_ARGUMENT);
          case NoHandlerFoundException ignored -> new ApiException(ErrorCode.NOT_FOUND);
          case NoResourceFoundException ignored -> new ApiException(ErrorCode.NOT_FOUND);
          case ErrorResponse rejected when rejected.getStatusCode().is4xxClientError() ->
              new ApiException(ErrorCode.INVALID_ARGUMENT);
          default -> unexpected(requestId, failure);
        };
    response.setStatus(error.httpStatus());
    response.setContentType(MediaType.APPLICATION_JSON_VALUE);
    try {
      json.writeValue(
          response.getOutputStream(),
          new ApiResponse<>(error.code(), error.getMessage(), requestId, error.data()));
    } catch (IOException writeFailure) {
      throw new UncheckedIOException(writeFailure);
    }
    return new ModelAndView();
  }

  private ApiException unexpected(String requestId, Exception failure) {
    LOG.error("请求处理失败，requestId={}，异常类型={}", requestId, failure.getClass().getName());
    return new ApiException(ErrorCode.INTERNAL_ERROR);
  }
}
