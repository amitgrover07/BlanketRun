package org.blanketrun.needs;
import com.amazonaws.services.lambda.runtime.Context;
import com.amazonaws.services.lambda.runtime.RequestHandler;
import com.amazonaws.services.lambda.runtime.events.APIGatewayProxyRequestEvent;
import com.amazonaws.services.lambda.runtime.events.APIGatewayProxyResponseEvent;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.blanketrun.common.*;
import software.amazon.awssdk.http.urlconnection.UrlConnectionHttpClient;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import java.util.List;
import java.util.Map;

/** POST /needs — shelter coordinator posts a need. orgId from the JWT; role SHELTER. */
public class NeedsLambda implements RequestHandler<APIGatewayProxyRequestEvent, APIGatewayProxyResponseEvent> {
  private static final ObjectMapper JSON = new ObjectMapper();
  private final NeedsService service;

  record Body(String shelterId, String itemType, String size, int requested, String urgency) {}

  private static final java.util.Set<String> ITEMS =
      java.util.Set.of("BLANKET", "JACKET", "SWEATER", "SHAWL", "SOCKS", "CAP", "MAT", "GLOVES");
  private static final java.util.Set<String> URGENCY = java.util.Set.of("TONIGHT", "48H", "WEEK");

  private static void validate(Body b) {
    if (b == null || b.shelterId() == null || b.shelterId().isBlank())
      throw new ApiError(400, "BAD_REQUEST", "shelterId required");
    if (!ITEMS.contains(b.itemType())) throw new ApiError(400, "BAD_REQUEST", "unknown itemType");
    if (!URGENCY.contains(b.urgency())) throw new ApiError(400, "BAD_REQUEST", "bad urgency");
    if (b.requested() < 1 || b.requested() > 1000) throw new ApiError(400, "BAD_REQUEST", "requested out of range");
  }

  public NeedsLambda(NeedsService service) { this.service = service; }
  public NeedsLambda() {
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
      String orgId = Auth.orgId(claims);
      String cityId = Auth.cityId(claims);
      Body b = JSON.readValue(req.getBody(), Body.class);
      validate(b);
      // Object-level authz: a SHELTER user may post only for their own shelter (admin-set
      // custom:shelterId), not any shelter in the org. Without a binding they cannot post.
      String ownShelter = Auth.shelterId(claims);
      if (ownShelter == null) throw new ApiError(403, "NO_SHELTER_BINDING", "User is not assigned to a shelter");
      if (!ownShelter.equals(b.shelterId())) throw new ApiError(403, "FORBIDDEN", "Not your shelter");
      // Cross-tenant IDOR guard: the shelter must exist in this org's registry.
      String shelterOrg = service.shelterOrg(b.shelterId());
      if (shelterOrg == null) throw new ApiError(404, "UNKNOWN_SHELTER", "No such shelter");
      if (!shelterOrg.equals(orgId)) throw new ApiError(403, "FORBIDDEN", "Different organisation");
      // TONIGHT is due by IST midnight; reject it past the 4 PM IST cutoff (too little SLA left).
      // Mirrors the UI so the rule holds for direct API calls too. (tonightAllowed is unit-tested.)
      if ("TONIGHT".equals(b.urgency())
          && !NeedsService.tonightAllowed(java.time.ZonedDateTime.now(NeedsService.IST)))
        throw new ApiError(422, "TONIGHT_CUTOFF",
            "TONIGHT needs can only be posted before " + NeedsService.TONIGHT_CUTOFF_HOUR
                + ":00 IST; use 48H or WEEK.");
      var events = service.postNeeds(new PostNeedsCommand(b.shelterId(), orgId, cityId,
          List.of(new NeedLine(b.itemType(), b.size(), b.requested(), b.urgency()))));
      return Http.json(201, Map.of("needIds", events.stream().map(NeedEventPayload::needId).toList()));
    } catch (ApiError e) {
      return Http.fromError(e);
    } catch (Exception e) {
      return Http.problem(500, "INTERNAL", "Something went wrong");
    }
  }
}
