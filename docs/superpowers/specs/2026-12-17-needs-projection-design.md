# Design Spec — Slice B: Needs service + projection

| | |
|---|---|
| **Date** | 2026-12-17 |
| **Slice** | B (depends on Slice A) |
| **Owner** | Amit |
| **Source docs** | `02-architecture.md` §3 (Needs service, §3.1 projections), §5.2 (NeedsTable), §6 (claim), §7 (need change); `01-product-strategy.md` §14 |
| **Status** | Approved 2026-12-17 |

## 1. Goal

Real shelter needs flow into the claim engine as `PLEDGE#` projections that carry `orgId`, and `ClaimService` org-scopes the pledge leg. This closes the deferred HIGH security finding for the PLEDGE resource. (VOL org-scoping stays deferred until the Org service builds the VOL projection.)

## 2. Approach (decided: B1)

Typed in-process event application. `NeedsService` mutations return `List<NeedEventPayload>`; tests feed them to `RunsProjector`, which maintains `PLEDGE#` items in RunsTable. This proves the Needs→projection→claim flow locally with no AWS. Real DynamoDB-Streams→EventBridge→Lambda wiring is deferred (CDK written, not deployed), same as Slice A.

Rejected: B2 full JSON-envelope + simulated stream records (more code, defer); B3 LocalStack/Docker EventBridge (Docker daemon not running).

## 3. Units

### 3.1 `needs` Maven module (new)
Owns `NeedsTable` (arch §5.2):
- Need item: PK `SHELTER#<shelterId>`, SK `NEED#<needId>`; attrs `requestId, itemType, size, requested, received, urgency (TONIGHT|48H|WEEK), status (OPEN|FILLED|CANCELLED|EXPIRED), validUntil, orgId, cityId, version, lastConfirmedAt, source`.
- GSI1 `orgId#cityId#status` / `urgency#validUntil` (open needs listing) — defined in CDK; not required by Slice B tests.

`NeedsService` (ctor `NeedsService(DynamoDbClient, String table)`):
- `List<NeedEventPayload> postNeeds(PostNeedsCommand cmd)` — one request with N item lines → N Need items sharing a `requestId` (ULID). Each writes status OPEN, received 0, version 1. Returns one `NeedPosted` payload per need.
- `List<NeedEventPayload> updateNeed(UpdateNeedCommand cmd)` — optimistic lock on `version` (409 `STALE_NEED` + latest on mismatch). Changes `requested`. Returns `NeedChanged`.
- `List<NeedEventPayload> cancelNeed(String shelterId, String needId, int expectedVersion)` — status→CANCELLED. Returns `NeedCancelled`.
- `List<NeedEventPayload> confirmReceipt(String shelterId, String needId, int qty)` — `received += qty`. Returns `NeedReceived`.

### 3.2 `NeedEventPayload` (in `common-java`)
`record NeedEventPayload(String type, String needId, String shelterId, String orgId, String itemType, int requested, int receivedDelta)` where `type ∈ {NeedPosted, NeedChanged, NeedCancelled, NeedReceived}`. Fields unused by a given type are 0/null.

### 3.3 `RunsProjector` (in `runs`)
`RunsProjector(DynamoDbClient, String runsTable)` with `void apply(NeedEventPayload e)`:
- **NeedPosted** → Put `PLEDGE#<needId>` {shelterId, itemType, requested, pledged 0, received 0, remaining = requested, status OPEN, orgId, version 1} (idempotent: `attribute_not_exists(PK)`, ignore if exists).
- **NeedChanged** → Update requested and `remaining = requested - pledged - received` (compute from current item; conditional on existence).
- **NeedCancelled** → Update status CANCELLED.
- **NeedReceived** → Update `received += delta, remaining -= delta`.

### 3.4 `ClaimService` change
Now also reads `PLEDGE#<needId>` (consistent). Pre-check `pledge.orgId == cmd.orgId()` → else `ApiError(403, "FORBIDDEN", ...)` (mirrors the bundle check). Add `orgId = :org` to the pledge leg's `conditionExpression` (defense-in-depth). Existing tests update their seeded PLEDGE to include `orgId`.

### 3.5 CDK `amplify/stacks/needs-service.ts`
`buildNeedsTable(stack, isProd)` → TableV2 PK/SK, GSI1 (orgId#cityId#status / urgency#validUntil), streams NEW_AND_OLD_IMAGES, TTL `expireAt`, PITR, prod deletion protection. Type-checked, not deployed.

## 4. Tests
- **NeedsService (local):** postNeeds with 2 item lines → 2 needs, same requestId, 2 NeedPosted payloads; updateNeed changes requested + returns NeedChanged; stale version → 409; cancelNeed → CANCELLED; confirmReceipt → received updated.
- **RunsProjector (local):** each payload type produces the correct PLEDGE# state; NeedPosted is idempotent.
- **End-to-end (local):** postNeeds → apply NeedPosted via projector → seed matching ALLOC + VOL → `ClaimService.claim` succeeds and pledges against the projected need (remaining decremented).
- **Security:** claim where need.orgId ≠ caller org → 403, PLEDGE untouched.
- Existing Slice A tests still green (PLEDGE seeds get `orgId`).

## 5. Success criteria
1. `cd services && ./mvnw test` → all green (new + existing).
2. End-to-end test: a claim consumes a projector-built need.
3. Cross-org need claim → 403.
4. `amplify && npx tsc --noEmit` → exit 0.
5. `BUILD_LOG.md` updated per task; committed.

## 6. Deferred (recorded)
- Real streams→EventBridge→Lambda wiring (CDK not deployed).
- VOL org-scoping — needs the Org service VOL projection (then add `orgId=:org` to the VOL leg).
- Mid-route re-evaluation of in-flight runs on NeedChanged (architecture §7) — matching/redirect slice.
- API/Cognito; Inventory/ALLOC projection; open-needs query endpoint.
