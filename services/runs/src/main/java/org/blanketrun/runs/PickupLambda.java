package org.blanketrun.runs;
import com.amazonaws.services.lambda.runtime.Context;
import com.amazonaws.services.lambda.runtime.RequestHandler;
import com.amazonaws.services.lambda.runtime.events.APIGatewayProxyRequestEvent;
import com.amazonaws.services.lambda.runtime.events.APIGatewayProxyResponseEvent;
import org.blanketrun.common.*;
import software.amazon.awssdk.http.urlconnection.UrlConnectionHttpClient;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import java.util.Map;

/**
 * POST /runs/{runId}/pickup — CLAIMED -> PICKED_UP.
 * Restricted to LEAD until pickup-code delivery + verification exists: the code is the proof of the
 * physical handover, so a volunteer cannot self-confirm pickup without it. The lead confirms at the
 * point. (PickupService still supports volunteer+code pickup for when that path lands.)
 */
public class PickupLambda implements RequestHandler<APIGatewayProxyRequestEvent, APIGatewayProxyResponseEvent> {
  private final PickupService service;
  public PickupLambda(PickupService service) { this.service = service; }
  public PickupLambda() {
    this.service = new PickupService(DynamoDbClient.builder().httpClient(UrlConnectionHttpClient.create()).build(),
        System.getenv("RUNS_TABLE"));
  }
  @Override
  public APIGatewayProxyResponseEvent handleRequest(APIGatewayProxyRequestEvent req, Context ctx) {
    try {
      var claims = Auth.claims(req);
      Auth.requireGroup(claims, "LEAD");   // LEAD-only until code verification exists
      Auth.requireApproved(claims);
      String runId = Handlers.pathRunId(req);
      service.pickup(Auth.sub(claims), Auth.orgId(claims), true, runId);
      return Http.json(200, Map.of("runId", runId, "state", "PICKED_UP"));
    } catch (ApiError e) { return Http.fromError(e); }
    catch (Exception e) { return Http.problem(500, "INTERNAL", "Something went wrong"); }
  }
}
