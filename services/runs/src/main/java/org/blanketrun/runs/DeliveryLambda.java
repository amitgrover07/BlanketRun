package org.blanketrun.runs;
import com.amazonaws.services.lambda.runtime.Context;
import com.amazonaws.services.lambda.runtime.RequestHandler;
import com.amazonaws.services.lambda.runtime.events.APIGatewayProxyRequestEvent;
import com.amazonaws.services.lambda.runtime.events.APIGatewayProxyResponseEvent;
import org.blanketrun.common.*;
import software.amazon.awssdk.http.urlconnection.UrlConnectionHttpClient;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import java.util.Map;

/** POST /runs/{runId}/delivery — PICKED_UP -> DELIVERED. Owner-authorized; role VOLUNTEER. */
public class DeliveryLambda implements RequestHandler<APIGatewayProxyRequestEvent, APIGatewayProxyResponseEvent> {
  private final DeliveryService service;
  public DeliveryLambda(DeliveryService service) { this.service = service; }
  public DeliveryLambda() {
    this.service = new DeliveryService(DynamoDbClient.builder().httpClient(UrlConnectionHttpClient.create()).build(),
        System.getenv("RUNS_TABLE"));
  }
  @Override
  public APIGatewayProxyResponseEvent handleRequest(APIGatewayProxyRequestEvent req, Context ctx) {
    try {
      var claims = Auth.claims(req);
      Auth.requireGroup(claims, "VOLUNTEER");
      Auth.requireApproved(claims);
      String runId = Handlers.pathRunId(req);
      service.deliver(Auth.sub(claims), runId);
      return Http.json(200, Map.of("runId", runId, "state", "DELIVERED"));
    } catch (ApiError e) { return Http.fromError(e); }
    catch (Exception e) { return Http.problem(500, "INTERNAL", "Something went wrong"); }
  }
}
