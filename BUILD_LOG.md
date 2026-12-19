# Blanket Run — Build Log

Running record of what has been built, verified, and deferred. One entry per task.

## Slice A — Runs & Claims consistency core

### 2026-12-17 — Task 1: Maven skeleton
- Created Maven parent + `common-java` + `runs` modules.
- Maven wrapper: jar-based `mvnw` (v3.3.2). The `only-script` variant 404'd for this tag, and the jar did not self-download under git-bash, so `maven-wrapper.jar` is fetched from Maven Central and **committed** for reproducibility (removed from .gitignore).
- Verified: `./mvnw -q validate` → exit 0 (Maven 3.9.9 downloaded by wrapper).
- Deferred: nothing new.

### 2026-12-17 — Task 2: common-java utilities
- Built `Av`, `Ulid` (26-char Crockford base32), `PickupCode` (4-digit + salted SHA-256 hash), `ApiError`.
- Verified: `./mvnw -pl common-java test` → PickupCodeTest 2/2, UlidTest 1/1, all green.
- Deferred: nothing new.

### 2026-12-17 — Task 3: Runs keys + conflict mapper
- Built `RunsKeys` (ALLOC#/PLEDGE#/VOL#/RUN# composite keys) and `ConflictMapper` (cancellation-reason index → BUNDLE_TAKEN/NEED_FILLED/CLAIM_LIMIT_REACHED/DUPLICATE_RUN/CONFLICT).
- Verified: ConflictMapperTest 2/2, RunsKeysTest 1/1 green. Note: `-am -Dtest=...` requires `-Dsurefire.failIfNoSpecifiedTests=false` (filter also hits common-java which has no matching test).
- Deferred: nothing new.

### 2026-12-17 — Security follow-up: PickupCode (automated review, MEDIUM)
- Finding: 4-digit code (10^4) under plain SHA-256 is brute-forceable.
- Decision: pickup code is a short-lived in-person OTP (PRD US-34); primary control is server-side rate-limiting + lease TTL at the pickup-validation endpoint (deferred slice), NOT hash strength. Argon2 on a human-typed 4-digit code is the wrong control.
- Hardened now: documented the model in `PickupCode`; `runId` (ULID, 80 random bits) is the per-record salt (kills precomputation); added constant-time `matches()` for the future endpoint; test covers it.
- Not exploitable in slice A: nothing validates the code yet (no endpoint). TODO (pickup slice): enforce per-run attempt lockout. Consider ADR-016 when 04-decision-log is on disk.
- Verified: PickupCodeTest 3/3 green.

### 2026-12-17 — Task 4: embedded DynamoDB Local harness
- Built `LocalDynamo` (in-JVM `DynamoDBProxyServer` on a random free port, SDK v2 client, `createRunsTable`) + `LocalDynamoSmokeTest`.
- Native-lib gotcha RESOLVED: maven-dependency-plugin copied sqlite4java `win32-x64.dll` etc. to `target/native-libs`, surefire sets `sqlite4java.library.path`. No Docker required.
- Verified: LocalDynamoSmokeTest 1/1 green (server start + put/get, 3.9s).
- Deferred: nothing new.

### 2026-12-17 — Task 5: ClaimService (atomic claim)
- Built `ClaimCommand`/`ClaimResult` records, `LeaseScheduler` interface + `NoopLeaseScheduler`, and `ClaimService` — the 4-op `TransactWriteItems` (ALLOC available→claimed; PLEDGE room check; VOL limit; RUN idempotent create) per architecture §6.2. Conflict → ApiError(409, mapped code); missing bundle → 404.
- Verified: ClaimServiceTest 2/2 green (happy path pledges 10 of bundle, remaining 25→15, activeClaims→1; missing bundle → 404).
- Deferred: real EventBridge Scheduler impl (NoopLeaseScheduler used); API Gateway handler wrapper.

### 2026-12-17 — Task 6: concurrency proof (THE hard problem)
- `ClaimConcurrencyTest`: 50 threads race one bundle via `ExecutorService` + `CountDownLatch`.
- RESULT: success=1, BUNDLE_TAKEN=49, other=0; ALLOC=CLAIMED, pledged=10, remaining=15. Single-winner guarantee proven at the DynamoDB conditional-transaction level.
- Full suite `./mvnw test`: 11 tests, 7 classes, all green.
- Deferred: nothing new.

### 2026-12-17 — Task 7: ExpireService (lease expiry)
- Built `ExpireService.expire(runId)`: conditional transaction RUN CLAIMED→EXPIRED, ALLOC→AVAILABLE (cond runId match), PLEDGE pledged-=q/remaining+=q, VOL activeClaims-=1. Returns false (no-op) if run absent/not CLAIMED or condition fails.
- Verified: ExpireServiceTest 1/1 green (release restores bundle AVAILABLE, remaining 25, activeClaims 0, run EXPIRED; second expire no-op).
- Deferred: EventBridge Scheduler trigger that *calls* this (real impl) — state math fully tested here.

### 2026-12-17 — Security follow-up: ClaimService (automated review)
- #1 HIGH tenant spoofing (stored client orgId): FIXED. Caller org must equal the bundle's authoritative org (else ApiError 403); RUN now persists the bundle's org, not the client value. Restores architecture §11 / impl-guide §7.2 intent. Test `crossOrgClaimIsForbidden` added (403, bundle untouched).
- #2 MEDIUM cross-need pledge: mostly BY DESIGN — a run is volunteer+bundle+chosen open need (PRD §14.1); bundles are not pre-bound to a need. Residual cross-ORG pledge risk closes when PLEDGE projection carries orgId (projection slice); org-scoping the bundle (#1) is the enforced control now. Deferred with rationale.
- #3 MEDIUM fail-open lease / Noop in prod: already a documented deferral. Production plan: real EventBridge Scheduler + nightly reconciliation sweeper (ADR-005, architecture §6.5) that expires overdue `leaseExpiresAt`, and RUN items will set numeric TTL `expireAt`. Not exploitable in slice A (no prod wiring, no API). TODO (deploy slice): guard that a real scheduler is configured; sweeper job.
- Verified: ClaimServiceTest 3/3 green.

### 2026-12-17 — Task 8: CDK table definitions (not deployed)
- `amplify/stacks/runs-service.ts`: `buildRunsTable` (PK/SK, GSI1/2/3, streams NEW_AND_OLD_IMAGES, TTL expireAt, PITR, prod deletion protection) + `buildIdempotencyTable` (id PK, TTL expiration). Matches architecture §5.3.
- CDK version note: pinned `aws-cdk-lib 2.173.2`; this version uses `pointInTimeRecovery: true` (boolean), not the newer `pointInTimeRecoverySpecification` object the docs show. Behaviour identical.
- Verified: `npm install` + `npx tsc --noEmit` → exit 0. NOT deployed (no AWS account/CLI this session).
- Deferred: actual CDK deploy, Lambda wiring, API Gateway, Cognito, stream publisher, other services.

---

## Slice A — DONE (2026-12-17)

**Outcome:** the product's hard problem is built and proven locally — a bundle can be claimed exactly once under concurrency, with conditional pledge, per-volunteer limit, org isolation, and lease expiry. No AWS, no Docker required.

**Verification:** `cd services && ./mvnw test` → **13 tests, 8 classes, 0 failures.**
- Headline: `ClaimConcurrencyTest` — 50 parallel claims → success=1, BUNDLE_TAKEN=49, other=0; ALLOC=CLAIMED, pledged=10, remaining=15.
- `ExpireServiceTest` — lease expiry releases bundle + restores pledge; re-expire is a no-op.
- Tenant isolation — `crossOrgClaimIsForbidden` → 403.
- `amplify && npx tsc --noEmit` → exit 0 (CDK table defs type-check).

**Files created:**
- `services/pom.xml`, `services/mvnw*`, `services/.mvn/wrapper/*` (jar-based wrapper, no global Maven)
- `services/common-java/`: `Av`, `Ulid`, `PickupCode` (+ constant-time `matches`), `ApiError` (+ tests)
- `services/runs/`: `RunsKeys`, `ConflictMapper`, `ClaimCommand`/`ClaimResult`, `LeaseScheduler`/`NoopLeaseScheduler`, `ClaimService`, `ExpireService` (+ `LocalDynamo` harness + 5 test classes)
- `amplify/stacks/runs-service.ts` (RunsTable + IdempotencyTable, not deployed) + `package.json`/`tsconfig.json`
- `docs/superpowers/specs/2026-12-17-runs-claims-core-design.md`, `docs/superpowers/plans/2026-12-17-runs-claims-core.md`

**Deferred (future slices), with reason:**
- Real AWS deploy — no AWS account/CLI in this session; needs console steps (impl-guide §1).
- EventBridge Scheduler real impl + nightly reconciliation sweeper — `NoopLeaseScheduler` used; expiry state math fully tested.
- API Gateway + Cognito + Lambda handler wrappers — slice A is service-layer only.
- Stream publisher / EventBridge / AppSync / Notification — event + real-time slices.
- AI services (intake, matching, forecast) — Python slices.
- PWA frontend + offline outbox — frontend slice.
- PLEDGE `orgId` for cross-org pledge guard — arrives with the Needs projection slice.
- Pickup-validation endpoint with per-run attempt lockout — pickup slice (see security follow-up).

### 2026-12-17 — Security follow-up #2 (re-flag): full three-resource org scoping
- Automated review (2× HIGH): claim transaction org-scopes only ALLOC (bundle), not PLEDGE (need) or VOL (volunteer).
- Acknowledged, same deferral as above. `PLEDGE#`/`VOL#` are projections owned by the Needs and Org services (future slices) and do not yet carry `orgId`; that schema is undesigned. Enforced control today = bundle-org check (403 on mismatch). Not exploitable in slice A: no API/JWT, `cmd.orgId` is trusted (test-only), single-org dataset.
- MUST-DO when projections land: add `orgId = :callerOrg` conditionExpression (or pre-check) to the PLEDGE and VOL updates so all three mutated items are validated against the authenticated principal. Tracked here as the acceptance criterion for the Needs/Org projection slice.

## Slice B — Needs service + projection

### 2026-12-17 — Task 1: shared DynamoDB-Local harness
- Moved `LocalDynamo` to `common-java` (test sources) and publish it via a `test-jar`; `createRunsTable`→`createTable` (generic PK/SK). `runs` now depends on the common-java test-jar. Native-lib copy + surefire sqlite path added to common-java.
- Verified: `./mvnw test` → 13 tests green through the shared harness.

### 2026-12-17 — Task 2: NeedEventPayload
- Added shared `NeedEventPayload` record (type/needId/shelterId/orgId/itemType/requested/receivedDelta) + type constants. Installed common-java (main + test-jar) to local repo.

### 2026-12-17 — Task 3: Needs service
- New `needs` module: `NeedsKeys`, `NeedLine`/`PostNeedsCommand`/`UpdateNeedCommand`, `NeedsService` (postNeeds multi-line→needs w/ shared requestId; updateNeed + optimistic lock→409 STALE_NEED; cancelNeed; confirmReceipt). Each mutation returns typed `NeedEventPayload`s. NeedsTable items carry orgId/cityId (arch §5.2).
- Verified: NeedsServiceTest 5/5 green.

### 2026-12-17 — Task 4: RunsProjector
- `RunsProjector.apply(NeedEventPayload)` maintains PLEDGE# in RunsTable: POSTED→create (remaining=requested, orgId, OPEN, idempotent via attribute_not_exists); CHANGED→recompute remaining; RECEIVED→received+=d/remaining-=d; CANCELLED→status. In-process now; Streams→EventBridge wiring deferred.
- Verified: RunsProjectorTest 5/5 green (incl. idempotent re-post).

### 2026-12-17 — Task 5: org-scope the pledge leg (closes PLEDGE half of HIGH finding)
- ClaimService now reads PLEDGE# and rejects cross-org need (403), plus `orgId = :org` on the pledge condition (defense-in-depth). PLEDGE now carries orgId (from the projector), so this is enforceable.
- Updated PLEDGE seeds in Claim/Expire/Concurrency tests with orgId; added `crossOrgNeedClaimForbidden`.
- Verified: `./mvnw test` → 24 tests green.
- Still deferred: VOL org-scoping (needs the Org service VOL projection).

### 2026-12-17 — Task 6: CDK NeedsTable (not deployed)
- `amplify/stacks/needs-service.ts`: NeedsTable PK/SK + GSI1 (orgId#cityId#status / urgency#validUntil), streams, TTL, PITR, prod deletion protection.
- Verified: `npx tsc --noEmit` → exit 0.

### 2026-12-17 — Security follow-up: RunsProjector idempotency/ordering (automated review, 2× MEDIUM)
- Findings: RECEIVED double-applies on redelivery; CHANGED is read-then-write (TOCTOU/lost update). Real for an at-least-once stream consumer; stock accuracy is the product's core (guardrails G2/G3), so fixed now rather than deferred.
- Fix: added monotonic `version` to `NeedEventPayload` (= the need item's version); `NeedsService` emits it (post=1, update/cancel/receipt bump+return version). `RunsProjector` stores `needVersion` on PLEDGE and guards every non-create update with `attribute_exists AND needVersion < :v` (sets needVersion in the same write). Redelivered/out-of-order events are idempotent no-ops. Matches architecture §8.
- Verified: `./mvnw test` → 26 tests (new: receivedRedeliveryIsIdempotent, staleChangedIsNoOp).

### 2026-12-17 — Task 7: end-to-end + close-out

## Slice B — DONE (2026-12-17)

**Outcome:** real shelter needs now flow into the claim engine as org-scoped PLEDGE projections, and the claim org-scopes the pledge leg — closing the PLEDGE half of the tenant-isolation finding. Projection is idempotent and version-ordered (stock-accuracy safe).

**Verification:** `cd services && ./mvnw test` → **27 tests, 11 classes, 0 failures.**
- E2E `NeedToClaimE2ETest`: `NeedsService.postNeeds` → `RunsProjector.apply` (PLEDGE# with orgId) → `ClaimService.claim` → remaining 25→15.
- Cross-org need claim → 403. RECEIVED redelivery + stale CHANGED → idempotent no-ops.

**Files created:** `services/needs/**` (NeedsKeys, NeedLine, PostNeedsCommand, UpdateNeedCommand, NeedsService + test); `services/runs/.../RunsProjector.java` + test; `NeedToClaimE2ETest`; `common-java/.../NeedEventPayload.java` + shared `LocalDynamo` test-jar; `amplify/stacks/needs-service.ts`; spec + plan docs.

**Security closed this slice:** PLEDGE org-scoping (403 cross-org need); projection idempotency/ordering via needVersion guard.

**Still deferred:** real Streams→EventBridge→Lambda wiring (projector called in-process); VOL org-scoping (needs Org service VOL projection) — add `orgId=:org` to the VOL leg then; mid-route re-evaluation of in-flight runs on NeedChanged (matching/redirect slice); Inventory/ALLOC projection; API/Cognito; open-needs query endpoint.

## Slice C — Inventory service + ALLOC projection

### 2026-12-17 — Task 1: BundleEventPayload
- Added shared `BundleEventPayload` (type/bundleId/orgId/pointId/qtyTotal/version). Reinstalled common-java.

### 2026-12-17 — Task 2: Inventory service
- New `inventory` module: `InventoryKeys`, `BundleLine`/`CreateBundleCommand`/`AdjustBundleCommand`, `InventoryService` (createBundle→code+qtyTotal+items list; voidBundle/adjustBundle optimistic-locked→409 STALE_BUNDLE; getStock sums per itemType excluding VOID). Emits `BundleEventPayload`s. InventoryTable items per arch §5.1.
- Verified: InventoryServiceTest 5/5 green.

### 2026-12-17 — Task 3: RunsProjector ALLOC overload
- `RunsProjector.apply(BundleEventPayload)`: CREATED→ALLOC AVAILABLE {orgId,pointId,qtyTotal,bundleVersion}, idempotent; VOIDED→VOID only when AVAILABLE (claimed/in-flight bundle left alone); ADJUSTED→qtyTotal when AVAILABLE. All non-create writes guarded by `#status=AVAILABLE AND bundleVersion < :v` → idempotent/ordered.
- Verified: RunsProjectorBundleTest 5/5 (incl. idempotent re-deliver, stale no-op, void no-op when CLAIMED).

### 2026-12-17 — Task 4: CDK InventoryTable (not deployed)
- `amplify/stacks/inventory-service.ts`: InventoryTable PK/SK + GSI1 (orgId#cityId/createdAt), streams, TTL, PITR, prod deletion protection. `tsc --noEmit` exit 0.

### 2026-12-17 — Task 5: full E2E + close-out

## Slice C — DONE (2026-12-17)

**Outcome:** real bundles flow into the claim engine as org-scoped, idempotent, version-ordered `ALLOC#` projections. Claims no longer hand-seed bundles — the full path is Inventory + Needs -> projection -> claim.

**Verification:** `cd services && ./mvnw test` → **38 tests, 13 classes, 0 failures.**
- E2E `BundleNeedToClaimE2ETest`: createBundle → ALLOC; postNeeds → PLEDGE; claim → CLAIMED, remaining 25→15; only VOL hand-seeded.
- ALLOC projection idempotent + version-guarded; VOID skips an already-CLAIMED bundle.

**Files:** `services/inventory/**` (InventoryKeys, BundleLine, CreateBundleCommand, AdjustBundleCommand, InventoryService + test); `RunsProjector` bundle overload + `RunsProjectorBundleTest`; `BundleNeedToClaimE2ETest`; `common-java/.../BundleEventPayload.java`; `amplify/stacks/inventory-service.ts`; spec + plan.

**Still deferred:** real Streams→EventBridge→Lambda wiring; VOL org-scoping (Org slice) — last open security item; `STOCK#` counter via stream handler (getStock computed by query); claimed-bundle void→claimer alert; API/Cognito; geo/GSI3 "available near me".

## Slice D — Org service + VOL projection

### 2026-12-17 — Task 1: UserEventPayload
- Added shared `UserEventPayload` (type/userId/orgId/maxClaims/version). Reinstalled common-java.

### 2026-12-17 — Task 2: Org service
- New `org` module: `OrgKeys`, `ApproveUserCommand`/`RegisterPointCommand`/`RegisterShelterCommand`, `OrgService` (approveUser→USER# APPROVED + UserApproved event; registerPoint/registerShelter→registry items). OrgTable per arch §3. Cognito wiring deferred to API/auth slice.
- Verified: OrgServiceTest 3/3 green.

### 2026-12-17 — Task 3: RunsProjector VOL overload
- `RunsProjector.apply(UserEventPayload)`: UserApproved → VOL# {activeClaims 0, maxClaims, orgId, reliabilityScore 100, userVersion}, idempotent (attribute_not_exists) so redelivery never resets activeClaims.
- Verified: RunsProjectorUserTest 2/2 (incl. redelivery does not reset an in-flight activeClaims).

### 2026-12-17 — Task 4: org-scope the VOL leg (CLOSES the final tenant-isolation finding)
- ClaimService now reads VOL# and rejects cross-org volunteer (403), plus `orgId = :vorg` on the VOL-leg condition. All THREE claim legs (ALLOC, PLEDGE, VOL) are now org-scoped — the original HIGH "scope every resource" finding is fully closed.
- Updated all VOL seeds (Claim/Expire/Concurrency + both E2E) with orgId; added `crossOrgVolunteerClaimForbidden`.
- Verified: `./mvnw test` → 44 tests green.

### 2026-12-17 — Task 5: CDK OrgTable (not deployed)
- `amplify/stacks/org-service.ts`: OrgTable PK/SK + GSI1, streams, TTL, PITR, prod deletion protection. `tsc --noEmit` exit 0. Four service tables now defined in CDK (Runs, Needs, Inventory, Org).

### 2026-12-17 — Security follow-up: OrgService create-only writes (automated review, 2× HIGH)
- Findings: blind PutItems let a second call overwrite a USER#/POINT#/SHELTER# item → cross-tenant hijack; approveUser hard-coded version=1.
- Fix: all three writes are now create-only (`attribute_not_exists(PK)` → ApiError 409), so an existing registry/user entry cannot be silently overwritten by another org. Test `duplicateWritesAreRejected` confirms original org preserved.
- Deferred (explicit): re-approval / re-registration as a distinct UPDATE op — must read-check current orgId, bump version, and the projector must apply maxClaims on higher userVersion. Create-only closes the hijack vector in the meantime.

### 2026-12-17 — Task 6: capstone E2E + close-out

## Slice D — DONE (2026-12-17)

**Outcome:** the Org service + VOL projection complete the event-driven core. All three claim legs (ALLOC bundle, PLEDGE need, VOL volunteer) are now org-scoped and fully projected — the original "scope every resource" tenant-isolation finding is **fully closed**.

**Verification:** `cd services && ./mvnw test` → **46 tests, 17 classes, 0 failures.**
- Capstone `FullyProjectedClaimE2ETest`: approveUser→VOL, createBundle→ALLOC, postNeeds→PLEDGE, then claim with NOTHING hand-seeded → CLAIMED, remaining 25→15, VOL activeClaims 1.
- Cross-org volunteer → 403. Org registry writes create-only (hijack rejected).

**Files:** `services/org/**` (OrgKeys, Approve/RegisterPoint/RegisterShelter commands, OrgService + test); `RunsProjector` user overload + `RunsProjectorUserTest`; `FullyProjectedClaimE2ETest`; `common-java/.../UserEventPayload.java`; `amplify/stacks/org-service.ts`; spec + plan.

**Security closed this slice:** VOL org-scoping (final tenant finding); Org registry writes create-only.

**State of the system:** 4 services (Runs, Needs, Inventory, Org) + projector; 4 CDK tables; 46 tests. The claim engine is fully data-driven, tenant-isolated on all legs, idempotent/version-ordered projections.

**Still deferred:** real Streams→EventBridge→Lambda wiring; Cognito + post-confirmation trigger + API Gateway (the "make it callable" slice); re-approval/re-registration update ops (version bump + projector maxClaims update); point/shelter local-copy projections into Inventory/Needs; mid-route re-evaluation (matching/redirect slice); notifications/AppSync; AI services; PWA.

## Slice E — Matching + mid-route redirect

### 2026-12-17 — Task 1: Python scorer
- New Python lane `services/matching/` (pytest, stdlib only). `scorer.py`: `Weights`, `Candidate`, `score()` — deterministic formula per PRD §16.1 AI-2.
- Verified: `python -m pytest` → 6 passed.

### 2026-12-17 — Tasks 2+3: matching + explain (python)
- `explain.py` template; `matching.py` `rank`/`best_alternative`/`reevaluate`.
- Verified: `python -m pytest` → 12 passed (scorer 6, explain 1, matching 5).

### 2026-12-17 — Task 4: Java RedirectService
- `RedirectService.redirect(runId,newNeedId,qtyMin)`: atomic TransactWriteItems — release old PLEDGE, pledge new PLEDGE (cond OPEN AND remaining>=q AND orgId=:org), RUN→REDIRECTED + needId/GSI2 updated. Cross-org/no-room target → 409 REDIRECT_TARGET_UNAVAILABLE.
- Verified: RedirectServiceTest 3/3 green.

### 2026-12-17 — Task 5: contract + close-out

## Slice E — DONE (2026-12-17)

**Outcome:** deterministic ranked run suggestions + redirect selection (Python, per ADR-008) and the mid-route redirect re-pledge write (Java consistency core). First polyglot slice — Python lane stood up with pytest.

**Verification:** Python `cd services/matching && python -m pytest` → **12 passed**. Java `cd services && ./mvnw test` → **49 tests green**.

**Files:** `services/matching/` (scorer.py, matching.py, explain.py, tests, pytest.ini, README contract); `services/runs/.../RedirectService.java` + `RedirectServiceTest`.

**Cross-lane contract:** `reevaluate(...)` option `{run_id,new_need_id,qty}` → Java `RedirectService.redirect(runId,newNeedId,qtyMin)`. Documented in `services/matching/README.md`.

**Deferred:** on-NeedChanged auto-trigger + GSI2 run-finder + `RedirectSuggested` event; real Bedrock explanation; distance sourcing from Org geo (point/shelter projections); notifications; API; Parameter Store weights.

### 2026-12-17 — Security follow-up: RedirectService (automated review, HIGH+MEDIUM)
- Findings: unconditioned RUN write (TOCTOU/fail-open), partial-qty over-commitment, missing ownership/authorization.
- Fixed: redirect now takes `(actorId, actorOrgId, …)` and rejects anyone but the run's own volunteer in its org (403); RUN write conditioned on `state = :read AND needId = :old AND volunteerId = :actor AND version = :ver` with version bump; old-need release guarded by `pledged >= :q`; partial redirect rejected (400, split deferred) so sum(pledged)/run.qty stay consistent.
- Verified: RedirectServiceTest 6/6 (ownership 403, wrong-org 403, partial 400, move/cross-org/no-room).
- Deferred: coordinator-role override; split/partial redirect with run.qty update.

## Slice F — Stream publisher + event backbone

### 2026-12-17 — Task 1: EventJson + Jackson
- Added jackson-databind 2.18.2 to common-java; `EventJson.data(payload)` serializes a payload to the `lastEventData` JSON string. Reinstalled common-java.
- Verified: EventJsonTest 1/1 green.

### 2026-12-17 — Task 2: stream publisher (python)
- `services/stream-publisher/app.py`: pure `record_handler(record, sink, source, bus)` → EventBridge entry {Source, DetailType=lastEvent, Detail={eventId, occurredAt, orgId, data}}; skips writes without lastEvent. `handler` batches to put_events.
- Verified: `python -m pytest` → 3 passed (entry build, skip non-event, occurredAt fallback).

### 2026-12-17 — Task 3: Needs transactional-outbox emission (worked example)
- `postNeeds` now writes `lastEvent` (NeedPosted) + `lastEventData` (EventJson of the payload) on the same write that creates the need — the stream publisher forwards these.
- Verified: NeedsServiceTest 6/6 (postWritesOutboxFields asserts both fields).
- Follow-up (documented): identical emission on updateNeed/cancelNeed/confirmReceipt and in Inventory/Org/Runs mutations (mechanical; receipt also needs an expectedVersion to carry a monotonic event version).

### 2026-12-17 — Security follow-up: stream publisher (automated review, 3× MEDIUM)
- Fixed: (1) silent event loss → handler inspects FailedEntryCount and returns failed records' SequenceNumbers as `batchItemFailures` (poller retries only those); (2) poison batch → entries chunked to EventBridge's 10/call limit; (3) event spoofing → `DetailType` constrained to a server-side allowlist of known event names (unknown `lastEvent` dropped, never forwarded).
- Verified: publisher pytest 4 passed (added anti-spoof test). orgId still read from the item's authoritative attribute (set only by service code).

### 2026-12-17 — Task 4: ProjectionHandler (event -> projector)
- `ProjectionHandler.handle(detailType, detailJson)` parses the event `data` (the serialized payload) via Jackson and dispatches to `RunsProjector.apply` for Need/Bundle/User events; unknown type is a no-op. Closes the loop: event JSON -> projection.
- Verified: ProjectionHandlerTest 3/3 (NeedPosted -> PLEDGE, BundleCreated -> ALLOC, unknown no-op).

### 2026-12-17 — Task 5: CDK event backbone (not deployed)
- `amplify/stacks/events-stack.ts`: EventBridge bus (+archive), SQS DLQ, a Python stream-publisher Lambda per table with DynamoDB-stream sources (LATEST, batch 25, reportBatchItemFailures, onFailure→DLQ), and a rule routing `blanketrun.*` → Java projector Lambda. `tsc --noEmit` exit 0.
- Note: the CDK references `ProjectionLambda::handleRequest` — the thin EventBridge Lambda entrypoint wrapping `ProjectionHandler` lands with the deploy slice (same as API handler wrappers).

### 2026-12-17 — Security follow-up: DLQ encryption (automated review, MEDIUM)
- events-stack DLQ now `KMS_MANAGED` encryption at rest + `enforceSSL: true` (failed event payloads may carry orgId). `tsc` exit 0.

### 2026-12-17 — Task 6: contract + close-out

## Slice F — DONE (2026-12-17)

**Outcome:** the transactional-outbox event backbone is built and unit-tested — service write carries `lastEvent`/`lastEventData` → stream-publisher Lambda → EventBridge → `ProjectionHandler` → `RunsProjector`. The real deploy is the only missing piece (needs AWS).

**Verification:** Java `./mvnw test` → **57 green**; Python `stream-publisher` → **4**, `matching` → **12** (16 py). `amplify npx tsc --noEmit` → exit 0.

**Files:** `services/stream-publisher/` (app.py, tests, pytest.ini, README envelope contract); `common-java/.../EventJson.java` (+jackson); `needs/.../NeedsService` outbox on postNeeds; `runs/.../ProjectionHandler.java` + test; `amplify/stacks/events-stack.ts`.

**Security closed this slice:** publisher allowlist (anti-spoof) + chunking + partial-batch failures; DLQ encryption.

**Deferred:** live deploy; `ProjectionLambda` entrypoint; outbox emission on remaining Needs mutations + Inventory/Org/Runs (mechanical); EventBridge Pipes (ADR-015 keeps the Lambda); API/Cognito.

## Slice G — Forecast service (2026-12-17)
- Python `services/forecast/`: `heuristic.py` (cold-start demand), `regression.py` (stdlib OLS for history), `weather.py` (Open-Meteo URL+parser, live fetch deferred), `forecast.py` (`cold_night_card` → expected need vs stock gap).
- CDK `forecast-service.ts`: ForecastTable + nightly scheduler (15:30 UTC) → forecast Lambda. Not deployed.
- Verified: `python -m pytest` → 7 passed; `tsc --noEmit` exit 0.
- Deferred: live Open-Meteo fetch; model training/persistence; IMD cold-wave flag; ForecastUpdated → admin board.

## Slice H — Notifications (2026-12-17)
- Python `services/notification/`: `routing.py` (event→live channel: volunteer vs org board), `throttle.py` (G7 ≤3 push/volunteer/night). Pure, unit-tested.
- CDK `notification-service.ts`: NotifTable + Notification Lambda + EventBridge rule on user-facing detail-types. AppSync Events API construct absent in CDK 2.173.2 → wire via CfnApi/upgrade at deploy (noted). Not deployed.
- Verified: `python -m pytest` → 4 passed; `tsc --noEmit` exit 0.
- Deferred: AppSync Events API + SigV4 publish; Web Push/VAPID; live channel auth (onSubscribe).

## Slice I — AI Intake (2026-12-17)
- Python `services/ai-intake/intake.py`: `strip_pii` (phone mask before the model ever sees text), `apply_guardrails` (drop items whose evidence isn't in source = anti-hallucination G11, drop qty > 3×headcount), `parse(text, model_fn)` with an injected model → fully testable without Bedrock. Live `bedrock_model`/`handler` (Converse tool-use) are deferred wrappers.
- CDK `intake-service.ts`: IntakeTable + Intake Lambda + least-priv Bedrock IAM (India profile + both regional FM ARNs). Not deployed.
- Verified: `python -m pytest` → 5 passed; `tsc --noEmit` exit 0.
- Deferred: live Bedrock; 150-case eval harness in CI; aiTrace persistence; human-confirm UI.

## Slice J — API + Cognito + Lambda handlers (2026-12-17)
- common-java: `Auth` (JWT claims → sub/orgId/groups; identity from token never body, arch §11) + `Http` (proxy responses + RFC9457 problem+json) + aws-lambda-java-core/events. Tested (HttpAuthTest 4/4).
- runs: `ClaimLambda` — POST /runs/claims HTTP adapter over ClaimService (requireGroup VOLUNTEER, orgId/userId from JWT). Tested (ClaimLambdaTest 3/3: 201 / 403 non-volunteer / 409 BUNDLE_TAKEN).
- CDK `api-stack.ts`: Cognito user pool (email sign-in, TOTP optional, custom:orgId, 4 groups) + REST API + Cognito authorizer + /runs/claims route + SnapStart. Raw CDK (Amplify defineAuth is the deploy path). Not deployed.
- Verified: Java `./mvnw test` → 64 green; `tsc --noEmit` exit 0.
- Deferred: the other endpoints (needs/inventory/intake/match/redirect handlers — same adapter pattern), Amplify defineAuth wiring, real lease scheduler, WAF, DLT SMS.

### 2026-12-17 — Security follow-up: ai-intake guardrails (automated review, HIGH+3 MEDIUM)
- Fixed: empty-evidence now fails CLOSED (drop); grounding uses full-evidence containment (min len 3) not a 12-char prefix; quantity has an absolute ceiling (ABS_MAX_QTY=1000) applied even when headcount is unknown, plus qty>=1; PII strip broadened to separated phone digits and now masks emails too.
- Verified: ai-intake pytest 8 passed (added empty-evidence, absolute-cap, separated-phone/email tests).

## Slice K — PWA frontend (2026-12-17)
- React + Vite + TS PWA in `web/`: offline command `Outbox` (Dexie/IndexedDB) with idempotency keys, device-time-ordered replay, server-as-truth (ADR-006); `api.ts` (token + Idempotency-Key fetch); minimal volunteer UI (ranked runs, claim, offline-tolerant delivery confirm); vite-plugin-pwa (service worker + manifest + offline shell).
- Verified: `npx vitest run` → 5 passed (enqueue, ordered replay, applied/rejected, offline retention, double-flush idempotency). `npm run build` → PWA built, JS 78.8 KB gzip (< 300 KB NFR §18).
- Runs locally: `cd web && npm run dev` (mock sync; swap `makeApi()` for the deployed API).
- Deferred: Cognito/Amplify auth wiring, live API integration, AppSync live channel subscription, Background Sync API, real icons, full flows (pickup/redirect screens).

### 2026-12-17 — Security follow-up: Cognito client attribute write-scoping (automated review, CRITICAL)
- Finding: self-signup + a client able to write `custom:orgId`/`custom:status` would let a user set their own tenant → bypass all org scoping (the backend trusts orgId from the JWT).
- Fix (api-stack.ts): the web client `readAttributes` include orgId/status (token carries them) but `writeAttributes` are email-only. Tenant/approval attributes are set exclusively by the admin approval flow (AdminUpdateUserAttributes). `tsc` exit 0.

## Slice L — Reconciliation + CI (2026-12-17)
- `ReconciliationService.reconcile(now)` (impl-guide §16, guardrail G1): scans active runs, expires overdue CLAIMED leases via ExpireService (backstop for a missed Scheduler), flags any bundle with >1 active run. Returns {expired, integrityViolations}.
- CI: `amplify.yml` (backend Java+Python build/test + pipeline-deploy; frontend web build) and `.github/workflows/ci.yml` (java test, python matrix, web test+build, infra tsc — runs on PR + push to main).
- Verified: ReconciliationServiceTest 3/3 (expires overdue, leaves fresh, flags double-active); Java `./mvnw test` → 67 green.
- Deferred: wire reconciliation to a nightly Scheduler Lambda; emit IntegrityViolation CloudWatch metric + alarm (G1).

### 2026-12-18 — Security follow-up: reconciliation detect-before-remediate (automated review, MEDIUM)
- Finding: expiring an overdue lease mid-count could mask a real double-claim.
- Fix: two passes — pass 1 counts active runs per bundle from the scanned snapshot and flags >1 (detection); pass 2 expires overdue leases (remediation). Remediation never affects the violation count.
- Verified: ReconciliationServiceTest 3/3; Java suite 67 green.

## Slice M — Delhi pilot simulator (2026-12-18)
- `services/runs/src/test/.../sim/Simulator.java`: drives the REAL services (Org/Inventory/Needs/Claim/Expire/Reconciliation + projector) over embedded DynamoDB Local — seeds 10 points, 20 shelters (4 women / 4 family / 12 men), 40 volunteers; runs 7 nights of cold-curve demand with claim contention, no-shows, deliveries; measures North Star + guardrails. (Java, not the Python stub the impl-guide sketched, so it exercises the actual consistency core.)
- Result (seed 42): WVWD 240; double-claims 0 (G1); wasted-trip rate 3.7% (< 10% G6); fairness 0.93x (>= 0.9 G4).
- Verified: SimulatorTest asserts G1=0, WVWD>0, wasted<=10%; Java suite 68 green.
- Deferred: geo/distance + the Python matching scorer in the loop; richer demand model; CSV export.

## Slice N — Observability dashboard + analytics + deploy runbook (2026-12-18)
- Dashboard decision: AWS-native, not a custom app. CloudWatch for system health + guardrails; Athena for the North Star.
- `amplify/stacks/observability-stack.ts`: CloudWatch dashboard **BlanketRun-Guardrails** (claim p95, 5xx %, claim success/conflict, integrity, DLQ, alert latency) + alarms (G1/G13/G14/DLQ) → SNS. tsc clean. Not deployed.
- `analytics/athena/`: event-lake table DDL + `wvwd.sql` (North Star: received vs open need ≤48h) + `fairness.sql` (G4 underserved vs overall fill).
- `docs/DEPLOY-RUNBOOK.md`: ordered AWS deploy checklist (account → live) with the exact "mechanical bucket" gaps listed.
- Custom-metric emission (Powertools EMF) is the one runtime wiring the dashboard needs — documented as a deploy gap.

## Slice O — Outbox emission on create producers (2026-12-18)
- Transactional-outbox fields (`lastEvent`/`lastEventData`) now on every CREATE producer so all projections fire from the real stream on deploy: Inventory `createBundle` (BundleCreated), Org `approveUser` (UserApproved), `registerShelter` (ShelterRegistered — consumed by fairness.sql), `registerPoint` (CollectionPointRegistered). Stream-publisher allowlist extended with the two registry events.
- Verified: Inventory 6/6, Org 5/5, publisher 4/4; Java suite 70 green.
- Remaining mechanical (documented): outbox on the UPDATE mutations (needs update/cancel/receipt, inventory void/adjust) — they carry a monotonic version, so the cleanest form adds an expectedVersion to confirmReceipt; not done this slice to avoid churning the simulator/test signatures.

## Slice P — Outbox on update mutations (2026-12-18)
- `lastEvent`/`lastEventData` now rewritten on the UPDATE mutations so their stream records emit the correct event (not a stale create): Needs `updateNeed`→NeedChanged, `cancelNeed`→NeedCancelled; Inventory `voidBundle`→BundleVoided, `adjustBundle`→BundleAdjusted (all version = expectedVersion+1).
- Stream publisher hardened (security review): skips a record whose `lastEventData` equals the OldImage's — a non-event update can no longer re-emit a stale event. Test added.
- `confirmReceipt` deliberately NOT given outbox here: receipts are additive/concurrent, so they need per-event idempotency (a unique receipt eventId the projector dedupes on), not the monotonic version guard. Deferred with rationale — a real design item, not mechanical.
- Verified: Needs 6/6, Inventory 6/6, publisher 5/5; Java suite 70 green; simulator still passes.

## Slice Q — Core HTTP handlers (2026-12-18)
- Cloned the ClaimLambda adapter pattern across roles: `NeedsLambda` (POST /needs, SHELTER), `InventoryLambda` (POST bundles, LEAD), `RedirectLambda` (POST /runs/{runId}/redirect, VOLUNTEER). Each: JWT claims → orgId/actor (never body), role gate, service call, ApiError → problem+json.
- Verified: NeedsLambdaTest, InventoryLambdaTest, RedirectLambdaTest (201 + 403 per role); Java suite 76 green.
- Remaining handlers (same clone, lower value): runs pickup/delivery/release/mine, intake parse, match suggestions. API-stack currently routes only /runs/claims; add routes + these at deploy.

## Slice R — Run lifecycle (pickup / deliver / release) (2026-12-18)
- Completed the run state machine (PRD §14.2, US-33/34/35): `PickupService` (CLAIMED→PICKED_UP), `DeliveryService` (PICKED_UP→DELIVERED, ALLOC→DONE, volunteer freed; owner-authorized), `ReleaseService` (CLAIMED→RELEASED, bundle+pledge restored; owner-authorized). All emit outbox events (RunPickedUp/Delivered/Released).
- Verified: RunLifecycleTest 5/5 (full lifecycle + non-owner 403 on deliver/release + pickup-state guard); Java suite 81 green.

### 2026-12-18 — Security follow-up: handler validation + IDOR note (automated review, 2 HIGH + 2 MEDIUM)
- Input validation added to NeedsLambda/InventoryLambda: itemType enum, urgency enum, qty/requested in [1,1000], non-empty bounded lines → 400 on bad input (closes the MEDIUM findings).
- HIGH cross-tenant IDOR (body shelterId/pointId could reference another org): mitigated now (orgId stamped from the token, so nothing cross-org is claimable); full ownership check requires the Needs/Inventory shelter/point **local-copy projection** — documented as that slice's acceptance criterion.

## Slice S — Registry projections + IDOR close (2026-12-18)
- Needs/Inventory now keep a local registry copy (arch §3): `NeedsService.applyShelterRegistered` + `shelterOrg`; `InventoryService.applyPointRegistered` + `pointInfo` (projected from Org's ShelterRegistered/CollectionPointRegistered on deploy).
- HIGH IDOR CLOSED: `NeedsLambda`/`InventoryLambda` verify the shelterId/pointId exists in the caller's org (403 cross-org, 404 unknown); bundle pointCode now taken from the authoritative stored record, not the body.
- Security follow-up: `PickupService.pickup(actorOrgId, runId)` now org-scoped (condition `orgId = :org`); pickup-code verification still deferred (plaintext code not yet surfaced by ClaimService).
- Verified: Needs 9, Inventory 9 (incl. cross-org 403 / unknown 404 / bad-input 400), run lifecycle 5; Java suite 86 green.
- Remaining: ProjectionHandler dispatch of ShelterRegistered/CollectionPointRegistered into Needs/Inventory projectors (deploy wiring); pickup-code delivery + verification.

## Slice T — Run-lifecycle HTTP handlers (2026-12-18)
- `PickupLambda` / `DeliveryLambda` / `ReleaseLambda` over the Slice-R services; shared `Handlers.pathRunId`. Role gates: pickup allows LEAD or VOLUNTEER; delivery/release VOLUNTEER (owner-authorized).
- Security follow-up: `PickupService.pickup(actorId, actorOrgId, isLead, runId)` — a non-lead can only pick up their OWN run (`volunteerId = :actor`), a LEAD any run in their org; org condition always. `Auth` gains `hasGroup`/`requireAnyGroup`.
- Verified: LifecycleHandlersTest 3/3 (pickup→deliver, release, non-role 403); Java suite 89 green.
- The volunteer flow is now callable end-to-end over HTTP: claim → pickup → deliver (and release / redirect).

### 2026-12-18 — Security follow-up: pickup LEAD-only until code verification (automated review, MEDIUM)
- Finding: a volunteer self-confirming pickup over the API bypasses the physical-handover check (the pickup code).
- Fix: `PickupLambda` restricted to LEAD (the lead confirms handover at the point). `PickupService` keeps the volunteer+code-capable logic for when pickup-code delivery lands. Tests updated (pickup via LEAD; volunteer → 403).

## Rectification pass — P0 bug fixes (2026-12-18)
Audited RECTIFICATION-SPEC.md against code (docs/RECTIFICATION-AUDIT.md), then fixed the actionable P0s:
- P0-1: ClaimService/ExpireService/RedirectService emit `lastEventData` (+version); publisher skips payload-less records (no KeyError / DLQ poison). 
- P0-3: RunsProjector.received releases `pledged` so `remaining = requested − pledged − received` stays exact (was double-subtracting → negative).
- P0-4: DeliveryService accepts REDIRECTED; RedirectService requires PICKED_UP (no CLAIMED→REDIRECTED→DELIVERED pickup bypass); ReconciliationService counts REDIRECTED + flags PLEDGE arithmetic drift.
- P0-5: getStock counts only AT_POINT bundles.
- P0-8: publisher carries cityId; wvwd.sql excludes receipts after NeedCancelled.
- P0-9: Simulator drives full claim→pickup→deliver→confirmReceipt lifecycle.
- Frontend: Outbox.flush() pulls server state before replay (architecture §8).
- NOT changed: P0-2 data.orgId null (envelope orgId is authoritative; cosmetic) + confirmReceipt outbox (deferred, needs per-event id); P0-6/7, GSI-for-queries, P1/P2 (deploy/feature work).
- Verified: Java 92, publisher 6, web 6 — all green.

### 2026-12-18 — Security follow-up: receipt projection CAS + negative-pledge guards (automated review, 2 MEDIUM)
- `RunsProjector.received`: read-then-write replaced with compare-and-set (condition on read pledged/received/remaining + needVersion idempotency check + bounded retry) — TOCTOU-safe, never silently drops a non-stale event.
- `ExpireService`/`ReleaseService` pledge release guarded `pledged >= :q` (never negative; RedirectService already had it).
- `ReconciliationService` also flags negative `pledged`/`remaining`.
- Deferred (documented): per-run receipt attribution (release the specific run's pledge) needs the confirmReceipt outbox with a receipt eventId/runId — tied to the deferred receipt-event wiring.
- Verified: Java 92 green.

## Re-audit pass (2026-12-18)
Fixed the actionable new findings from the post-8856e37 re-audit:
- occurredAt: Pickup/Delivery/Release/Expire/Redirect now set `updatedAt` on the RUN write, so Run* events emit the real event time (not claim time) — fixes audit timestamps + AlertLatencyMs (G16).
- DeliveryService: VOL leg guarded `activeClaims >= :one` (never negative); 409 message corrected to "PICKED_UP or REDIRECTED".
- Verified: Java 92 green.

Acknowledged, NOT changed this pass (justified):
- cityId null on non-Needs items: carrying cityId on RUN/BUNDLE/USER/POINT/SHELTER requires plumbing `custom:cityId` from the JWT through every command (Auth doesn't extract it yet). Cross-cutting; Athena `cityId` is nullable. Grouped with the API/command work.
- Walk-in receipt while CLAIMED lowering aggregate `pledged` → a later expire/release (`pledged >= :q`) could cancel and strand the run: real, but tied to the deferred per-run receipt attribution (confirmReceipt eventId outbox). Not triggered today (confirmReceipt emits no NeedReceived).
- received() 4-retry silent drop / out-of-order needVersion skip: same deferral (per-event eventId); per-item Stream ordering makes it non-issue in the wired path.
- Simulator mid-route NeedChanged + redirect: test-realism enhancement, not a correctness bug.

## cityId plumbing (2026-12-18)
- `custom:cityId` now flows from the JWT through the whole command layer: `Auth.cityId(claims)` (default "del") → handlers → commands → items.
- Commands gained a `cityId` field with a backward-compatible auxiliary constructor (defaults "del"), so all ~38 existing call sites compile unchanged; only the handlers (Claim/Inventory/Needs) set the real token city.
- Persisted on RUN/BUNDLE/USER/POINT/SHELTER items (top-level attr the publisher envelope reads) + added to CollectionPointRegistered/ShelterRegistered event data. Every event family now carries cityId, not just Needs.
- Verified: Java 93 (+cityId persistence test), publisher 7 (+cityId forward test) green.

## Deploy wiring — Slice U: foundation (2026-12-18)
- `ProjectionLambda` (runs): EventBridge target that unwraps `{detail-type, detail}` → `ProjectionHandler.handle`. Unit-tested against embedded DynamoDB Local.
- `forecast.handler` (nightly: Open-Meteo → ForecastTable → ForecastUpdated) and `notification/app.py` (route + throttle + AppSync SigV4 publish) entrypoints added — live parts `# pragma: no cover`, pure logic still unit-tested.
- `requirements.txt` for all 5 Python services (boto3 is runtime-provided; notification adds pywebpush).
- `events-stack.ts` fixes: per-env bus name (`blanketrun-<addr>`), `RUNS_TABLE` env + `grantReadWriteData` on the projector (was missing), `ProjectionLambda` handler now exists.
- Verified: Java 94 (ProjectionLambdaTest), notification 4; `tsc --noEmit` exit 0. NOT deployed (needs AWS).
- Next: backend.ts assembly + auth/resource.ts (needs @aws-amplify/backend), api-stack remaining routes + live aliases, AppSync/Scheduler/Firehose/SSM stacks, observability email+EMF.

## Deploy wiring — Slice V: backend assembly (2026-12-18)
- `amplify/auth/resource.ts`: Cognito `defineAuth` (email, 4 groups, custom:orgId/cityId/status, optional TOTP).
- `amplify/backend.ts`: full Amplify Gen 2 assembly — DataStack (7 tables), ApiStack (REST + Cognito authorizer + claim route), EventsStack (streams→publisher→bus→projector + notifications), JobsStack (forecast schedule + intake), ObservabilityStack (dashboard + alarms), `addOutput({apiUrl})`.
- Bumped `aws-cdk-lib` 2.173.2 → 2.189.1 (Amplify peer requirement; also unblocks the AppSync `EventApi` construct for a follow-up). Added `@aws-amplify/backend` + `backend-cli`; `"type": "module"`; tsconfig → ESNext/bundler.
- Verified: `npx tsc --noEmit` exit 0 across backend.ts + auth + all stacks (against real Amplify + CDK 2.189). NOT synthesized/deployed (needs AWS account + `ampx sandbox` bootstrap).
- Remaining deploy work: api-stack remaining routes + live aliases + idempotency/scheduler wiring; real AppSync EventApi (now available); Scheduler LeaseGroup; Firehose→S3 + Athena flatten; SSM params; observability email subscription + EMF metric emission.

### 2026-12-18 — Security follow-up: Amplify auth hardening (automated review, HIGH + 2 MEDIUM)
- HIGH tenant tampering (reopened on the Amplify path): `backend.ts` now sets `cfnUserPoolClient.writeAttributes = ['email']` so the app client cannot write custom:orgId/cityId/status (only the admin flow sets them). auth/resource.ts comment corrected.
- MEDIUM approval ignored: added `Auth.requireApproved(claims)` (403 NOT_APPROVED unless custom:status == APPROVED), wired into all 7 HTTP handlers. Tests gated with APPROVED; unapproved→403 proof tests added (ClaimLambda + HttpAuthTest).
- MEDIUM ADMIN MFA: comment corrected — enforcement is DEFERRED to a pre-token-generation trigger (REQUIRED mode rejected: would force MFA on volunteers). Don't ship ADMIN routes before it.
- Verified: Java 96, tsc 0.

## Deploy wiring — Slices W/X/Y (2026-12-19)

### Slice W — fat-jar packaging + full API routes
- `maven-shade-plugin` centralized in parent `pluginManagement` (ServicesResourceTransformer to merge AWS SDK v2 `META-INF/services`); activated in runs/needs/inventory/org. Produces ~16 MB deployable jars (`<module>-1.0.0.jar`) with deps bundled. org has no Lambda but is shaded harmlessly.
- `api-stack.ts` `buildApi` rewritten: a `javaFn` helper (JAVA_21, ARM64, SnapStart ON_PUBLISHED_VERSIONS) returns `{fn, alias}`; every integration points at the `live` alias so SnapStart actually applies. Routes wired: POST /runs/claims, /runs/{runId}/{pickup,delivery,redirect,release}, /needs, /bundles. `buildApi` now also takes needsTable + inventoryTable.
- Verified: `./mvnw -DskipTests package` builds all fat jars (AWS SDK bundled); `tsc --noEmit` 0.

### Slice X — lease-expiry scheduler (closes the NoopLeaseScheduler gap)
- `EventBridgeLeaseScheduler` (real `LeaseScheduler`): one-time, self-deleting (`ActionAfterCompletion.DELETE`) schedule named `expire-<runId>` (idempotent; ConflictException swallowed), UTC `at()` expression, targets ExpireFn alias with `{"runId":...}`. TDD: EventBridgeLeaseSchedulerTest (2).
- `ExpireLambda`: EventBridge Scheduler target over ExpireService. `ClaimLambda` now env-selects the real scheduler (SCHEDULE_GROUP/EXPIRE_FN_ARN/SCHEDULER_ROLE_ARN) else Noop.
- CDK: ExpireFn + alias, CfnScheduleGroup `blanketrun-leases-<addr>`, scheduler role (assumed by scheduler.amazonaws.com, invoke on expire alias), ClaimFn granted scheduler:CreateSchedule + scoped iam:PassRole. Added `software.amazon.awssdk:scheduler`.
- Security (review finding 1, MEDIUM fail-open): ExpireService no longer swallows all TransactionCanceledException — returns no-op false ONLY when reasons[0] (RUN-state) is ConditionalCheckFailed; rethrows TransactionConflict/throttling so the async ExpireFn retries. ExpireFn gets an SQS DLQ backstop.

### Slice Y — reconciliation backstop + fixes
- `ReconciliationLambda` on a 5-min `events.Rule` — expires overdue leases a missed schedule left behind; logs INTEGRITY_VIOLATION + RECONCILE_EXPIRE_FAILED for alarms.
- Security (review, unhandled-exception-control-bypass): `reconcile()` isolates per-run expiry failures (catch DynamoDbException → Report.failed, continue) so one inconsistent run can't abort the sweep. Report gains `failed`. Test: inconsistent run + healthy overdue run → expired=1 failed=1.
- Security (review, fail-open-ineffective-control): moved ExpireFn `configureAsyncInvoke`/DLQ from `.fn` ($LATEST) to `.alias` (`live`, the invoked qualifier).
- Verified: ReconciliationLambdaTest (3) + ReconciliationServiceTest (4) + ExpireServiceTest (1) green; tsc 0.
- Still NOT deployed (needs AWS). Remaining: real AppSync EventApi, Firehose→S3 + Athena flatten, SSM params, observability email sub + EMF metrics, ADMIN-MFA pre-token trigger, confirmReceipt eventId outbox, GSIs-for-queries, pickup-code delivery/verification, Extend/Return services, PWA build-out.

## Deploy wiring — Slices Z/AA/AB (2026-12-19, cont.)

### Slice Z — observability gaps closed
- `Emf` helper (common-java): EMF-to-stdout metric emitter (no metrics SDK dep). ClaimLambda emits ClaimSucceeded/ClaimConflict(409); ReconciliationLambda emits IntegrityViolation each cycle — dashboard + G1 alarm now have a real source. TDD: EmfTest (2).
- observability-stack: `alarmEmail` was accepted but never subscribed (alarms fired into the void) → now `topic.addSubscription(EmailSubscription)`. Added ExpireDlq depth alarm + widget; `buildApi` returns `expireDlq`, backend passes it.

### Slice AA — read-path part 1 (API was write-only)
- `GET /runs/{runId}` (RunQueryService + RunGetLambda, read-only grant): safe-field projection (no pickupCodeHash/outbox/GSI); org-scoped → cross-tenant = 404.
- Security (review, intra-org IDOR): object-level authz — a volunteer reads only runs where volunteerId == sub; LEAD/ADMIN read any in-org. Tests: non-owner → 404, privileged → ok.
- `GET /needs?shelterId` (NeedsQueryService + NeedsGetLambda): base-table PK query, shelter-org IDOR guard, safe projection. Per-shelter authz deferred pending a shelterId JWT claim.

### Slice AB — read-path part 2: available-bundles board
- `GET /bundles` via a sparse GSI3 on RunsTable ALLOC# (GSI3PK=AVAIL#<org>, GSI3SK=bundleId) present only while AVAILABLE: projector sets at BundleCreated; claim REMOVEs atomically; expire/release restore; void REMOVEs. Board = ALLOC# status truth, perfectly consistent with the claim path.
- BundleBoardQueryService + BundleBoardLambda (runs module, read-only). LocalDynamo now builds GSI3. TDD: BundleBoardQueryServiceTest (4) — org-scope, claim-removes, expire/release-restore, void-removes.
- Read endpoints: GET /runs/{runId}, GET /needs, GET /bundles. Still NOT deployed (needs AWS).
- Remaining: AppSync EventApi (live push), Firehose→S3+Athena, SSM params, ADMIN-MFA pre-token trigger, confirmReceipt eventId outbox, pickup-code delivery/verification, Extend/Return services, PWA build-out (now unblocked by read-path).
