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

/** GET /bundles — available-bundles board for the caller's org (volunteer supply view). Read-only. */
public class BundleBoardLambda implements RequestHandler<APIGatewayProxyRequestEvent, APIGatewayProxyResponseEvent> {
  private final BundleBoardQueryService service;

  public BundleBoardLambda(BundleBoardQueryService service) { this.service = service; }

  public BundleBoardLambda() {
    DynamoDbClient ddb = DynamoDbClient.builder().httpClient(UrlConnectionHttpClient.create()).build();
    this.service = new BundleBoardQueryService(ddb, System.getenv("RUNS_TABLE"));
  }

  @Override
  public APIGatewayProxyResponseEvent handleRequest(APIGatewayProxyRequestEvent req, Context ctx) {
    try {
      var claims = Auth.claims(req);
      Auth.requireAnyGroup(claims, "VOLUNTEER", "LEAD", "ADMIN");
      Auth.requireApproved(claims);
      var bundles = service.listAvailable(Auth.orgId(claims));
      return Http.json(200, Map.of("bundles", bundles));
    } catch (ApiError e) {
      return Http.fromError(e);
    } catch (Exception e) {
      return Http.problem(500, "INTERNAL", "Something went wrong");
    }
  }
}
