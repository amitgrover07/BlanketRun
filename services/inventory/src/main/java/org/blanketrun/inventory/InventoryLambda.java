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
      Auth.requireGroup(claims, "LEAD");
      String orgId = Auth.orgId(claims);
      Body b = JSON.readValue(req.getBody(), Body.class);
      var lines = b.lines().stream().map(l -> new BundleLine(l.itemType(), l.size(), l.qty())).toList();
      var events = service.createBundle(new CreateBundleCommand(b.pointId(), b.pointCode(), orgId, lines));
      return Http.json(201, Map.of("bundleId", events.get(0).bundleId()));
    } catch (ApiError e) {
      return Http.fromError(e);
    } catch (Exception e) {
      return Http.problem(500, "INTERNAL", "Something went wrong");
    }
  }
}
