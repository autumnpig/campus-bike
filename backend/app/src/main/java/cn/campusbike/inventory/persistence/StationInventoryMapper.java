package cn.campusbike.inventory.persistence;

import java.time.LocalDateTime;
import java.util.List;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

@Mapper
public interface StationInventoryMapper {

  String COLUMNS =
      " id, run_id AS runId, station_id AS stationId, on_hand AS onHand,"
          + " reserved_out AS reservedOut, reserved_in AS reservedIn,"
          + " alert_open AS alertOpen, alert_cycle AS alertCycle,"
          + " cooldown_until AS cooldownUntil, sim_at AS simAt,"
          + " created_at AS createdAt, updated_at AS updatedAt, version ";

  @Insert(
      """
      <script>
      INSERT INTO station_inventory
        (run_id, station_id, on_hand, reserved_out, reserved_in, alert_open,
          alert_cycle, cooldown_until, sim_at)
      VALUES
      <foreach collection="inventories" item="i" separator=",">
        (#{i.runId}, #{i.stationId}, #{i.onHand}, #{i.reservedOut}, #{i.reservedIn},
          #{i.alertOpen}, #{i.alertCycle}, #{i.cooldownUntil,jdbcType=TIMESTAMP}, #{i.simAt})
      </foreach>
      </script>
      """)
  int insertBatch(@Param("inventories") List<StationInventoryEntity> inventories);

  @Select(
      "SELECT "
          + COLUMNS
          + " FROM station_inventory WHERE run_id = #{runId}"
          + " ORDER BY station_id ASC, id ASC")
  List<StationInventoryEntity> findByRunId(@Param("runId") long runId);

  @Select(
      "SELECT "
          + COLUMNS
          + " FROM station_inventory"
          + " WHERE run_id = #{runId} AND station_id = #{stationId}")
  StationInventoryEntity findByRunIdAndStationId(
      @Param("runId") long runId, @Param("stationId") long stationId);

  /** 按站点编号升序锁定指定轮次的库存行，固定加锁顺序以避免并发死锁；空集合直接返回空列表。 */
  default List<StationInventoryEntity> findByRunIdAndStationIdsForUpdate(
      long runId, List<Long> stationIds) {
    if (stationIds == null || stationIds.isEmpty()) {
      return List.of();
    }
    return selectForUpdate(runId, stationIds);
  }

  @Select(
      """
      <script>
      SELECT
      """
          + COLUMNS
          + """
      FROM station_inventory
      WHERE run_id = #{runId}
        AND station_id IN
        <foreach collection="stationIds" item="stationId" open="(" separator="," close=")">
          #{stationId}
        </foreach>
      ORDER BY station_id ASC
      FOR UPDATE
      </script>
      """)
  List<StationInventoryEntity> selectForUpdate(
      @Param("runId") long runId, @Param("stationIds") List<Long> stationIds);

  @Update(
      """
      UPDATE station_inventory
      SET on_hand = #{onHand},
          reserved_out = #{reservedOut},
          reserved_in = #{reservedIn},
          alert_open = #{alertOpen},
          alert_cycle = #{alertCycle},
          cooldown_until = #{cooldownUntil,jdbcType=TIMESTAMP},
          sim_at = #{simAt},
          version = version + 1
      WHERE run_id = #{runId}
        AND station_id = #{stationId}
        AND version = #{expectedVersion}
      """)
  int updateState(
      @Param("runId") long runId,
      @Param("stationId") long stationId,
      @Param("onHand") int onHand,
      @Param("reservedOut") int reservedOut,
      @Param("reservedIn") int reservedIn,
      @Param("alertOpen") boolean alertOpen,
      @Param("alertCycle") long alertCycle,
      @Param("cooldownUntil") LocalDateTime cooldownUntil,
      @Param("simAt") LocalDateTime simAt,
      @Param("expectedVersion") long expectedVersion);

  @Select("SELECT COALESCE(SUM(on_hand), 0) FROM station_inventory WHERE run_id = #{runId}")
  long sumOnHandByRunId(@Param("runId") long runId);
}
