package cn.campusbike.common;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/** 全局异常处理器，将业务异常与系统异常统一封装为 Result。 */
@RestControllerAdvice
public class GlobalExceptionHandler {

  private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

  @ExceptionHandler(BusinessException.class)
  public ResponseEntity<Result<Void>> handleBusiness(BusinessException ex) {
    HttpStatus status = ex.getCode() == 401 ? HttpStatus.UNAUTHORIZED : HttpStatus.OK;
    return ResponseEntity.status(status).body(Result.error(ex.getCode(), ex.getMessage()));
  }

  @ExceptionHandler({IllegalArgumentException.class, HttpMessageNotReadableException.class})
  public ResponseEntity<Result<Void>> handleBadRequest(Exception ex) {
    return ResponseEntity.ok(Result.error(400, "请求参数无效: " + ex.getMessage()));
  }

  @ExceptionHandler(Exception.class)
  public ResponseEntity<Result<Void>> handleOther(Exception ex) {
    log.error("系统内部异常", ex);
    return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
        .body(Result.error(500, "系统内部异常，请稍后重试"));
  }
}
