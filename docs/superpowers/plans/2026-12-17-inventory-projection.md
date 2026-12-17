# Inventory Service + ALLOC Projection — Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: superpowers:executing-plans. Checkbox steps.

**Goal:** Real bundles flow into the claim engine as org-scoped, idempotent `ALLOC#` projections; claims stop hand-seeding bundles.

**Architecture:** New `inventory` module owns `InventoryTable`; mutations return `BundleEventPayload`s; `RunsProjector` gains a bundle-event overload maintaining `ALLOC#` with a `bundleVersion` guard (same pattern as PLEDGE).

**Tech Stack:** as prior slices.

## Global Constraints
- Same version floors; DynamoDB Local 2.5.3 test scope; `./mvnw` from `services/`.
- Data model authoritative from arch §5.1 / §5.3. `qtyTotal` stored on bundle and ALLOC.
- Projection updates version-guarded (`bundleVersion < :v`) + idempotent (architecture §8).
- After each task append a dated BUILD_LOG entry in the same commit. Conventional Commits.
- `-pl X -am -Dtest=...` needs `-Dsurefire.failIfNoSpecifiedTests=false`.

---

### Task 1: BundleEventPayload (common-java)
**Files:** Create `services/common-java/src/main/java/org/blanketrun/common/BundleEventPayload.java`
- [ ] Implement:
```java
package org.blanketrun.common;
public record BundleEventPayload(String type, String bundleId, String orgId, String pointId,
                                 int qtyTotal, int version) {
  public static final String CREATED = "BundleCreated";
  public static final String VOIDED = "BundleVoided";
  public static final String ADJUSTED = "BundleAdjusted";
}
```
- [ ] `./mvnw -q -pl common-java install` (refresh main jar + test-jar in local repo). Commit `feat: BundleEventPayload shared event record`.

---

### Task 2: inventory module + InventoryService (TDD)
**Files:**
- Create `services/inventory/pom.xml` (mirror `needs/pom.xml`: deps common-java, common-java test-jar, dynamodb, url-connection-client, junit test, DynamoDBLocal test; native-lib copy + surefire sqlite path)
- Modify `services/pom.xml` modules: add `<module>inventory</module>`
- Create `services/inventory/src/main/java/org/blanketrun/inventory/`: `InventoryKeys`, `BundleLine`, `CreateBundleCommand`, `AdjustBundleCommand`, `InventoryService`
- Test `services/inventory/src/test/java/org/blanketrun/inventory/InventoryServiceTest.java`

**Interfaces produced:**
- `InventoryKeys.bundle(pointId, bundleId)` → `{PK: POINT#<p>, SK: BUNDLE#<b>}`
- `record BundleLine(String itemType, String size, int qty)`
- `record CreateBundleCommand(String pointId, String pointCode, String orgId, java.util.List<BundleLine> lines)`
- `record AdjustBundleCommand(String pointId, String bundleId, int newQtyTotal, int expectedVersion)`
- `InventoryService(DynamoDbClient, String table)` with `createBundle`, `voidBundle(pointId,bundleId,reason,expectedVersion)`, `adjustBundle`, `Map<String,Integer> getStock(pointId)`, each mutation returning `List<BundleEventPayload>`.

- [ ] **Step 1 (test first):** `InventoryServiceTest` (local, `db.createTable(table)`):
  - createBundle 2 lines (BLANKET 10, JACKET 5) at point LN → 1 BundleCreated, qtyTotal 15, orgId; stored item code matches `^LN-\\d{4}$`, physicalStatus AT_POINT.
  - voidBundle → BundleVoided, stored physicalStatus VOID; stale version → ApiError 409.
  - adjustBundle newQtyTotal 8 → BundleAdjusted, stored qtyTotal 8.
  - getStock → {BLANKET:10, JACKET:5} before void; VOID bundle excluded.
- [ ] **Step 2:** Run → compile fail.
- [ ] **Step 3:** Implement. Key points:
  - `createBundle`: bundleId `"b_"+Ulid.next()`; code `pointCode + "-" + String.format("%04d", new java.security.SecureRandom().nextInt(10000))`; qtyTotal = Σ qty; itemsJson via a tiny manual JSON (or store a stringified list) — store `itemsJson` as `AttributeValue` list of maps instead, to avoid a JSON lib: `AttributeValue.fromL(...)`. Keep itemType→qty reconstructable for getStock.
  - `voidBundle`/`adjustBundle`: `UpdateItem` with `conditionExpression("version = :v")`, catch `ConditionalCheckFailedException` → `ApiError(409,"STALE_BUNDLE",...)`, `returnValues(ALL_NEW)`.
  - `getStock`: `Query` PK=POINT#<p>, SK begins_with BUNDLE#, filter physicalStatus <> VOID, sum qty per itemType from the stored list.
- [ ] **Step 4:** Run `./mvnw -q -pl inventory -am test -Dsurefire.failIfNoSpecifiedTests=false` → green.
- [ ] **Step 5:** `./mvnw -q install -DskipTests` (so inventory resolves for the E2E task). Commit `feat: Inventory service (create/void/adjust/stock) + InventoryTable keys`.

---

### Task 3: RunsProjector bundle overload (TDD)
**Files:**
- Modify `services/runs/src/main/java/org/blanketrun/runs/RunsProjector.java`
- Test `services/runs/src/test/java/org/blanketrun/runs/RunsProjectorBundleTest.java`

**Interface:** add `void apply(BundleEventPayload e)` (overload).

- [ ] **Step 1 (test first):** `RunsProjectorBundleTest` (local):
  - BundleCreated(b1, org1, point1, qtyTotal 10, v1) → `ALLOC#b1` status AVAILABLE, orgId org1, qtyTotal 10, bundleVersion 1.
  - re-deliver → idempotent (no overwrite/throw).
  - BundleAdjusted(b1, qtyTotal 8, v2) → qtyTotal 8; stale v1 again → no-op.
  - BundleVoided(b1, v3) → status VOID. Separately: when ALLOC is CLAIMED, BundleVoided is a no-op (seed ALLOC CLAIMED, apply void, assert still CLAIMED).
- [ ] **Step 2:** Run → compile fail.
- [ ] **Step 3:** Implement the overload:
  - CREATED → Put `ALLOC#<id>` {PK, SK META, status AVAILABLE, orgId, pointId, qtyTotal, version 1, bundleVersion = e.version}, condition `attribute_not_exists(PK)`, swallow CCF.
  - VOIDED → UpdateItem SET status=VOID, bundleVersion=:v; condition `attribute_exists(PK) AND #s = :avail AND bundleVersion < :v` (names {#s:status}, values {:void, :avail=AVAILABLE, :v}); swallow CCF.
  - ADJUSTED → UpdateItem SET qtyTotal=:q, bundleVersion=:v; condition `attribute_exists(PK) AND #s = :avail AND bundleVersion < :v`; swallow CCF.
- [ ] **Step 4:** Run `./mvnw -q -pl runs -am test -Dtest=RunsProjectorBundleTest -Dsurefire.failIfNoSpecifiedTests=false` → green.
- [ ] **Step 5:** Commit `feat: RunsProjector builds ALLOC# from bundle events (version-guarded)`.

---

### Task 4: CDK InventoryTable (type-checked, not deployed)
**Files:** Create `amplify/stacks/inventory-service.ts`
- [ ] **Step 1:** `buildInventoryTable(stack,isProd)` → TableV2 PK/SK, GSI1 (`GSI1PK`/`GSI1SK`), streams NEW_AND_OLD_IMAGES, TTL `expireAt`, `pointInTimeRecovery: true`, deletion protection/removal by isProd (mirror needs-service.ts).
- [ ] **Step 2:** `cd amplify && npx tsc --noEmit` → exit 0.
- [ ] **Step 3:** Commit `feat: CDK InventoryTable definition (not deployed)`.

---

### Task 5: Full E2E (bundle + need → project → claim) + close-out
**Files:**
- Modify `services/runs/pom.xml` (add `inventory` test-scope dependency)
- Test `services/runs/src/test/java/org/blanketrun/runs/BundleNeedToClaimE2ETest.java`
- Modify `BUILD_LOG.md`

- [ ] **Step 1:** Add to runs/pom.xml test deps: `org.blanketrun:inventory:1.0.0` scope test.
- [ ] **Step 2:** `BundleNeedToClaimE2ETest` (local): one InventoryTable, one NeedsTable, one RunsTable. `InventoryService.createBundle` (BLANKET 10 at point LN, org1) → `RunsProjector.apply(BundleEventPayload)` into RunsTable. `NeedsService.postNeeds` (BLANKET 25, org1) → `RunsProjector.apply(NeedEventPayload)`. Seed ONLY `VOL#u1`. `ClaimService.claim(bundleId, needId, u1, org1)` → CLAIMED; ALLOC CLAIMED; PLEDGE remaining 15. (bundleId comes from the BundleCreated payload; needId from NeedPosted payload.)
- [ ] **Step 3:** Run `./mvnw -q test` → all green; capture totals.
- [ ] **Step 4:** Append "Slice C — DONE" to BUILD_LOG (files, totals, that claims no longer hand-seed ALLOC, deferred list). Commit `test: bundle+need->project->claim E2E; slice C close-out`.

## Self-Review
- Spec §3.1 Inventory → Task 2; §3.2 payload → Task 1; §3.3 projector → Task 3; §3.5 CDK → Task 4; §4 tests → Tasks 2,3,5. ✓
- Placeholders: none; code/approach concrete. ✓
- Type consistency: `BundleEventPayload(type,bundleId,orgId,pointId,qtyTotal,version)`; `InventoryService` returns `List<BundleEventPayload>`; `RunsProjector.apply(BundleEventPayload)`; `InventoryKeys.bundle`. ✓
