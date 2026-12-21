package cn.campusbike.campus.persistence;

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
public interface CampusEventMapper {

  String COLUMNS =
      " id, name, kind, local_time AS `localTime`, weekdays, enabled,"
          + " created_at AS createdAt, updated_at AS updatedAt, version ";

  default long insert(CampusEventEntity event) {
    Map<String, Object> values = new HashMap<>();
    values.put("name", event.name());
    values.put("kind", event.kind());
    values.put("localTime", event.localTime());
    values.put("weekdays", event.weekdays());
    values.put("enabled", event.enabled());
    insertRow(values);
    return ((Number) values.get("id")).longValue();
  }

  @Insert(
      """
      INSERT INTO campus_event (name, kind, local_time, weekdays, enabled)
      VALUES (#{name}, #{kind}, #{localTime}, #{weekdays}, #{enabled})
      """)
  @Options(useGeneratedKeys = true, keyProperty = "id", keyColumn = "id")
  int insertRow(Map<String, Object> values);

  @Select("SELECT " + COLUMNS + " FROM campus_event WHERE id = #{id}")
  CampusEventEntity findById(@Param("id") long id);

  @Select("SELECT " + COLUMNS + " FROM campus_event WHERE id = #{id} FOR SHARE")
  CampusEventEntity findByIdForShare(@Param("id") long id);

  @Select("SELECT " + COLUMNS + " FROM campus_event WHERE id = #{id} FOR UPDATE")
  CampusEventEntity findByIdForUpdate(@Param("id") long id);

  @Select(
      """
      <script>
      SELECT
      """
          + COLUMNS
          + """
      FROM campus_event
      <where>
        <if test="query.kind != null and query.kind != ''">
          AND kind = #{query.kind}
        </if>
        <if test="query.enabled != null">
          AND enabled = #{query.enabled}
        </if>
        <if test="query.stationId != null">
          AND EXISTS (
            SELECT 1 FROM event_target t
            WHERE t.event_id = campus_event.id AND t.station_id = #{query.stationId}
          )
        </if>
      </where>
      ORDER BY local_time ASC, id ASC
      LIMIT #{query.limit} OFFSET #{query.offset}
      </script>
      """)
  List<CampusEventEntity> findPage(@Param("query") CampusEventQuery query);

  @Select(
      """
      <script>
      SELECT COUNT(*)
      FROM campus_event
      <where>
        <if test="query.kind != null and query.kind != ''">
          AND kind = #{query.kind}
        </if>
        <if test="query.enabled != null">
          AND enabled = #{query.enabled}
        </if>
        <if test="query.stationId != null">
          AND EXISTS (
            SELECT 1 FROM event_target t
            WHERE t.event_id = campus_event.id AND t.station_id = #{query.stationId}
          )
        </if>
      </where>
      </script>
      """)
  long count(@Param("query") CampusEventQuery query);

  @Select(
      "SELECT " + COLUMNS + " FROM campus_event WHERE enabled = 1 ORDER BY local_time ASC, id ASC")
  List<CampusEventEntity> findAllEnabled();

  @Select(
      """
      <script>
      SELECT COUNT(*)
      FROM campus_event e
      JOIN event_target t ON t.event_id = e.id
      WHERE e.enabled = 1
        AND e.local_time = #{localTime}
        AND (e.weekdays &amp; #{weekdaysMask}) &lt;&gt; 0
        AND t.station_id = #{stationId}
        <if test="excludeEventId != null">
          AND e.id &lt;&gt; #{excludeEventId}
        </if>
      FOR SHARE
      </script>
      """)
  long countConflicts(
      @Param("stationId") long stationId,
      @Param("localTime") java.time.LocalTime localTime,
      @Param("weekdaysMask") int weekdaysMask,
      @Param("excludeEventId") Long excludeEventId);

  @Update(
      """
      <script>
      UPDATE campus_event
      <set>
        <if test="name != null">name = #{name},</if>
        <if test="kind != null">kind = #{kind},</if>
        <if test="localTime != null">local_time = #{localTime},</if>
        <if test="weekdays != null">weekdays = #{weekdays},</if>
        <if test="enabled != null">enabled = #{enabled},</if>
        version = version + 1
      </set>
      WHERE id = #{id} AND version = #{expectedVersion}
      </script>
      """)
  int updateEvent(
      @Param("id") long id,
      @Param("name") String name,
      @Param("kind") String kind,
      @Param("localTime") java.time.LocalTime localTime,
      @Param("weekdays") Integer weekdays,
      @Param("enabled") Boolean enabled,
      @Param("expectedVersion") long expectedVersion);
}
