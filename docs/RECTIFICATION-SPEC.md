# Blanket Run — Code-to-Docs Audit & Rectification Specification

> **Purpose:** Hand-off document for a coding agent to verify, rectify, and wire the `Blanket_Run` repository so that it matches the product and technical specifications in `01-product-strategy.md` (PRD), `02-architecture.md`, `03-aws-implementation-guide.md`, `04-decision-log.md` (ADRs 001–015), and `docs/DEPLOY-RUNBOOK.md`.
>
> **Audit date:** 2026-12-18 (read-only audit; no application code was modified when creating this spec).

---

## Agent Instructions (Read Before Editing)

1. **Verify each finding first** by reading the referenced file and line range before applying changes.
2. **Fix in priority order (P0 -> P1 -> P2):** fix local state-machine, outbox, and math bugs (P0) before wiring Lambdas/CDK (P1) and frontend/analytics (P2).
3. **Preserve existing invariants:** never weaken conditional DynamoDB transactions (`ClaimService`, `ExpireService`, `RedirectService`, `ReleaseService`, `DeliveryService`), org-scoping from JWT claims (`Auth.java`), or fail-closed AI guardrails (`intake.py`).
4. **Add regression tests for every P0 fix** (embedded DynamoDB Local in Java, `pytest` in Python, `vitest` in `web/`).
5. **Run the full verification suite** at the bottom after each milestone.

---

## Part 1 — P0: Bugs & Direct Contradictions in Existing Code

### P0-1: `ClaimService` writes `lastEvent` without `lastEventData` (crashes `stream-publisher`)
- **Files:**
  - `services/runs/src/main/java/org/blanketrun/runs/ClaimService.java` (line 85)
  - `services/runs/src/main/java/org/blanketrun/runs/ExpireService.java` (lines 22–28)
  - `services/runs/src/main/java/org/blanketrun/runs/RedirectService.java` (lines 59–69)
  - `services/stream-publisher/app.py` (lines 37–54)
- **What is wrong:**
  - `ClaimService.claim()` puts `"lastEvent", s("RunClaimed")` on `RUN#<runId>` **without** `"lastEventData"`.
  - `stream-publisher/app.py` checks `if "lastEvent" not in img: return`, then unconditionally executes `json.loads(_v(img["lastEventData"]))` (line 53). Every `RunClaimed` stream record will throw `KeyError: 'lastEventData'` and poison the DynamoDB Stream batch into the DLQ.
  - `ExpireService.expire()` and `RedirectService.redirect()` do not write `lastEvent` / `lastEventData` (`RunExpired` / `RunRedirected`) at all.
- **Required fix:**
  1. In `ClaimService.claim()`, write `lastEventData` serialized via `EventJson.data(...)` containing `runId`, `bundleId`, `needId`, `volunteerId`, `qty`, `leaseExpiresAt`, `orgId` (and `updatedAt`/`createdAt`).
  2. In `ExpireService.expire()`, write `lastEvent = "RunExpired"`, `lastEventData = EventJson.data(...)`, `updatedAt`, and `version = version + 1`.
  3. In `RedirectService.redirect()`, write `lastEvent = "RunRedirected"`, `lastEventData = EventJson.data(...)`, and `updatedAt`.
  4. In `services/stream-publisher/app.py`, guard `if "lastEventData" not in img` (skip or log cleanly instead of crashing the entire batch).
- **Test to add:** Assert `lastEvent` and valid JSON `lastEventData` exist after `ClaimService.claim`, `ExpireService.expire`, and `RedirectService.redirect`, and feed the resulting DynamoDB item image into `stream-publisher/app.py`'s `record_handler`.

---

### P0-2: `InventoryService` & `NeedsService` write `null` fields in `lastEventData`, and `confirmReceipt` emits no outbox event
- **Files:**
  - `services/inventory/src/main/java/org/blanketrun/inventory/InventoryService.java` (lines 64–86)
  - `services/needs/src/main/java/org/blanketrun/needs/NeedsService.java` (lines 58–98)
- **What is wrong:**
  - `InventoryService.voidBundle()` and `adjustBundle()` build `pre = new BundleEventPayload(..., null, pointId, ...)` with `orgId = null` (and `qtyTotal = 0` for `voidBundle`) *before* `applyVersioned` fetches `ALL_NEW`. Thus `lastEventData` stored in DynamoDB and sent to EventBridge has `"orgId": null`.
  - `NeedsService.updateNeed()` and `cancelNeed()` likewise build `pre = new NeedEventPayload(..., null, null, ...)` with `orgId = null` and `itemType = null`.
  - `NeedsService.confirmReceipt()` updates `received` and `version`, but writes **no** `lastEvent` / `lastEventData` (`NeedReceived`). Both `analytics/athena/wvwd.sql` and `analytics/athena/fairness.sql` query `WHERE detailType = 'NeedReceived'`, and `RunsProjector` relies on `NeedReceived` in production.
- **Required fix:**
  1. Ensure `orgId` (and `itemType` / `qtyTotal`) are populated in `lastEventData` before writing—either by reading the item first (or accepting `orgId` + `itemType` from the validated caller/command) or writing an outbox record atomically.
  2. In `NeedsService.confirmReceipt()`, write `lastEvent = NeedEventPayload.RECEIVED` and `lastEventData` including a unique `eventId` (ULID/UUID) per receipt so concurrent additive receipts can be deduplicated idempotently by `RunsProjector`.
- **Test to add:** Assert `lastEventData` in DynamoDB has non-null `orgId` (and `itemType` / `qtyTotal`) for `voidBundle`, `adjustBundle`, `updateNeed`, `cancelNeed`, and `NeedReceived` for `confirmReceipt`.

---

### P0-3: Double-subtraction bug on `PLEDGE.remaining` in `RunsProjector.received()`
- **Files:**
  - `services/runs/src/main/java/org/blanketrun/runs/ClaimService.java` (lines 61–67)
  - `services/runs/src/main/java/org/blanketrun/runs/DeliveryService.java` (lines 17–51)
  - `services/runs/src/main/java/org/blanketrun/runs/RunsProjector.java` (lines 118–122)
- **What is wrong:**
  - `ClaimService.claim()` executes `SET pledged = pledged + :q, remaining = remaining - :q`.
  - `RunsProjector.received()` executes `SET received = received + :d, remaining = remaining - :d` **without** decrementing `pledged`.
  - For a need with `requested = 10`, after claiming `10` (`pledged=10, remaining=0`) and confirming receipt of `10` (`received=10`), `remaining` becomes `-10` instead of `0` (`requested - pledged - received`), and `pledged` stays `10` forever.
- **Required fix:**
  - Align the `RunDelivered` vs `NeedReceived` contract across `DeliveryService`, `NeedsService`, and `RunsProjector`:
    - When a shelter confirms receipt for a claimed delivery (or `DeliveryService` delivers a pledged run), decrement `pledged` by the delivered pledged amount while incrementing `received`, so `remaining = requested - pledged - received` stays exact.
    - If walk-in (unpledged) receipts are supported, only the unpledged portion (`max(0, d - pledged)` or explicitly unpledged receipt) should reduce `remaining`.
    - Add `conditionExpression` / idempotency dedupe by `eventId` (not `needVersion < :v` alone if multiple receipts arrive) for `NeedReceived`.
- **Test to add:** E2E test: `postNeeds(10)` -> `claim(10)` -> `pickup` -> `deliver` -> `confirmReceipt(10)` -> assert `pledged == 0`, `received == 10`, `remaining == 0`.

---

### P0-4: `DeliveryService` rejects `REDIRECTED` runs; `ReconciliationService` & `RedirectService` gaps
- **Files:**
  - `services/runs/src/main/java/org/blanketrun/runs/DeliveryService.java` (lines 30–40)
  - `services/runs/src/main/java/org/blanketrun/runs/RedirectService.java` (lines 25–39, 61)
  - `services/runs/src/main/java/org/blanketrun/runs/ReconciliationService.java` (lines 29–49)
- **What is wrong:**
  1. PRD §14.2 state machine defines `PICKED_UP --> REDIRECTED --> DELIVERED`. `DeliveryService.deliver()` checks `.conditionExpression("#st = :picked")` (`"PICKED_UP"` only), so any run transitioned to `"REDIRECTED"` by `RedirectService` fails delivery with `409 NOT_DELIVERABLE`.
  2. `RedirectService.redirect()` allows redirecting from `"CLAIMED"` (before pickup) as well as `"PICKED_UP"`, and throws `400 PARTIAL_REDIRECT_UNSUPPORTED` if `0 < qtyMin < runQty` (PRD §13.3/§14.3/US-35 require split/partial redirect: deliver `qtyMin` to original shelter + redirect remainder or create split run).
  3. `ReconciliationService.reconcile()` counts active runs only for `"CLAIMED"` and `"PICKED_UP"` (missing `"REDIRECTED"`), and does **not** check the `remaining == requested - activePledges - received` invariant required by `02-architecture.md §6.5`.
- **Required fix:**
  1. In `DeliveryService.deliver()`, allow `#st IN (:picked, :redirected)`.
  2. Verify whether `RedirectService` should require `"PICKED_UP"` (or preserve a `pickedUp` flag if pre-pickup redirect is allowed, so `CLAIMED -> REDIRECTED -> DELIVERED` cannot bypass pickup). Implement split/partial redirect if `qtyMin < runQty` (or document/implement the split run model).
  3. In `ReconciliationService.reconcile()`, include `"REDIRECTED"` in active-run bundle checks and add the `PLEDGE` `remaining` arithmetic check (`requested - sum(active run qtys for needId) - received == remaining`), reporting mismatches in `integrityViolations`.
- **Test to add:** `RunLifecycleTest` covering `claim -> pickup -> redirect -> deliver`, plus `ReconciliationServiceTest` verifying `REDIRECTED` double-claim detection and `PLEDGE.remaining` drift detection.

---

### P0-5: Missing / stale GSI keys and stock-status filter bug
- **Files:**
  - `services/runs/src/main/java/org/blanketrun/runs/PickupService.java` (line 25)
  - `services/runs/src/main/java/org/blanketrun/runs/DeliveryService.java` (line 29)
  - `services/runs/src/main/java/org/blanketrun/runs/ReleaseService.java` (line 29)
  - `services/runs/src/main/java/org/blanketrun/runs/ExpireService.java` (line 24)
  - `services/runs/src/main/java/org/blanketrun/runs/RedirectService.java` (line 61)
  - `services/runs/src/main/java/org/blanketrun/runs/RunsProjector.java` (lines 62–71)
  - `services/runs/src/main/java/org/blanketrun/runs/ClaimService.java` (lines 53–60)
  - `services/needs/src/main/java/org/blanketrun/needs/NeedsService.java` (lines 41–52)
  - `services/inventory/src/main/java/org/blanketrun/inventory/InventoryService.java` (lines 52–59, 94–96)
- **What is wrong:**
  1. All 5 run lifecycle services update `state` (and some update `GSI2SK`), **none** update `GSI1SK` (`<state>#<createdAt>` per `02-architecture.md §5.3`). `GSI1SK` stays `"CLAIMED#<createdAt>"` permanently.
  2. `RunsProjector.bundleCreated()` does not set sparse `GSI3PK` (`orgId#cityId#geohash5`) or `GSI3SK` (`AVAILABLE#createdAt`), `ClaimService` does not `REMOVE GSI3PK, GSI3SK`, and `ExpireService`/`ReleaseService` do not restore `GSI3PK`/`GSI3SK`.
  3. `NeedsService.postNeeds()` does not set `GSI1PK` (`orgId#cityId#OPEN`), `GSI1SK` (`urgency#validUntil`), `validUntil`, `lastConfirmedAt`, or `expireAt` (needed for `ListOpenNeeds` and `02-architecture.md §5.2`). `updateNeed` / `cancelNeed` should also update `GSI1PK` / `GSI1SK` / `expireAt` when status changes.
  4. `InventoryService.createBundle()` does not set `GSI1PK` (`orgId#cityId`) / `GSI1SK` (`createdAt`).
  5. `InventoryService.getStock()` (line 95) skips only `"VOID"`, **not** `"IN_TRANSIT"` or `"DELIVERED"`. Once `OnRunPickedUp` updates `physicalStatus`, picked-up/delivered bundles would still be counted as available stock.
- **Required fix:** Update `GSI1SK` on every run state transition; populate/remove/restore sparse `GSI3` on `ALLOC#`; populate/maintain `GSI1` + `validUntil`/`expireAt` on `NeedsTable` and `GSI1` on `InventoryTable`; change `InventoryService.getStock()` to count only `"AT_POINT"` bundles (or maintain `STOCK#<itemType>`).

---

### P0-6: `PickupCode` plaintext is generated, hashed, and thrown away (`US-34`)
- **Files:**
  - `services/runs/src/main/java/org/blanketrun/runs/ClaimService.java` (lines 81, 96)
  - `services/runs/src/main/java/org/blanketrun/runs/ClaimResult.java`
  - `services/runs/src/main/java/org/blanketrun/runs/PickupService.java` (line 20)
- **What is wrong:** `ClaimService` hashes `PickupCode.generate()` and saves `pickupCodeHash`, but never returns the plaintext 4-digit code to the volunteer (so neither the volunteer nor the collection lead can know it), and `PickupService.pickup(actorOrgId, runId)` does not accept or verify the code against `pickupCodeHash` (nor enforce per-run attempt lockout as noted in `PickupCode.java`).
- **Required fix:** Return `pickupCode` in `ClaimResult` (and store/retrieve safely for `GET /runs/mine` for the owning volunteer only), add `pickupCode` parameter + `PickupCode.matches(...)` validation + failed-attempt counter/lockout in `PickupService.pickup(...)`.

---

### P0-7: `AI Intake` (`intake.py`) omits system prompt, `audience`, `notes`, `IntakeTable`, `aiTrace`, and eval set
- **Files:**
  - `services/ai-intake/intake.py` (lines 49–81)
  - Missing: `services/ai-intake/evals/cases.jsonl`, `services/ai-intake/evals/test_eval.py`, `services/ai-intake/requirements.txt`
- **What is wrong (vs `03-aws-implementation-guide.md §12`, `02-architecture.md §9`, `01-product-strategy.md §16.1/§16.3`):**
  1. `bedrock_model()` sends no `system` prompt to `brt.converse(...)` (missing the Hindi/Hinglish glossary: `kambal/razai -> BLANKET`, `chatai/gadda -> MAT`, `ladies/mahila -> ADULT_FEMALE`, `bachche -> CHILD`, `aaj raat -> TONIGHT`, and evidence rules).
  2. `schema` omits `audience` (`ADULT_MALE`, `ADULT_FEMALE`, `CHILD`, `ANY`) and `notes`.
  3. `handler()` does not check Cognito role (`SHELTER` / `ADMIN`), does not read `/blanketrun/ai/modelId` from SSM Parameter Store, does not compute/return `aiTrace` (`modelId, promptVersion, inputHash, latencyMs, tokensIn, tokensOut, confidence`), and does not write the draft + `aiTrace` to `INTAKE_TABLE` with a 30-day TTL (`expireAt`).
  4. The 150-case eval set (`50 Hindi, 50 Hinglish, 50 English`) and `pytest -m eval` test (`F1 >= 0.90`) are missing.
- **Required fix:** Add the `SYSTEM` prompt, `audience`/`notes` schema fields, `IntakeTable` persistence with 30-day `expireAt`, `aiTrace` payload, auth check, and `evals/cases.jsonl` + `test_eval.py`.

---

### P0-8: `Athena` table schema vs `stream-publisher` mismatch & `wvwd.sql` open-need check
- **Files:**
  - `analytics/athena/00-create-table.sql` (lines 3–10)
  - `analytics/athena/wvwd.sql` (lines 1–26)
  - `services/stream-publisher/app.py` (lines 48–60)
- **What is wrong:**
  1. `00-create-table.sql` defines flat Parquet columns `eventId, detailType, source, occurredAt, orgId, cityId, data`. `stream-publisher/app.py` does not include `cityId` in the event `detail`, and EventBridge sends nested `{source, detail-type, detail: {...}}` to Firehose—so Firehose needs a record transformation (or dynamic mapping) to flatten into those Parquet columns, and `stream-publisher` must include `cityId`.
  2. `wvwd.sql` joins `NeedReceived` to `NeedPosted` within 48h, but does not exclude `NeedReceived` events occurring after `NeedCancelled` (PRD §9.1: *"against an open need"*).
- **Required fix:** Propagate `cityId` on domain items/events and in `stream-publisher/app.py`, wire Firehose record transformation to match `00-create-table.sql`, and exclude cancelled/closed needs in `wvwd.sql`.

---

### P0-9: `Simulator.java` bypasses `PickupService` and `DeliveryService` and omits mid-route changes
- **File:** `services/runs/src/test/java/org/blanketrun/runs/sim/Simulator.java` (lines 110–125)
- **What is wrong:** Calls `needs.confirmReceipt(...)` directly on `CLAIMED` runs without calling `PickupService.pickup` or `DeliveryService.deliver`. As a result, runs remain `CLAIMED`, `activeClaims` is never decremented, and mid-route need changes/redirects (`03 §17`) are never tested in the simulation.
- **Required fix:** Drive full `claim -> pickup -> (optional NeedChanged + redirect) -> deliver -> confirmReceipt` in `Simulator.run()`.

---

## Part 2 — P1: Unwired / Missing Infrastructure & CDK (`amplify/`)

1. **Amplify Gen 2 entrypoint missing:**
   - `amplify.yml` runs `npx ampx pipeline-deploy --branch $AWS_BRANCH --app-id $AWS_APP_ID`, but **neither `amplify/backend.ts` nor `amplify/auth/resource.ts` exists**, and `amplify/package.json` lacks `@aws-amplify/backend` and `@aws-amplify/backend-cli`.
   - Fix: Create `amplify/auth/resource.ts` (`03 §4`), `amplify/backend.ts` (`03 §7.4` assembling all stacks and `backend.addOutput({ custom: { apiUrl, events } })`), and add `@aws-amplify/backend` / `@aws-amplify/backend-cli` to `amplify/package.json`.
2. **`amplify.yml` Python packaging missing:**
   - `amplify.yml` runs `pytest` for Python services, but does **not** install dependencies into `build/` (`pip install -r requirements.txt -t build/ --platform manylinux2014_aarch64 --only-binary=:all: --python-version 3.12 && cp *.py build/` per `03 §15`), and none of the 5 Python services have a `requirements.txt`.
3. **`amplify/stacks/api-stack.ts` incomplete:**
   - Only wires `POST /runs/claims`. Wire all remaining endpoints from `02-architecture.md §10` (`/me`, `/orgs/{orgId}/approvals/{userId}`, `/points`, `/shelters`, `/inventory/...`, `/needs/...`, `/intake/parse`, `/match/suggestions`, `/runs/...`, `/board`).
   - Point integrations at Lambda **`live` aliases** (`lambda.Alias`) so **SnapStart** actually takes effect (`03 §7.3`, Troubleshooting table).
   - Pass `IDEMPOTENCY_TABLE`, `LEASE_GROUP`, `EXPIRE_FN_ARN`, `SCHEDULER_ROLE_ARN`, and Scheduler/IAM policies to the `runs` Lambdas.
   - Lock CORS `allowOrigins` from `ALL_ORIGINS` (`*`) to the Amplify domain for prod (`isProd`).
4. **`amplify/stacks/events-stack.ts` bugs & gaps:**
   - References nonexistent handler `org.blanketrun.runs.ProjectionLambda::handleRequest` (only `ProjectionHandler` exists).
   - Does not pass `RUNS_TABLE` env var or `runsTable.grantReadWriteData(projector)`.
   - Hardcodes `eventBusName: 'blanketrun'`, which will collide if `dev` and `prod` (or sandboxes) deploy to the same AWS account. Scope the bus name per stack/env (`blanketrun-${stack.node.addr.slice(0, 6)}` or branch env).
   - Missing event rules routing `RunPickedUp`/`RunReturned` -> `Inventory`, `RunDelivered` -> `Needs`, `RunNeedsAttention` -> `Matching`, and `blanketrun.*` -> `Firehose` -> S3 event lake.
5. **Missing CDK resources from `02-architecture.md` & `03-aws-implementation-guide.md`:**
   - **AppSync Events** (`EventApi` + `live` channel namespace + `onSubscribe` JS authorization handler checking `ctx.identity.sub` and `ctx.identity.claims['custom:orgId']`).
   - **EventBridge Scheduler** `LeaseGroup` (`CfnScheduleGroup`).
   - **Matching stack** (`amplify/stacks/matching-service.ts`).
   - **Firehose -> S3** audit/analytics lake + **S3** photo upload bucket (block public access, presigned URLs, 90-day Glacier lifecycle).
   - **SSM Parameter Store** keys (`/blanketrun/ai/modelId`, feature flags, ranking weights, lease minutes).
6. **`amplify/stacks/observability-stack.ts` gaps:**
   - Accepts `alarmEmail?: string` but never subscribes it to `AlarmsTopic` (`topic.addSubscription(new subs.EmailSubscription(deps.alarmEmail))`).
   - Add alarms for `AlertLatencyMs p95 > 120000` (G16) and `IntakeFn Errors > 5` (`03 §16`).
   - Add Powertools EMF custom metric emission (`ClaimSucceeded`, `ClaimConflict`, `LeaseExpired`, `RedirectAccepted`, `IntegrityViolation`, `AlertLatencyMs`, `IntakeLatencyMs`) inside the Lambdas.

---

## Part 3 — P1/P2: Missing Lambdas, Service Logic & Security/Privacy Controls

### 3.1 `runs` Service (`services/runs/`)
- Implement real `EventBridgeLeaseScheduler` (`03 §10`) with T+60m expiry (`expire-<runId>`) and T+45m warning (`warn-<runId>` emitting `RunLeaseExpiring`), plus `cancel(runId)` called on pickup/release/redirect, and replace `new NoopLeaseScheduler()` in `ClaimLambda`.
- Add `Idempotency-Key` header validation + `clientRequestToken` in `ClaimLambda` (`03 §7.2`), and Powertools `@Idempotent` on `SyncLambda`.
- Add missing Lambda entrypoints & services:
  - `ProjectionLambda` (wrapping `ProjectionHandler`)
  - `PickupLambda` (`POST /runs/{runId}/pickup`)
  - `DeliveryLambda` (`POST /runs/{runId}/delivery`)
  - `ReleaseLambda` (`DELETE /runs/{runId}/claim`)
  - `ExtendService` + `ExtendLambda` (`POST /runs/{runId}/extend`, +30m max 1 extension, PRD R2 / US-32)
  - `ReturnService` + handler (`PICKED_UP -> RETURNED -> AVAILABLE`, PRD §14.2)
  - `ExpireLambda` (EventBridge Scheduler target wrapping `ExpireService`)
  - `MyRunsLambda` (`GET /runs/mine`, querying `GSI1`)
  - `SyncLambda` (`POST /runs/sync`, batch replay of offline outbox commands)
  - `BoardLambda` (`GET /board`, admin live ops snapshot)
  - `ReconciliationLambda` (nightly Scheduler target wrapping `ReconciliationService` + emitting `IntegrityViolation`)
- Wire `NeedChanged` (when `remaining < 0` or reduced below pledged) in `RunsProjector.changed()` to query `GSI2` (`NEED#<needId>`) for `CLAIMED`/`PICKED_UP`/`REDIRECTED` runs and emit `RunNeedsAttention` (`overBy` qty) onto EventBridge.

### 3.2 `inventory`, `needs`, `org` Services
- **Inventory (`services/inventory/`):**
  - Add HTTP Lambdas for `PATCH /inventory/bundles/{bundleId}` (`voidBundle` / `adjustBundle`) and `GET /inventory/points/{pointId}/stock` (`getStock`), and change `POST` route to `/inventory/points/{pointId}/bundles` (`02 §10`).
  - Add event consumer Lambdas for `CollectionPointRegistered`, `RunPickedUp` (`physicalStatus -> IN_TRANSIT`), and `RunReturned` (`physicalStatus -> AT_POINT`).
  - Maintain `STOCK#<itemType>` summary items (or strictly count `AT_POINT` only in `getStock`).
- **Needs (`services/needs/`):**
  - Add HTTP Lambdas for `PATCH /needs/{needId}` (`updateNeed`/`cancelNeed`), `POST /needs/{needId}/receipts` (`confirmReceipt`), and `GET /needs/open` (querying `GSI1` + radius filter).
  - Support multi-line `PostNeedsCommand` in `NeedsLambda` (currently `NeedsLambda.Body` accepts only a single item).
  - Add event consumer Lambdas for `ShelterRegistered` and `RunDelivered` (auto-reconcile/update need).
- **Org (`services/org/`):**
  - Add HTTP Lambdas for `GET /me`, `DELETE /me` (DPDP Act 2023 erasure + anonymization, `02 §11`), `POST /orgs/{orgId}/approvals/{userId}` (calling Cognito `AdminAddUserToGroup` & `AdminUpdateUserAttributes` for `custom:orgId`/`custom:status`, `03 §9`), `POST /points`, and `POST /shelters` (geocoding via Amazon Location Service Places API and storing `lat`, `lng`, `geohash5`, `geohash6`, `leadUserIds`, `capacity`).

### 3.3 Python Services (`services/forecast/`, `services/notification/`, `services/matching/`)
- **`services/forecast/forecast.py`:** Add `handler(event, context)` (referenced by `forecast-service.ts`) that fetches 7-day Open-Meteo forecasts (`weather.fetch`), reads zone stock/history, writes `FORECAST#<zone>#<date>` items to `FORECAST_TABLE` with TTL, and publishes `ForecastUpdated` to EventBridge.
- **`services/notification/`:** Create `app.py` with `handler(event, context)` (referenced by `notification-service.ts`) that routes events (`routing.py`), enforces per-volunteer nightly throttle in `NOTIF_TABLE` (`throttle.py`, guardrail G7 `<= 3/night`), publishes to AppSync Events over HTTPS with SigV4 (`03 §11`), sends Web Push via `pywebpush` (VAPID key from SSM SecureString), and emits `AlertLatencyMs` EMF metric (G16).
- **`services/matching/`:** Add Lambda handlers for `GET /match/suggestions` (reads `GSI3` available bundles + open needs, runs `matching.rank`, optionally calls Bedrock Claude Haiku 4.5 in one batched call with 1.5s timeout fallback to `explain.py`) and for `RunNeedsAttention` -> `matching.reevaluate` -> publishes `RedirectSuggested`.

### 3.4 Security & Privacy Gaps (`01 §18 / §21`, `02 §11`)
- **Resource-level authorization (IDOR beyond `orgId`):**
  - `InventoryLambda` (`InventoryService`) currently checks `point.orgId().equals(orgId)`, **not** whether the calling `LEAD` user (`Auth.sub(claims)`) is listed in that point's `leadUserIds`.
  - `NeedsLambda` (`NeedsService`) checks `shelterOrg.equals(orgId)`, **not** whether the calling `SHELTER` user is assigned to that `shelterId`.
- **Women's shelter address gating (Risk K7):** Ensure `GET /needs/open`, `GET /match/suggestions`, and `GET /board` redact exact street addresses for shelters with `addressVisibility == "CLAIM_ONLY"` (all women's/family/children's shelters) unless the requester is an `ADMIN` or an approved volunteer with an active claim for that shelter.
- **Volunteer phone masking (Risk K8):** Reveal volunteer/lead/shelter phone numbers only in active claim responses (`CLAIMED` / `PICKED_UP` / `REDIRECTED`).
- **Admin MFA enforcement:** Enforce TOTP MFA check for `ADMIN` group actions (`03 §4`).

---

## Part 4 — P2: Frontend PWA & Offline Outbox (`web/`)

- **Files:**
  - `web/package.json`
  - `web/src/main.tsx`
  - `web/src/api.ts`
  - `web/src/App.tsx`
  - `web/src/offline/outbox.ts`
- **Gaps vs `01 §13/§15`, `02 §8`, `03 §14`:**
  1. `web/package.json` lacks `aws-amplify`, `@aws-amplify/ui-react`, and `react-router-dom`.
  2. `web/src/main.tsx` does not call `Amplify.configure(outputs)` or configure `API.Events` for AppSync Events.
  3. `web/src/offline/outbox.ts`: `Outbox.flush()` does **not** pull `GET /runs/mine` before replaying queued commands (`02 §8` / `03 §14.4` require pulling latest run state first so mid-route need changes or expiries are never missed).
  4. `web/src/App.tsx`: currently a single-screen mock (`MOCK_RUNS` + mock `Outbox` sync). It lacks:
     - `visibilitychange` listener to trigger `outbox.flush()` on app foreground (`03 §14.4`).
     - Real `makeApi` + `POST /runs/sync` integration with `Idempotency-Key: sync-${cmds[0].id}`.
     - Cognito sign-in / DPDP consent screen + `DELETE /me`.
     - Role-specific views: **Volunteer** (ranked run list with AI "why" explanation, atomic Claim button, active run cached offline in `db.runs`, 4-digit pickup code display, Google Maps deep-link, mid-route `deliver / redirect / return` alert via AppSync Events), **Collection Lead** (bundle intake, stock view, void/adjust, pickup code confirmation), **Shelter Coordinator** (structured need form, AI free-text parse + editable chip confirmation, receipt confirmation), and **Admin** (live ops board, cold-night forecast card, user/shelter/point approvals, CSV export).

---

## Part 5 — Verification Checklist for the Fixing Agent

After implementing fixes, verify all layers pass without relaxed assertions:

```powershell
# 1. Java domain services, embedded DynamoDB Local concurrency/E2E tests & simulator
cd services
./mvnw -B test

# 2. Python services (unit + evals)
cd services/stream-publisher; python -m pytest
cd ../ai-intake; python -m pytest   # and python -m pytest -m eval (once evals/cases.jsonl & Bedrock creds are wired)
cd ../matching; python -m pytest
cd ../forecast; python -m pytest
cd ../notification; python -m pytest

# 3. Infrastructure TypeScript check (and Amplify synth once backend.ts is added)
cd ../../amplify
npx tsc --noEmit

# 4. Frontend PWA unit tests and production build
cd ../web
npm test
npm run build
```
