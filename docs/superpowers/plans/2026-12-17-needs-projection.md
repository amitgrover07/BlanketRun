# Needs Service + Projection — Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: superpowers:executing-plans. Checkbox (`- [ ]`) steps.

**Goal:** Shelter needs flow into the claim engine as `PLEDGE#` projections carrying `orgId`; `ClaimService` org-scopes the pledge leg (closes the deferred HIGH finding for PLEDGE).

**Architecture:** New `needs` Maven module owns `NeedsTable`. Mutations return typed `NeedEventPayload`s. A `RunsProjector` in the `runs` module applies them to `PLEDGE#` items. Tests apply events in-process (no EventBridge). Shared DynamoDB-Local harness via a `common-java` test-jar.

**Tech Stack:** as Slice A (Java 21, AWS SDK v2, DynamoDB Local 2.5.3, JUnit 5, CDK TS).

## Global Constraints
- Same version floors as Slice A (see that plan). DynamoDB Local 2.5.3 test scope.
- Data model authoritative from `02-architecture.md` §5.2 (needs) / §5.3 (pledge).
- `remaining` stored (= requested − pledged − received).
- After each task append a dated `BUILD_LOG.md` entry in the same commit. Conventional Commits.
- Run Maven via `./mvnw` from `services/`. `-Dtest` with `-am` needs `-Dsurefire.failIfNoSpecifiedTests=false`.

---

### Task 1: Shared DynamoDB-Local harness (common-java test-jar)

Move `LocalDynamo` to `common-java` so both `runs` and `needs` reuse it.

**Files:**
- Modify: `services/common-java/pom.xml` (add `url-connection-client`, `DynamoDBLocal` test, native-lib copy + surefire sqlite path, `maven-jar-plugin` test-jar)
- Move: `services/runs/src/test/.../LocalDynamo.java` → `services/common-java/src/test/java/org/blanketrun/common/LocalDynamo.java` (package `org.blanketrun.common`; rename `createRunsTable`→`createTable`; keep `TABLE` constant)
- Modify: `services/runs/pom.xml` (add dependency on common-java test-jar)
- Modify: runs test files to `import org.blanketrun.common.LocalDynamo;` and call `db.createTable(...)`

- [ ] **Step 1:** Add to `common-java/pom.xml` `<dependencies>`: `url-connection-client`, and `com.amazonaws:DynamoDBLocal:${ddblocal.version}` (test). Add `<build><plugins>` with the same `maven-dependency-plugin` copy-native-libs (phase test-compile, types so,dll,dylib, outputDir `${project.build.directory}/native-libs`), the surefire `sqlite4java.library.path` systemProperty, and `maven-jar-plugin` 3.4.1 with an execution binding goal `test-jar`.
- [ ] **Step 2:** Move `LocalDynamo.java` to `common-java/src/test/java/org/blanketrun/common/`, change package to `org.blanketrun.common`, rename method `createRunsTable`→`createTable`. (Code identical otherwise.)
- [ ] **Step 3:** In `runs/pom.xml` add test dependency: `org.blanketrun:common-java:1.0.0` classifier `tests` type `test-jar` scope test.
- [ ] **Step 4:** Update runs tests: delete old `LocalDynamo.java` from runs; in `LocalDynamoSmokeTest`, `ClaimServiceTest`, `ExpireServiceTest`, `ClaimConcurrencyTest` add `import org.blanketrun.common.LocalDynamo;` and replace `createRunsTable(` → `createTable(`.
- [ ] **Step 5:** Run `cd services && ./mvnw -q test`. Expected: all existing tests green through the shared harness.
- [ ] **Step 6:** Commit `feat: shared DynamoDB-Local test harness in common-java test-jar`.

---

### Task 2: NeedEventPayload (common-java)

**Files:** Create `services/common-java/src/main/java/org/blanketrun/common/NeedEventPayload.java`

- [ ] **Step 1:** Implement:
```java
package org.blanketrun.common;
public record NeedEventPayload(String type, String needId, String shelterId, String orgId,
                               String itemType, int requested, int receivedDelta) {
  public static final String POSTED = "NeedPosted";
  public static final String CHANGED = "NeedChanged";
  public static final String CANCELLED = "NeedCancelled";
  public static final String RECEIVED = "NeedReceived";
}
```
- [ ] **Step 2:** `./mvnw -q -pl common-java install` (install so runs/needs resolve it). Commit `feat: NeedEventPayload shared event record`.

---

### Task 3: needs module + NeedsService (TDD)

**Files:**
- Create `services/needs/pom.xml` (like runs: deps common-java, common-java test-jar, dynamodb, url-connection-client, junit test, DynamoDBLocal test; native-lib copy + surefire sqlite path)
- Modify `services/pom.xml` modules: add `<module>needs</module>`
- Create `services/needs/src/main/java/org/blanketrun/needs/`: `NeedsKeys`, `PostNeedsCommand`, `NeedLine`, `UpdateNeedCommand`, `NeedsService`
- Test `services/needs/src/test/java/org/blanketrun/needs/NeedsServiceTest.java`

**Interfaces (produced):**
- `NeedsKeys.need(shelterId, needId)` → `{PK: SHELTER#<s>, SK: NEED#<n>}`
- `record NeedLine(String itemType, String size, int requested, String urgency)`
- `record PostNeedsCommand(String shelterId, String orgId, String cityId, java.util.List<NeedLine> lines)`
- `record UpdateNeedCommand(String shelterId, String needId, int requested, int expectedVersion)`
- `NeedsService(DynamoDbClient, String table)` with `List<NeedEventPayload> postNeeds(cmd)`, `List<NeedEventPayload> updateNeed(cmd)`, `List<NeedEventPayload> cancelNeed(shelterId, needId, expectedVersion)`, `List<NeedEventPayload> confirmReceipt(shelterId, needId, qty)`.

- [ ] **Step 1 (test first):** Write `NeedsServiceTest` (local DDB, `db.createTable(table)`): postNeeds with 2 lines → 2 items same `requestId`, 2 `NeedPosted` payloads with correct orgId/requested; updateNeed changes requested + returns `NeedChanged`; stale version → `ApiError` 409; cancelNeed → status CANCELLED; confirmReceipt → received incremented.
- [ ] **Step 2:** Run → compile fail.
- [ ] **Step 3:** Implement `NeedsKeys`, records, `NeedsService`:
  - postNeeds: `requestId = Ulid.next()`; for each line `needId = "need_"+Ulid.next()`; PutItem with status OPEN, received 0, version 1, orgId/cityId/itemType/size/requested/urgency, `requestId`. Collect `NeedEventPayload(POSTED, needId, shelterId, orgId, itemType, requested, 0)`.
  - updateNeed: UpdateItem SET requested=:r, version=version+1, condition `version = :v` (else catch `ConditionalCheckFailedException` → `ApiError(409,"STALE_NEED",...)`). Return `NeedChanged(... requested ...)`.
  - cancelNeed: UpdateItem SET status=CANCELLED, version+1, condition version=:v. Return `NeedCancelled`.
  - confirmReceipt: UpdateItem SET received = received + :q. Return `NeedReceived(... receivedDelta=q)`.
- [ ] **Step 4:** Run `./mvnw -q -pl needs -am test -Dsurefire.failIfNoSpecifiedTests=false` → green.
- [ ] **Step 5:** Commit `feat: Needs service (post/update/cancel/receipt) + NeedsTable keys`.

---

### Task 4: RunsProjector (TDD)

**Files:**
- Create `services/runs/src/main/java/org/blanketrun/runs/RunsProjector.java`
- Test `services/runs/src/test/java/org/blanketrun/runs/RunsProjectorTest.java`

**Interface:** `RunsProjector(DynamoDbClient, String runsTable)` with `void apply(NeedEventPayload e)`.

- [ ] **Step 1 (test first):** `RunsProjectorTest` (local): apply `NeedPosted(need1, req 25, org1)` → `PLEDGE#need1` exists: requested 25, pledged 0, received 0, remaining 25, status OPEN, orgId org1. Re-apply NeedPosted → idempotent (no overwrite/throw). apply `NeedChanged(need1, requested 10)` → remaining 10. apply `NeedReceived(need1, delta 3)` → received 3, remaining 7. apply `NeedCancelled(need1)` → status CANCELLED.
- [ ] **Step 2:** Run → compile fail.
- [ ] **Step 3:** Implement:
  - POSTED → Put `PLEDGE#<needId>` {shelterId, itemType, requested, pledged 0, received 0, remaining=requested, status OPEN, orgId, version 1}, condition `attribute_not_exists(PK)`; swallow `ConditionalCheckFailedException` (idempotent).
  - CHANGED → read item, compute `remaining = requested - pledged - received`; UpdateItem SET requested=:r, remaining=:rem.
  - RECEIVED → UpdateItem SET received = received + :d, remaining = remaining - :d.
  - CANCELLED → UpdateItem SET status = :c.
- [ ] **Step 4:** Run `./mvnw -q -pl runs -am test -Dtest=RunsProjectorTest -Dsurefire.failIfNoSpecifiedTests=false` → green.
- [ ] **Step 5:** Commit `feat: RunsProjector builds PLEDGE# from need events (with orgId)`.

---

### Task 5: ClaimService org-scopes the pledge (TDD)

**Files:**
- Modify `services/runs/src/main/java/org/blanketrun/runs/ClaimService.java`
- Modify `services/runs/src/test/java/org/blanketrun/runs/ClaimServiceTest.java` (seed PLEDGE with orgId; add cross-org-need test)
- Modify `ExpireServiceTest`, `ClaimConcurrencyTest` seeds to include `orgId` on PLEDGE

- [ ] **Step 1:** Update ClaimService: after reading ALLOC, also GetItem `PLEDGE#<needId>` (consistent); if present and `orgId != cmd.orgId()` → `ApiError(403,"FORBIDDEN","Different organisation")`. Add `AND orgId = :org` to the pledge update `conditionExpression`, with `:org` = `s(cmd.orgId())`. (If PLEDGE absent, let the transaction condition fail as today.)
- [ ] **Step 2:** Update all PLEDGE seeds in tests to include `"orgId", s("org1")`. Add `ClaimServiceTest.crossOrgNeedClaimForbidden`: seed PLEDGE orgId org2, claim with org1 bundle + org1 caller → 403 (bundle check passes, need check fails), ALLOC untouched. Wait — bundle is org1, need is org2; caller org1. Bundle check passes, need org check → 403.
- [ ] **Step 3:** Run `./mvnw -q test` → all green.
- [ ] **Step 4:** Commit `fix(security): org-scope the pledge leg of the claim (403 cross-org need)`.

---

### Task 6: CDK NeedsTable (type-checked, not deployed)

**Files:** Create `amplify/stacks/needs-service.ts`

- [ ] **Step 1:** `buildNeedsTable(stack, isProd)` → TableV2 PK/SK, GSI1 (`GSI1PK`/`GSI1SK`), streams NEW_AND_OLD_IMAGES, TTL `expireAt`, PITR, `deletionProtection`/`removalPolicy` by isProd (mirror runs-service.ts).
- [ ] **Step 2:** `cd amplify && npx tsc --noEmit` → exit 0.
- [ ] **Step 3:** Commit `feat: CDK NeedsTable definition (not deployed)`.

---

### Task 7: End-to-end test + close-out

**Files:**
- Test `services/runs/src/test/java/org/blanketrun/runs/NeedToClaimE2ETest.java`
- Modify `BUILD_LOG.md`

- [ ] **Step 1:** `NeedToClaimE2ETest` (local, depends on needs module — place in runs test with needs as a test dependency, OR in needs test with runs as dep). Simplest: put in `runs` tests, add `needs` as test-scope dependency in runs pom. Flow: one NeedsTable + one RunsTable (two `createTable` calls, distinct names). `NeedsService.postNeeds` (1 line, BLANKET 25, org1) → take the `NeedPosted` payload → `RunsProjector.apply` into RunsTable → seed matching `ALLOC#b1` (org1, qty 10) + `VOL#u1` → `ClaimService.claim(b1, thatNeedId, u1, org1)` → assert CLAIMED, PLEDGE remaining 15.
- [ ] **Step 2:** Run `./mvnw -q test` → all green; capture totals.
- [ ] **Step 3:** Append "Slice B — DONE" to BUILD_LOG (files, test totals, closed security item for PLEDGE, deferred list incl. VOL scoping). Commit `docs: slice B close-out`.

## Self-Review
- Spec §3.1 Needs → Task 3. §3.2 payload → Task 2. §3.3 projector → Task 4. §3.4 claim org-scope → Task 5. §3.5 CDK → Task 6. §4 tests → Tasks 3,4,5,7. Shared harness enabling multi-module tests → Task 1. ✓
- Placeholders: none; code shown for new types. ✓
- Type consistency: `NeedEventPayload(type,needId,shelterId,orgId,itemType,requested,receivedDelta)`, `NeedsService` returns `List<NeedEventPayload>`, `RunsProjector.apply(NeedEventPayload)`, `createTable(name)` — consistent across tasks. ✓
