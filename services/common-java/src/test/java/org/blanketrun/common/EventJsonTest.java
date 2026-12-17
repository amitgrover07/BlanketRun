package org.blanketrun.common;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class EventJsonTest {
  @Test void serializesPayloadFields() {
    var p = new NeedEventPayload(NeedEventPayload.POSTED, "need1", "sh1", "org1", "BLANKET", 25, 0, 1);
    String json = EventJson.data(p);
    assertTrue(json.contains("\"needId\":\"need1\""), json);
    assertTrue(json.contains("\"requested\":25"), json);
  }
}
