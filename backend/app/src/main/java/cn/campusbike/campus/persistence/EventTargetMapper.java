package cn.campusbike.campus.persistence;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface EventTargetMapper {

  String COLUMNS =
      " id, event_id AS eventId, station_id AS stationId, target_mode AS targetMode,"
          + " target_value AS targetValue, direction, rationale, created_at AS createdAt ";

  default long insert(EventTargetEntity target) {
    Map<String, Object> values = new HashMap<>();
    values.put("eventId", target.eventId());
    values.put("stationId", target.stationId());
    values.put("targetMode", target.targetMode());
    values.put("targetValue", target.targetValue());
    values.put("direction", target.direction());
    values.put("rationale", target.rationale());
    insertRow(values);
    return ((Number) values.get("id")).longValue();
  }

  @Insert(
      """
      INSERT INTO event_target
        (event_id, station_id, target_mode, target_value, direction, rationale)
      VALUES
        (#{eventId}, #{stationId}, #{targetMode}, #{targetValue}, #{direction}, #{rationale})
      """)
  @Options(useGeneratedKeys = true, keyProperty = "id", keyColumn = "id")
  int insertRow(Map<String, Object> values);

  @Insert(
      """
      <script>
      INSERT INTO event_target
        (event_id, station_id, target_mode, target_value, direction, rationale)
      VALUES
      <foreach collection="targets" item="t" separator=",">
        (#{t.eventId}, #{t.stationId}, #{t.targetMode}, #{t.targetValue},
          #{t.direction}, #{t.rationale})
      </foreach>
      </script>
      """)
  int insertBatch(@Param("targets") List<EventTargetEntity> targets);

  @Select(
      "SELECT "
          + COLUMNS
          + " FROM event_target WHERE event_id = #{eventId}"
          + " ORDER BY station_id ASC, id ASC")
  List<EventTargetEntity> findByEventId(@Param("eventId") long eventId);

  @Select(
      "SELECT "
          + COLUMNS
          + " FROM event_target WHERE event_id = #{eventId}"
          + " ORDER BY station_id ASC, id ASC FOR SHARE")
  List<EventTargetEntity> findByEventIdForShare(@Param("eventId") long eventId);

  @Select(
      """
      <script>
      SELECT
      """
          + COLUMNS
          + """
      FROM event_target
      WHERE event_id IN
      <foreach collection="eventIds" item="id" open="(" separator="," close=")">#{id}</foreach>
      ORDER BY event_id ASC, station_id ASC, id ASC
      </script>
      """)
  List<EventTargetEntity> findByEventIds(@Param("eventIds") List<Long> eventIds);

  @Delete("DELETE FROM event_target WHERE event_id = #{eventId}")
  int deleteByEventId(@Param("eventId") long eventId);
}
