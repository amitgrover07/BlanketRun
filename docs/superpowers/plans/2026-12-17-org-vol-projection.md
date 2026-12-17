# Org Service + VOL Projection — Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: superpowers:executing-plans. Checkbox steps.

**Goal:** Build the Org service + VOL projection and org-scope the claim's volunteer leg, closing the final tenant-isolation finding.

**Architecture:** New `org` module owns `OrgTable`; `approveUser` emits `UserApproved`; `RunsProjector` gains a user-event overload building `VOL#`; `ClaimService` org-scopes the VOL leg.

## Global Constraints
- Same version floors; DynamoDB Local 2.5.3 test; `./mvnw` from `services/`.
- Projection idempotent + version-guarded (architecture §8).
- After each task append a BUILD_LOG entry in the same commit. Conventional Commits.
- `-pl X -am -Dtest=...` needs `-Dsurefire.failIfNoSpecifiedTests=false`.

---

### Task 1: UserEventPayload (common-java)
**Files:** Create `services/common-java/src/main/java/org/blanketrun/common/UserEventPayload.java`
```java
package org.blanketrun.common;
public record UserEventPayload(String type, String userId, String orgId, int maxClaims, int version) {
  public static final String APPROVED = "UserApproved";
}
```
- [ ] Implement, then `./mvnw -q -pl common-java install`. Commit `feat: UserEventPayload shared event record`.

---

### Task 2: org module + OrgService (TDD)
**Files:**
- Create `services/org/pom.xml` (mirror needs/pom.xml)
- Modify `services/pom.xml` modules: add `<module>org</module>`
- Create `services/org/src/main/java/org/blanketrun/org/`: `OrgKeys`, `ApproveUserCommand`, `RegisterPointCommand`, `RegisterShelterCommand`, `OrgService`
- Test `services/org/src/test/java/org/blanketrun/org/OrgServiceTest.java`

**Interfaces:**
- `OrgKeys.user(userId)`→`{PK:USER#<u>,SK:META}`, `OrgKeys.point(pointId)`, `OrgKeys.shelter(shelterId)`
- `record ApproveUserCommand(String userId, String orgId, String role, int maxClaims)`
- `record RegisterPointCommand(String pointId, String orgId, String name, String pointCode)`
- `record RegisterShelterCommand(String shelterId, String orgId, String name, String type)`
- `OrgService(DynamoDbClient, String table)`: `List<UserEventPayload> approveUser(cmd)`, `String registerPoint(cmd)`, `String registerShelter(cmd)`.

- [ ] **Step 1 (test first):** `OrgServiceTest` (local, `db.createTable(table)`):
  - approveUser(u1, org1, VOLUNTEER, 2) → 1 UserApproved (userId u1, orgId org1, maxClaims 2); stored USER# status APPROVED, role VOLUNTEER.
  - registerPoint(p1, org1, "Lajpat RWA", "LN") → stored POINT# with orgId + name + pointCode; returns "p1".
  - registerShelter(s1, org1, "Kashmere Gate", "MEN") → stored SHELTER# with type MEN; returns "s1".
- [ ] **Step 2:** Run → compile fail.
- [ ] **Step 3:** Implement:
  - approveUser: PutItem USER# {orgId, role, status APPROVED, maxClaims, version 1, updatedAt}. Return `List.of(new UserEventPayload(APPROVED, userId, orgId, maxClaims, 1))`.
  - registerPoint: PutItem POINT# {orgId, name, pointCode, version 1}; return pointId.
  - registerShelter: PutItem SHELTER# {orgId, name, type, addressVisibility "CLAIM_ONLY", version 1}; return shelterId.
- [ ] **Step 4:** Run `./mvnw -q -pl org -am test -Dsurefire.failIfNoSpecifiedTests=false` → green.
- [ ] **Step 5:** `./mvnw -q install -DskipTests`. Commit `feat: Org service (approveUser/registerPoint/registerShelter)`.

---

### Task 3: RunsProjector VOL overload (TDD)
**Files:**
- Modify `services/runs/src/main/java/org/blanketrun/runs/RunsProjector.java`
- Test `services/runs/src/test/java/org/blanketrun/runs/RunsProjectorUserTest.java`

**Interface:** add `void apply(UserEventPayload e)`.

- [ ] **Step 1 (test first):** `RunsProjectorUserTest` (local): UserApproved(u1, org1, maxClaims 2, v1) → `VOL#u1` {activeClaims 0, maxClaims 2, orgId org1, userVersion 1}. Re-deliver → idempotent (activeClaims stays 0 even if bumped between — assert maxClaims unchanged and item not recreated by checking activeClaims unaffected after manual bump + re-apply).
- [ ] **Step 2:** Run → compile fail.
- [ ] **Step 3:** Implement overload:
  - APPROVED → Put `VOL#<userId>` {PK, SK META, activeClaims 0, maxClaims = e.maxClaims, orgId = e.orgId, reliabilityScore 100, version 1, userVersion = e.version}, condition `attribute_not_exists(PK)`, swallow CCF (idempotent).
- [ ] **Step 4:** Run `./mvnw -q -pl runs -am test -Dtest=RunsProjectorUserTest -Dsurefire.failIfNoSpecifiedTests=false` → green.
- [ ] **Step 5:** Commit `feat: RunsProjector builds VOL# from UserApproved`.

---

### Task 4: ClaimService org-scopes the VOL leg (TDD)
**Files:**
- Modify `services/runs/src/main/java/org/blanketrun/runs/ClaimService.java`
- Modify tests: `ClaimServiceTest` (seed VOL with orgId; add cross-org-volunteer test), `ExpireServiceTest`, `ClaimConcurrencyTest`, `NeedToClaimE2ETest`, `BundleNeedToClaimE2ETest` (VOL seeds get orgId)

- [ ] **Step 1:** ClaimService: after the pledge org pre-check, GetItem `VOL#<volunteerId>` (consistent); if present and `orgId != cmd.orgId()` → `ApiError(403,"FORBIDDEN",...)`. Change the VOL-leg conditionExpression to `activeClaims < maxClaims AND orgId = :vorg` and add `:vorg` = `s(cmd.orgId())` to that update's values.
- [ ] **Step 2:** Update every VOL seed to include `"orgId", s("org1")`:
  - `ClaimServiceTest.seedVol` → add orgId param (default org1). Add `crossOrgVolunteerClaimForbidden`: seed VOL u9 orgId org2, claim with bundle org1 + need org1 + caller org1 + volunteer u9... but caller org must match volunteer? The caller IS the volunteer in prod (token sub). Model: cmd.volunteerId + cmd.orgId both from token. A cross-org case: volunteer's VOL.orgId (org2) differs from cmd.orgId (org1) → 403. Seed VOL u9 org2; claim(b1 org1, n1 org1, u9, org1) → 403.
  - `ExpireServiceTest`, `ClaimConcurrencyTest` (50 VOLs), both E2E tests → add orgId to VOL puts.
- [ ] **Step 3:** Run `./mvnw -q test` → all green.
- [ ] **Step 4:** Commit `fix(security): org-scope the volunteer leg of the claim (closes final tenant finding)`.

---

### Task 5: CDK OrgTable (type-checked, not deployed)
**Files:** Create `amplify/stacks/org-service.ts`
- [ ] **Step 1:** `buildOrgTable(stack,isProd)` → PK/SK, GSI1, streams, TTL `expireAt`, `pointInTimeRecovery: true`, deletion protection/removal by isProd (mirror needs-service.ts).
- [ ] **Step 2:** `cd amplify && npx tsc --noEmit` → exit 0.
- [ ] **Step 3:** Commit `feat: CDK OrgTable definition (not deployed)`.

---

### Task 6: Capstone E2E (fully projected, zero hand-seed) + close-out
**Files:**
- Modify `services/runs/pom.xml` (add `org` test-scope dependency)
- Test `services/runs/src/test/java/org/blanketrun/runs/FullyProjectedClaimE2ETest.java`
- Modify `BUILD_LOG.md`

- [ ] **Step 1:** Add runs test dep `org.blanketrun:org:1.0.0` scope test.
- [ ] **Step 2:** `FullyProjectedClaimE2ETest` (local): OrgTable, InventoryTable, NeedsTable, RunsTable. `OrgService.approveUser(u1,org1,VOLUNTEER,2)` → project VOL; `InventoryService.createBundle` → project ALLOC; `NeedsService.postNeeds` → project PLEDGE; `ClaimService.claim(bundleId, needId, u1, org1)` with NO manual seeds → CLAIMED, ALLOC CLAIMED, PLEDGE remaining 15, VOL activeClaims 1.
- [ ] **Step 3:** Run `./mvnw -q test` → all green; capture totals.
- [ ] **Step 4:** Append "Slice D — DONE" to BUILD_LOG: files, totals, **all three claim legs now org-scoped (VOL finding CLOSED)**, remaining deferred (Cognito/API, real streams, local-copy projections). Commit `test: fully-projected claim E2E; slice D close-out`.

## Self-Review
- Spec §3.1 Org → Task 2; §3.2 payload → Task 1; §3.3 VOL projection → Task 3; §3.4 claim VOL scope → Task 4; §3.5 CDK → Task 5; §4 tests → Tasks 2,3,4,6. ✓
- Placeholders: none. ✓
- Type consistency: `UserEventPayload(type,userId,orgId,maxClaims,version)`; `OrgService.approveUser→List<UserEventPayload>`; `RunsProjector.apply(UserEventPayload)`; `OrgKeys.{user,point,shelter}`. ✓
