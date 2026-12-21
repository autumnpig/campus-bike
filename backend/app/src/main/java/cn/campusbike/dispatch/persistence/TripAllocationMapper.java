package cn.campusbike.dispatch.persistence;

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
public interface TripAllocationMapper {

  String COLUMNS =
      " id, trip_id AS tripId, task_id AS taskId, active_task_id AS activeTaskId,"
          + " station_id AS stationId, stop_no AS stopNo, quantity, delivered, eta,"
          + " created_at AS createdAt, updated_at AS updatedAt, version ";

  default long insert(TripAllocationEntity allocation) {
    Map<String, Object> values = new HashMap<>();
    values.put("tripId", allocation.tripId());
    values.put("taskId", allocation.taskId());
    values.put("activeTaskId", allocation.activeTaskId());
    values.put("stationId", allocation.stationId());
    values.put("stopNo", allocation.stopNo());
    values.put("quantity", allocation.quantity());
    values.put("delivered", allocation.delivered());
    values.put("eta", allocation.eta());
    insertRow(values);
    return ((Number) values.get("id")).longValue();
  }

  @Insert(
      """
      INSERT INTO trip_allocation
        (trip_id, task_id, active_task_id, station_id, stop_no, quantity, delivered, eta)
      VALUES
        (#{tripId}, #{taskId}, #{activeTaskId,jdbcType=BIGINT}, #{stationId},
          #{stopNo}, #{quantity}, #{delivered}, #{eta})
      """)
  @Options(useGeneratedKeys = true, keyProperty = "id", keyColumn = "id")
  int insertRow(Map<String, Object> values);

  @Select("SELECT " + COLUMNS + " FROM trip_allocation WHERE id = #{id}")
  TripAllocationEntity findById(@Param("id") long id);

  @Select("SELECT " + COLUMNS + " FROM trip_allocation WHERE id = #{id} FOR UPDATE")
  TripAllocationEntity findByIdForUpdate(@Param("id") long id);

  @Select(
      "SELECT "
          + COLUMNS
          + " FROM trip_allocation WHERE trip_id = #{tripId}"
          + " ORDER BY stop_no ASC, id ASC")
  List<TripAllocationEntity> findByTripId(@Param("tripId") long tripId);

  @Select("SELECT " + COLUMNS + " FROM trip_allocation WHERE task_id = #{taskId} ORDER BY id ASC")
  List<TripAllocationEntity> findByTaskId(@Param("taskId") long taskId);

  @Update(
      """
      UPDATE trip_allocation
      SET delivered = #{delivered},
          version = version + 1
      WHERE id = #{id} AND version = #{expectedVersion}
      """)
  int updateDelivered(
      @Param("id") long id,
      @Param("delivered") int delivered,
      @Param("expectedVersion") long expectedVersion);

  @Update(
      """
      UPDATE trip_allocation
      SET active_task_id = NULL,
          version = version + 1
      WHERE id = #{id} AND version = #{expectedVersion}
      """)
  int releaseActiveTask(@Param("id") long id, @Param("expectedVersion") long expectedVersion);
}
