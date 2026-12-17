package org.blanketrun.runs;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.services.dynamodb.model.CancellationReason;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class ConflictMapperTest {
  private static CancellationReason failed() { return CancellationReason.builder().code("ConditionalCheckFailed").build(); }
  private static CancellationReason none() { return CancellationReason.builder().code("None").build(); }

  @Test void mapsByIndex() {
    assertEquals("BUNDLE_TAKEN", ConflictMapper.code(List.of(failed(), none(), none(), none())));
    assertEquals("NEED_FILLED", ConflictMapper.code(List.of(none(), failed(), none(), none())));
    assertEquals("CLAIM_LIMIT_REACHED", ConflictMapper.code(List.of(none(), none(), failed(), none())));
    assertEquals("DUPLICATE_RUN", ConflictMapper.code(List.of(none(), none(), none(), failed())));
  }
  @Test void fallbackWhenNoConditionFailure() {
    assertEquals("CONFLICT", ConflictMapper.code(List.of(none(), none(), none(), none())));
  }
}
