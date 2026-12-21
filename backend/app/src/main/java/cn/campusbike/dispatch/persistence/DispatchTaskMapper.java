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
public interface DispatchTaskMapper {

  String COLUMNS =
      " id, run_id AS runId, demand_key AS demandKey,"
          + " event_instance_id AS eventInstanceId, demand_round AS demandRound,"
          + " source, task_type AS taskType, reason, station_id AS stationId,"
          + " pickup_id AS pickupId, event_id AS eventId, priority, deadline, urgency,"
          + " state, quantity, delivered, claimed_pending AS claimedPending,"
          + " truck_id AS truckId, cancel_requested AS cancelRequested,"
          + " sim_at AS simAt, result_code AS resultCode, snapshot,"
          + " created_at AS createdAt, updated_at AS updatedAt, version ";

  String PAGE_FILTER =
      """
      <where>
        AND run_id = #{query.runId}
        <if test="query.state != null and query.state != ''">
          AND state = #{query.state}
        </if>
        <if test="query.source != null and query.source != ''">
          AND source = #{query.source}
        </if>
        <if test="query.taskType != null and query.taskType != ''">
          AND task_type = #{query.taskType}
        </if>
        <if test="query.priority != null">
          AND priority = #{query.priority}
        </if>
        <if test="query.stationId != null">
          AND station_id = #{query.stationId}
        </if>
        <if test="query.truckId != null">
          AND truck_id = #{query.truckId}
        </if>
      </where>
      """;

  default long insert(DispatchTaskEntity task) {
    Map<String, Object> values = new HashMap<>();
    values.put("runId", task.runId());
    values.put("demandKey", task.demandKey());
    values.put("eventInstanceId", task.eventInstanceId());
    values.put("demandRound", task.demandRound());
    values.put("source", task.source());
    values.put("taskType", task.taskType());
    values.put("reason", task.reason());
    values.put("stationId", task.stationId());
    values.put("pickupId", task.pickupId());
    values.put("eventId", task.eventId());
    values.put("priority", task.priority());
    values.put("deadline", task.deadline());
    values.put("urgency", task.urgency());
    values.put("state", task.state());
    values.put("quantity", task.quantity());
    values.put("delivered", task.delivered());
    values.put("claimedPending", task.claimedPending());
    values.put("truckId", task.truckId());
    values.put("cancelRequested", task.cancelRequested());
    values.put("simAt", task.simAt());
    values.put("resultCode", task.resultCode());
    values.put("snapshot", task.snapshot());
    insertRow(values);
    return ((Number) values.get("id")).longValue();
  }

  @Insert(
      """
      INSERT INTO dispatch_task
        (run_id, demand_key, event_instance_id, demand_round, source, task_type, reason,
          station_id, pickup_id, event_id, priority, deadline, urgency, state, quantity,
          delivered, claimed_pending, truck_id, cancel_requested, sim_at, result_code,
          snapshot)
      VALUES
        (#{runId}, #{demandKey}, #{eventInstanceId,jdbcType=VARCHAR}, #{demandRound},
          #{source}, #{taskType}, #{reason}, #{stationId}, #{pickupId,jdbcType=BIGINT},
          #{eventId,jdbcType=BIGINT}, #{priority}, #{deadline,jdbcType=TIMESTAMP},
          #{urgency}, #{state}, #{quantity}, #{delivered}, #{claimedPending},
          #{truckId,jdbcType=BIGINT}, #{cancelRequested}, #{simAt}, #{resultCode},
          #{snapshot})
      """)
  @Options(useGeneratedKeys = true, keyProperty = "id", keyColumn = "id")
  int insertRow(Map<String, Object> values);

  @Select("SELECT " + COLUMNS + " FROM dispatch_task WHERE id = #{id}")
  DispatchTaskEntity findById(@Param("id") long id);

  @Select("SELECT " + COLUMNS + " FROM dispatch_task WHERE id = #{id} FOR UPDATE")
  DispatchTaskEntity findByIdForUpdate(@Param("id") long id);

  @Select(
      "SELECT "
          + COLUMNS
          + " FROM dispatch_task WHERE run_id = #{runId} AND demand_key = #{demandKey}")
  DispatchTaskEntity findByRunIdAndDemandKey(
      @Param("runId") long runId, @Param("demandKey") String demandKey);

  @Select(
      """
      <script>
      SELECT MAX(demand_round)
      FROM dispatch_task
      WHERE run_id = #{runId} AND station_id = #{stationId}
      <choose>
        <when test="eventInstanceId != null">
          AND event_instance_id = #{eventInstanceId}
        </when>
        <otherwise>
          AND event_instance_id IS NULL
        </otherwise>
      </choose>
      </script>
      """)
  Integer findMaxDemandRound(
      @Param("runId") long runId,
      @Param("stationId") long stationId,
      @Param("eventInstanceId") String eventInstanceId);

  @Select(
      "SELECT "
          + COLUMNS
          + " FROM dispatch_task"
          + " WHERE run_id = #{runId} AND state = 'WAITING'"
          + " ORDER BY priority ASC, deadline ASC,"
          + " (CAST(quantity AS SIGNED) - CAST(claimed_pending AS SIGNED)"
          + " - CAST(delivered AS SIGNED)) DESC,"
          + " created_at ASC, id ASC")
  List<DispatchTaskEntity> findClaimCandidates(@Param("runId") long runId);

  @Select(
      """
      <script>
      SELECT
      """
          + COLUMNS
          + """
      FROM dispatch_task
      """
          + PAGE_FILTER
          + """
      ORDER BY
      <choose>
        <when test="query.sortColumn.name() == 'DEADLINE'">
          (deadline IS NULL) ASC, deadline
          <choose>
            <when test="query.sortAscending">ASC</when>
            <otherwise>DESC</otherwise>
          </choose>,
          id ASC
        </when>
        <when test="query.sortColumn.name() == 'CREATED_AT'">
          created_at
          <choose>
            <when test="query.sortAscending">ASC</when>
            <otherwise>DESC</otherwise>
          </choose>,
          id ASC
        </when>
        <when test="query.sortColumn.name() == 'UPDATED_AT'">
          updated_at
          <choose>
            <when test="query.sortAscending">ASC</when>
            <otherwise>DESC</otherwise>
          </choose>,
          id ASC
        </when>
        <when test="query.sortColumn.name() == 'ID'">
          id
          <choose>
            <when test="query.sortAscending">ASC</when>
            <otherwise>DESC</otherwise>
          </choose>
        </when>
        <otherwise>
          priority
          <choose>
            <when test="query.sortAscending">ASC</when>
            <otherwise>DESC</otherwise>
          </choose>,
          (deadline IS NULL) ASC,
          deadline ASC,
          (CAST(quantity AS SIGNED) - CAST(claimed_pending AS SIGNED)
            - CAST(delivered AS SIGNED)) DESC,
          created_at ASC,
          id ASC
        </otherwise>
      </choose>
      LIMIT #{query.limit} OFFSET #{query.offset}
      </script>
      """)
  List<DispatchTaskEntity> findPage(@Param("query") DispatchTaskQuery query);

  @Select(
      """
      <script>
      SELECT COUNT(*)
      FROM dispatch_task
      """
          + PAGE_FILTER
          + """
      </script>
      """)
  long count(@Param("query") DispatchTaskQuery query);

  @Update(
      """
      UPDATE dispatch_task
      SET state = 'CLAIMED',
          truck_id = #{truckId},
          version = version + 1
      WHERE id = #{id}
        AND state = 'WAITING'
        AND truck_id IS NULL
        AND version = #{expectedVersion}
      """)
  int claim(
      @Param("id") long id,
      @Param("truckId") long truckId,
      @Param("expectedVersion") long expectedVersion);

  @Update(
      """
      UPDATE dispatch_task
      SET state = #{state},
          result_code = #{resultCode},
          version = version + 1
      WHERE id = #{id} AND version = #{expectedVersion}
      """)
  int updateState(
      @Param("id") long id,
      @Param("state") String state,
      @Param("resultCode") int resultCode,
      @Param("expectedVersion") long expectedVersion);

  @Update(
      """
      UPDATE dispatch_task
      SET claimed_pending = #{claimedPending},
          version = version + 1
      WHERE id = #{id} AND version = #{expectedVersion}
      """)
  int updateClaimedPending(
      @Param("id") long id,
      @Param("claimedPending") int claimedPending,
      @Param("expectedVersion") long expectedVersion);

  @Update(
      """
      UPDATE dispatch_task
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
      UPDATE dispatch_task
      SET cancel_requested = #{cancelRequested},
          version = version + 1
      WHERE id = #{id} AND version = #{expectedVersion}
      """)
  int updateCancelRequested(
      @Param("id") long id,
      @Param("cancelRequested") boolean cancelRequested,
      @Param("expectedVersion") long expectedVersion);

  @Update(
      """
      UPDATE dispatch_task
      SET state = #{state},
          truck_id = NULL,
          version = version + 1
      WHERE id = #{id} AND version = #{expectedVersion}
      """)
  int releaseClaim(
      @Param("id") long id,
      @Param("state") String state,
      @Param("expectedVersion") long expectedVersion);
}
