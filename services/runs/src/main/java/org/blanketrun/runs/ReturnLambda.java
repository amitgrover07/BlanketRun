package org.blanketrun.runs;

import com.amazonaws.services.lambda.runtime.Context;
import com.amazonaws.services.lambda.runtime.RequestHandler;
import com.amazonaws.services.lambda.runtime.events.APIGatewayProxyRequestEvent;
import com.amazonaws.services.lambda.runtime.events.APIGatewayProxyResponseEvent;
import org.blanketrun.common.ApiError;
import org.blanketrun.common.Auth;
import org.blanketrun.common.Http;
import software.amazon.awssdk.http.urlconnection.UrlConnectionHttpClient;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;

import java.util.Map;

/**
 * POST /runs/{runId}/return — PICKED_UP / REDIRECTED -> RETURNED.
 * LEAD-only: confirms the volunteer physically returned the bundle back to the collection point
 * so it safely reappears on the available-bundles board.
 */
public class ReturnLambda implements RequestHandler<APIGatewayProxyRequestEvent, APIGatewayProxyResponseEvent> {
  private final ReturnService service;

  public ReturnLambda(ReturnService service) { this.service = service; }

  public ReturnLambda() {
    this.service = new ReturnService(
        DynamoDbClient.builder().httpClient(UrlConnectionHttpClient.create()).build(),
        System.getenv("RUNS_TABLE"));
  }

  @Override
  public APIGatewayProxyResponseEvent handleRequest(APIGatewayProxyRequestEvent req, Context ctx) {
    try {
      var claims = Auth.claims(req);
      Auth.requireGroup(claims, "LEAD");
      Auth.requireApproved(claims);
      String runId = Handlers.pathRunId(req);
      service.returnToPoint(Auth.orgId(claims), runId);
      return Http.json(200, Map.of("runId", runId, "state", "RETURNED"));
    } catch (ApiError e) {
      return Http.fromError(e);
    } catch (Exception e) {
      return Http.problem(500, "INTERNAL", "Something went wrong");
    }
  }
}
