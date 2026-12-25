// DO NOT EDIT - generated from docs/openapi.yaml by node scripts/codegen/gen-api.mjs
package cn.campusbike.generated;

import java.util.Set;
import javax.annotation.processing.Generated;

/** OpenAPI 契约摘要与离线核验辅助类。 */
@Generated("scripts/codegen/gen-api.mjs")
public final class OpenApiContract {
  public static final String VERSION = "1.0.0";
  public static final int PATH_COUNT = 45;
  public static final int OPERATION_COUNT = 53;
  public static final int SCHEMA_COUNT = 110;

  private static final Set<String> PATH_SET = Set.copyOf(OpenApiPaths.ALL);
  private static final Set<String> OPERATION_SET = Set.copyOf(OpenApiOperationIds.ALL);

  private OpenApiContract() {}

  public static boolean isKnownPath(String path) {
    return PATH_SET.contains(path);
  }

  public static boolean isKnownOperationId(String operationId) {
    return OPERATION_SET.contains(operationId);
  }
}
