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
public interface ExecutionBatchMapper {

  String COLUMNS =
      " id, trip_id AS tripId, stage, stop_no AS stopNo, station_id AS stationId,"
          + " quantity, due_at AS dueAt, state, retry_count AS retryCount,"
          + " retry_at AS retryAt, result_code AS resultCode, finish_at AS finishAt,"
          + " created_at AS createdAt, updated_at AS updatedAt, version ";

  String JOINED_COLUMNS =
      " b.id, b.trip_id AS tripId, b.stage, b.stop_no AS stopNo,"
          + " b.station_id AS stationId, b.quantity, b.due_at AS dueAt, b.state,"
          + " b.retry_count AS retryCount, b.retry_at AS retryAt,"
          + " b.result_code AS resultCode, b.finish_at AS finishAt,"
          + " b.created_at AS createdAt, b.updated_at AS updatedAt, b.version ";

  default long insert(ExecutionBatchEntity batch) {
    Map<String, Object> values = new HashMap<>();
    values.put("tripId", batch.tripId());
    values.put("stage", batch.stage());
    values.put("stopNo", batch.stopNo());
    values.put("stationId", batch.stationId());
    values.put("quantity", batch.quantity());
    values.put("dueAt", batch.dueAt());
    values.put("state", batch.state());
    values.put("retryCount", batch.retryCount());
    values.put("retryAt", batch.retryAt());
    values.put("resultCode", batch.resultCode());
    values.put("finishAt", batch.finishAt());
    insertRow(values);
    return ((Number) values.get("id")).longValue();
  }

  @Insert(
      """
      INSERT INTO execution_batch
        (trip_id, stage, stop_no, station_id, quantity, due_at, state, retry_count,
          retry_at, result_code, finish_at)
      VALUES
        (#{tripId}, #{stage}, #{stopNo}, #{stationId}, #{quantity}, #{dueAt},
          #{state}, #{retryCount}, #{retryAt,jdbcType=TIMESTAMP}, #{resultCode},
          #{finishAt,jdbcType=TIMESTAMP})
      """)
  @Options(useGeneratedKeys = true, keyProperty = "id", keyColumn = "id")
  int insertRow(Map<String, Object> values);

  @Select("SELECT " + COLUMNS + " FROM execution_batch WHERE id = #{id}")
  ExecutionBatchEntity findById(@Param("id") long id);

  @Select("SELECT " + COLUMNS + " FROM execution_batch WHERE id = #{id} FOR UPDATE")
  ExecutionBatchEntity findByIdForUpdate(@Param("id") long id);

  @Select(
      "SELECT "
          + COLUMNS
          + " FROM execution_batch WHERE trip_id = #{tripId}"
          + " ORDER BY stop_no ASC, id ASC")
  List<ExecutionBatchEntity> findByTripId(@Param("tripId") long tripId);

  @Select(
      "SELECT "
          + COLUMNS
          + " FROM execution_batch"
          + " WHERE state = 'PENDING' AND due_at <= #{simNow}"
          + " ORDER BY due_at ASC, id ASC")
  List<ExecutionBatchEntity> findDue(@Param("simNow") LocalDateTime simNow);

  @Select(
      "SELECT "
          + COLUMNS
          + " FROM execution_batch"
          + " WHERE state = 'RETRY_WAIT' AND retry_at <= #{realNow}"
          + " ORDER BY retry_at ASC, id ASC")
  List<ExecutionBatchEntity> findDueRetries(@Param("realNow") LocalDateTime realNow);

  @Update(
      """
      UPDATE execution_batch
      SET state = 'PROCESSING',
          version = version + 1
      WHERE id = #{id}
        AND state IN ('PENDING', 'RETRY_WAIT')
        AND version = #{expectedVersion}
      """)
  int claim(@Param("id") long id, @Param("expectedVersion") long expectedVersion);

  @Update(
      """
      UPDATE execution_batch
      SET state = 'PROCESSING',
          retry_count = retry_count + 1,
          version = version + 1
      WHERE id = #{id}
        AND state IN ('PENDING', 'RETRY_WAIT')
        AND retry_count < 3
        AND version = #{expectedVersion}
      """)
  int claimRetry(@Param("id") long id, @Param("expectedVersion") long expectedVersion);

  @Update(
      """
      UPDATE execution_batch
      SET state = #{state},
          result_code = #{resultCode},
          finish_at = #{finishAt,jdbcType=TIMESTAMP},
          version = version + 1
      WHERE id = #{id} AND version = #{expectedVersion}
      """)
  int updateState(
      @Param("id") long id,
      @Param("state") String state,
      @Param("resultCode") int resultCode,
      @Param("finishAt") LocalDateTime finishAt,
      @Param("expectedVersion") long expectedVersion);

  @Update(
      """
      UPDATE execution_batch
      SET state = 'RETRY_WAIT',
          result_code = #{resultCode},
          retry_at = #{retryAt},
          version = version + 1
      WHERE id = #{id} AND version = #{expectedVersion}
      """)
  int updateRetryWait(
      @Param("id") long id,
      @Param("resultCode") int resultCode,
      @Param("retryAt") LocalDateTime retryAt,
      @Param("expectedVersion") long expectedVersion);

  @Select(
      "SELECT "
          + JOINED_COLUMNS
          + " FROM execution_batch b"
          + " JOIN dispatch_trip t ON t.id = b.trip_id"
          + " JOIN dispatch_plan p ON p.id = t.plan_id"
          + " WHERE p.run_id = #{runId} AND b.state = 'PROCESSING'"
          + " ORDER BY b.id ASC")
  List<ExecutionBatchEntity> findProcessingByRunId(@Param("runId") long runId);
}
