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
import software.amazon.awssdk.services.dynamodb.model.ConditionalCheckFailedException;

import java.util.Map;

/**
 * POST /needs/{needId}/receipts - a shelter records items physically received against one of its own
 * needs, so "received" and "remaining" reflect reality and the need's progress is visible. SHELTER
 * only, pinned to the caller's own shelter (admin-set custom:shelterId). needId comes from the path.
 *
 * <p>Note: the cross-service NeedReceived outbox event is a tracked deferral (needs a per-receipt
 * eventId the projector dedupes on); this endpoint updates the shelter's own read model directly,
 * which is what the shelter board + dashboard read.
 */
public class NeedsReceiptLambda implements RequestHandler<APIGatewayProxyRequestEvent, APIGatewayProxyResponseEvent> {
  private static final ObjectMapper JSON = new ObjectMapper();
  private final NeedsService service;

  record Body(int qty) {}

  public NeedsReceiptLambda(NeedsService service) { this.service = service; }
  public NeedsReceiptLambda() {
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
      String needId = pathNeedId(req);
      Body b = JSON.readValue(req.getBody(), Body.class);
      if (b == null || b.qty() < 1 || b.qty() > 1000) throw new ApiError(400, "BAD_REQUEST", "qty out of range");
      var events = service.confirmReceipt(shelterId, needId, b.qty());
      var ev = events.get(0);
      return Http.json(200, Map.of("needId", needId, "receivedDelta", b.qty(), "version", ev.version()));
    } catch (ConditionalCheckFailedException e) {
      return Http.fromError(new ApiError(404, "UNKNOWN_NEED", "No such need for this shelter"));
    } catch (ApiError e) {
      return Http.fromError(e);
    } catch (Exception e) {
      return Http.problem(500, "INTERNAL", "Something went wrong");
    }
  }

  static String pathNeedId(APIGatewayProxyRequestEvent req) {
    String id = req.getPathParameters() != null ? req.getPathParameters().get("needId") : null;
    if (id == null || id.isBlank()) throw new ApiError(400, "NEED_ID_REQUIRED", "needId path parameter required");
    return id;
  }
}
