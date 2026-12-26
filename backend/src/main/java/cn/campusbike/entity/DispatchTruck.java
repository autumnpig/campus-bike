package cn.campusbike.entity;

import com.baomidou.mybatisplus.annotation.FieldStrategy;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDateTime;

@TableName("dispatch_truck")
public class DispatchTruck {
  @TableId(type = IdType.AUTO)
  private Long id;
  private String code;
  private String area;
  private String depotCode;
  private Integer capacity;
  private Boolean enabled;
  private String state;
  private String nodeCode;
  private Integer cargo;
  private LocalDateTime availableAt;
  @TableField(updateStrategy = FieldStrategy.ALWAYS)
  private Long activeTripId;
  private LocalDateTime updatedAt;

  public Long getId() { return id; }
  public void setId(Long id) { this.id = id; }
  public String getCode() { return code; }
  public void setCode(String code) { this.code = code; }
  public String getArea() { return area; }
  public void setArea(String area) { this.area = area; }
  public String getDepotCode() { return depotCode; }
  public void setDepotCode(String depotCode) { this.depotCode = depotCode; }
  public Integer getCapacity() { return capacity; }
  public void setCapacity(Integer capacity) { this.capacity = capacity; }
  public Boolean getEnabled() { return enabled; }
  public void setEnabled(Boolean enabled) { this.enabled = enabled; }
  public String getState() { return state; }
  public void setState(String state) { this.state = state; }
  public String getNodeCode() { return nodeCode; }
  public void setNodeCode(String nodeCode) { this.nodeCode = nodeCode; }
  public Integer getCargo() { return cargo; }
  public void setCargo(Integer cargo) { this.cargo = cargo; }
  public LocalDateTime getAvailableAt() { return availableAt; }
  public void setAvailableAt(LocalDateTime availableAt) { this.availableAt = availableAt; }
  public Long getActiveTripId() { return activeTripId; }
  public void setActiveTripId(Long activeTripId) { this.activeTripId = activeTripId; }
  public LocalDateTime getUpdatedAt() { return updatedAt; }
  public void setUpdatedAt(LocalDateTime updatedAt) { this.updatedAt = updatedAt; }
}
