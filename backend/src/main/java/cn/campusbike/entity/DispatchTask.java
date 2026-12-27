package cn.campusbike.entity;

import com.baomidou.mybatisplus.annotation.FieldStrategy;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDateTime;

@TableName("dispatch_task")
public class DispatchTask {
  @TableId(type = IdType.AUTO)
  private Long id;
  private String source;
  private String taskType;
  private Long stationId;
  @TableField(updateStrategy = FieldStrategy.ALWAYS)
  private Long eventId;
  private Integer priority;
  private String urgency;
  private Integer quantity;
  private Integer delivered;
  private String state;
  @TableField(updateStrategy = FieldStrategy.ALWAYS)
  private LocalDateTime deadline;
  private String note;
  private LocalDateTime simAt;
  private LocalDateTime createdAt;
  private LocalDateTime updatedAt;

  public Long getId() { return id; }
  public void setId(Long id) { this.id = id; }
  public String getSource() { return source; }
  public void setSource(String source) { this.source = source; }
  public String getTaskType() { return taskType; }
  public void setTaskType(String taskType) { this.taskType = taskType; }
  public Long getStationId() { return stationId; }
  public void setStationId(Long stationId) { this.stationId = stationId; }
  public Long getEventId() { return eventId; }
  public void setEventId(Long eventId) { this.eventId = eventId; }
  public Integer getPriority() { return priority; }
  public void setPriority(Integer priority) { this.priority = priority; }
  public String getUrgency() { return urgency; }
  public void setUrgency(String urgency) { this.urgency = urgency; }
  public Integer getQuantity() { return quantity; }
  public void setQuantity(Integer quantity) { this.quantity = quantity; }
  public Integer getDelivered() { return delivered; }
  public void setDelivered(Integer delivered) { this.delivered = delivered; }
  public String getState() { return state; }
  public void setState(String state) { this.state = state; }
  public LocalDateTime getDeadline() { return deadline; }
  public void setDeadline(LocalDateTime deadline) { this.deadline = deadline; }
  public String getNote() { return note; }
  public void setNote(String note) { this.note = note; }
  public LocalDateTime getSimAt() { return simAt; }
  public void setSimAt(LocalDateTime simAt) { this.simAt = simAt; }
  public LocalDateTime getCreatedAt() { return createdAt; }
  public void setCreatedAt(LocalDateTime createdAt) { this.createdAt = createdAt; }
  public LocalDateTime getUpdatedAt() { return updatedAt; }
  public void setUpdatedAt(LocalDateTime updatedAt) { this.updatedAt = updatedAt; }
}
