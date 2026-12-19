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

/** GET /runs/{runId} — org-scoped run tracking for volunteers/leads. Read-only. */
public class RunGetLambda implements RequestHandler<APIGatewayProxyRequestEvent, APIGatewayProxyResponseEvent> {
  private final RunQueryService service;

  public RunGetLambda(RunQueryService service) { this.service = service; }

  public RunGetLambda() {
    DynamoDbClient ddb = DynamoDbClient.builder().httpClient(UrlConnectionHttpClient.create()).build();
    this.service = new RunQueryService(ddb, System.getenv("RUNS_TABLE"));
  }

  @Override
  public APIGatewayProxyResponseEvent handleRequest(APIGatewayProxyRequestEvent req, Context ctx) {
    try {
      var claims = Auth.claims(req);
      Auth.requireAnyGroup(claims, "VOLUNTEER", "LEAD", "ADMIN");
      Auth.requireApproved(claims);
      String runId = Handlers.pathRunId(req);
      boolean privileged = Auth.hasGroup(claims, "LEAD") || Auth.hasGroup(claims, "ADMIN");
      var run = service.get(runId, Auth.orgId(claims), Auth.sub(claims), privileged);
      if (run == null) throw new ApiError(404, "RUN_NOT_FOUND", "No such run");
      return Http.json(200, run);
    } catch (ApiError e) {
      return Http.fromError(e);
    } catch (Exception e) {
      return Http.problem(500, "INTERNAL", "Something went wrong");
    }
  }
}
