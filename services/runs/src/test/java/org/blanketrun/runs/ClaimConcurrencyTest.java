package org.blanketrun.runs;
import org.blanketrun.common.ApiError;
import org.blanketrun.common.LocalDynamo;
import org.junit.jupiter.api.*;
import software.amazon.awssdk.services.dynamodb.model.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import static org.blanketrun.common.Av.*;
import static org.junit.jupiter.api.Assertions.*;

class ClaimConcurrencyTest {
  static LocalDynamo db;
  @BeforeAll static void up() { db = LocalDynamo.start(); }
  @AfterAll static void down() { db.stop(); }

  @Test void exactlyOneOf50ClaimsWins() throws Exception {
    String table = "race_" + System.nanoTime();
    db.createTable(table);
    db.client().putItem(PutItemRequest.builder().tableName(table).item(new HashMap<>(Map.of(
      "PK", s("ALLOC#b-race"), "SK", s("META"), "status", s("AVAILABLE"),
      "orgId", s("org1"), "qtyTotal", n(10), "version", n(1)))).build());
    db.client().putItem(PutItemRequest.builder().tableName(table).item(new HashMap<>(Map.of(
      "PK", s("PLEDGE#n-race"), "SK", s("META"), "status", s("OPEN"), "orgId", s("org1"),
      "requested", n(25), "pledged", n(0), "received", n(0), "remaining", n(25), "version", n(1)))).build());
    int n = 50;
    for (int i = 0; i < n; i++) {
      db.client().putItem(PutItemRequest.builder().tableName(table).item(new HashMap<>(Map.of(
        "PK", s("VOL#u" + i), "SK", s("META"), "activeClaims", n(0), "maxClaims", n(2), "orgId", s("org1")))).build());
    }

    var svc = new ClaimService(db.client(), table, 60, new NoopLeaseScheduler());
    var pool = Executors.newFixedThreadPool(n);
    var start = new CountDownLatch(1);
    var success = new AtomicInteger(0);
    var taken = new AtomicInteger(0);
    var other = new AtomicInteger(0);
    var futures = new ArrayList<Future<?>>();

    for (int i = 0; i < n; i++) {
      final int id = i;
      futures.add(pool.submit(() -> {
        try {
          start.await();
          svc.claim(new ClaimCommand("b-race", "n-race", "u" + id, "org1", 0));
          success.incrementAndGet();
        } catch (ApiError e) {
          if ("BUNDLE_TAKEN".equals(e.code)) taken.incrementAndGet(); else other.incrementAndGet();
        } catch (Exception e) { other.incrementAndGet(); }
      }));
    }
    start.countDown();
    for (var f : futures) f.get(30, TimeUnit.SECONDS);
    pool.shutdown();

    assertEquals(1, success.get(), "exactly one claim must succeed");
    assertEquals(n - 1, taken.get(), "all others must get BUNDLE_TAKEN");
    assertEquals(0, other.get(), "no unexpected errors");

    var alloc = db.client().getItem(GetItemRequest.builder().tableName(table)
        .key(RunsKeys.alloc("b-race")).consistentRead(true).build()).item();
    assertEquals("CLAIMED", alloc.get("status").s());
    var pledge = db.client().getItem(GetItemRequest.builder().tableName(table)
        .key(RunsKeys.pledge("n-race")).consistentRead(true).build()).item();
    assertEquals("10", pledge.get("pledged").n());
    assertEquals("15", pledge.get("remaining").n());
  }
}
