package cn.campusbike.http;

public class ApiException extends RuntimeException {
  private final ErrorCode errorCode;
  private final Object data;

  public ApiException(ErrorCode errorCode) {
    this(errorCode, errorCode.message());
  }

  public ApiException(ErrorCode errorCode, String message) {
    this(errorCode, message, null);
  }

  public ApiException(ErrorCode errorCode, String message, Object data) {
    super(message);
    if (errorCode == ErrorCode.SUCCESS) {
      throw new IllegalArgumentException("业务异常必须使用失败码");
    }
    this.errorCode = errorCode;
    this.data = data;
  }

  public int code() {
    return errorCode.code();
  }

  public int httpStatus() {
    return errorCode.httpStatus();
  }

  public Object data() {
    return data;
  }
}
