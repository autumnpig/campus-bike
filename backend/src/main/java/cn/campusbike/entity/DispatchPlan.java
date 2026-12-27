package cn.campusbike.entity;

import com.baomidou.mybatisplus.annotation.FieldStrategy;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDateTime;

@TableName("dispatch_plan")
public class DispatchPlan {
  @TableId(type = IdType.AUTO)
  private Long id;
  private String source;
  private String state;
  private Integer totalBikes;
  private Integer deliveredBikes;
  private Long totalDistanceM;
  private LocalDateTime simAt;
  @TableField(updateStrategy = FieldStrategy.ALWAYS)
  private LocalDateTime finishAt;
  private LocalDateTime createdAt;

  public Long getId() { return id; }
  public void setId(Long id) { this.id = id; }
  public String getSource() { return source; }
  public void setSource(String source) { this.source = source; }
  public String getState() { return state; }
  public void setState(String state) { this.state = state; }
  public Integer getTotalBikes() { return totalBikes; }
  public void setTotalBikes(Integer totalBikes) { this.totalBikes = totalBikes; }
  public Integer getDeliveredBikes() { return deliveredBikes; }
  public void setDeliveredBikes(Integer deliveredBikes) { this.deliveredBikes = deliveredBikes; }
  public Long getTotalDistanceM() { return totalDistanceM; }
  public void setTotalDistanceM(Long totalDistanceM) { this.totalDistanceM = totalDistanceM; }
  public LocalDateTime getSimAt() { return simAt; }
  public void setSimAt(LocalDateTime simAt) { this.simAt = simAt; }
  public LocalDateTime getFinishAt() { return finishAt; }
  public void setFinishAt(LocalDateTime finishAt) { this.finishAt = finishAt; }
  public LocalDateTime getCreatedAt() { return createdAt; }
  public void setCreatedAt(LocalDateTime createdAt) { this.createdAt = createdAt; }
}
