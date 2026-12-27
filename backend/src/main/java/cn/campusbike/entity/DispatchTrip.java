package cn.campusbike.entity;

import com.baomidou.mybatisplus.annotation.FieldStrategy;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDateTime;

@TableName("dispatch_trip")
public class DispatchTrip {
  @TableId(type = IdType.AUTO)
  private Long id;
  private Long planId;
  private Integer tripNo;
  private Long truckId;
  private Long pickupStationId;
  private Long dropoffStationId;
  private Integer quantity;
  private Integer distanceM;
  private Integer traveledM;
  private String state;
  private LocalDateTime departAt;
  private LocalDateTime eta;
  @TableField(updateStrategy = FieldStrategy.ALWAYS)
  private LocalDateTime finishAt;
  private String routeJson;
  private String stopsJson;
  private LocalDateTime createdAt;

  public Long getId() { return id; }
  public void setId(Long id) { this.id = id; }
  public Long getPlanId() { return planId; }
  public void setPlanId(Long planId) { this.planId = planId; }
  public Integer getTripNo() { return tripNo; }
  public void setTripNo(Integer tripNo) { this.tripNo = tripNo; }
  public Long getTruckId() { return truckId; }
  public void setTruckId(Long truckId) { this.truckId = truckId; }
  public Long getPickupStationId() { return pickupStationId; }
  public void setPickupStationId(Long pickupStationId) { this.pickupStationId = pickupStationId; }
  public Long getDropoffStationId() { return dropoffStationId; }
  public void setDropoffStationId(Long dropoffStationId) { this.dropoffStationId = dropoffStationId; }
  public Integer getQuantity() { return quantity; }
  public void setQuantity(Integer quantity) { this.quantity = quantity; }
  public Integer getDistanceM() { return distanceM; }
  public void setDistanceM(Integer distanceM) { this.distanceM = distanceM; }
  public Integer getTraveledM() { return traveledM; }
  public void setTraveledM(Integer traveledM) { this.traveledM = traveledM; }
  public String getState() { return state; }
  public void setState(String state) { this.state = state; }
  public LocalDateTime getDepartAt() { return departAt; }
  public void setDepartAt(LocalDateTime departAt) { this.departAt = departAt; }
  public LocalDateTime getEta() { return eta; }
  public void setEta(LocalDateTime eta) { this.eta = eta; }
  public LocalDateTime getFinishAt() { return finishAt; }
  public void setFinishAt(LocalDateTime finishAt) { this.finishAt = finishAt; }
  public String getRouteJson() { return routeJson; }
  public void setRouteJson(String routeJson) { this.routeJson = routeJson; }
  public String getStopsJson() { return stopsJson; }
  public void setStopsJson(String stopsJson) { this.stopsJson = stopsJson; }
  public LocalDateTime getCreatedAt() { return createdAt; }
  public void setCreatedAt(LocalDateTime createdAt) { this.createdAt = createdAt; }
}
