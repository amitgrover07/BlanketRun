package org.blanketrun.common;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.*;

class EmfTest {
  private static final ObjectMapper M = new ObjectMapper();

  private String capture(Runnable r) {
    PrintStream original = System.out;
    var buf = new ByteArrayOutputStream();
    System.setOut(new PrintStream(buf, true, StandardCharsets.UTF_8));
    try { r.run(); } finally { System.setOut(original); }
    return buf.toString(StandardCharsets.UTF_8).trim();
  }

  @Test
  void emitsValidEmfLineWithNamespaceMetricAndValue() throws Exception {
    String line = capture(() -> Emf.count("BlanketRun", "ClaimSucceeded", 1));
    JsonNode doc = M.readTree(line);

    assertEquals(1, doc.get("ClaimSucceeded").asInt(), "metric value is a top-level member");
    JsonNode def = doc.get("_aws").get("CloudWatchMetrics").get(0);
    assertEquals("BlanketRun", def.get("Namespace").asText());
    assertEquals("ClaimSucceeded", def.get("Metrics").get(0).get("Name").asText());
    assertEquals("Count", def.get("Metrics").get(0).get("Unit").asText());
    // No dimensions -> a single empty dimension set (aggregate metric).
    assertEquals(0, def.get("Dimensions").get(0).size());
    assertTrue(doc.get("_aws").get("Timestamp").asLong() > 0);
  }

  @Test
  void neverThrowsFromTheHandlerPath() {
    assertDoesNotThrow(() -> Emf.count("BlanketRun", "X", 0));
  }
}
