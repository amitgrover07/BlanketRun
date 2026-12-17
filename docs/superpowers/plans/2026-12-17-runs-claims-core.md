# Runs & Claims Consistency Core — Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Build and locally prove the atomic single-winner bundle-claim transaction with pledge, volunteer-limit and lease-expiry, exactly as `02-architecture.md` §6.

**Architecture:** A Maven multi-module Java 21 project (`common-java`, `runs`). The claim is one DynamoDB `TransactWriteItems` with four conditional ops in a single `RunsTable`. Tests run against embedded DynamoDB Local (in-JVM, no Docker). A CDK stack declares the same table for later deployment but is not deployed in this slice.

**Tech Stack:** Java 21 (Corretto), Maven (via wrapper), AWS SDK v2 (`dynamodb`), DynamoDB Local 2.x (test), JUnit 5, AWS CDK (TypeScript) for the table definition only.

## Global Constraints

- Java release: **21** (`maven.compiler.release=21`).
- AWS SDK v2 BOM version: **2.30.0** (bump only if Maven cannot resolve; keep all SDK modules on the BOM).
- JUnit Jupiter: **5.11.4**.
- DynamoDB Local artifact: `com.amazonaws:DynamoDBLocal:2.5.3` from Maven Central, test scope (bump within 2.x if resolution fails).
- No global Maven install — use the committed `mvnw`/`mvnw.cmd` wrapper for every build command.
- Data model is authoritative from `02-architecture.md` §5.3 — do not invent fields.
- `remaining` is a **stored** attribute (DynamoDB conditions cannot do arithmetic).
- After each task, append a dated entry to `BUILD_LOG.md` (what built, command run + result, anything deferred) in the **same commit** as the task.
- Commit messages: Conventional Commits (`feat:`, `test:`, `chore:`, `docs:`).

---

### Task 1: Maven multi-module skeleton + wrapper

**Files:**
- Create: `services/pom.xml`
- Create: `services/.mvn/wrapper/maven-wrapper.properties`
- Create: `services/mvnw`, `services/mvnw.cmd`
- Create: `services/common-java/pom.xml`
- Create: `services/runs/pom.xml`
- Create: `BUILD_LOG.md`

**Interfaces:**
- Produces: parent artifact `org.blanketrun:services-parent:1.0.0`; modules `common-java`, `runs` that later tasks add sources to.

- [ ] **Step 1: Write parent `services/pom.xml`**

```xml
<project xmlns="http://maven.apache.org/POM/4.0.0"
         xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
         xsi:schemaLocation="http://maven.apache.org/POM/4.0.0 http://maven.apache.org/xsd/maven-4.0.0.xsd">
  <modelVersion>4.0.0</modelVersion>
  <groupId>org.blanketrun</groupId>
  <artifactId>services-parent</artifactId>
  <version>1.0.0</version>
  <packaging>pom</packaging>
  <modules>
    <module>common-java</module>
    <module>runs</module>
  </modules>
  <properties>
    <maven.compiler.release>21</maven.compiler.release>
    <project.build.sourceEncoding>UTF-8</project.build.sourceEncoding>
    <aws.sdk.version>2.30.0</aws.sdk.version>
    <junit.version>5.11.4</junit.version>
    <ddblocal.version>2.5.3</ddblocal.version>
  </properties>
  <dependencyManagement>
    <dependencies>
      <dependency>
        <groupId>software.amazon.awssdk</groupId><artifactId>bom</artifactId>
        <version>${aws.sdk.version}</version><type>pom</type><scope>import</scope>
      </dependency>
      <dependency>
        <groupId>org.junit</groupId><artifactId>junit-bom</artifactId>
        <version>${junit.version}</version><type>pom</type><scope>import</scope>
      </dependency>
    </dependencies>
  </dependencyManagement>
  <build>
    <pluginManagement>
      <plugins>
        <plugin><groupId>org.apache.maven.plugins</groupId><artifactId>maven-surefire-plugin</artifactId><version>3.5.2</version></plugin>
      </plugins>
    </pluginManagement>
  </build>
</project>
```

- [ ] **Step 2: Add the Maven wrapper**

Create `services/.mvn/wrapper/maven-wrapper.properties`:
```properties
wrapperVersion=3.3.2
distributionUrl=https://repo.maven.apache.org/maven2/org/apache/maven/apache-maven/3.9.9/apache-maven-3.9.9-bin.zip
```
Create `services/mvnw` and `services/mvnw.cmd` — fetch the official wrapper scripts:
```bash
cd services
curl -fsSL -o mvnw https://raw.githubusercontent.com/apache/maven-wrapper/maven-wrapper-3.3.2/maven-wrapper-distribution/src/resources/mvnw
curl -fsSL -o mvnw.cmd https://raw.githubusercontent.com/apache/maven-wrapper/maven-wrapper-3.3.2/maven-wrapper-distribution/src/resources/mvnw.cmd
chmod +x mvnw
```
(The wrapper downloads its own `maven-wrapper.jar` on first run from the `distributionUrl` host.)

- [ ] **Step 3: Write module POMs**

`services/common-java/pom.xml`:
```xml
<project xmlns="http://maven.apache.org/POM/4.0.0"
         xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
         xsi:schemaLocation="http://maven.apache.org/POM/4.0.0 http://maven.apache.org/xsd/maven-4.0.0.xsd">
  <modelVersion>4.0.0</modelVersion>
  <parent><groupId>org.blanketrun</groupId><artifactId>services-parent</artifactId><version>1.0.0</version></parent>
  <artifactId>common-java</artifactId>
  <dependencies>
    <dependency><groupId>software.amazon.awssdk</groupId><artifactId>dynamodb</artifactId></dependency>
    <dependency><groupId>org.junit.jupiter</groupId><artifactId>junit-jupiter</artifactId><scope>test</scope></dependency>
  </dependencies>
</project>
```

`services/runs/pom.xml` (note the native-libs copy — the DynamoDB-Local gotcha):
```xml
<project xmlns="http://maven.apache.org/POM/4.0.0"
         xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
         xsi:schemaLocation="http://maven.apache.org/POM/4.0.0 http://maven.apache.org/xsd/maven-4.0.0.xsd">
  <modelVersion>4.0.0</modelVersion>
  <parent><groupId>org.blanketrun</groupId><artifactId>services-parent</artifactId><version>1.0.0</version></parent>
  <artifactId>runs</artifactId>
  <dependencies>
    <dependency><groupId>org.blanketrun</groupId><artifactId>common-java</artifactId><version>1.0.0</version></dependency>
    <dependency><groupId>software.amazon.awssdk</groupId><artifactId>dynamodb</artifactId></dependency>
    <dependency><groupId>software.amazon.awssdk</groupId><artifactId>url-connection-client</artifactId></dependency>
    <dependency><groupId>org.junit.jupiter</groupId><artifactId>junit-jupiter</artifactId><scope>test</scope></dependency>
    <dependency><groupId>com.amazonaws</groupId><artifactId>DynamoDBLocal</artifactId><version>${ddblocal.version}</version><scope>test</scope></dependency>
  </dependencies>
  <build>
    <plugins>
      <plugin>
        <groupId>org.apache.maven.plugins</groupId><artifactId>maven-dependency-plugin</artifactId><version>3.8.1</version>
        <executions><execution>
          <id>copy-native-libs</id><phase>test-compile</phase><goals><goal>copy-dependencies</goal></goals>
          <configuration>
            <includeScope>test</includeScope>
            <includeTypes>so,dll,dylib</includeTypes>
            <outputDirectory>${project.build.directory}/native-libs</outputDirectory>
          </configuration>
        </execution></executions>
      </plugin>
      <plugin>
        <groupId>org.apache.maven.plugins</groupId><artifactId>maven-surefire-plugin</artifactId>
        <configuration>
          <systemPropertyVariables>
            <sqlite4java.library.path>${project.build.directory}/native-libs</sqlite4java.library.path>
          </systemPropertyVariables>
        </configuration>
      </plugin>
    </plugins>
  </build>
</project>
```

- [ ] **Step 4: Write initial `BUILD_LOG.md`**

```markdown
# Blanket Run — Build Log

Running record of what has been built, verified, and deferred. One entry per task.

## Slice A — Runs & Claims consistency core

### 2026-12-17 — Task 1: Maven skeleton
- Created Maven parent + `common-java` + `runs` modules, committed Maven wrapper (no global Maven).
- Verified: `./mvnw -q validate` succeeds.
- Deferred: nothing new.
```

- [ ] **Step 5: Verify the skeleton builds**

Run: `cd services && ./mvnw -q validate`
Expected: completes with no error (BUILD SUCCESS / no output in `-q`). First run downloads Maven; allow network.

- [ ] **Step 6: Commit**

```bash
git add services BUILD_LOG.md
git commit -m "chore: maven multi-module skeleton with wrapper (slice A)"
```

---

### Task 2: common-java utilities (TDD)

**Files:**
- Create: `services/common-java/src/main/java/org/blanketrun/common/Av.java`
- Create: `services/common-java/src/main/java/org/blanketrun/common/Ulid.java`
- Create: `services/common-java/src/main/java/org/blanketrun/common/PickupCode.java`
- Create: `services/common-java/src/main/java/org/blanketrun/common/ApiError.java`
- Test: `services/common-java/src/test/java/org/blanketrun/common/PickupCodeTest.java`
- Test: `services/common-java/src/test/java/org/blanketrun/common/UlidTest.java`

**Interfaces:**
- Produces:
  - `Av.s(String) -> AttributeValue`, `Av.n(int) -> AttributeValue`, `Av.n(long) -> AttributeValue`
  - `Ulid.next() -> String` (26-char, lexicographically sortable, unique)
  - `PickupCode.generate() -> String` (4-digit), `PickupCode.hash(String code, String runId) -> String` (hex SHA-256, deterministic)
  - `ApiError extends RuntimeException` with `int status`, `String code`, constructor `ApiError(int status, String code, String message)`

- [ ] **Step 1: Write failing tests**

`PickupCodeTest.java`:
```java
package org.blanketrun.common;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class PickupCodeTest {
  @Test void generateIsFourDigits() {
    for (int i = 0; i < 100; i++) assertTrue(PickupCode.generate().matches("\\d{4}"));
  }
  @Test void hashIsDeterministicAndSalted() {
    assertEquals(PickupCode.hash("4821", "run_1"), PickupCode.hash("4821", "run_1"));
    assertNotEquals(PickupCode.hash("4821", "run_1"), PickupCode.hash("4821", "run_2"));
    assertEquals(64, PickupCode.hash("4821", "run_1").length());
  }
}
```
`UlidTest.java`:
```java
package org.blanketrun.common;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class UlidTest {
  @Test void uniqueAndSortable() {
    var ids = new ArrayList<String>();
    for (int i = 0; i < 1000; i++) ids.add(Ulid.next());
    assertEquals(26, ids.get(0).length());
    assertEquals(1000, new HashSet<>(ids).size());
  }
}
```

- [ ] **Step 2: Run to verify fail**

Run: `cd services && ./mvnw -q -pl common-java test`
Expected: compile failure (symbols `PickupCode`, `Ulid` not found).

- [ ] **Step 3: Implement**

`Av.java`:
```java
package org.blanketrun.common;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
public final class Av {
  private Av() {}
  public static AttributeValue s(String v) { return AttributeValue.fromS(v); }
  public static AttributeValue n(int v) { return AttributeValue.fromN(Integer.toString(v)); }
  public static AttributeValue n(long v) { return AttributeValue.fromN(Long.toString(v)); }
}
```
`Ulid.java` (Crockford base32, 48-bit time + 80-bit randomness):
```java
package org.blanketrun.common;
import java.security.SecureRandom;
public final class Ulid {
  private static final char[] E = "0123456789ABCDEFGHJKMNPQRSTVWXYZ".toCharArray();
  private static final SecureRandom R = new SecureRandom();
  private Ulid() {}
  public static String next() {
    long t = System.currentTimeMillis();
    byte[] rnd = new byte[10]; R.nextBytes(rnd);
    char[] out = new char[26];
    for (int i = 9; i >= 0; i--) { out[i] = E[(int) (t & 0x1F)]; t >>>= 5; }
    int bits = 0, buf = 0, idx = 10;
    for (byte b : rnd) {
      buf = (buf << 8) | (b & 0xFF); bits += 8;
      while (bits >= 5) { bits -= 5; out[idx++] = E[(buf >>> bits) & 0x1F]; }
    }
    if (idx < 26) out[idx] = E[(buf << (5 - bits)) & 0x1F];
    return new String(out);
  }
}
```
`PickupCode.java`:
```java
package org.blanketrun.common;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
public final class PickupCode {
  private static final SecureRandom R = new SecureRandom();
  private PickupCode() {}
  public static String generate() { return String.format("%04d", R.nextInt(10000)); }
  public static String hash(String code, String runId) {
    try {
      var md = MessageDigest.getInstance("SHA-256");
      byte[] d = md.digest((runId + ":" + code).getBytes(StandardCharsets.UTF_8));
      var sb = new StringBuilder(64);
      for (byte b : d) sb.append(Character.forDigit((b >> 4) & 0xF, 16)).append(Character.forDigit(b & 0xF, 16));
      return sb.toString();
    } catch (Exception e) { throw new IllegalStateException(e); }
  }
}
```
`ApiError.java`:
```java
package org.blanketrun.common;
public class ApiError extends RuntimeException {
  public final int status; public final String code;
  public ApiError(int status, String code, String message) { super(message); this.status = status; this.code = code; }
}
```

- [ ] **Step 4: Run to verify pass**

Run: `cd services && ./mvnw -q -pl common-java test`
Expected: PASS (both test classes green).

- [ ] **Step 5: Commit** (append BUILD_LOG entry first)

```bash
git add services BUILD_LOG.md
git commit -m "feat: common-java utilities (Av, Ulid, PickupCode, ApiError)"
```

---

### Task 3: Runs keys + conflict mapper (TDD)

**Files:**
- Create: `services/runs/src/main/java/org/blanketrun/runs/RunsKeys.java`
- Create: `services/runs/src/main/java/org/blanketrun/runs/ConflictMapper.java`
- Test: `services/runs/src/test/java/org/blanketrun/runs/RunsKeysTest.java`
- Test: `services/runs/src/test/java/org/blanketrun/runs/ConflictMapperTest.java`

**Interfaces:**
- Produces:
  - `RunsKeys.alloc(String bundleId) -> Map<String,AttributeValue>` → `{PK: ALLOC#<id>, SK: META}`
  - `RunsKeys.pledge(String needId) -> Map<String,AttributeValue>` → `{PK: PLEDGE#<id>, SK: META}`
  - `RunsKeys.vol(String userId) -> Map<String,AttributeValue>` → `{PK: VOL#<id>, SK: META}`
  - `RunsKeys.run(String runId) -> Map<String,AttributeValue>` → `{PK: RUN#<id>, SK: META}`
  - `ConflictMapper.code(List<CancellationReason>) -> String` returning `BUNDLE_TAKEN|NEED_FILLED|CLAIM_LIMIT_REACHED|DUPLICATE_RUN|CONFLICT` by the index of the first `ConditionalCheckFailed`.

- [ ] **Step 1: Write failing tests**

`RunsKeysTest.java`:
```java
package org.blanketrun.runs;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class RunsKeysTest {
  @Test void buildsCompositeKeys() {
    assertEquals("ALLOC#b1", RunsKeys.alloc("b1").get("PK").s());
    assertEquals("META", RunsKeys.alloc("b1").get("SK").s());
    assertEquals("PLEDGE#n1", RunsKeys.pledge("n1").get("PK").s());
    assertEquals("VOL#u1", RunsKeys.vol("u1").get("PK").s());
    assertEquals("RUN#r1", RunsKeys.run("r1").get("PK").s());
  }
}
```
`ConflictMapperTest.java`:
```java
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
```

- [ ] **Step 2: Run to verify fail**

Run: `cd services && ./mvnw -q -pl runs -am test`
Expected: compile failure (`RunsKeys`, `ConflictMapper` not found). `-am` also builds `common-java`.

- [ ] **Step 3: Implement**

`RunsKeys.java`:
```java
package org.blanketrun.runs;
import org.blanketrun.common.Av;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import java.util.Map;
public final class RunsKeys {
  private RunsKeys() {}
  private static Map<String,AttributeValue> key(String pk) { return Map.of("PK", Av.s(pk), "SK", Av.s("META")); }
  public static Map<String,AttributeValue> alloc(String bundleId) { return key("ALLOC#" + bundleId); }
  public static Map<String,AttributeValue> pledge(String needId) { return key("PLEDGE#" + needId); }
  public static Map<String,AttributeValue> vol(String userId) { return key("VOL#" + userId); }
  public static Map<String,AttributeValue> run(String runId) { return key("RUN#" + runId); }
}
```
`ConflictMapper.java`:
```java
package org.blanketrun.runs;
import software.amazon.awssdk.services.dynamodb.model.CancellationReason;
import java.util.List;
public final class ConflictMapper {
  private static final String[] CODES = {"BUNDLE_TAKEN", "NEED_FILLED", "CLAIM_LIMIT_REACHED", "DUPLICATE_RUN"};
  private ConflictMapper() {}
  public static String code(List<CancellationReason> reasons) {
    for (int i = 0; i < reasons.size() && i < CODES.length; i++) {
      if ("ConditionalCheckFailed".equals(reasons.get(i).code())) return CODES[i];
    }
    return "CONFLICT";
  }
}
```

- [ ] **Step 4: Run to verify pass**

Run: `cd services && ./mvnw -q -pl runs -am test`
Expected: PASS.

- [ ] **Step 5: Commit** (append BUILD_LOG entry)

```bash
git add services BUILD_LOG.md
git commit -m "feat: runs keys and transaction conflict mapper"
```

---

### Task 4: Embedded DynamoDB Local test harness

**Files:**
- Create: `services/runs/src/test/java/org/blanketrun/runs/LocalDynamo.java`
- Test: `services/runs/src/test/java/org/blanketrun/runs/LocalDynamoSmokeTest.java`

**Interfaces:**
- Produces:
  - `LocalDynamo.start() -> LocalDynamo` (starts an in-memory server on a free port, returns handle)
  - `LocalDynamo.client() -> DynamoDbClient` (SDK v2 client pointed at the local server)
  - `LocalDynamo.createRunsTable(String tableName)` (PK/SK schema, on-demand billing)
  - `LocalDynamo.stop()`
  - Constant `LocalDynamo.TABLE = "RunsTable-test"`

- [ ] **Step 1: Write the harness**

`LocalDynamo.java`:
```java
package org.blanketrun.runs;
import com.amazonaws.services.dynamodbv2.local.main.ServerRunner;
import com.amazonaws.services.dynamodbv2.local.server.DynamoDBProxyServer;
import software.amazon.awssdk.auth.credentials.*;
import software.amazon.awssdk.http.urlconnection.UrlConnectionHttpClient;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.*;
import java.net.URI;
import java.net.ServerSocket;

public class LocalDynamo {
  public static final String TABLE = "RunsTable-test";
  private DynamoDBProxyServer server;
  private DynamoDbClient client;
  private int port;

  public static LocalDynamo start() {
    LocalDynamo d = new LocalDynamo();
    try {
      try (ServerSocket s = new ServerSocket(0)) { d.port = s.getLocalPort(); }
      d.server = ServerRunner.createServerFromCommandLineArgs(
          new String[]{"-inMemory", "-port", Integer.toString(d.port)});
      d.server.start();
      d.client = DynamoDbClient.builder()
          .httpClient(UrlConnectionHttpClient.create())
          .endpointOverride(URI.create("http://localhost:" + d.port))
          .region(Region.AP_SOUTH_1)
          .credentialsProvider(StaticCredentialsProvider.create(
              AwsBasicCredentials.create("local", "local")))
          .build();
      return d;
    } catch (Exception e) { throw new IllegalStateException("DynamoDB Local start failed", e); }
  }

  public DynamoDbClient client() { return client; }

  public void createRunsTable(String tableName) {
    client.createTable(CreateTableRequest.builder()
        .tableName(tableName)
        .attributeDefinitions(
            AttributeDefinition.builder().attributeName("PK").attributeType(ScalarAttributeType.S).build(),
            AttributeDefinition.builder().attributeName("SK").attributeType(ScalarAttributeType.S).build())
        .keySchema(
            KeySchemaElement.builder().attributeName("PK").keyType(KeyType.HASH).build(),
            KeySchemaElement.builder().attributeName("SK").keyType(KeyType.RANGE).build())
        .billingMode(BillingMode.PAY_PER_REQUEST)
        .build());
  }

  public void stop() {
    try { if (client != null) client.close(); if (server != null) server.stop(); }
    catch (Exception ignored) {}
  }
}
```

- [ ] **Step 2: Write the smoke test**

`LocalDynamoSmokeTest.java`:
```java
package org.blanketrun.runs;
import org.junit.jupiter.api.*;
import software.amazon.awssdk.services.dynamodb.model.*;
import java.util.Map;
import static org.blanketrun.common.Av.s;
import static org.junit.jupiter.api.Assertions.*;

class LocalDynamoSmokeTest {
  static LocalDynamo db;
  @BeforeAll static void up() { db = LocalDynamo.start(); db.createRunsTable(LocalDynamo.TABLE); }
  @AfterAll static void down() { db.stop(); }

  @Test void putAndGet() {
    db.client().putItem(PutItemRequest.builder().tableName(LocalDynamo.TABLE)
        .item(Map.of("PK", s("ALLOC#b1"), "SK", s("META"), "status", s("AVAILABLE"))).build());
    var got = db.client().getItem(GetItemRequest.builder().tableName(LocalDynamo.TABLE)
        .key(RunsKeys.alloc("b1")).consistentRead(true).build()).item();
    assertEquals("AVAILABLE", got.get("status").s());
  }
}
```

- [ ] **Step 3: Run to verify it passes (proves native libs + server work)**

Run: `cd services && ./mvnw -q -pl runs -am test -Dtest=LocalDynamoSmokeTest`
Expected: PASS. If it fails with `UnsatisfiedLinkError`/`sqlite4java`, confirm Task 1 copied native libs to `target/native-libs` and surefire sets `sqlite4java.library.path` (re-run `./mvnw -pl runs test-compile` to trigger the copy).

- [ ] **Step 4: Commit** (append BUILD_LOG entry noting the native-lib gotcha outcome)

```bash
git add services BUILD_LOG.md
git commit -m "test: embedded DynamoDB Local harness + smoke test"
```

---

### Task 5: ClaimService — the atomic claim (TDD, happy path)

**Files:**
- Create: `services/runs/src/main/java/org/blanketrun/runs/ClaimCommand.java`
- Create: `services/runs/src/main/java/org/blanketrun/runs/ClaimResult.java`
- Create: `services/runs/src/main/java/org/blanketrun/runs/LeaseScheduler.java`
- Create: `services/runs/src/main/java/org/blanketrun/runs/NoopLeaseScheduler.java`
- Create: `services/runs/src/main/java/org/blanketrun/runs/ClaimService.java`
- Test: `services/runs/src/test/java/org/blanketrun/runs/ClaimServiceTest.java`

**Interfaces:**
- Consumes: `RunsKeys`, `ConflictMapper`, `Av`, `Ulid`, `PickupCode`, `ApiError`, `LocalDynamo` (test).
- Produces:
  - `record ClaimCommand(String bundleId, String needId, String volunteerId, String orgId, int qtyMin)`
  - `record ClaimResult(String runId, String state, String leaseExpiresAt)`
  - `interface LeaseScheduler { void scheduleExpiry(String runId, java.time.Instant at); }`
  - `class NoopLeaseScheduler implements LeaseScheduler` (records last call for assertions: `String lastRunId`)
  - `class ClaimService` ctor `ClaimService(DynamoDbClient ddb, String table, int leaseMinutes, LeaseScheduler scheduler)` with method `ClaimResult claim(ClaimCommand cmd)`:
    - reads `ALLOC#<bundle>` (consistent) to get `qtyTotal`; `pledgeQty = clamp(cmd.qtyMin>0?qtyMin:qtyTotal, 1, qtyTotal)`.
    - runs the 4-op `TransactWriteItems` from §4.2 of the spec.
    - on success calls `scheduler.scheduleExpiry(runId, leaseExpiresAt)` and returns result.
    - on `TransactionCanceledException` throws `ApiError(409, ConflictMapper.code(reasons), ...)`.
    - if ALLOC missing throws `ApiError(404, "BUNDLE_NOT_FOUND", ...)`.

- [ ] **Step 1: Write failing test (seed helper + happy path)**

`ClaimServiceTest.java`:
```java
package org.blanketrun.runs;
import org.junit.jupiter.api.*;
import software.amazon.awssdk.services.dynamodb.model.*;
import java.util.*;
import static org.blanketrun.common.Av.*;
import static org.junit.jupiter.api.Assertions.*;

class ClaimServiceTest {
  static LocalDynamo db;
  @BeforeAll static void up() { db = LocalDynamo.start(); }
  @AfterAll static void down() { db.stop(); }

  String table;
  @BeforeEach void freshTable(TestInfo info) {
    table = "t_" + Math.abs(info.getDisplayName().hashCode()) + "_" + System.nanoTime();
    db.createRunsTable(table);
    seedAlloc("b1", "org1", 10);
    seedPledge("n1", 25);
    seedVol("u1", 0, 2);
  }
  void seedAlloc(String id, String org, int qty) {
    db.client().putItem(PutItemRequest.builder().tableName(table).item(new HashMap<>(Map.of(
      "PK", s("ALLOC#"+id), "SK", s("META"), "status", s("AVAILABLE"),
      "orgId", s(org), "qtyTotal", n(qty), "version", n(1)))).build());
  }
  void seedPledge(String id, int requested) {
    db.client().putItem(PutItemRequest.builder().tableName(table).item(new HashMap<>(Map.of(
      "PK", s("PLEDGE#"+id), "SK", s("META"), "status", s("OPEN"),
      "requested", n(requested), "pledged", n(0), "received", n(0),
      "remaining", n(requested), "version", n(1)))).build());
  }
  void seedVol(String id, int active, int max) {
    db.client().putItem(PutItemRequest.builder().tableName(table).item(new HashMap<>(Map.of(
      "PK", s("VOL#"+id), "SK", s("META"), "activeClaims", n(active), "maxClaims", n(max)))).build());
  }
  Map<String,AttributeValue> get(Map<String,AttributeValue> key) {
    return db.client().getItem(GetItemRequest.builder().tableName(table).key(key).consistentRead(true).build()).item();
  }

  @Test void happyPathClaimsBundleAndPledges() {
    var sched = new NoopLeaseScheduler();
    var svc = new ClaimService(db.client(), table, 60, sched);
    var res = svc.claim(new ClaimCommand("b1", "n1", "u1", "org1", 0));

    assertEquals("CLAIMED", res.state());
    assertNotNull(res.runId());
    assertEquals(res.runId(), sched.lastRunId);

    assertEquals("CLAIMED", get(RunsKeys.alloc("b1")).get("status").s());
    assertEquals("10", get(RunsKeys.pledge("n1")).get("pledged").n());   // full bundle of 10 pledged
    assertEquals("15", get(RunsKeys.pledge("n1")).get("remaining").n()); // 25 - 10
    assertEquals("1", get(RunsKeys.vol("u1")).get("activeClaims").n());
  }

  @Test void missingBundleIs404() {
    var svc = new ClaimService(db.client(), table, 60, new NoopLeaseScheduler());
    var ex = assertThrows(org.blanketrun.common.ApiError.class,
        () -> svc.claim(new ClaimCommand("nope", "n1", "u1", "org1", 0)));
    assertEquals(404, ex.status);
  }
}
```

- [ ] **Step 2: Run to verify fail**

Run: `cd services && ./mvnw -q -pl runs -am test -Dtest=ClaimServiceTest`
Expected: compile failure (ClaimService etc. not found).

- [ ] **Step 3: Implement the records, scheduler, and service**

`ClaimCommand.java`:
```java
package org.blanketrun.runs;
public record ClaimCommand(String bundleId, String needId, String volunteerId, String orgId, int qtyMin) {}
```
`ClaimResult.java`:
```java
package org.blanketrun.runs;
public record ClaimResult(String runId, String state, String leaseExpiresAt) {}
```
`LeaseScheduler.java`:
```java
package org.blanketrun.runs;
import java.time.Instant;
public interface LeaseScheduler { void scheduleExpiry(String runId, Instant at); }
```
`NoopLeaseScheduler.java`:
```java
package org.blanketrun.runs;
import java.time.Instant;
public class NoopLeaseScheduler implements LeaseScheduler {
  public volatile String lastRunId;
  @Override public void scheduleExpiry(String runId, Instant at) { this.lastRunId = runId; }
}
```
`ClaimService.java`:
```java
package org.blanketrun.runs;
import org.blanketrun.common.ApiError;
import org.blanketrun.common.PickupCode;
import org.blanketrun.common.Ulid;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.*;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Map;
import static org.blanketrun.common.Av.*;

public class ClaimService {
  private final DynamoDbClient ddb;
  private final String table;
  private final int leaseMinutes;
  private final LeaseScheduler scheduler;

  public ClaimService(DynamoDbClient ddb, String table, int leaseMinutes, LeaseScheduler scheduler) {
    this.ddb = ddb; this.table = table; this.leaseMinutes = leaseMinutes; this.scheduler = scheduler;
  }

  public ClaimResult claim(ClaimCommand cmd) {
    var alloc = ddb.getItem(GetItemRequest.builder().tableName(table)
        .key(RunsKeys.alloc(cmd.bundleId())).consistentRead(true).build()).item();
    if (alloc == null || alloc.isEmpty()) throw new ApiError(404, "BUNDLE_NOT_FOUND", "Bundle not found");
    int bundleQty = Integer.parseInt(alloc.get("qtyTotal").n());
    int want = cmd.qtyMin() > 0 ? cmd.qtyMin() : bundleQty;
    int pledgeQty = Math.max(1, Math.min(bundleQty, want));

    String runId = "run_" + Ulid.next();
    Instant now = Instant.now();
    Instant lease = now.plus(leaseMinutes, ChronoUnit.MINUTES);

    var tx = TransactWriteItemsRequest.builder().transactItems(
      TransactWriteItem.builder().update(Update.builder().tableName(table)
        .key(RunsKeys.alloc(cmd.bundleId()))
        .updateExpression("SET #s = :claimed, runId = :run, #v = #v + :one")
        .conditionExpression("#s = :available")
        .expressionAttributeNames(Map.of("#s", "status", "#v", "version"))
        .expressionAttributeValues(Map.of(":claimed", s("CLAIMED"), ":available", s("AVAILABLE"),
            ":run", s(runId), ":one", n(1)))
        .build()).build(),
      TransactWriteItem.builder().update(Update.builder().tableName(table)
        .key(RunsKeys.pledge(cmd.needId()))
        .updateExpression("SET pledged = pledged + :q, remaining = remaining - :q, #v = #v + :one")
        .conditionExpression("#s = :open AND remaining >= :q")
        .expressionAttributeNames(Map.of("#s", "status", "#v", "version"))
        .expressionAttributeValues(Map.of(":q", n(pledgeQty), ":open", s("OPEN"), ":one", n(1)))
        .build()).build(),
      TransactWriteItem.builder().update(Update.builder().tableName(table)
        .key(RunsKeys.vol(cmd.volunteerId()))
        .updateExpression("SET activeClaims = activeClaims + :one")
        .conditionExpression("activeClaims < maxClaims")
        .expressionAttributeValues(Map.of(":one", n(1)))
        .build()).build(),
      TransactWriteItem.builder().put(Put.builder().tableName(table)
        .item(Map.ofEntries(
          Map.entry("PK", s("RUN#" + runId)), Map.entry("SK", s("META")),
          Map.entry("orgId", s(cmd.orgId())), Map.entry("volunteerId", s(cmd.volunteerId())),
          Map.entry("bundleId", s(cmd.bundleId())), Map.entry("needId", s(cmd.needId())),
          Map.entry("qty", n(pledgeQty)), Map.entry("state", s("CLAIMED")),
          Map.entry("leaseExpiresAt", s(lease.toString())),
          Map.entry("pickupCodeHash", s(PickupCode.hash(PickupCode.generate(), runId))),
          Map.entry("GSI1PK", s("VOL#" + cmd.volunteerId())), Map.entry("GSI1SK", s("CLAIMED#" + now)),
          Map.entry("GSI2PK", s("NEED#" + cmd.needId())), Map.entry("GSI2SK", s("CLAIMED")),
          Map.entry("createdAt", s(now.toString())), Map.entry("version", n(1)),
          Map.entry("lastEvent", s("RunClaimed"))))
        .conditionExpression("attribute_not_exists(PK)")
        .build()).build()
    ).build();

    try {
      ddb.transactWriteItems(tx);
    } catch (TransactionCanceledException e) {
      throw new ApiError(409, ConflictMapper.code(e.cancellationReasons()), "Claim conflict");
    }
    scheduler.scheduleExpiry(runId, lease);
    return new ClaimResult(runId, "CLAIMED", lease.toString());
  }
}
```

- [ ] **Step 4: Run to verify pass**

Run: `cd services && ./mvnw -q -pl runs -am test -Dtest=ClaimServiceTest`
Expected: PASS (both tests).

- [ ] **Step 5: Commit** (append BUILD_LOG entry)

```bash
git add services BUILD_LOG.md
git commit -m "feat: atomic ClaimService with conditional 4-op transaction"
```

---

### Task 6: Concurrency proof — exactly one winner (the headline test)

**Files:**
- Test: `services/runs/src/test/java/org/blanketrun/runs/ClaimConcurrencyTest.java`

**Interfaces:**
- Consumes: `ClaimService`, `ClaimCommand`, `LocalDynamo`, `NoopLeaseScheduler`, `ApiError`.

- [ ] **Step 1: Write the concurrency test**

`ClaimConcurrencyTest.java`:
```java
package org.blanketrun.runs;
import org.blanketrun.common.ApiError;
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
    db.createRunsTable(table);
    // one bundle (qty 10), one open need (25), 50 volunteers each allowed 2 claims
    db.client().putItem(PutItemRequest.builder().tableName(table).item(new HashMap<>(Map.of(
      "PK", s("ALLOC#b-race"), "SK", s("META"), "status", s("AVAILABLE"),
      "orgId", s("org1"), "qtyTotal", n(10), "version", n(1)))).build());
    db.client().putItem(PutItemRequest.builder().tableName(table).item(new HashMap<>(Map.of(
      "PK", s("PLEDGE#n-race"), "SK", s("META"), "status", s("OPEN"),
      "requested", n(25), "pledged", n(0), "received", n(0), "remaining", n(25), "version", n(1)))).build());
    int n = 50;
    for (int i = 0; i < n; i++) {
      db.client().putItem(PutItemRequest.builder().tableName(table).item(new HashMap<>(Map.of(
        "PK", s("VOL#u" + i), "SK", s("META"), "activeClaims", n(0), "maxClaims", n(2)))).build());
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
```

- [ ] **Step 2: Run the concurrency test**

Run: `cd services && ./mvnw -q -pl runs -am test -Dtest=ClaimConcurrencyTest`
Expected: PASS — `success=1`, `taken=49`, `other=0`, ALLOC=CLAIMED, remaining=15. This is the hard-problem proof.

- [ ] **Step 3: Run the whole runs module once**

Run: `cd services && ./mvnw -q test`
Expected: all tests across both modules PASS.

- [ ] **Step 4: Commit** (append BUILD_LOG entry quoting success/taken/other counts)

```bash
git add services BUILD_LOG.md
git commit -m "test: 50-way concurrency proof of single-winner claim"
```

---

### Task 7: ExpireService — lease expiry transaction (TDD)

**Files:**
- Create: `services/runs/src/main/java/org/blanketrun/runs/ExpireService.java`
- Test: `services/runs/src/test/java/org/blanketrun/runs/ExpireServiceTest.java`

**Interfaces:**
- Consumes: `ClaimService` (to set up state), `RunsKeys`, `Av`, `LocalDynamo`.
- Produces: `class ExpireService` ctor `ExpireService(DynamoDbClient ddb, String table)` with `boolean expire(String runId)`:
  - reads `RUN#<runId>` for bundleId/needId/volunteerId/qty; if absent or not CLAIMED returns `false` (no-op).
  - conditional transaction: RUN state CLAIMED→EXPIRED (cond state=CLAIMED); ALLOC status→AVAILABLE, runId removed (cond runId=:runId); PLEDGE pledged-=q, remaining+=q; VOL activeClaims-=1.
  - returns `true` on success, `false` if the condition made it a no-op (`TransactionCanceledException`).

- [ ] **Step 1: Write failing test**

`ExpireServiceTest.java`:
```java
package org.blanketrun.runs;
import org.junit.jupiter.api.*;
import software.amazon.awssdk.services.dynamodb.model.*;
import java.util.*;
import static org.blanketrun.common.Av.*;
import static org.junit.jupiter.api.Assertions.*;

class ExpireServiceTest {
  static LocalDynamo db;
  @BeforeAll static void up() { db = LocalDynamo.start(); }
  @AfterAll static void down() { db.stop(); }

  String table;
  @BeforeEach void fresh() {
    table = "exp_" + System.nanoTime();
    db.createRunsTable(table);
    db.client().putItem(PutItemRequest.builder().tableName(table).item(new HashMap<>(Map.of(
      "PK", s("ALLOC#b1"), "SK", s("META"), "status", s("AVAILABLE"),
      "orgId", s("org1"), "qtyTotal", n(10), "version", n(1)))).build());
    db.client().putItem(PutItemRequest.builder().tableName(table).item(new HashMap<>(Map.of(
      "PK", s("PLEDGE#n1"), "SK", s("META"), "status", s("OPEN"),
      "requested", n(25), "pledged", n(0), "received", n(0), "remaining", n(25), "version", n(1)))).build());
    db.client().putItem(PutItemRequest.builder().tableName(table).item(new HashMap<>(Map.of(
      "PK", s("VOL#u1"), "SK", s("META"), "activeClaims", n(0), "maxClaims", n(2)))).build());
  }
  Map<String,AttributeValue> get(Map<String,AttributeValue> k) {
    return db.client().getItem(GetItemRequest.builder().tableName(table).key(k).consistentRead(true).build()).item();
  }

  @Test void expiryReleasesBundleAndPledge() {
    var claim = new ClaimService(db.client(), table, 60, new NoopLeaseScheduler());
    var res = claim.claim(new ClaimCommand("b1", "n1", "u1", "org1", 0));
    var exp = new ExpireService(db.client(), table);

    assertTrue(exp.expire(res.runId()));
    assertEquals("AVAILABLE", get(RunsKeys.alloc("b1")).get("status").s());
    assertEquals("0", get(RunsKeys.pledge("n1")).get("pledged").n());
    assertEquals("25", get(RunsKeys.pledge("n1")).get("remaining").n());
    assertEquals("0", get(RunsKeys.vol("u1")).get("activeClaims").n());
    assertEquals("EXPIRED", get(RunsKeys.run(res.runId())).get("state").s());

    assertFalse(exp.expire(res.runId()), "second expire is a harmless no-op");
  }
}
```

- [ ] **Step 2: Run to verify fail**

Run: `cd services && ./mvnw -q -pl runs -am test -Dtest=ExpireServiceTest`
Expected: compile failure (`ExpireService` not found).

- [ ] **Step 3: Implement**

`ExpireService.java`:
```java
package org.blanketrun.runs;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.*;
import java.util.Map;
import static org.blanketrun.common.Av.*;

public class ExpireService {
  private final DynamoDbClient ddb;
  private final String table;
  public ExpireService(DynamoDbClient ddb, String table) { this.ddb = ddb; this.table = table; }

  public boolean expire(String runId) {
    var run = ddb.getItem(GetItemRequest.builder().tableName(table)
        .key(RunsKeys.run(runId)).consistentRead(true).build()).item();
    if (run == null || run.isEmpty() || !"CLAIMED".equals(run.get("state").s())) return false;
    String bundleId = run.get("bundleId").s();
    String needId = run.get("needId").s();
    String volId = run.get("volunteerId").s();
    int qty = Integer.parseInt(run.get("qty").n());

    var tx = TransactWriteItemsRequest.builder().transactItems(
      TransactWriteItem.builder().update(Update.builder().tableName(table)
        .key(RunsKeys.run(runId))
        .updateExpression("SET #s = :expired")
        .conditionExpression("#s = :claimed")
        .expressionAttributeNames(Map.of("#s", "state"))
        .expressionAttributeValues(Map.of(":expired", s("EXPIRED"), ":claimed", s("CLAIMED")))
        .build()).build(),
      TransactWriteItem.builder().update(Update.builder().tableName(table)
        .key(RunsKeys.alloc(bundleId))
        .updateExpression("SET #s = :available REMOVE runId")
        .conditionExpression("runId = :runId")
        .expressionAttributeNames(Map.of("#s", "status"))
        .expressionAttributeValues(Map.of(":available", s("AVAILABLE"), ":runId", s(runId)))
        .build()).build(),
      TransactWriteItem.builder().update(Update.builder().tableName(table)
        .key(RunsKeys.pledge(needId))
        .updateExpression("SET pledged = pledged - :q, remaining = remaining + :q")
        .expressionAttributeValues(Map.of(":q", n(qty)))
        .build()).build(),
      TransactWriteItem.builder().update(Update.builder().tableName(table)
        .key(RunsKeys.vol(volId))
        .updateExpression("SET activeClaims = activeClaims - :one")
        .expressionAttributeValues(Map.of(":one", n(1)))
        .build()).build()
    ).build();

    try { ddb.transactWriteItems(tx); return true; }
    catch (TransactionCanceledException e) { return false; }
  }
}
```

- [ ] **Step 4: Run to verify pass**

Run: `cd services && ./mvnw -q -pl runs -am test -Dtest=ExpireServiceTest`
Expected: PASS.

- [ ] **Step 5: Commit** (append BUILD_LOG entry)

```bash
git add services BUILD_LOG.md
git commit -m "feat: ExpireService conditional lease-expiry transaction"
```

---

### Task 8: CDK table definition (type-checked, not deployed)

**Files:**
- Create: `amplify/package.json`
- Create: `amplify/tsconfig.json`
- Create: `amplify/stacks/runs-service.ts`

**Interfaces:**
- Produces: `buildRunsTable(stack, isProd) -> TableV2` and `buildIdempotencyTable(stack, isProd) -> TableV2` matching `02-architecture.md` §5.3 (PK/SK, GSI1/2/3, streams NEW_AND_OLD_IMAGES, TTL `expireAt`, PITR, deletion protection in prod).

- [ ] **Step 1: Write `amplify/package.json`**

```json
{
  "name": "blanketrun-infra",
  "private": true,
  "version": "1.0.0",
  "devDependencies": {
    "aws-cdk-lib": "2.173.2",
    "constructs": "10.4.2",
    "typescript": "5.7.2"
  }
}
```

- [ ] **Step 2: Write `amplify/tsconfig.json`**

```json
{
  "compilerOptions": {
    "target": "ES2022",
    "module": "NodeNext",
    "moduleResolution": "NodeNext",
    "strict": true,
    "esModuleInterop": true,
    "skipLibCheck": true,
    "noEmit": true
  },
  "include": ["stacks/**/*.ts"]
}
```

- [ ] **Step 3: Write `amplify/stacks/runs-service.ts`**

```ts
import { RemovalPolicy, Stack } from 'aws-cdk-lib';
import * as ddb from 'aws-cdk-lib/aws-dynamodb';

export function buildRunsTable(stack: Stack, isProd: boolean): ddb.TableV2 {
  return new ddb.TableV2(stack, 'RunsTable', {
    partitionKey: { name: 'PK', type: ddb.AttributeType.STRING },
    sortKey: { name: 'SK', type: ddb.AttributeType.STRING },
    billing: ddb.Billing.onDemand(),
    dynamoStream: ddb.StreamViewType.NEW_AND_OLD_IMAGES,
    timeToLiveAttribute: 'expireAt',
    pointInTimeRecoverySpecification: { pointInTimeRecoveryEnabled: true },
    deletionProtection: isProd,
    removalPolicy: isProd ? RemovalPolicy.RETAIN : RemovalPolicy.DESTROY,
    globalSecondaryIndexes: [
      { indexName: 'GSI1', partitionKey: { name: 'GSI1PK', type: ddb.AttributeType.STRING },
        sortKey: { name: 'GSI1SK', type: ddb.AttributeType.STRING } },
      { indexName: 'GSI2', partitionKey: { name: 'GSI2PK', type: ddb.AttributeType.STRING },
        sortKey: { name: 'GSI2SK', type: ddb.AttributeType.STRING } },
      { indexName: 'GSI3', partitionKey: { name: 'GSI3PK', type: ddb.AttributeType.STRING },
        sortKey: { name: 'GSI3SK', type: ddb.AttributeType.STRING } },
    ],
  });
}

export function buildIdempotencyTable(stack: Stack, isProd: boolean): ddb.TableV2 {
  return new ddb.TableV2(stack, 'IdempotencyTable', {
    partitionKey: { name: 'id', type: ddb.AttributeType.STRING },
    billing: ddb.Billing.onDemand(),
    timeToLiveAttribute: 'expiration',
    deletionProtection: isProd,
    removalPolicy: isProd ? RemovalPolicy.RETAIN : RemovalPolicy.DESTROY,
  });
}
```

- [ ] **Step 4: Install and type-check**

Run:
```bash
cd amplify && npm install --no-audit --no-fund && npx tsc --noEmit
```
Expected: no type errors (exit 0). (If `aws-cdk-lib 2.173.2` is unavailable, use the latest `2.x` and record it in BUILD_LOG.)

- [ ] **Step 5: Commit** (append BUILD_LOG entry; add `amplify/node_modules` is already gitignored)

```bash
git add amplify BUILD_LOG.md
git commit -m "feat: CDK RunsTable + IdempotencyTable definitions (not deployed)"
```

---

### Task 9: Slice close-out — full build + BUILD_LOG summary

**Files:**
- Modify: `BUILD_LOG.md`

- [ ] **Step 1: Run the full backend test suite**

Run: `cd services && ./mvnw -q test`
Expected: all tests pass. Capture the summary line.

- [ ] **Step 2: Write the slice-A summary in BUILD_LOG.md**

Append a "Slice A — DONE" section: list every file created, the passing test counts, the concurrency result (`success=1/taken=49`), and the explicit deferred list (AWS deploy, EventBridge Scheduler real impl, API Gateway/Cognito, Powertools idempotency, SnapStart, other 7 services, PWA, AI) with a one-line reason each.

- [ ] **Step 3: Commit**

```bash
git add BUILD_LOG.md
git commit -m "docs: slice A close-out summary in build log"
```

---

## Self-Review

**Spec coverage:**
- §1 single-winner claim → Tasks 5, 6. ✓
- §4.1 data model → Task 4 (table), Task 5 (item shapes). ✓
- §4.2 claim transaction → Task 5. ✓
- §4.3 lease expiry → Task 7 (`LeaseScheduler` iface in Task 5). ✓
- §5 tests (unit/concurrency/expiry) → Tasks 2,3 (unit), 6 (concurrency), 7 (expiry). ✓
- §6 success criteria → Task 6 (mvnw test), Task 8 (tsc), Task 9 (BUILD_LOG), all tasks commit. ✓
- §7 caveats (Scheduler deferred, DDB-Local) → `NoopLeaseScheduler` (Task 5), recorded in BUILD_LOG each task. ✓
- BUILD_LOG "separate record" requirement → Task 1 creates it, every task appends, Task 9 summarizes. ✓

**Placeholder scan:** no TBD/TODO; all code shown in full. ✓

**Type consistency:** `ClaimService(DynamoDbClient, String, int, LeaseScheduler)`, `claim(ClaimCommand)->ClaimResult`, `ExpireService(DynamoDbClient, String).expire(String)->boolean`, `RunsKeys.{alloc,pledge,vol,run}`, `ConflictMapper.code(List<CancellationReason>)`, `NoopLeaseScheduler.lastRunId` — consistent across tasks. ✓
