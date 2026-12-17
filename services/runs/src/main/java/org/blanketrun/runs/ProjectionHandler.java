package org.blanketrun.runs;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.blanketrun.common.BundleEventPayload;
import org.blanketrun.common.NeedEventPayload;
import org.blanketrun.common.UserEventPayload;

/**
 * Consumes an EventBridge event (detail-type + detail JSON produced by the stream publisher)
 * and applies it to the RunsProjector. The event's `data` object is the serialized payload.
 */
public class ProjectionHandler {
  private static final ObjectMapper M = new ObjectMapper();
  private final RunsProjector projector;
  public ProjectionHandler(RunsProjector projector) { this.projector = projector; }

  public void handle(String detailType, String detailJson) {
    JsonNode data;
    try {
      data = M.readTree(detailJson).path("data");
    } catch (Exception e) {
      throw new IllegalArgumentException("bad event detail json", e);
    }
    try {
      switch (detailType) {
        case NeedEventPayload.POSTED, NeedEventPayload.CHANGED,
             NeedEventPayload.CANCELLED, NeedEventPayload.RECEIVED ->
            projector.apply(M.treeToValue(data, NeedEventPayload.class));
        case BundleEventPayload.CREATED, BundleEventPayload.VOIDED, BundleEventPayload.ADJUSTED ->
            projector.apply(M.treeToValue(data, BundleEventPayload.class));
        case UserEventPayload.APPROVED ->
            projector.apply(M.treeToValue(data, UserEventPayload.class));
        default -> { /* unknown event type ignored */ }
      }
    } catch (Exception e) {
      throw new IllegalStateException("failed to project " + detailType, e);
    }
  }
}
