package org.blanketrun.runs;
import com.amazonaws.services.lambda.runtime.events.APIGatewayProxyRequestEvent;
import org.blanketrun.common.ApiError;

final class Handlers {
  private Handlers() {}
  static String pathRunId(APIGatewayProxyRequestEvent req) {
    String runId = req.getPathParameters() != null ? req.getPathParameters().get("runId") : null;
    if (runId == null || runId.isBlank()) throw new ApiError(400, "RUN_ID_REQUIRED", "runId path parameter required");
    return runId;
  }
}
