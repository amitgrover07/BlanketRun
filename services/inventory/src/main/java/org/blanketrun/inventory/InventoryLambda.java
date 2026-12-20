package org.blanketrun.inventory;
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

/** POST /inventory/bundles — collection lead logs a bundle. orgId from the JWT; role LEAD. */
public class InventoryLambda implements RequestHandler<APIGatewayProxyRequestEvent, APIGatewayProxyResponseEvent> {
  private static final ObjectMapper JSON = new ObjectMapper();
  private final InventoryService service;

  record Line(String itemType, String size, int qty) {}
  record Body(String pointId, String pointCode, List<Line> lines) {}
  record VoidBody(String pointId, String reason, Integer version) {}

  private static final java.util.Set<String> ITEMS =
      java.util.Set.of("BLANKET", "JACKET", "SWEATER", "SHAWL", "SOCKS", "CAP", "MAT", "GLOVES");

  private static void validate(Body b) {
    if (b == null || b.pointId() == null || b.pointId().isBlank())
      throw new ApiError(400, "BAD_REQUEST", "pointId required");
    if (b.lines() == null || b.lines().isEmpty() || b.lines().size() > 50)
      throw new ApiError(400, "BAD_REQUEST", "lines must be 1..50");
    for (var l : b.lines()) {
      if (!ITEMS.contains(l.itemType())) throw new ApiError(400, "BAD_REQUEST", "unknown itemType");
      if (l.qty() < 1 || l.qty() > 1000) throw new ApiError(400, "BAD_REQUEST", "qty out of range");
    }
  }

  public InventoryLambda(InventoryService service) { this.service = service; }
  public InventoryLambda() {
    this.service = new InventoryService(
        DynamoDbClient.builder().httpClient(UrlConnectionHttpClient.create()).build(),
        System.getenv("INVENTORY_TABLE"));
  }

  @Override
  public APIGatewayProxyResponseEvent handleRequest(APIGatewayProxyRequestEvent req, Context ctx) {
    try {
      var claims = Auth.claims(req);
      String resource = req.getResource() == null ? "" : req.getResource();
      String method = req.getHttpMethod() == null ? "" : req.getHttpMethod();

      if (resource.endsWith("/points") && "GET".equalsIgnoreCase(method)) {
        Auth.requireAnyGroup(claims, "LEAD", "VOLUNTEER", "ADMIN");
        Auth.requireApproved(claims);
        return Http.json(200, Map.of("points", service.listPoints(Auth.orgId(claims))));
      }

      if (resource.endsWith("/void")) {
        Auth.requireGroup(claims, "LEAD");
        Auth.requireApproved(claims);
        String orgId = Auth.orgId(claims);
        String bundleId = req.getPathParameters() != null ? req.getPathParameters().get("bundleId") : null;
        if (bundleId == null || bundleId.isBlank())
          throw new ApiError(400, "BAD_REQUEST", "bundleId required");
        VoidBody vb = JSON.readValue(req.getBody(), VoidBody.class);
        if (vb == null || vb.pointId() == null || vb.pointId().isBlank())
          throw new ApiError(400, "BAD_REQUEST", "pointId required");
        var point = service.pointInfo(vb.pointId());
        if (point == null) throw new ApiError(404, "UNKNOWN_POINT", "No such collection point");
        if (!point.orgId().equals(orgId)) throw new ApiError(403, "FORBIDDEN", "Different organisation");
        int ver = (vb.version() != null && vb.version() > 0)
            ? vb.version()
            : service.currentBundleVersion(vb.pointId(), bundleId, orgId);
        String reason = (vb.reason() == null || vb.reason().isBlank()) ? "LEAD_VOID" : vb.reason().trim();
        var events = service.voidBundle(vb.pointId(), bundleId, reason, ver);
        return Http.json(200, Map.of("bundleId", bundleId, "physicalStatus", "VOID",
            "version", events.get(0).version()));
      }

      Auth.requireGroup(claims, "LEAD");
      Auth.requireApproved(claims);
      String orgId = Auth.orgId(claims);
      Body b = JSON.readValue(req.getBody(), Body.class);
      validate(b);
      // Cross-tenant IDOR guard: the point must exist in this org's registry; pointCode is taken
      // from the authoritative stored record, not the request body.
      var point = service.pointInfo(b.pointId());
      if (point == null) throw new ApiError(404, "UNKNOWN_POINT", "No such collection point");
      if (!point.orgId().equals(orgId)) throw new ApiError(403, "FORBIDDEN", "Different organisation");
      var lines = b.lines().stream().map(l -> new BundleLine(l.itemType(), l.size(), l.qty())).toList();
      var events = service.createBundle(new CreateBundleCommand(b.pointId(), point.pointCode(), orgId,
          Auth.cityId(claims), lines));
      return Http.json(201, Map.of("bundleId", events.get(0).bundleId()));
    } catch (ApiError e) {
      return Http.fromError(e);
    } catch (Exception e) {
      return Http.problem(500, "INTERNAL", "Something went wrong");
    }
  }
}
