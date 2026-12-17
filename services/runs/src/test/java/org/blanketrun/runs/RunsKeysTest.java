package org.blanketrun.runs;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class RunsKeysTest {
  @Test void buildsCompositeKeys() {
    assertEquals("ALLOC#b1", RunsKeys.alloc("b1").get("PK").s());
    assertEquals("META", RunsKeys.alloc("b1").get("SK").s());
    assertEquals("PLEDGE#n1", RunsKeys.pledge("n1").get("PK").s());
    assertEquals("VOL#u1", RunsKeys.vol("u1").get("PK").s());
    assertEquals("RUN#r1", RunsKeys.run("r1").get("PK").s());
  }
}
