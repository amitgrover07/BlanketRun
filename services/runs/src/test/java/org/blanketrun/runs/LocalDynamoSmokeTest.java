package org.blanketrun.runs;
import org.blanketrun.common.LocalDynamo;
import org.junit.jupiter.api.*;
import software.amazon.awssdk.services.dynamodb.model.*;
import java.util.Map;
import static org.blanketrun.common.Av.s;
import static org.junit.jupiter.api.Assertions.*;

class LocalDynamoSmokeTest {
  static LocalDynamo db;
  @BeforeAll static void up() { db = LocalDynamo.start(); db.createTable(LocalDynamo.TABLE); }
  @AfterAll static void down() { db.stop(); }

  @Test void putAndGet() {
    db.client().putItem(PutItemRequest.builder().tableName(LocalDynamo.TABLE)
        .item(Map.of("PK", s("ALLOC#b1"), "SK", s("META"), "status", s("AVAILABLE"))).build());
    var got = db.client().getItem(GetItemRequest.builder().tableName(LocalDynamo.TABLE)
        .key(RunsKeys.alloc("b1")).consistentRead(true).build()).item();
    assertEquals("AVAILABLE", got.get("status").s());
  }
}
