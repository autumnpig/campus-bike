package cn.campusbike.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDateTime;

@TableName("station")
public class Station {
  @TableId(type = IdType.AUTO)
  private Long id;
  private String code;
  private String name;
  private String area;
  private String nodeCode;
  private Integer capacity;
  private Integer baseTarget;
  private Integer urgentPct;
  private Integer triggerPct;
  private Integer clearPct;
  private Integer initialBikes;
  private Integer onHand;
  private Integer reservedOut;
  private Integer reservedIn;
  private Boolean alertOpen;
  private LocalDateTime updatedAt;

  public Long getId() { return id; }
  public void setId(Long id) { this.id = id; }
  public String getCode() { return code; }
  public void setCode(String code) { this.code = code; }
  public String getName() { return name; }
  public void setName(String name) { this.name = name; }
  public String getArea() { return area; }
  public void setArea(String area) { this.area = area; }
  public String getNodeCode() { return nodeCode; }
  public void setNodeCode(String nodeCode) { this.nodeCode = nodeCode; }
  public Integer getCapacity() { return capacity; }
  public void setCapacity(Integer capacity) { this.capacity = capacity; }
  public Integer getBaseTarget() { return baseTarget; }
  public void setBaseTarget(Integer baseTarget) { this.baseTarget = baseTarget; }
  public Integer getUrgentPct() { return urgentPct; }
  public void setUrgentPct(Integer urgentPct) { this.urgentPct = urgentPct; }
  public Integer getTriggerPct() { return triggerPct; }
  public void setTriggerPct(Integer triggerPct) { this.triggerPct = triggerPct; }
  public Integer getClearPct() { return clearPct; }
  public void setClearPct(Integer clearPct) { this.clearPct = clearPct; }
  public Integer getInitialBikes() { return initialBikes; }
  public void setInitialBikes(Integer initialBikes) { this.initialBikes = initialBikes; }
  public Integer getOnHand() { return onHand; }
  public void setOnHand(Integer onHand) { this.onHand = onHand; }
  public Integer getReservedOut() { return reservedOut; }
  public void setReservedOut(Integer reservedOut) { this.reservedOut = reservedOut; }
  public Integer getReservedIn() { return reservedIn; }
  public void setReservedIn(Integer reservedIn) { this.reservedIn = reservedIn; }
  public Boolean getAlertOpen() { return alertOpen; }
  public void setAlertOpen(Boolean alertOpen) { this.alertOpen = alertOpen; }
  public LocalDateTime getUpdatedAt() { return updatedAt; }
  public void setUpdatedAt(LocalDateTime updatedAt) { this.updatedAt = updatedAt; }
}
