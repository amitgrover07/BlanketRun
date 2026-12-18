package org.blanketrun.runs;
import com.amazonaws.services.lambda.runtime.Context;
import com.amazonaws.services.lambda.runtime.RequestHandler;
import com.amazonaws.services.lambda.runtime.events.APIGatewayProxyRequestEvent;
import com.amazonaws.services.lambda.runtime.events.APIGatewayProxyResponseEvent;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.blanketrun.common.*;
import software.amazon.awssdk.http.urlconnection.UrlConnectionHttpClient;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import java.util.Map;

/** POST /runs/{runId}/redirect — volunteer accepts a redirect. Actor from the JWT; role VOLUNTEER. */
public class RedirectLambda implements RequestHandler<APIGatewayProxyRequestEvent, APIGatewayProxyResponseEvent> {
  private static final ObjectMapper JSON = new ObjectMapper();
  private final RedirectService service;

  record Body(String newNeedId, int qtyMin) {}

  public RedirectLambda(RedirectService service) { this.service = service; }
  public RedirectLambda() {
    this.service = new RedirectService(
        DynamoDbClient.builder().httpClient(UrlConnectionHttpClient.create()).build(),
        System.getenv("RUNS_TABLE"));
  }

  @Override
  public APIGatewayProxyResponseEvent handleRequest(APIGatewayProxyRequestEvent req, Context ctx) {
    try {
      var claims = Auth.claims(req);
      Auth.requireGroup(claims, "VOLUNTEER");
      Auth.requireApproved(claims);
      String actorId = Auth.sub(claims);
      String orgId = Auth.orgId(claims);
      String runId = req.getPathParameters() != null ? req.getPathParameters().get("runId") : null;
      if (runId == null) throw new ApiError(400, "RUN_ID_REQUIRED", "runId path parameter required");
      Body b = JSON.readValue(req.getBody(), Body.class);
      service.redirect(actorId, orgId, runId, b.newNeedId(), b.qtyMin());
      return Http.json(200, Map.of("runId", runId, "state", "REDIRECTED", "needId", b.newNeedId()));
    } catch (ApiError e) {
      return Http.fromError(e);
    } catch (Exception e) {
      return Http.problem(500, "INTERNAL", "Something went wrong");
    }
  }
}
