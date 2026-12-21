package cn.campusbike.dispatch.persistence;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface BatchFailureMapper {

  String COLUMNS =
      " id, batch_id AS batchId, attempt_no AS attemptNo, error_code AS errorCode,"
          + " retryable, detail, request_id AS requestId, created_at AS createdAt ";

  default long insert(BatchFailureEntity failure) {
    Map<String, Object> values = new HashMap<>();
    values.put("batchId", failure.batchId());
    values.put("attemptNo", failure.attemptNo());
    values.put("errorCode", failure.errorCode());
    values.put("retryable", failure.retryable());
    values.put("detail", failure.detail());
    values.put("requestId", failure.requestId());
    insertRow(values);
    return ((Number) values.get("id")).longValue();
  }

  @Insert(
      """
      INSERT INTO batch_failure
        (batch_id, attempt_no, error_code, retryable, detail, request_id)
      VALUES
        (#{batchId}, #{attemptNo}, #{errorCode}, #{retryable}, #{detail}, #{requestId})
      """)
  @Options(useGeneratedKeys = true, keyProperty = "id", keyColumn = "id")
  int insertRow(Map<String, Object> values);

  @Select(
      "SELECT "
          + COLUMNS
          + " FROM batch_failure WHERE batch_id = #{batchId}"
          + " ORDER BY attempt_no ASC, id ASC")
  List<BatchFailureEntity> findByBatchId(@Param("batchId") long batchId);
}
