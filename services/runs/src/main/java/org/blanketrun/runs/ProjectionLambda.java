package org.blanketrun.runs;
import com.amazonaws.services.lambda.runtime.Context;
import com.amazonaws.services.lambda.runtime.RequestHandler;
import com.fasterxml.jackson.databind.ObjectMapper;
import software.amazon.awssdk.http.urlconnection.UrlConnectionHttpClient;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import java.util.Map;

/**
 * EventBridge target that applies a domain event to the Runs projections.
 * The event bus delivers {@code {"detail-type": ..., "detail": {...}, ...}}; this unwraps it and
 * hands (detailType, detailJson) to {@link ProjectionHandler}.
 */
public class ProjectionLambda implements RequestHandler<Map<String, Object>, Void> {
  private static final ObjectMapper JSON = new ObjectMapper();
  private final ProjectionHandler handler;

  public ProjectionLambda(ProjectionHandler handler) { this.handler = handler; }

  public ProjectionLambda() {
    DynamoDbClient ddb = DynamoDbClient.builder().httpClient(UrlConnectionHttpClient.create()).build();
    this.handler = new ProjectionHandler(new RunsProjector(ddb, System.getenv("RUNS_TABLE")));
  }

  @Override
  public Void handleRequest(Map<String, Object> event, Context ctx) {
    String detailType = (String) event.get("detail-type");
    Object detail = event.get("detail");
    try {
      handler.handle(detailType, JSON.writeValueAsString(detail));
    } catch (Exception e) {
      throw new RuntimeException("projection failed for " + detailType, e);
    }
    return null;
  }
}
