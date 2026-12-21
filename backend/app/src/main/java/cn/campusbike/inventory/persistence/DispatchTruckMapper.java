package cn.campusbike.inventory.persistence;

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
public interface DispatchTruckMapper {

  String COLUMNS =
      " id, run_id AS runId, code, area, capacity, enabled, state,"
          + " node_code AS nodeCode, cargo, available_at AS availableAt,"
          + " created_at AS createdAt, updated_at AS updatedAt, version ";

  default long insert(DispatchTruckEntity truck) {
    Map<String, Object> values = new HashMap<>();
    values.put("runId", truck.runId());
    values.put("code", truck.code());
    values.put("area", truck.area());
    values.put("capacity", truck.capacity());
    values.put("enabled", truck.enabled());
    values.put("state", truck.state());
    values.put("nodeCode", truck.nodeCode());
    values.put("cargo", truck.cargo());
    values.put("availableAt", truck.availableAt());
    insertRow(values);
    return ((Number) values.get("id")).longValue();
  }

  @Insert(
      """
      INSERT INTO dispatch_truck
        (run_id, code, area, capacity, enabled, state, node_code, cargo, available_at)
      VALUES
        (#{runId}, #{code}, #{area,jdbcType=VARCHAR}, #{capacity}, #{enabled},
          #{state}, #{nodeCode}, #{cargo}, #{availableAt})
      """)
  @Options(useGeneratedKeys = true, keyProperty = "id", keyColumn = "id")
  int insertRow(Map<String, Object> values);

  @Insert(
      """
      <script>
      INSERT INTO dispatch_truck
        (run_id, code, area, capacity, enabled, state, node_code, cargo, available_at)
      VALUES
      <foreach collection="trucks" item="t" separator=",">
        (#{t.runId}, #{t.code}, #{t.area,jdbcType=VARCHAR}, #{t.capacity},
          #{t.enabled}, #{t.state}, #{t.nodeCode}, #{t.cargo}, #{t.availableAt})
      </foreach>
      </script>
      """)
  int insertBatch(@Param("trucks") List<DispatchTruckEntity> trucks);

  @Select("SELECT " + COLUMNS + " FROM dispatch_truck WHERE id = #{id}")
  DispatchTruckEntity findById(@Param("id") long id);

  @Select("SELECT " + COLUMNS + " FROM dispatch_truck WHERE id = #{id} FOR SHARE")
  DispatchTruckEntity findByIdForShare(@Param("id") long id);

  @Select("SELECT " + COLUMNS + " FROM dispatch_truck WHERE id = #{id} FOR UPDATE")
  DispatchTruckEntity findByIdForUpdate(@Param("id") long id);

  @Select(
      """
      <script>
      SELECT
      """
          + COLUMNS
          + """
      FROM dispatch_truck
      <where>
        AND run_id = #{query.runId}
        <if test="query.area != null and query.area != ''">
          AND area = #{query.area}
        </if>
        <if test="query.enabled != null">
          AND enabled = #{query.enabled}
        </if>
        <if test="query.state != null and query.state != ''">
          AND state = #{query.state}
        </if>
      </where>
      ORDER BY code ASC, id ASC
      LIMIT #{query.limit} OFFSET #{query.offset}
      </script>
      """)
  List<DispatchTruckEntity> findPage(@Param("query") DispatchTruckQuery query);

  @Select(
      """
      <script>
      SELECT COUNT(*)
      FROM dispatch_truck
      <where>
        AND run_id = #{query.runId}
        <if test="query.area != null and query.area != ''">
          AND area = #{query.area}
        </if>
        <if test="query.enabled != null">
          AND enabled = #{query.enabled}
        </if>
        <if test="query.state != null and query.state != ''">
          AND state = #{query.state}
        </if>
      </where>
      </script>
      """)
  long count(@Param("query") DispatchTruckQuery query);

  @Select(
      "SELECT "
          + COLUMNS
          + " FROM dispatch_truck"
          + " WHERE run_id = #{runId} AND enabled = 1 AND state = 'IDLE'"
          + " ORDER BY available_at ASC, code ASC, id ASC")
  List<DispatchTruckEntity> findIdleAvailable(@Param("runId") long runId);

  @Update(
      """
      UPDATE dispatch_truck
      SET area = #{area,jdbcType=VARCHAR},
          capacity = #{capacity},
          enabled = #{enabled},
          version = version + 1
      WHERE id = #{id} AND version = #{expectedVersion}
      """)
  int updateConfig(
      @Param("id") long id,
      @Param("area") String area,
      @Param("capacity") int capacity,
      @Param("enabled") boolean enabled,
      @Param("expectedVersion") long expectedVersion);

  @Update(
      """
      UPDATE dispatch_truck
      SET state = #{state},
          node_code = #{nodeCode},
          cargo = #{cargo},
          available_at = #{availableAt},
          version = version + 1
      WHERE id = #{id} AND version = #{expectedVersion}
      """)
  int updateRuntime(
      @Param("id") long id,
      @Param("state") String state,
      @Param("nodeCode") String nodeCode,
      @Param("cargo") int cargo,
      @Param("availableAt") LocalDateTime availableAt,
      @Param("expectedVersion") long expectedVersion);

  @Select("SELECT COALESCE(SUM(cargo), 0) FROM dispatch_truck WHERE run_id = #{runId}")
  long sumCargoByRunId(@Param("runId") long runId);

  @Select("SELECT COUNT(*) FROM dispatch_truck WHERE run_id = #{runId} AND enabled = 1")
  long countEnabledByRunId(@Param("runId") long runId);

  @Select("SELECT COUNT(*) FROM dispatch_truck WHERE run_id = #{runId} AND enabled = 1 FOR SHARE")
  long countEnabledByRunIdForShare(@Param("runId") long runId);

  @Select(
      "SELECT COUNT(*) FROM dispatch_truck"
          + " WHERE run_id = #{runId} AND code = #{code} FOR SHARE")
  long countByRunIdAndCodeForShare(@Param("runId") long runId, @Param("code") String code);
}
