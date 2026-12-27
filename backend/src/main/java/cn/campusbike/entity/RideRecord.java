package cn.campusbike.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDateTime;

@TableName("ride_record")
public class RideRecord {
  @TableId(type = IdType.AUTO)
  private Long id;
  private Long fromStationId;
  private Long toStationId;
  private Integer quantity;
  private LocalDateTime simAt;

  public Long getId() { return id; }
  public void setId(Long id) { this.id = id; }
  public Long getFromStationId() { return fromStationId; }
  public void setFromStationId(Long fromStationId) { this.fromStationId = fromStationId; }
  public Long getToStationId() { return toStationId; }
  public void setToStationId(Long toStationId) { this.toStationId = toStationId; }
  public Integer getQuantity() { return quantity; }
  public void setQuantity(Integer quantity) { this.quantity = quantity; }
  public LocalDateTime getSimAt() { return simAt; }
  public void setSimAt(LocalDateTime simAt) { this.simAt = simAt; }
}
