package org.blanketrun.common;
import com.fasterxml.jackson.databind.ObjectMapper;

/** Serializes a domain-event payload to the JSON string stored in an item's {@code lastEventData}. */
public final class EventJson {
  private static final ObjectMapper M = new ObjectMapper();
  private EventJson() {}
  public static String data(Object payload) {
    try { return M.writeValueAsString(payload); }
    catch (Exception e) { throw new IllegalStateException("event serialize failed", e); }
  }
}
