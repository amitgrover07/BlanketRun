# Design Spec — Slice C: Inventory service + ALLOC projection

| | |
|---|---|
| **Date** | 2026-12-17 |
| **Slice** | C (depends on A, B) |
| **Source docs** | `02-architecture.md` §3 (Inventory), §5.1 (InventoryTable), §5.3 (ALLOC), §6 (claim), §8 (idempotent consumers); `01-product-strategy.md` US-10/11/12 |
| **Status** | Approved 2026-12-17 |

## 1. Goal
Real bundles flow into the claim engine as `ALLOC#` projections carrying `orgId`, so claims no longer hand-seed bundles. Projection is org-aware, idempotent, and version-ordered from the start (the pattern established for PLEDGE in Slice B).

## 2. Approach (B1, as prior slices)
Typed in-process event application; `InventoryService` returns `List<BundleEventPayload>`; tests feed them to `RunsProjector`. Embedded DynamoDB Local. Real Streams→EventBridge→Lambda wiring deferred (CDK written, not deployed).

## 3. Units

### 3.1 `inventory` Maven module
Owns `InventoryTable` (arch §5.1):
- Bundle item: PK `POINT#<pointId>`, SK `BUNDLE#<bundleId>`; attrs `code` (e.g. `LN-0142`), `orgId`, `pointId`, `itemsJson` (list of {type,size,qty}), `qtyTotal`, `physicalStatus` (AT_POINT|IN_TRANSIT|DELIVERED|VOID), `version`, `createdAt`, `voidReason?`.

`InventoryService(DynamoDbClient, String table)`:
- `List<BundleEventPayload> createBundle(CreateBundleCommand)` — `bundleId = "b_"+Ulid`; `code = pointCode + "-" + 4 digits`; `qtyTotal = Σ line.qty`; status AT_POINT, version 1. Returns one `BundleCreated`.
- `List<BundleEventPayload> voidBundle(pointId, bundleId, reason, expectedVersion)` — optimistic lock; status→VOID, version+1. Returns `BundleVoided`.
- `List<BundleEventPayload> adjustBundle(AdjustBundleCommand)` — set new qtyTotal (and itemsJson), optimistic lock. Returns `BundleAdjusted`.
- `Map<String,Integer> getStock(pointId)` — query the point's bundles, sum `qtyTotal`... actually sum per itemType from itemsJson for bundles not VOID. (Simple query aggregate; no STOCK# counter in this slice.)

### 3.2 `BundleEventPayload` (common-java)
`record BundleEventPayload(String type, String bundleId, String orgId, String pointId, int qtyTotal, int version)` with constants `CREATED="BundleCreated"`, `VOIDED="BundleVoided"`, `ADJUSTED="BundleAdjusted"`.

### 3.3 `RunsProjector` (extend)
Add `apply(BundleEventPayload)`:
- **BundleCreated** → Put `ALLOC#<bundleId>` {status AVAILABLE, orgId, pointId, qtyTotal, version 1, bundleVersion = e.version}, condition `attribute_not_exists(PK)` (idempotent).
- **BundleVoided** → set status VOID, condition `attribute_exists AND status = AVAILABLE AND bundleVersion < :v` (a claimed/in-flight bundle is left alone — the physical-missing alert path is deferred); swallow ConditionalCheckFailed.
- **BundleAdjusted** → set qtyTotal, condition `attribute_exists AND status = AVAILABLE AND bundleVersion < :v`; swallow on fail.

(Keep the existing `apply(NeedEventPayload)` method; overload by type.)

### 3.4 Claim — unchanged
Already reads `ALLOC#` and org-checks it (Slice A). The E2E simply stops hand-seeding ALLOC.

### 3.5 CDK `amplify/stacks/inventory-service.ts`
`buildInventoryTable(stack,isProd)` → PK/SK, GSI1 (`orgId#cityId`/`createdAt` for the admin board), streams NEW_AND_OLD_IMAGES, TTL `expireAt`, PITR, prod deletion protection. Type-checked, not deployed.

## 4. Tests
- **InventoryService (local):** createBundle → item persisted, code matches `^<prefix>-\d{4}$`, qtyTotal summed, 1 BundleCreated with that qtyTotal/orgId; voidBundle → status VOID + BundleVoided; stale version → 409; adjustBundle → qtyTotal updated; getStock → per-itemType sums excluding VOID.
- **RunsProjector (local):** BundleCreated → ALLOC AVAILABLE w/ orgId+qtyTotal+bundleVersion; re-deliver → idempotent; BundleVoided → VOID (and no-op when ALLOC is CLAIMED); stale BundleAdjusted → no-op.
- **End-to-end (local):** createBundle → project ALLOC; postNeeds → project PLEDGE; `ClaimService.claim` succeeds with only the volunteer hand-seeded; remaining decremented, ALLOC CLAIMED.
- Existing tests stay green.

## 5. Success criteria
1. `cd services && ./mvnw test` green (new + existing), incl. zero-hand-seed-ALLOC E2E.
2. `amplify && npx tsc --noEmit` exit 0.
3. BUILD_LOG updated per task; committed.

## 6. Deferred
Real Streams→EventBridge→Lambda wiring; VOL org-scoping (Org slice); `STOCK#` counter via stream handler (getStock computed by query here); claimed-bundle void→claimer alert; API/Cognito; geo/GSI3 "available near me".
