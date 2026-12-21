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
public interface StationMapper {

  String COLUMNS =
      " id, code, name, area, node_code AS nodeCode, capacity,"
          + " created_at AS createdAt, updated_at AS updatedAt, version ";

  default long insert(StationEntity station) {
    Map<String, Object> values = new HashMap<>();
    values.put("code", station.code());
    values.put("name", station.name());
    values.put("area", station.area());
    values.put("nodeCode", station.nodeCode());
    values.put("capacity", station.capacity());
    insertRow(values);
    return ((Number) values.get("id")).longValue();
  }

  @Insert(
      """
      INSERT INTO station (code, name, area, node_code, capacity)
      VALUES (#{code}, #{name}, #{area}, #{nodeCode}, #{capacity})
      """)
  @Options(useGeneratedKeys = true, keyProperty = "id", keyColumn = "id")
  int insertRow(Map<String, Object> values);

  @Insert(
      """
      <script>
      INSERT INTO station (code, name, area, node_code, capacity) VALUES
      <foreach collection="stations" item="s" separator=",">
        (#{s.code}, #{s.name}, #{s.area}, #{s.nodeCode}, #{s.capacity})
      </foreach>
      </script>
      """)
  int insertBatch(@Param("stations") List<StationEntity> stations);

  @Select("SELECT " + COLUMNS + " FROM station WHERE id = #{id}")
  StationEntity findById(@Param("id") long id);

  @Select("SELECT " + COLUMNS + " FROM station WHERE code = #{code}")
  StationEntity findByCode(@Param("code") String code);

  @Select(
      """
      <script>
      SELECT
      """
          + COLUMNS
          + """
      FROM station
      WHERE id IN
      <foreach collection="ids" item="id" open="(" separator="," close=")">#{id}</foreach>
      ORDER BY id ASC
      FOR UPDATE
      </script>
      """)
  List<StationEntity> findByIdsForUpdate(@Param("ids") List<Long> ids);

  @Select(
      """
      <script>
      SELECT
      """
          + COLUMNS
          + """
      FROM station
      <where>
        <if test="query.keyword != null and query.keyword != ''">
          AND (code LIKE CONCAT('%', #{query.keyword}, '%')
            OR name LIKE CONCAT('%', #{query.keyword}, '%'))
        </if>
        <if test="query.area != null and query.area != ''">
          AND area = #{query.area}
        </if>
      </where>
      ORDER BY
      <choose>
        <when test="query.sortColumn.name() == 'CODE'">code</when>
        <when test="query.sortColumn.name() == 'NAME'">name</when>
        <when test="query.sortColumn.name() == 'AREA'">area</when>
        <when test="query.sortColumn.name() == 'CAPACITY'">capacity</when>
        <when test="query.sortColumn.name() == 'UPDATED_AT'">updated_at</when>
        <otherwise>id</otherwise>
      </choose>
      <choose>
        <when test="query.sortAscending">ASC</when>
        <otherwise>DESC</otherwise>
      </choose>,
      id ASC
      LIMIT #{query.limit} OFFSET #{query.offset}
      </script>
      """)
  List<StationEntity> findPage(@Param("query") StationQuery query);

  @Select(
      """
      <script>
      SELECT COUNT(*)
      FROM station
      <where>
        <if test="query.keyword != null and query.keyword != ''">
          AND (code LIKE CONCAT('%', #{query.keyword}, '%')
            OR name LIKE CONCAT('%', #{query.keyword}, '%'))
        </if>
        <if test="query.area != null and query.area != ''">
          AND area = #{query.area}
        </if>
      </where>
      </script>
      """)
  long count(@Param("query") StationQuery query);

  @Update(
      """
      <script>
      UPDATE station
      <set>
        <if test="name != null">name = #{name},</if>
        <if test="capacity != null">capacity = #{capacity},</if>
        version = version + 1
      </set>
      WHERE id = #{id} AND version = #{expectedVersion}
      </script>
      """)
  int updateDetails(
      @Param("id") long id,
      @Param("name") String name,
      @Param("capacity") Integer capacity,
      @Param("expectedVersion") long expectedVersion);
}
