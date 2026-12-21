package cn.campusbike.campus.persistence;

import java.util.List;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

@Mapper
public interface StationPolicyMapper {

  String COLUMNS =
      " id, station_id AS stationId, base_target AS baseTarget,"
          + " urgent_pct AS urgentPct, trigger_pct AS triggerPct, clear_pct AS clearPct,"
          + " cooldown_minutes AS cooldownMinutes, created_at AS createdAt,"
          + " updated_at AS updatedAt, version ";

  @Insert(
      """
      INSERT INTO station_policy
        (station_id, base_target, urgent_pct, trigger_pct, clear_pct, cooldown_minutes)
      VALUES
        (#{stationId}, #{baseTarget}, #{urgentPct}, #{triggerPct}, #{clearPct},
          #{cooldownMinutes})
      """)
  int insert(StationPolicyEntity policy);

  @Insert(
      """
      <script>
      INSERT INTO station_policy
        (station_id, base_target, urgent_pct, trigger_pct, clear_pct, cooldown_minutes)
      VALUES
      <foreach collection="policies" item="p" separator=",">
        (#{p.stationId}, #{p.baseTarget}, #{p.urgentPct}, #{p.triggerPct}, #{p.clearPct},
          #{p.cooldownMinutes})
      </foreach>
      </script>
      """)
  int insertBatch(@Param("policies") List<StationPolicyEntity> policies);

  @Select("SELECT " + COLUMNS + " FROM station_policy WHERE station_id = #{stationId}")
  StationPolicyEntity findByStationId(@Param("stationId") long stationId);

  @Select("SELECT " + COLUMNS + " FROM station_policy WHERE station_id = #{stationId} FOR UPDATE")
  StationPolicyEntity findByStationIdForUpdate(@Param("stationId") long stationId);

  @Select("SELECT " + COLUMNS + " FROM station_policy ORDER BY station_id ASC, id ASC")
  List<StationPolicyEntity> findAll();

  @Update(
      """
      UPDATE station_policy
      SET base_target = #{baseTarget},
          urgent_pct = #{urgentPct},
          trigger_pct = #{triggerPct},
          clear_pct = #{clearPct},
          cooldown_minutes = #{cooldownMinutes},
          version = version + 1
      WHERE station_id = #{stationId} AND version = #{expectedVersion}
      """)
  int updatePolicy(
      @Param("stationId") long stationId,
      @Param("baseTarget") int baseTarget,
      @Param("urgentPct") int urgentPct,
      @Param("triggerPct") int triggerPct,
      @Param("clearPct") int clearPct,
      @Param("cooldownMinutes") int cooldownMinutes,
      @Param("expectedVersion") long expectedVersion);
}
