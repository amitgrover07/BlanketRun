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
 * GET /runs/mine - the signed-in volunteer's own runs (newest first), so the UI can list and select a
 * run to track/deliver/release without copying a run id. Scoped to the caller's Cognito sub by the
 * GSI1 partition key, so a volunteer only ever sees their own runs. Read-only.
 */
public class RunsMineLambda implements RequestHandler<APIGatewayProxyRequestEvent, APIGatewayProxyResponseEvent> {
  private final RunsMineQueryService service;

  public RunsMineLambda(RunsMineQueryService service) { this.service = service; }

  public RunsMineLambda() {
    DynamoDbClient ddb = DynamoDbClient.builder().httpClient(UrlConnectionHttpClient.create()).build();
    this.service = new RunsMineQueryService(ddb, System.getenv("RUNS_TABLE"));
  }

  @Override
  public APIGatewayProxyResponseEvent handleRequest(APIGatewayProxyRequestEvent req, Context ctx) {
    try {
      var claims = Auth.claims(req);
      Auth.requireAnyGroup(claims, "VOLUNTEER", "LEAD", "ADMIN");
      Auth.requireApproved(claims);
      return Http.json(200, Map.of("runs", service.listMine(Auth.sub(claims))));
    } catch (ApiError e) {
      return Http.fromError(e);
    } catch (Exception e) {
      return Http.problem(500, "INTERNAL", "Something went wrong");
    }
  }
}
