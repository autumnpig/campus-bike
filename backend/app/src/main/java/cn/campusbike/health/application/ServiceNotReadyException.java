package cn.campusbike.health.application;

public class ServiceNotReadyException extends RuntimeException {
  public ServiceNotReadyException() {
    super("服务未就绪");
  }
}
