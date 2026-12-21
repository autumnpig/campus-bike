package cn.campusbike.simulation.persistence;

import java.math.BigDecimal;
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
public interface SimulationRunMapper {

  String COLUMNS =
      " id, active_slot AS activeSlot, clock, mode, mode_epoch AS modeEpoch,"
          + " sim_at AS simAt, speed, tick_seconds AS tickSeconds, seed,"
          + " scene_version AS sceneVersion, start_at AS startAt,"
          + " scene_snapshot AS sceneSnapshot, cursor_no AS cursorNo, phase,"
          + " config_version AS configVersion,"
          + " step_target_sim_at AS stepTargetSimAt,"
          + " step_request_id AS stepRequestId, last_code AS lastCode,"
          + " created_at AS createdAt, updated_at AS updatedAt, version ";

  default long insert(SimulationRunEntity run) {
    Map<String, Object> values = new HashMap<>();
    values.put("activeSlot", run.activeSlot());
    values.put("clock", run.clock());
    values.put("mode", run.mode());
    values.put("modeEpoch", run.modeEpoch());
    values.put("simAt", run.simAt());
    values.put("speed", run.speed());
    values.put("tickSeconds", run.tickSeconds());
    values.put("seed", run.seed());
    values.put("sceneVersion", run.sceneVersion());
    values.put("startAt", run.startAt());
    values.put("sceneSnapshot", run.sceneSnapshot());
    values.put("cursorNo", run.cursorNo());
    values.put("phase", run.phase());
    values.put("configVersion", run.configVersion());
    values.put("stepTargetSimAt", run.stepTargetSimAt());
    values.put("stepRequestId", run.stepRequestId());
    values.put("lastCode", run.lastCode());
    insertRow(values);
    return ((Number) values.get("id")).longValue();
  }

  @Insert(
      """
      INSERT INTO simulation_run
        (active_slot, clock, mode, mode_epoch, sim_at, speed, tick_seconds, seed,
          scene_version, start_at, scene_snapshot, cursor_no, phase, config_version,
          step_target_sim_at, step_request_id, last_code)
      VALUES
        (#{activeSlot,jdbcType=TINYINT}, #{clock}, #{mode}, #{modeEpoch}, #{simAt},
          #{speed}, #{tickSeconds}, #{seed}, #{sceneVersion}, #{startAt},
          #{sceneSnapshot}, #{cursorNo}, #{phase}, #{configVersion},
          #{stepTargetSimAt,jdbcType=TIMESTAMP}, #{stepRequestId,jdbcType=VARCHAR},
          #{lastCode})
      """)
  @Options(useGeneratedKeys = true, keyProperty = "id", keyColumn = "id")
  int insertRow(Map<String, Object> values);

  @Select("SELECT " + COLUMNS + " FROM simulation_run WHERE active_slot = 1")
  SimulationRunEntity findActive();

  @Select("SELECT " + COLUMNS + " FROM simulation_run WHERE active_slot = 1 FOR UPDATE")
  SimulationRunEntity findActiveForUpdate();

  @Select("SELECT " + COLUMNS + " FROM simulation_run WHERE id = #{id}")
  SimulationRunEntity findById(@Param("id") long id);

  @Select(
      "SELECT "
          + COLUMNS
          + " FROM simulation_run ORDER BY created_at DESC, id DESC"
          + " LIMIT #{limit} OFFSET #{offset}")
  List<SimulationRunEntity> listRounds(@Param("offset") int offset, @Param("limit") int limit);

  @Select(
      """
      <script>
      SELECT
      """
          + COLUMNS
          + """
      FROM simulation_run
      ORDER BY
      <choose>
        <when test="sortField == 'roundId' or sortField == 'id'">id</when>
        <when test="sortField == 'active'">(active_slot IS NOT NULL)</when>
        <when test="sortField == 'scenarioVersion'">scene_version</when>
        <when test="sortField == 'seed'">seed</when>
        <when test="sortField == 'clock'">clock</when>
        <when test="sortField == 'simAt'">sim_at</when>
        <when test="sortField == 'startAt'">start_at</when>
        <otherwise>created_at</otherwise>
      </choose>
      <choose>
        <when test="ascending">ASC, id ASC</when>
        <otherwise>DESC, id DESC</otherwise>
      </choose>
      LIMIT #{limit} OFFSET #{offset}
      </script>
      """)
  List<SimulationRunEntity> listRoundsSorted(
      @Param("sortField") String sortField,
      @Param("ascending") boolean ascending,
      @Param("offset") long offset,
      @Param("limit") int limit);

  @Select("SELECT COUNT(*) FROM simulation_run")
  long countRounds();

  @Update(
      """
      UPDATE simulation_run
      SET active_slot = NULL,
          scene_snapshot = #{sceneSnapshot},
          version = version + 1
      WHERE id = #{id} AND active_slot = 1 AND version = #{expectedVersion}
      """)
  int archiveActive(
      @Param("id") long id,
      @Param("sceneSnapshot") String sceneSnapshot,
      @Param("expectedVersion") long expectedVersion);

  @Update(
      """
      UPDATE simulation_run
      SET clock = #{clock},
          mode = #{mode},
          mode_epoch = #{modeEpoch},
          speed = #{speed},
          step_target_sim_at = #{stepTargetSimAt,jdbcType=TIMESTAMP},
          step_request_id = #{stepRequestId,jdbcType=VARCHAR},
          config_version = config_version + 1,
          version = version + 1
      WHERE id = #{id} AND config_version = #{expectedConfigVersion}
      """)
  int updateControl(
      @Param("id") long id,
      @Param("clock") String clock,
      @Param("mode") String mode,
      @Param("modeEpoch") long modeEpoch,
      @Param("speed") BigDecimal speed,
      @Param("stepTargetSimAt") LocalDateTime stepTargetSimAt,
      @Param("stepRequestId") String stepRequestId,
      @Param("expectedConfigVersion") long expectedConfigVersion);

  @Update(
      """
      UPDATE simulation_run
      SET sim_at = #{simAt},
          cursor_no = #{cursorNo},
          phase = #{phase},
          step_target_sim_at = #{stepTargetSimAt,jdbcType=TIMESTAMP},
          step_request_id = #{stepRequestId,jdbcType=VARCHAR},
          last_code = #{lastCode},
          version = version + 1
      WHERE id = #{id} AND version = #{expectedVersion}
      """)
  int updateProgress(
      @Param("id") long id,
      @Param("simAt") LocalDateTime simAt,
      @Param("cursorNo") long cursorNo,
      @Param("phase") String phase,
      @Param("stepTargetSimAt") LocalDateTime stepTargetSimAt,
      @Param("stepRequestId") String stepRequestId,
      @Param("lastCode") int lastCode,
      @Param("expectedVersion") long expectedVersion);
}
