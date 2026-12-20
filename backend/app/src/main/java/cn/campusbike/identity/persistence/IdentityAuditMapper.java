package cn.campusbike.identity.persistence;

import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface IdentityAuditMapper {
  @Insert(
      """
      INSERT INTO operation_log (admin_id, request_id, action, state, result_code, detail)
      VALUES (#{adminId,jdbcType=BIGINT}, #{requestId}, #{action}, #{state}, #{resultCode},
        JSON_OBJECT('actorType', IF(#{adminId,jdbcType=BIGINT} IS NULL, 'ANONYMOUS', 'ADMIN')))
      """)
  void append(
      @Param("adminId") Long adminId,
      @Param("requestId") String requestId,
      @Param("action") String action,
      @Param("state") String state,
      @Param("resultCode") int resultCode);
}
