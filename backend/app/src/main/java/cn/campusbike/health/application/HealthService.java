package cn.campusbike.health.application;

import cn.campusbike.health.persistence.DatabaseProbeMapper;
import org.springframework.boot.availability.ApplicationAvailability;
import org.springframework.boot.availability.ReadinessState;
import org.springframework.stereotype.Service;

@Service
public class HealthService {
  private final ApplicationAvailability availability;
  private final DatabaseProbeMapper database;

  public HealthService(ApplicationAvailability availability, DatabaseProbeMapper database) {
    this.availability = availability;
    this.database = database;
  }

  public void requireReady() {
    if (availability.getReadinessState() != ReadinessState.ACCEPTING_TRAFFIC
        || database.checkConnection() != 1) {
      throw new ServiceNotReadyException();
    }
  }
}
