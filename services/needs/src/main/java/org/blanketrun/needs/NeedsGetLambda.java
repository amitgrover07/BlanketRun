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
    this.service = new NeedsQueryService(ddb, System.getenv("NEEDS_TABLE"), System.getenv("RUNS_TABLE"));
  }

  @Override
  public APIGatewayProxyResponseEvent handleRequest(APIGatewayProxyRequestEvent req, Context ctx) {
    try {
      var claims = Auth.claims(req);
      Auth.requireAnyGroup(claims, "SHELTER", "LEAD", "ADMIN");
      Auth.requireApproved(claims);
      Map<String, String> qs = req.getQueryStringParameters();
      String shelterId = qs == null ? null : qs.get("shelterId");
      // Object-level authz: LEAD/ADMIN may read any shelter in their org; a SHELTER user is pinned to
      // their own shelter (admin-set custom:shelterId) and cannot read another shelter's needs.
      boolean privileged = Auth.hasGroup(claims, "LEAD") || Auth.hasGroup(claims, "ADMIN");
      if (!privileged) {
        String ownShelter = Auth.shelterId(claims);
        if (ownShelter == null) throw new ApiError(403, "NO_SHELTER_BINDING", "User is not assigned to a shelter");
        if (shelterId == null || shelterId.isBlank()) shelterId = ownShelter;      // default to own
        else if (!shelterId.equals(ownShelter)) throw new ApiError(403, "FORBIDDEN", "Not your shelter");
      }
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
