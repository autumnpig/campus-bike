package cn.campusbike.campus.domain;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** 在应用启动时加载并校验标准校园场景资源，若配置损坏则中止启动。 */
@Configuration(proxyBeanMethods = false)
public class ScenarioCatalogConfiguration {

  @Bean
  ScenarioCatalog scenarioCatalog() {
    return ScenarioCatalog.loadStandard();
  }
}
