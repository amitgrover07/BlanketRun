package org.blanketrun.common;
import com.amazonaws.services.lambda.runtime.events.APIGatewayProxyResponseEvent;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.LinkedHashMap;
import java.util.Map;

/** API Gateway proxy responses, including RFC 9457 problem+json for errors. */
public final class Http {
  private static final ObjectMapper M = new ObjectMapper();
  private static final Map<String, String> JSON_HEADERS = Map.of(
      "Content-Type", "application/json", "Access-Control-Allow-Origin", "*");
  private Http() {}

  public static APIGatewayProxyResponseEvent json(int status, Object body) {
    return resp(status, write(body));
  }

  public static APIGatewayProxyResponseEvent problem(int status, String code, String message) {
    var p = new LinkedHashMap<String, Object>();
    p.put("type", "https://blanketrun.app/errors/" + code.toLowerCase());
    p.put("title", message);
    p.put("status", status);
    p.put("code", code);
    return resp(status, write(p));
  }

  public static APIGatewayProxyResponseEvent fromError(ApiError e) {
    return problem(e.status, e.code, e.getMessage());
  }

  private static APIGatewayProxyResponseEvent resp(int status, String body) {
    return new APIGatewayProxyResponseEvent().withStatusCode(status).withHeaders(JSON_HEADERS).withBody(body);
  }

  private static String write(Object o) {
    try { return M.writeValueAsString(o); }
    catch (Exception e) { return "{\"code\":\"SERIALIZATION_ERROR\"}"; }
  }
}
