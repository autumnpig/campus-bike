package cn.campusbike.common;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/** 加盐 SHA-256 密码工具（无需额外引入 Spring Security）。 */
public final class PasswordUtil {

  private static final String SALT = "campus-bike:";

  private PasswordUtil() {}

  public static String hash(String rawPassword) {
    if (rawPassword == null) {
      return "";
    }
    try {
      MessageDigest md = MessageDigest.getInstance("SHA-256");
      byte[] digest = md.digest((SALT + rawPassword).getBytes(StandardCharsets.UTF_8));
      return HexFormat.of().formatHex(digest);
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("SHA-256 算法不可用", e);
    }
  }

  public static boolean matches(String rawPassword, String expectedHash) {
    if (rawPassword == null || expectedHash == null) {
      return false;
    }
    return MessageDigest.isEqual(
        hash(rawPassword).getBytes(StandardCharsets.UTF_8),
        expectedHash.getBytes(StandardCharsets.UTF_8));
  }
}
