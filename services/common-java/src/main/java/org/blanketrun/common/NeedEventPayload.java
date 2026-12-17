package org.blanketrun.common;
/**
 * A Needs domain event. {@code version} is the need item's monotonically increasing version at the
 * time of the event; projection consumers use it to apply events idempotently and in order
 * (apply only when the stored needVersion is lower), per architecture §8.
 */
public record NeedEventPayload(String type, String needId, String shelterId, String orgId,
                               String itemType, int requested, int receivedDelta, int version) {
  public static final String POSTED = "NeedPosted";
  public static final String CHANGED = "NeedChanged";
  public static final String CANCELLED = "NeedCancelled";
  public static final String RECEIVED = "NeedReceived";
}
