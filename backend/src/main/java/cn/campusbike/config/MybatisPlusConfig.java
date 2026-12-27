package cn.campusbike.config;

import cn.campusbike.algorithm.RoadGraph;
import cn.campusbike.algorithm.ShortestPathSolver;
import cn.campusbike.algorithm.ShortestPathSolver.DistanceMatrix;
import cn.campusbike.algorithm.TidalRideFlow;
import com.baomidou.mybatisplus.extension.plugins.MybatisPlusInterceptor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** MyBatis-Plus 与算法核心组件 Bean 配置。 */
@Configuration
public class MybatisPlusConfig {

  @Bean
  public MybatisPlusInterceptor mybatisPlusInterceptor() {
    return new MybatisPlusInterceptor();
  }

  @Bean
  public ScenarioCatalog scenarioCatalog() {
    return ScenarioCatalog.loadStandard();
  }

  @Bean
  public RoadGraph campusRoadGraph(ScenarioCatalog catalog) {
    return catalog.buildRoadGraph();
  }

  @Bean
  public DistanceMatrix campusDistanceMatrix(RoadGraph graph) {
    return ShortestPathSolver.solve(graph);
  }

  @Bean
  public TidalRideFlow tidalRideFlow(ScenarioCatalog catalog) {
    return new TidalRideFlow(catalog);
  }
}
