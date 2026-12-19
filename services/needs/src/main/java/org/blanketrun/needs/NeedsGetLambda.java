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

/** GET /needs?shelterId=&lt;id&gt; — org-scoped list of a shelter's needs. Read-only. */
public class NeedsGetLambda implements RequestHandler<APIGatewayProxyRequestEvent, APIGatewayProxyResponseEvent> {
  private final NeedsQueryService service;

  public NeedsGetLambda(NeedsQueryService service) { this.service = service; }

  public NeedsGetLambda() {
    DynamoDbClient ddb = DynamoDbClient.builder().httpClient(UrlConnectionHttpClient.create()).build();
    this.service = new NeedsQueryService(ddb, System.getenv("NEEDS_TABLE"));
  }

  @Override
  public APIGatewayProxyResponseEvent handleRequest(APIGatewayProxyRequestEvent req, Context ctx) {
    try {
      var claims = Auth.claims(req);
      Auth.requireAnyGroup(claims, "SHELTER", "LEAD", "ADMIN");
      Auth.requireApproved(claims);
      Map<String, String> qs = req.getQueryStringParameters();
      String shelterId = qs == null ? null : qs.get("shelterId");
      if (shelterId == null || shelterId.isBlank()) {
        throw new ApiError(400, "MISSING_SHELTER_ID", "shelterId query parameter is required");
      }
      var needs = service.listByShelter(shelterId, Auth.orgId(claims));
      if (needs == null) throw new ApiError(404, "UNKNOWN_SHELTER", "No such shelter");
      return Http.json(200, Map.of("needs", needs));
    } catch (ApiError e) {
      return Http.fromError(e);
    } catch (Exception e) {
      return Http.problem(500, "INTERNAL", "Something went wrong");
    }
  }
}
