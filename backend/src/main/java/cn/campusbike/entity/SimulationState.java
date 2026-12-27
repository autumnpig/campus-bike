package cn.campusbike.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDateTime;

@TableName("simulation_state")
public class SimulationState {
  @TableId(type = IdType.INPUT)
  private Long id;
  private String scenarioVersion;
  private Long seed;
  private String clock;
  private String mode;
  private LocalDateTime simAt;
  private LocalDateTime startAt;
  private Integer speed;
  private Long cursorNo;
  private LocalDateTime updatedAt;

  public Long getId() { return id; }
  public void setId(Long id) { this.id = id; }
  public String getScenarioVersion() { return scenarioVersion; }
  public void setScenarioVersion(String scenarioVersion) { this.scenarioVersion = scenarioVersion; }
  public Long getSeed() { return seed; }
  public void setSeed(Long seed) { this.seed = seed; }
  public String getClock() { return clock; }
  public void setClock(String clock) { this.clock = clock; }
  public String getMode() { return mode; }
  public void setMode(String mode) { this.mode = mode; }
  public LocalDateTime getSimAt() { return simAt; }
  public void setSimAt(LocalDateTime simAt) { this.simAt = simAt; }
  public LocalDateTime getStartAt() { return startAt; }
  public void setStartAt(LocalDateTime startAt) { this.startAt = startAt; }
  public Integer getSpeed() { return speed; }
  public void setSpeed(Integer speed) { this.speed = speed; }
  public Long getCursorNo() { return cursorNo; }
  public void setCursorNo(Long cursorNo) { this.cursorNo = cursorNo; }
  public LocalDateTime getUpdatedAt() { return updatedAt; }
  public void setUpdatedAt(LocalDateTime updatedAt) { this.updatedAt = updatedAt; }
}
