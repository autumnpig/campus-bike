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
public interface DispatchPlanMapper {

  String COLUMNS =
      " id, run_id AS runId, execution_key AS executionKey, cycle_no AS cycleNo,"
          + " mode_epoch AS modeEpoch, source, state, claimed, delivered,"
          + " sim_at AS simAt, finish_at AS finishAt,"
          + " cancel_requested AS cancelRequested, result_code AS resultCode, snapshot,"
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
        <if test="query.from != null">
          AND created_at &gt;= #{query.from}
        </if>
        <if test="query.to != null">
          AND created_at &lt; #{query.to}
        </if>
      </where>
      """;

  default long insert(DispatchPlanEntity plan) {
    Map<String, Object> values = new HashMap<>();
    values.put("runId", plan.runId());
    values.put("executionKey", plan.executionKey());
    values.put("cycleNo", plan.cycleNo());
    values.put("modeEpoch", plan.modeEpoch());
    values.put("source", plan.source());
    values.put("state", plan.state());
    values.put("claimed", plan.claimed());
    values.put("delivered", plan.delivered());
    values.put("simAt", plan.simAt());
    values.put("finishAt", plan.finishAt());
    values.put("cancelRequested", plan.cancelRequested());
    values.put("resultCode", plan.resultCode());
    values.put("snapshot", plan.snapshot());
    insertRow(values);
    return ((Number) values.get("id")).longValue();
  }

  @Insert(
      """
      INSERT INTO dispatch_plan
        (run_id, execution_key, cycle_no, mode_epoch, source, state, claimed, delivered,
          sim_at, finish_at, cancel_requested, result_code, snapshot)
      VALUES
        (#{runId}, #{executionKey}, #{cycleNo}, #{modeEpoch}, #{source}, #{state},
          #{claimed}, #{delivered}, #{simAt}, #{finishAt,jdbcType=TIMESTAMP},
          #{cancelRequested}, #{resultCode}, #{snapshot})
      """)
  @Options(useGeneratedKeys = true, keyProperty = "id", keyColumn = "id")
  int insertRow(Map<String, Object> values);

  @Select("SELECT " + COLUMNS + " FROM dispatch_plan WHERE id = #{id}")
  DispatchPlanEntity findById(@Param("id") long id);

  @Select("SELECT " + COLUMNS + " FROM dispatch_plan WHERE id = #{id} FOR UPDATE")
  DispatchPlanEntity findByIdForUpdate(@Param("id") long id);

  @Select(
      "SELECT "
          + COLUMNS
          + " FROM dispatch_plan WHERE run_id = #{runId} AND execution_key = #{executionKey}")
  DispatchPlanEntity findByRunIdAndExecutionKey(
      @Param("runId") long runId, @Param("executionKey") String executionKey);

  @Select(
      "SELECT " + COLUMNS + " FROM dispatch_plan WHERE run_id = #{runId} AND cycle_no = #{cycleNo}")
  DispatchPlanEntity findByRunIdAndCycleNo(
      @Param("runId") long runId, @Param("cycleNo") long cycleNo);

  @Select(
      """
      <script>
      SELECT
      """
          + COLUMNS
          + """
      FROM dispatch_plan
      """
          + PAGE_FILTER
          + """
      ORDER BY
      <choose>
        <when test="query.sortColumn.name() == 'SIM_AT'">sim_at</when>
        <when test="query.sortColumn.name() == 'FINISH_AT'">finish_at</when>
        <when test="query.sortColumn.name() == 'ID'">id</when>
        <otherwise>created_at</otherwise>
      </choose>
      <choose>
        <when test="query.sortAscending">ASC</when>
        <otherwise>DESC</otherwise>
      </choose>,
      id ASC
      LIMIT #{query.limit} OFFSET #{query.offset}
      </script>
      """)
  List<DispatchPlanEntity> findPage(@Param("query") DispatchPlanQuery query);

  @Select(
      """
      <script>
      SELECT COUNT(*)
      FROM dispatch_plan
      """
          + PAGE_FILTER
          + """
      </script>
      """)
  long count(@Param("query") DispatchPlanQuery query);

  @Update(
      """
      UPDATE dispatch_plan
      SET state = #{state},
          delivered = #{delivered},
          finish_at = #{finishAt,jdbcType=TIMESTAMP},
          result_code = #{resultCode},
          version = version + 1
      WHERE id = #{id} AND version = #{expectedVersion}
      """)
  int updateProgress(
      @Param("id") long id,
      @Param("state") String state,
      @Param("delivered") int delivered,
      @Param("finishAt") LocalDateTime finishAt,
      @Param("resultCode") int resultCode,
      @Param("expectedVersion") long expectedVersion);

  @Update(
      """
      UPDATE dispatch_plan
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
      UPDATE dispatch_plan
      SET cancel_requested = #{cancelRequested},
          version = version + 1
      WHERE id = #{id} AND version = #{expectedVersion}
      """)
  int updateCancelRequested(
      @Param("id") long id,
      @Param("cancelRequested") boolean cancelRequested,
      @Param("expectedVersion") long expectedVersion);
}
