package org.blanketrun.runs;
import software.amazon.awssdk.services.dynamodb.model.CancellationReason;
import java.util.List;
public final class ConflictMapper {
  private static final String[] CODES = {"BUNDLE_TAKEN", "NEED_FILLED", "CLAIM_LIMIT_REACHED", "DUPLICATE_RUN"};
  private ConflictMapper() {}
  public static String code(List<CancellationReason> reasons) {
    for (int i = 0; i < reasons.size() && i < CODES.length; i++) {
      if ("ConditionalCheckFailed".equals(reasons.get(i).code())) return CODES[i];
    }
    return "CONFLICT";
  }
}
