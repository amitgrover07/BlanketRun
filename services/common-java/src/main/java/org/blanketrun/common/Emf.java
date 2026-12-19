package org.blanketrun.common;

import com.fasterxml.jackson.databind.ObjectMapper;

import java.util.List;
import java.util.Map;

/**
 * Emits a single CloudWatch Embedded Metric Format (EMF) line to stdout. In Lambda, the log pipeline
 * parses EMF lines and extracts the named metric into the given namespace with no dimensions (one
 * aggregate datapoint) — no metrics SDK/PutMetricData call needed (impl-guide §16). Emission is
 * best-effort: a serialization failure is swallowed so metrics can never break the handler.
 */
public final class Emf {
  private static final ObjectMapper M = new ObjectMapper();

  private Emf() {}

  public static void count(String namespace, String name, double value) {
    emit(namespace, name, "Count", value);
  }

  public static void metric(String namespace, String name, String unit, double value) {
    emit(namespace, name, unit, value);
  }

  private static void emit(String namespace, String name, String unit, double value) {
    var doc = Map.of(
        "_aws", Map.of(
            "Timestamp", System.currentTimeMillis(),
            "CloudWatchMetrics", List.of(Map.of(
                "Namespace", namespace,
                "Dimensions", List.of(List.of()),
                "Metrics", List.of(Map.of("Name", name, "Unit", unit))))),
        name, value);
    try {
      System.out.println(M.writeValueAsString(doc));
    } catch (Exception ignored) {
      // best-effort telemetry; never propagate from the handler path
    }
  }
}
