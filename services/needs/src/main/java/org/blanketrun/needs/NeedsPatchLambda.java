package org.blanketrun.needs;

import com.amazonaws.services.lambda.runtime.Context;
import com.amazonaws.services.lambda.runtime.RequestHandler;
import com.amazonaws.services.lambda.runtime.events.APIGatewayProxyRequestEvent;
import com.amazonaws.services.lambda.runtime.events.APIGatewayProxyResponseEvent;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.blanketrun.common.ApiError;
import org.blanketrun.common.Auth;
import org.blanketrun.common.Http;
import software.amazon.awssdk.http.urlconnection.UrlConnectionHttpClient;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;

import java.util.Map;

/**
 * PATCH /needs/{needId} - a shelter updates (requested qty) or cancels one of its own needs (keeping
 * GSI1 and the NeedChanged/NeedCancelled outbox in sync via {@link NeedsService}). SHELTER only,
 * pinned to the caller's own shelter. Optimistic-locked: the body must carry the current
 * {@code version} (409 STALE_NEED on mismatch, so a stale tab can't clobber a concurrent change).
 */
public class NeedsPatchLambda implements RequestHandler<APIGatewayProxyRequestEvent, APIGatewayProxyResponseEvent> {
  private static final ObjectMapper JSON = new ObjectMapper();
  private final NeedsService service;

  record Body(String action, int version, Integer requested) {}

  public NeedsPatchLambda(NeedsService service) { this.service = service; }
  public NeedsPatchLambda() {
    this.service = new NeedsService(
        DynamoDbClient.builder().httpClient(UrlConnectionHttpClient.create()).build(),
        System.getenv("NEEDS_TABLE"));
  }

  @Override
  public APIGatewayProxyResponseEvent handleRequest(APIGatewayProxyRequestEvent req, Context ctx) {
    try {
      var claims = Auth.claims(req);
      Auth.requireGroup(claims, "SHELTER");
      Auth.requireApproved(claims);
      String shelterId = Auth.shelterId(claims);
      if (shelterId == null) throw new ApiError(403, "NO_SHELTER_BINDING", "User is not assigned to a shelter");
      String needId = NeedsReceiptLambda.pathNeedId(req);
      Body b = JSON.readValue(req.getBody(), Body.class);
      if (b == null || b.version() < 1)
        throw new ApiError(400, "BAD_REQUEST", "action and current version (>= 1) required");
      if ("cancel".equals(b.action())) {
        var events = service.cancelNeed(shelterId, needId, b.version());
        return Http.json(200, Map.of("needId", needId, "status", "CANCELLED",
            "version", events.get(0).version()));
      }
      if ("update".equals(b.action())) {
        if (b.requested() == null || b.requested() < 1 || b.requested() > 1000)
          throw new ApiError(400, "BAD_REQUEST", "requested must be 1..1000");
        var events = service.updateNeed(new UpdateNeedCommand(shelterId, needId, b.requested(), b.version()));
        var ev = events.get(0);
        return Http.json(200, Map.of("needId", needId, "requested", ev.requested(),
            "status", ev.status() != null ? ev.status() : "OPEN", "version", ev.version()));
      }
      throw new ApiError(400, "BAD_REQUEST", "supported actions: cancel, update");
    } catch (ApiError e) {
      return Http.fromError(e);
    } catch (Exception e) {
      return Http.problem(500, "INTERNAL", "Something went wrong");
    }
  }
}
