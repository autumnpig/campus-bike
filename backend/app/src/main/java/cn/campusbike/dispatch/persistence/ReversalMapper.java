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
public interface ReversalMapper {

  String COLUMNS =
      " id, run_id AS runId, request_key AS requestKey, line_no AS lineNo,"
          + " admin_id AS adminId, plan_id AS planId, task_id AS taskId,"
          + " allocation_id AS allocationId, compensation_task_id AS compensationTaskId,"
          + " quantity, compensated, state, reason_text AS reasonText,"
          + " result_code AS resultCode, created_at AS createdAt,"
          + " updated_at AS updatedAt, version ";

  default long insert(ReversalEntity reversal) {
    Map<String, Object> values = new HashMap<>();
    values.put("runId", reversal.runId());
    values.put("requestKey", reversal.requestKey());
    values.put("lineNo", reversal.lineNo());
    values.put("adminId", reversal.adminId());
    values.put("planId", reversal.planId());
    values.put("taskId", reversal.taskId());
    values.put("allocationId", reversal.allocationId());
    values.put("compensationTaskId", reversal.compensationTaskId());
    values.put("quantity", reversal.quantity());
    values.put("compensated", reversal.compensated());
    values.put("state", reversal.state());
    values.put("reasonText", reversal.reasonText());
    values.put("resultCode", reversal.resultCode());
    insertRow(values);
    return ((Number) values.get("id")).longValue();
  }

  @Insert(
      """
      INSERT INTO reversal
        (run_id, request_key, line_no, admin_id, plan_id, task_id, allocation_id,
          compensation_task_id, quantity, compensated, state, reason_text, result_code)
      VALUES
        (#{runId}, #{requestKey}, #{lineNo}, #{adminId}, #{planId,jdbcType=BIGINT},
          #{taskId,jdbcType=BIGINT}, #{allocationId,jdbcType=BIGINT},
          #{compensationTaskId,jdbcType=BIGINT}, #{quantity}, #{compensated},
          #{state}, #{reasonText}, #{resultCode})
      """)
  @Options(useGeneratedKeys = true, keyProperty = "id", keyColumn = "id")
  int insertRow(Map<String, Object> values);

  @Select("SELECT " + COLUMNS + " FROM reversal WHERE id = #{id}")
  ReversalEntity findById(@Param("id") long id);

  @Select("SELECT " + COLUMNS + " FROM reversal WHERE id = #{id} FOR UPDATE")
  ReversalEntity findByIdForUpdate(@Param("id") long id);

  @Select(
      "SELECT "
          + COLUMNS
          + " FROM reversal WHERE run_id = #{runId} AND request_key = #{requestKey}"
          + " ORDER BY line_no ASC, id ASC")
  List<ReversalEntity> findByRunIdAndRequestKey(
      @Param("runId") long runId, @Param("requestKey") String requestKey);

  @Select(
      """
      SELECT COALESCE(
        SUM(CAST(quantity AS SIGNED) - CAST(compensated AS SIGNED)), 0
      )
      FROM reversal
      WHERE allocation_id = #{allocationId}
        AND state NOT IN ('FAILED', 'CANCELLED')
      """)
  long sumCommittedByAllocationId(@Param("allocationId") long allocationId);

  @Select("SELECT " + COLUMNS + " FROM reversal WHERE compensation_task_id = #{compensationTaskId}")
  ReversalEntity findByCompensationTaskId(@Param("compensationTaskId") long compensationTaskId);

  @Update(
      """
      UPDATE reversal
      SET compensated = #{compensated},
          state = #{state},
          result_code = #{resultCode},
          version = version + 1
      WHERE id = #{id} AND version = #{expectedVersion}
      """)
  int updateCompensated(
      @Param("id") long id,
      @Param("compensated") int compensated,
      @Param("state") String state,
      @Param("resultCode") int resultCode,
      @Param("expectedVersion") long expectedVersion);
}
