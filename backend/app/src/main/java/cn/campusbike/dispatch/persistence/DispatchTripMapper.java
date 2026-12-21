package cn.campusbike.dispatch.persistence;

import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

@Mapper
public interface DispatchTripMapper {

  String COLUMNS =
      " id, plan_id AS planId, trip_no AS tripNo, truck_id AS truckId,"
          + " active_truck_id AS activeTruckId, pickup_id AS pickupId, state, quantity,"
          + " depart_at AS departAt, eta, finish_at AS finishAt, distance_m AS distanceM,"
          + " traveled_m AS traveledM, route, created_at AS createdAt,"
          + " updated_at AS updatedAt, version ";

  String JOINED_COLUMNS =
      " t.id, t.plan_id AS planId, t.trip_no AS tripNo, t.truck_id AS truckId,"
          + " t.active_truck_id AS activeTruckId, t.pickup_id AS pickupId, t.state,"
          + " t.quantity, t.depart_at AS departAt, t.eta, t.finish_at AS finishAt,"
          + " t.distance_m AS distanceM, t.traveled_m AS traveledM, t.route,"
          + " t.created_at AS createdAt, t.updated_at AS updatedAt, t.version ";

  default long insert(DispatchTripEntity trip) {
    Map<String, Object> values = new HashMap<>();
    values.put("planId", trip.planId());
    values.put("tripNo", trip.tripNo());
    values.put("truckId", trip.truckId());
    values.put("activeTruckId", trip.activeTruckId());
    values.put("pickupId", trip.pickupId());
    values.put("state", trip.state());
    values.put("quantity", trip.quantity());
    values.put("departAt", trip.departAt());
    values.put("eta", trip.eta());
    values.put("finishAt", trip.finishAt());
    values.put("distanceM", trip.distanceM());
    values.put("traveledM", trip.traveledM());
    values.put("route", trip.route());
    insertRow(values);
    return ((Number) values.get("id")).longValue();
  }

  @Insert(
      """
      INSERT INTO dispatch_trip
        (plan_id, trip_no, truck_id, active_truck_id, pickup_id, state, quantity,
          depart_at, eta, finish_at, distance_m, traveled_m, route)
      VALUES
        (#{planId}, #{tripNo}, #{truckId}, #{activeTruckId,jdbcType=BIGINT},
          #{pickupId}, #{state}, #{quantity}, #{departAt,jdbcType=TIMESTAMP}, #{eta},
          #{finishAt,jdbcType=TIMESTAMP}, #{distanceM}, #{traveledM}, #{route})
      """)
  @Options(useGeneratedKeys = true, keyProperty = "id", keyColumn = "id")
  int insertRow(Map<String, Object> values);

  @Select("SELECT " + COLUMNS + " FROM dispatch_trip WHERE id = #{id}")
  DispatchTripEntity findById(@Param("id") long id);

  @Select("SELECT " + COLUMNS + " FROM dispatch_trip WHERE id = #{id} FOR UPDATE")
  DispatchTripEntity findByIdForUpdate(@Param("id") long id);

  @Select(
      "SELECT "
          + COLUMNS
          + " FROM dispatch_trip WHERE plan_id = #{planId}"
          + " ORDER BY trip_no ASC, id ASC")
  List<DispatchTripEntity> findByPlanId(@Param("planId") long planId);

  @Select("SELECT " + COLUMNS + " FROM dispatch_trip WHERE active_truck_id = #{activeTruckId}")
  DispatchTripEntity findByActiveTruckId(@Param("activeTruckId") long activeTruckId);

  @Select(
      "SELECT "
          + JOINED_COLUMNS
          + " FROM dispatch_trip t JOIN dispatch_plan p ON p.id = t.plan_id"
          + " WHERE p.run_id = #{runId} AND t.state IN ('RESERVED', 'DEPARTED', 'BLOCKED')"
          + " ORDER BY t.id ASC")
  List<DispatchTripEntity> findActiveByRunId(@Param("runId") long runId);

  @Update(
      """
      UPDATE dispatch_trip
      SET state = #{state},
          version = version + 1
      WHERE id = #{id} AND version = #{expectedVersion}
      """)
  int updateState(
      @Param("id") long id,
      @Param("state") String state,
      @Param("expectedVersion") long expectedVersion);

  @Update(
      """
      UPDATE dispatch_trip
      SET state = 'DEPARTED',
          depart_at = #{departAt},
          version = version + 1
      WHERE id = #{id} AND version = #{expectedVersion}
      """)
  int markDeparted(
      @Param("id") long id,
      @Param("departAt") LocalDateTime departAt,
      @Param("expectedVersion") long expectedVersion);

  @Update(
      """
      UPDATE dispatch_trip
      SET state = #{state},
          finish_at = #{finishAt},
          version = version + 1
      WHERE id = #{id} AND version = #{expectedVersion}
      """)
  int updateFinish(
      @Param("id") long id,
      @Param("state") String state,
      @Param("finishAt") LocalDateTime finishAt,
      @Param("expectedVersion") long expectedVersion);

  @Update(
      """
      UPDATE dispatch_trip
      SET traveled_m = #{traveledM},
          version = version + 1
      WHERE id = #{id} AND version = #{expectedVersion}
      """)
  int updateTraveled(
      @Param("id") long id,
      @Param("traveledM") int traveledM,
      @Param("expectedVersion") long expectedVersion);

  @Update(
      """
      UPDATE dispatch_trip
      SET state = #{state},
          finish_at = #{finishAt,jdbcType=TIMESTAMP},
          active_truck_id = NULL,
          version = version + 1
      WHERE id = #{id} AND version = #{expectedVersion}
      """)
  int releaseActiveTruck(
      @Param("id") long id,
      @Param("state") String state,
      @Param("finishAt") LocalDateTime finishAt,
      @Param("expectedVersion") long expectedVersion);
}
