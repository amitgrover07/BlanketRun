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
      String orgId = Auth.orgId(claims);
      String cityId = String.valueOf(claims.getOrDefault("custom:cityId", "del"));
      Body b = JSON.readValue(req.getBody(), Body.class);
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
