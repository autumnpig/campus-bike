package cn.campusbike.inventory.persistence;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface InventoryMovementMapper {

  String COLUMNS =
      " id, run_id AS runId, movement_key AS movementKey, kind,"
          + " cursor_no AS cursorNo, batch_id AS batchId,"
          + " from_station_id AS fromStationId, to_station_id AS toStationId,"
          + " truck_id AS truckId, quantity, sim_at AS simAt, balances,"
          + " created_at AS createdAt ";

  default long insert(InventoryMovementEntity movement) {
    Map<String, Object> values = new HashMap<>();
    values.put("runId", movement.runId());
    values.put("movementKey", movement.movementKey());
    values.put("kind", movement.kind());
    values.put("cursorNo", movement.cursorNo());
    values.put("batchId", movement.batchId());
    values.put("fromStationId", movement.fromStationId());
    values.put("toStationId", movement.toStationId());
    values.put("truckId", movement.truckId());
    values.put("quantity", movement.quantity());
    values.put("simAt", movement.simAt());
    values.put("balances", movement.balances());
    insertRow(values);
    return ((Number) values.get("id")).longValue();
  }

  @Insert(
      """
      INSERT INTO inventory_movement
        (run_id, movement_key, kind, cursor_no, batch_id, from_station_id,
          to_station_id, truck_id, quantity, sim_at, balances)
      VALUES
        (#{runId}, #{movementKey}, #{kind}, #{cursorNo,jdbcType=BIGINT},
          #{batchId,jdbcType=BIGINT}, #{fromStationId,jdbcType=BIGINT},
          #{toStationId,jdbcType=BIGINT}, #{truckId,jdbcType=BIGINT}, #{quantity},
          #{simAt}, #{balances})
      """)
  @Options(useGeneratedKeys = true, keyProperty = "id", keyColumn = "id")
  int insertRow(Map<String, Object> values);

  @Select(
      "SELECT "
          + COLUMNS
          + " FROM inventory_movement"
          + " WHERE run_id = #{runId} AND movement_key = #{movementKey}")
  InventoryMovementEntity findByRunIdAndMovementKey(
      @Param("runId") long runId, @Param("movementKey") String movementKey);

  @Select("SELECT " + COLUMNS + " FROM inventory_movement WHERE batch_id = #{batchId}")
  InventoryMovementEntity findByBatchId(@Param("batchId") long batchId);

  @Select(
      "SELECT " + COLUMNS + " FROM inventory_movement WHERE run_id = #{runId}" + " ORDER BY id ASC")
  List<InventoryMovementEntity> findByRunId(@Param("runId") long runId);
}
