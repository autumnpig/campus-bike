package cn.campusbike.http;

import java.util.Map;
import java.util.regex.Pattern;

public final class IfMatchHeader {
  private static final Pattern VERSION = Pattern.compile("\"([0-9]+)\"");

  private IfMatchHeader() {}

  public static long parse(String value) {
    if (value == null) {
      throw new ApiException(ErrorCode.INVALID_ARGUMENT, "缺少 If-Match 请求头");
    }
    var matcher = VERSION.matcher(value);
    if (!matcher.matches()) {
      throw new ApiException(ErrorCode.INVALID_ARGUMENT, "If-Match 必须为带双引号的非负整数版本号");
    }
    try {
      return Long.parseLong(matcher.group(1));
    } catch (NumberFormatException failure) {
      throw new ApiException(ErrorCode.INVALID_ARGUMENT, "If-Match 版本号超出范围");
    }
  }

  public static void requireCurrent(long submittedVersion, long currentVersion) {
    if (submittedVersion != currentVersion) {
      throw new ApiException(
          ErrorCode.VERSION_CONFLICT,
          ErrorCode.VERSION_CONFLICT.message(),
          Map.of("currentVersion", currentVersion));
    }
  }
}
