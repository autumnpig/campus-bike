package cn.campusbike.simulation.application;

import java.time.Instant;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;

@Configuration(proxyBeanMethods = false)
@EnableScheduling
@Profile("!integration | simulation-runtime")
class SimulationClockConfiguration {
  private final SimulationClockCoordinator clock;
  private volatile boolean ready;

  SimulationClockConfiguration(SimulationClockCoordinator clock) {
    this.clock = clock;
  }

  @Bean
  ApplicationRunner initializeSimulation(ScenarioBootstrapService bootstrap) {
    return arguments -> {
      bootstrap.bootstrapIfEmpty();
      clock.recover();
      ready = true;
    };
  }

  @Scheduled(fixedDelay = 25)
  void wakeSimulation() {
    if (ready) {
      clock.wakeUp(System.nanoTime(), Instant.now());
    }
  }
}
