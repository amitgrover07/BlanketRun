# Design Spec — Slice D: Org service + VOL projection

| | |
|---|---|
| **Date** | 2026-12-17 |
| **Slice** | D (depends on A, B, C) |
| **Source docs** | `02-architecture.md` §3 (Org & Identity), §5.3 (VOL), §6 (claim), §11 (tenancy); `01-product-strategy.md` US-01/02/03 |
| **Status** | Approved 2026-12-17 |

## 1. Goal
Register orgs/users/points/shelters; build `VOL#` projections from user approval; org-scope the claim's volunteer leg. Closes the final deferred tenant-isolation finding — after this, all three claim legs (bundle, need, volunteer) are org-scoped and fully event-projected.

## 2. Approach (B1)
In-process typed events; embedded DynamoDB Local; real Streams/EventBridge/Cognito wiring deferred.

## 3. Units

### 3.1 `org` Maven module
Owns `OrgTable` (arch §3):
- User: PK `USER#<userId>`, SK `META`; attrs `orgId`, `role` (ADMIN|LEAD|SHELTER|VOLUNTEER), `status` (PENDING|APPROVED|SUSPENDED), `maxClaims`, `version`.
- Point registry: PK `POINT#<pointId>`, SK `META`; attrs `orgId`, `name`, `pointCode`, `geohash?`.
- Shelter registry: PK `SHELTER#<shelterId>`, SK `META`; attrs `orgId`, `name`, `type`, `addressVisibility`.

`OrgService(DynamoDbClient, String table)`:
- `List<UserEventPayload> approveUser(ApproveUserCommand cmd)` — upsert USER# status APPROVED, role, orgId, maxClaims (default 2), version 1. Returns one `UserApproved` payload.
- `void registerPoint(RegisterPointCommand)` / `void registerShelter(RegisterShelterCommand)` — write registry items. (Emit events for future consumers; VOL is the only projection consumed this slice. Keep return minimal — `void` or the written id.)

### 3.2 `UserEventPayload` (common-java)
`record UserEventPayload(String type, String userId, String orgId, int maxClaims, int version)` with `APPROVED = "UserApproved"`.

### 3.3 `RunsProjector` (extend)
`apply(UserEventPayload e)`:
- **UserApproved** → Put `VOL#<userId>` {activeClaims 0, maxClaims, orgId, reliabilityScore 100, version 1, userVersion = e.version}, condition `attribute_not_exists(PK)` (idempotent). (A re-approval with higher version could bump maxClaims via a guarded update; keep POSTED-style create for this slice, re-approval update deferred.)

### 3.4 `ClaimService` change
Read `VOL#<userId>` (consistent). If present and `orgId != cmd.orgId()` → `ApiError(403,"FORBIDDEN",...)`. Add `orgId = :org` to the VOL-leg `conditionExpression` (now `activeClaims < maxClaims AND orgId = :org`). Update VOL seeds in all tests to include `orgId`; add a cross-org-volunteer 403 test.

### 3.5 CDK `amplify/stacks/org-service.ts`
`buildOrgTable(stack,isProd)` → PK/SK, GSI1, streams NEW_AND_OLD_IMAGES, TTL `expireAt`, PITR, prod deletion protection. Type-checked, not deployed.

## 4. Tests
- **OrgService (local):** approveUser → USER# APPROVED w/ role/orgId/maxClaims + 1 UserApproved payload; registerPoint/registerShelter → registry items persisted.
- **RunsProjector (local):** UserApproved → VOL# {activeClaims 0, maxClaims, orgId}; re-deliver → idempotent.
- **ClaimService:** cross-org volunteer (VOL orgId ≠ caller) → 403, ALLOC untouched. Existing claim tests pass with orgId-seeded VOL.
- **Capstone E2E (local):** approveUser → VOL, createBundle → ALLOC, postNeeds → PLEDGE, claim with NOTHING hand-seeded → CLAIMED, remaining decremented.

## 5. Success criteria
1. `cd services && ./mvnw test` green incl. capstone E2E + cross-org-volunteer 403.
2. `amplify && npx tsc --noEmit` exit 0.
3. BUILD_LOG records the VOL org-scoping finding as CLOSED.

## 6. Deferred
Cognito wiring + post-confirmation trigger (API/auth slice); point/shelter local-copy projections into Inventory/Needs; real Streams→EventBridge wiring; re-approval maxClaims update; reliability-score logic; API/Cognito.
