package org.blanketrun.runs;

import org.blanketrun.common.ApiError;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;

import java.util.Arrays;
import java.util.Map;

/**
 * Ensures a bundle's physical item types match the target shelter need's requested itemType
 * whenever the bundle carries projected {@code itemTypes}. Legacy bundles without {@code itemTypes}
 * pass unchecked for backward compatibility.
 */
final class ItemMatch {
  private ItemMatch() {}

  static void check(Map<String, AttributeValue> alloc, Map<String, AttributeValue> pledge) {
    if (alloc == null || pledge == null) return;
    var typesAttr = alloc.get("itemTypes");
    var needTypeAttr = pledge.get("itemType");
    if (typesAttr == null || typesAttr.s() == null || typesAttr.s().isBlank()) return;
    if (needTypeAttr == null || needTypeAttr.s() == null || needTypeAttr.s().isBlank()) return;

    String needType = needTypeAttr.s().trim();
    boolean matches = Arrays.stream(typesAttr.s().split(","))
        .map(String::trim)
        .anyMatch(t -> t.equalsIgnoreCase(needType));
    if (!matches) {
      throw new ApiError(400, "ITEM_MISMATCH",
          "Bundle contains " + typesAttr.s() + " which does not match shelter need (" + needType + ")");
    }
  }
}
