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
 * GET /runs/active - in-flight runs in the caller's org (CLAIMED/PICKED_UP/REDIRECTED), so a LEAD can
 * pick a run to confirm pickup or redirect without copying a run id. LEAD/ADMIN only, org-scoped.
 */
public class RunsActiveLambda implements RequestHandler<APIGatewayProxyRequestEvent, APIGatewayProxyResponseEvent> {
  private final RunsActiveQueryService service;

  public RunsActiveLambda(RunsActiveQueryService service) { this.service = service; }

  public RunsActiveLambda() {
    DynamoDbClient ddb = DynamoDbClient.builder().httpClient(UrlConnectionHttpClient.create()).build();
    this.service = new RunsActiveQueryService(ddb, System.getenv("RUNS_TABLE"));
  }

  @Override
  public APIGatewayProxyResponseEvent handleRequest(APIGatewayProxyRequestEvent req, Context ctx) {
    try {
      var claims = Auth.claims(req);
      Auth.requireAnyGroup(claims, "LEAD", "ADMIN");
      Auth.requireApproved(claims);
      String orgId = Auth.orgId(claims);
      if (orgId == null) throw new ApiError(403, "NO_TENANT", "Missing org claim");
      return Http.json(200, Map.of("runs", service.listActive(orgId)));
    } catch (ApiError e) {
      return Http.fromError(e);
    } catch (Exception e) {
      return Http.problem(500, "INTERNAL", "Something went wrong");
    }
  }
}
