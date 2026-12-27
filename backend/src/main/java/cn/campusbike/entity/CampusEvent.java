package cn.campusbike.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDateTime;

@TableName("campus_event")
public class CampusEvent {
  @TableId(type = IdType.AUTO)
  private Long id;
  private String code;
  private String name;
  private String kind;
  private String localTime;
  private Integer leadMinutes;
  private String weekdays;
  private Boolean enabled;
  private String targetsJson;
  private LocalDateTime updatedAt;

  public Long getId() { return id; }
  public void setId(Long id) { this.id = id; }
  public String getCode() { return code; }
  public void setCode(String code) { this.code = code; }
  public String getName() { return name; }
  public void setName(String name) { this.name = name; }
  public String getKind() { return kind; }
  public void setKind(String kind) { this.kind = kind; }
  public String getLocalTime() { return localTime; }
  public void setLocalTime(String localTime) { this.localTime = localTime; }
  public Integer getLeadMinutes() { return leadMinutes; }
  public void setLeadMinutes(Integer leadMinutes) { this.leadMinutes = leadMinutes; }
  public String getWeekdays() { return weekdays; }
  public void setWeekdays(String weekdays) { this.weekdays = weekdays; }
  public Boolean getEnabled() { return enabled; }
  public void setEnabled(Boolean enabled) { this.enabled = enabled; }
  public String getTargetsJson() { return targetsJson; }
  public void setTargetsJson(String targetsJson) { this.targetsJson = targetsJson; }
  public LocalDateTime getUpdatedAt() { return updatedAt; }
  public void setUpdatedAt(LocalDateTime updatedAt) { this.updatedAt = updatedAt; }
}
