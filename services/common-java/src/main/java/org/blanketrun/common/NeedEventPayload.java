package org.blanketrun.common;
public record NeedEventPayload(String type, String needId, String shelterId, String orgId,
                               String itemType, int requested, int receivedDelta) {
  public static final String POSTED = "NeedPosted";
  public static final String CHANGED = "NeedChanged";
  public static final String CANCELLED = "NeedCancelled";
  public static final String RECEIVED = "NeedReceived";
}
