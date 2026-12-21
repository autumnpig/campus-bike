package cn.campusbike.http;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** 暴露可注入的 {@link IdempotencyGuard}，供业务 Service 统一执行写操作去重。 */
@Configuration(proxyBeanMethods = false)
public class IdempotencyGuardConfiguration {

  @Bean
  IdempotencyGuard idempotencyGuard(IdempotencyStore store, ObjectMapper json) {
    return new IdempotencyGuard(store, json);
  }
}
