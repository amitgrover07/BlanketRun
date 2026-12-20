package org.blanketrun.needs;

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
 * GET /needs/open — org/city-wide OPEN needs, ordered by urgency then time. Lets a VOLUNTEER pick a
 * need to fulfil without knowing any shelterId. Org + city come from the JWT, so the result is
 * tenant-scoped by construction. Read-only.
 */
public class NeedsOpenLambda implements RequestHandler<APIGatewayProxyRequestEvent, APIGatewayProxyResponseEvent> {
  private final NeedsOpenQueryService service;

  public NeedsOpenLambda(NeedsOpenQueryService service) { this.service = service; }

  public NeedsOpenLambda() {
    DynamoDbClient ddb = DynamoDbClient.builder().httpClient(UrlConnectionHttpClient.create()).build();
    this.service = new NeedsOpenQueryService(ddb, System.getenv("NEEDS_TABLE"), System.getenv("RUNS_TABLE"));
  }

  @Override
  public APIGatewayProxyResponseEvent handleRequest(APIGatewayProxyRequestEvent req, Context ctx) {
    try {
      var claims = Auth.claims(req);
      Auth.requireAnyGroup(claims, "VOLUNTEER", "LEAD", "ADMIN");
      Auth.requireApproved(claims);
      String orgId = Auth.orgId(claims);
      String cityId = Auth.cityId(claims);
      if (orgId == null || cityId == null)
        throw new ApiError(403, "NO_TENANT", "Missing org/city claims");
      return Http.json(200, Map.of("needs", service.listOpen(orgId, cityId)));
    } catch (ApiError e) {
      return Http.fromError(e);
    } catch (Exception e) {
      return Http.problem(500, "INTERNAL", "Something went wrong");
    }
  }
}
