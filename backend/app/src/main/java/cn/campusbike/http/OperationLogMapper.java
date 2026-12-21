package cn.campusbike.http;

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

/**
 * 完整 {@code operation_log} 审计与请求去重持久化。
 *
 * <p>写入覆盖 V3 基础列和 V7 扩展列；查询按 {@code created_at DESC, id DESC} 稳定排序， 真实时间窗统一左闭右开，与 {@code
 * docs/DATABASE.md} 第 8、9 节一致。
 */
@Mapper
public interface OperationLogMapper {

  String COLUMNS =
      " id, admin_id AS adminId, request_id AS requestId, action, state,"
          + " result_code AS resultCode, sim_at AS simAt, detail, created_at AS createdAt,"
          + " run_id AS runId, dedup_key AS dedupKey, payload_hash AS payloadHash,"
          + " source, reason, station_id AS stationId, task_id AS taskId,"
          + " plan_id AS planId, batch_id AS batchId ";

  default long insert(OperationLogEntity entry) {
    Map<String, Object> values = new HashMap<>();
    values.put("adminId", entry.adminId());
    values.put("requestId", entry.requestId());
    values.put("action", entry.action());
    values.put("state", entry.state());
    values.put("resultCode", entry.resultCode());
    values.put("simAt", entry.simAt());
    values.put("detail", entry.detail());
    values.put("createdAt", entry.createdAt());
    values.put("runId", entry.runId());
    values.put("dedupKey", entry.dedupKey());
    values.put("payloadHash", entry.payloadHash());
    values.put("source", entry.source());
    values.put("reason", entry.reason());
    values.put("stationId", entry.stationId());
    values.put("taskId", entry.taskId());
    values.put("planId", entry.planId());
    values.put("batchId", entry.batchId());
    insertRow(values);
    return ((Number) values.get("id")).longValue();
  }

  @Insert(
      """
      INSERT INTO operation_log
        (admin_id, request_id, action, state, result_code, sim_at, detail, created_at,
          run_id, dedup_key, payload_hash, source, reason, station_id, task_id, plan_id,
          batch_id)
      VALUES
        (#{adminId,jdbcType=BIGINT}, #{requestId}, #{action}, #{state}, #{resultCode},
          #{simAt,jdbcType=TIMESTAMP}, #{detail,jdbcType=VARCHAR},
          COALESCE(#{createdAt,jdbcType=TIMESTAMP}, CURRENT_TIMESTAMP(3)),
          #{runId,jdbcType=BIGINT}, #{dedupKey,jdbcType=VARCHAR},
          #{payloadHash,jdbcType=VARCHAR}, #{source,jdbcType=VARCHAR},
          #{reason,jdbcType=VARCHAR}, #{stationId,jdbcType=BIGINT},
          #{taskId,jdbcType=BIGINT}, #{planId,jdbcType=BIGINT},
          #{batchId,jdbcType=BIGINT})
      """)
  @Options(useGeneratedKeys = true, keyProperty = "id", keyColumn = "id")
  int insertRow(Map<String, Object> values);

  @Select("SELECT " + COLUMNS + " FROM operation_log WHERE dedup_key = #{dedupKey}")
  OperationLogEntity findByDedupKey(@Param("dedupKey") String dedupKey);

  /**
   * 读取去重键的最新已提交行。
   *
   * <p>使用当前读（{@code FOR SHARE}），确保 REPEATABLE READ 下唯一键冲突后能读到 竞争事务刚提交的受理记录。
   */
  @Select("SELECT " + COLUMNS + " FROM operation_log WHERE dedup_key = #{dedupKey} FOR SHARE")
  OperationLogEntity findByDedupKeyForShare(@Param("dedupKey") String dedupKey);

  @Select(
      "SELECT "
          + COLUMNS
          + " FROM operation_log WHERE request_id = #{requestId} ORDER BY id DESC LIMIT 1")
  OperationLogEntity findLatestByRequestId(@Param("requestId") String requestId);

  @Select(
      "SELECT " + COLUMNS + " FROM operation_log WHERE request_id = #{requestId} ORDER BY id ASC")
  List<OperationLogEntity> findAllByRequestId(@Param("requestId") String requestId);

  @Select(
      """
      <script>
      SELECT
      """
          + COLUMNS
          + """
      FROM operation_log
      <where>
        <if test="query.roundId != null">
          AND run_id = #{query.roundId}
        </if>
        <if test="query.planId != null">
          AND plan_id = #{query.planId}
        </if>
        <if test="query.taskId != null">
          AND task_id = #{query.taskId}
        </if>
        <if test="query.requestId != null">
          AND request_id = #{query.requestId}
        </if>
        <if test="query.action != null">
          AND action = #{query.action}
        </if>
        <if test="query.from != null">
          AND created_at &gt;= #{query.from}
        </if>
        <if test="query.to != null">
          AND created_at &lt; #{query.to}
        </if>
      </where>
      ORDER BY created_at DESC, id DESC
      LIMIT #{limit} OFFSET #{offset}
      </script>
      """)
  List<OperationLogEntity> findPage(
      @Param("query") OperationLogQuery query,
      @Param("offset") long offset,
      @Param("limit") int limit);

  @Select(
      """
      <script>
      SELECT
      """
          + COLUMNS
          + """
      FROM operation_log
      <where>
        <if test="query.roundId != null">
          AND run_id = #{query.roundId}
        </if>
        <if test="query.planId != null">
          AND plan_id = #{query.planId}
        </if>
        <if test="query.taskId != null">
          AND task_id = #{query.taskId}
        </if>
        <if test="query.requestId != null">
          AND request_id = #{query.requestId}
        </if>
        <if test="query.action != null">
          AND action = #{query.action}
        </if>
        <if test="query.from != null">
          AND created_at &gt;= #{query.from}
        </if>
        <if test="query.to != null">
          AND created_at &lt; #{query.to}
        </if>
      </where>
      ORDER BY
      <choose>
        <when test="sortField == 'id'">id</when>
        <otherwise>created_at</otherwise>
      </choose>
      <choose>
        <when test="ascending">ASC, id ASC</when>
        <otherwise>DESC, id DESC</otherwise>
      </choose>
      LIMIT #{limit} OFFSET #{offset}
      </script>
      """)
  List<OperationLogEntity> findPageSorted(
      @Param("query") OperationLogQuery query,
      @Param("sortField") String sortField,
      @Param("ascending") boolean ascending,
      @Param("offset") long offset,
      @Param("limit") int limit);

  @Select(
      """
      <script>
      SELECT COUNT(*)
      FROM operation_log
      <where>
        <if test="query.roundId != null">
          AND run_id = #{query.roundId}
        </if>
        <if test="query.planId != null">
          AND plan_id = #{query.planId}
        </if>
        <if test="query.taskId != null">
          AND task_id = #{query.taskId}
        </if>
        <if test="query.requestId != null">
          AND request_id = #{query.requestId}
        </if>
        <if test="query.action != null">
          AND action = #{query.action}
        </if>
        <if test="query.from != null">
          AND created_at &gt;= #{query.from}
        </if>
        <if test="query.to != null">
          AND created_at &lt; #{query.to}
        </if>
      </where>
      </script>
      """)
  long count(@Param("query") OperationLogQuery query);

  @Update(
      """
      UPDATE operation_log
      SET request_id = #{requestId},
          detail = JSON_OBJECT(
            'actorType', 'IDEMPOTENCY',
            'responseReference', #{responseReference})
      WHERE dedup_key = #{dedupKey}
      """)
  int attachResponseReference(
      @Param("dedupKey") String dedupKey,
      @Param("requestId") String requestId,
      @Param("responseReference") String responseReference);

  /** 审计分页条件；{@code from} 含、{@code to} 不含，均为真实时间。 */
  record OperationLogQuery(
      Long roundId,
      Long planId,
      Long taskId,
      String requestId,
      String action,
      LocalDateTime from,
      LocalDateTime to) {}
}
