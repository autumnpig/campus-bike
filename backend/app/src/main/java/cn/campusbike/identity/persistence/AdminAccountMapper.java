package cn.campusbike.identity.persistence;

import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface AdminAccountMapper {
  @Select(
      "SELECT id, username, password_hash AS passwordHash, role, enabled "
          + "FROM admin_account WHERE username = 'admin'")
  AdminAccount findPreset();

  @Insert(
      """
      INSERT INTO admin_account (username, password_hash)
      VALUES ('admin', #{passwordHash})
      ON DUPLICATE KEY UPDATE id = id
      """)
  void initialize(String passwordHash);
}
