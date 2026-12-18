# Blanket Run — Rectification-Spec Audit & Justification

> **What this is:** a finding-by-finding verdict on `RECTIFICATION-SPEC.md`, checked against the actual code on `main` (`30a019d`, 2026-12-18). For each item: **verdict**, the **evidence** (file:line), and the **justification** for fixing or not fixing. No application code was changed to produce this document.

## Verdict legend
- **AGREE — BUG**: real defect in shipped code; should be fixed.
- **AGREE — DEFERRED**: valid, and already recorded as a deliberate deferral in `BUILD_LOG.md` / `DEPLOY-RUNBOOK.md`; the spec's suggested fix is the right one.
- **PARTIAL**: valid in part; one or more sub-claims need correction or nuance.
- **NO CHANGE**: not a defect as stated (with reason).

**Headline:** the audit is high quality. Of the P0 items, **8 are real bugs or correct deferrals and 1 is partial**. P1/P2 are all valid and match the deploy-glue/frontend work explicitly deferred in `DEPLOY-RUNBOOK.md → Gaps`. The highest-impact *latent deploy-blocker* is **P0-1** (publisher crashes on every `RunClaimed`).

---

## Part 1 — P0

### P0-1 — `lastEvent` without `lastEventData` crashes the publisher — **AGREE — BUG (P0, deploy-blocker)**
- Evidence: `ClaimService.java:85` writes `Map.entry("lastEvent", s("RunClaimed"))` with **no** `lastEventData`. `ExpireService.java:22-27` sets `state=EXPIRED` with no `lastEvent`/`lastEventData` and no `version` bump. `RedirectService` sets `state=REDIRECTED` with no `lastEvent`/`lastEventData`. `stream-publisher/app.py:44,53` — for a record with `lastEvent` present but `lastEventData` absent, line 44 passes the allowlist (`RunClaimed`/`RunExpired`/`RunRedirected` are allowlisted) and line 53 `img["lastEventData"]` raises `KeyError`, poisoning the whole Stream batch to the DLQ.
- Justification: confirmed on all three paths. Currently latent (Streams aren't wired locally) but it will fail on first deploy. The publisher KeyError guard (`if "lastEventData" not in img: return`) and emitting `lastEventData` from all three run services are both required. **Fix.**
- Note: because the `RunClaimed` item never gets `lastEventData`, Expire/Redirect items also still carry the stale `lastEvent="RunClaimed"` with no data — same crash. Fixing all three services + the publisher guard closes it.

### P0-2 — `null` fields in `lastEventData`; `confirmReceipt` emits no event — **PARTIAL (one AGREE-BUG, one AGREE-DEFERRED)**
- Evidence: `InventoryService.voidBundle/adjustBundle` and `NeedsService.updateNeed/cancelNeed` build `pre = new …EventPayload(…, null, …)` before the write, so `detail.data.orgId`/`itemType` are `null`. `NeedsService.confirmReceipt` writes `received`+`version` but **no** `lastEvent`/`lastEventData`.
- Justification:
  - **Nuance (correct the spec):** the EventBridge envelope's **top-level `orgId`** comes from the *item's* `orgId` attribute (`app.py:52` reads `img.orgId`), which **is** set correctly on every bundle/need item. Only the *nested* `detail.data.orgId` is null. So downstream consumers that read `detail.orgId` are fine; the projectors that consume these events (`BundleVoided`/`BundleAdjusted`/`NeedChanged`/`NeedCancelled`) use `needId`/`bundleId`/`version`/`qtyTotal` — none read `data.orgId`. Impact is cosmetic today, but it is still wrong data on the wire → **AGREE-BUG (low), fix** by sourcing `orgId`/`itemType` into `data`.
  - `confirmReceipt` no-outbox is **AGREE — DEFERRED**: already recorded in `BUILD_LOG.md` (Slice P) — receipts are additive/concurrent and need a per-event `eventId` the projector dedupes on, not the monotonic version guard. The spec's fix (unique `eventId`) is exactly the recorded plan. Tied to P0-3.

### P0-3 — `PLEDGE.remaining` double-subtraction (`pledged` never released) — **AGREE — BUG (latent)**
- Evidence: `ClaimService.java:63` `pledged += q, remaining -= q`. `RunsProjector.java:120` `received += d, remaining -= d` — `pledged` is **not** decremented. `DeliveryService` does not touch the PLEDGE at all.
- Justification: the invariant is `remaining = requested - pledged - received`. On receipt the pledged amount must convert to received (`pledged -= d`); because it doesn't, delivered items are counted as *both* pledged and received, driving `remaining` negative and leaving `pledged` stuck. Confirmed. **Currently latent** (the `NeedReceived` path isn't emitted — see P0-2 confirmReceipt — so `received()` never runs in the wired flow), but the contract is wrong and must be fixed together with the receipt wiring. **Fix** (decrement `pledged` on the pledged portion; only the unpledged/walk-in portion reduces `remaining`).

### P0-4 — delivery rejects `REDIRECTED`; redirect/reconciliation gaps — **AGREE (mix of BUG + DEFERRED)**
- Evidence: `DeliveryService.java` condition `#st = :picked` (PICKED_UP only). `RedirectService.java:26` allows `CLAIMED` **or** `PICKED_UP`, sets `state=REDIRECTED`; line 37-38 throws `400 PARTIAL_REDIRECT_UNSUPPORTED`. `ReconciliationService.java:29` counts only `CLAIMED`/`PICKED_UP`; no `remaining = requested − Σactive − received` check.
- Justification:
  - **AGREE-BUG:** a run redirected (→ `REDIRECTED`) can never be delivered (`DeliveryService` wants `PICKED_UP`) → `409`. Must allow `#st IN (:picked, :redirected)`. Confirmed against PRD §14.2 (`REDIRECTED --> DELIVERED`).
  - **AGREE-BUG:** `RedirectService` allowing redirect from `CLAIMED` lets `CLAIMED → REDIRECTED → DELIVERED` bypass pickup. Should require `PICKED_UP` (or keep a `pickedUp` flag).
  - **AGREE-BUG:** `ReconciliationService` must include `REDIRECTED` in the per-bundle active count and add the PLEDGE arithmetic check (architecture §6.5). Confirmed missing.
  - **AGREE-DEFERRED:** split/partial redirect (`qtyMin < runQty`) is recorded as deferred in `BUILD_LOG.md` (Slice E); the spec's requirement to implement it is valid future work.

### P0-5 — stale/missing GSI keys; `getStock` filter — **PARTIAL (AGREE-BUG on getStock & GSI1SK; rest AGREE-DEFERRED)**
- Evidence: none of `Pickup/Delivery/Release/Expire/Redirect` update `GSI1SK` (stays `CLAIMED#<createdAt>`). `RunsProjector.bundleCreated` sets no sparse `GSI3`; `ClaimService` does not `REMOVE GSI3*`. `NeedsService.postNeeds` sets no `GSI1`/`validUntil`/`expireAt`. `InventoryService.createBundle` sets no `GSI1`. `InventoryService.getStock` skips only `"VOID"` (not `IN_TRANSIT`/`DELIVERED`/`DONE`).
- Justification:
  - **AGREE-BUG:** `getStock` will over-count once bundles move past `AT_POINT` (the delivery path sets `ALLOC` status `DONE`, but the Inventory bundle's `physicalStatus` lifecycle via `OnRunPickedUp`/`OnRunReturned` isn't wired; the filter should count only `AT_POINT`). Low blast radius today (no pickup→inventory event), real once wired. **Fix the filter.**
  - **AGREE-BUG (low):** `GSI1SK` staleness on run transitions is a latent query bug — but **no code queries GSI1 yet** (`GET /runs/mine` isn't built). So it's harmless until that endpoint lands; correct to fix when wiring `MyRunsLambda`.
  - **AGREE-DEFERRED:** GSI3 "available near me", NeedsTable `GSI1`/`validUntil`/`expireAt`, InventoryTable `GSI1` all exist only to serve query endpoints (`/needs/open`, `/match/suggestions`, board) that are themselves deferred (DEPLOY-RUNBOOK gaps). Populate them **with** those endpoints, not before.

### P0-6 — pickup code generated, hashed, discarded — **AGREE — DEFERRED**
- Evidence: `ClaimService.java:81` hashes `PickupCode.generate()`; `ClaimResult` has only `(runId, state, leaseExpiresAt)` — no plaintext. `PickupService.pickup(actorId, actorOrgId, isLead, runId)` takes no code.
- Justification: exactly the gap recorded in `BUILD_LOG.md` (PickupCode security follow-up + Slice T) and mitigated by restricting the pickup endpoint to **LEAD-only** (`PickupLambda`, commit `30a019d`). The full fix (return code in `ClaimResult`, verify in `PickupService` with attempt lockout) is the correct next step. **Fix when building code delivery.**

### P0-7 — AI Intake missing system prompt, schema fields, trace, table, evals — **AGREE — BUG/DEFERRED**
- Evidence: `intake.py:63` `brt.converse(...)` has **no** `system=` argument (no Hindi/Hinglish glossary, no evidence rules); schema (`:58-61`) omits `audience` and `notes`; `handler` (`:76`) has no role check, no SSM `modelId`, no `aiTrace`, no `IntakeTable` write; no `evals/cases.jsonl` / `test_eval.py` / `requirements.txt`.
- Justification: all confirmed against impl-guide §12 / architecture §9. The pure, tested core (`parse`/`strip_pii`/`apply_guardrails`) is correct and fail-closed; the live `bedrock_model`/`handler` are the deferred Bedrock wrappers (`BUILD_LOG.md` Slice I). The system prompt + `audience`/`notes` + eval set are genuine quality gaps worth building before any live AI use. **Fix (grouped with the Bedrock deploy step).**

### P0-8 — Athena schema vs publisher; `wvwd.sql` open-need check — **AGREE — BUG (analytics)**
- Evidence: `00-create-table.sql` has flat columns incl. `cityId`; `app.py` `detail` (`:48-54`) has no `cityId`, and the event is nested `{detail:{…}}` (needs a Firehose record transform to flatten). `wvwd.sql` joins `NeedReceived`→`NeedPosted` ≤48h but does not exclude needs later `NeedCancelled`.
- Justification: confirmed. `cityId` isn't carried on items/events today; the Firehose→S3 flatten transform isn't written (DEPLOY-RUNBOOK gap). The `wvwd.sql` "open need" exclusion is a correctness nuance per PRD §9.1. All valid. **Fix** (propagate `cityId`, add the Firehose transform, exclude cancelled needs).

### P0-9 — Simulator bypasses pickup/delivery; no mid-route changes — **AGREE — BUG (test realism)**
- Evidence: `sim/Simulator.java` calls `needs.confirmReceipt(...)` directly on `CLAIMED` runs; no `PickupService.pickup`/`DeliveryService.deliver`; no `NeedChanged`+redirect.
- Justification: confirmed — the simulator exercises claim + expiry + reconciliation but not the lifecycle built in Slice R, so `activeClaims` is freed only via expiry and redirect is never simulated. The sim still proves the headline (0 double-claims), but driving the full `claim→pickup→redirect?→deliver` loop would make it faithful. **Fix** (medium value; improves the portfolio demo).

---

## Part 2 — P1 (Infra / CDK) — **ALL AGREE; these are the documented deploy gaps**
Every P1 item is accurate and already enumerated in `DEPLOY-RUNBOOK.md → Gaps`:
- **`backend.ts` / `auth/resource.ts` missing; `@aws-amplify/backend*` not in `amplify/package.json`** — confirmed (only `aws-cdk-lib` is a dep). The stacks are written as standalone functions awaiting assembly. **Fix at deploy (runbook §2).**
- **`amplify.yml` Python packaging + per-service `requirements.txt` missing** — confirmed (no `requirements.txt` in any Python service; current ones use stdlib/boto3 only). **Fix at deploy (runbook §4).**
- **`api-stack.ts` wires only `/runs/claims`; integrations not on `live` aliases; no idempotency/scheduler env; CORS `*`** — confirmed. **Fix at deploy (runbook §4/§9).**
- **`events-stack.ts`: references nonexistent `ProjectionLambda`; no `RUNS_TABLE`/grant; hardcoded `eventBusName:'blanketrun'` (env collision); missing Run*→service rules and `blanketrun.*`→Firehose** — confirmed (`events-stack.ts`). **Fix (ProjectionLambda entry + per-env bus name + rules).**
- **Missing CDK: AppSync Events, Scheduler `LeaseGroup`, matching stack, Firehose→S3, photo S3, SSM params** — confirmed none exist (AppSync `EventApi` isn't even in CDK 2.173.2 — see `notification-service.ts` note; needs a CDK bump or `CfnApi`). **Fix at deploy.**
- **`observability-stack.ts`: `alarmEmail` never subscribed; missing G16/IntakeFn alarms; no EMF metric emission in Lambdas** — confirmed (`alarmEmail?` is accepted but unused; the dashboard references metrics no Lambda emits). **Fix** (subscribe email; add Powertools EMF emission — the one runtime gap the dashboard needs).

**Justification for grouping, not fixing now:** all P1 items require an AWS account/CLI to validate (synth/deploy) and several are cross-cutting assembly. They are correctly staged for the deploy session; writing them blind risks `tsc`-green-but-wrong wiring. Priority: `backend.ts` + `events-stack` `ProjectionLambda`/bus-name are the first two.

---

## Part 3 — P1/P2 (Missing Lambdas, service logic, security) — **AGREE (mix)**
- **Missing run Lambdas/services** (`ProjectionLambda`, `Extend`, `Return`, `Expire`, `MyRuns`, `Sync`, `Board`, real `EventBridgeLeaseScheduler`, `RunNeedsAttention` wiring): **AGREE.** `PickupLambda`/`DeliveryLambda`/`ReleaseLambda` now **exist** (Slice T) — correct the spec there. The rest are deferred (runbook). `ExtendService`/`ReturnService` are genuinely missing MVP features (US-32, §14.2). **Build `Extend`/`Return` + the lease scheduler as real features; the rest at deploy.**
- **Inventory/Needs/Org HTTP + event-consumer Lambdas; multi-line `NeedsLambda`; Org `/me`,`DELETE /me`, approvals, geocoding:** **AGREE** — all deferred; `NeedsLambda` single-line is a real limitation (the service supports multi-line). **Build with the API surface.**
- **Security/privacy §3.4:**
  - `leadUserIds` / shelter-assignment resource check (beyond `orgId`): **AGREE — BUG (medium).** Confirmed `InventoryLambda`/`NeedsLambda` check only org, not that the actor owns the point/shelter. Closing it needs `leadUserIds`/shelter-assignment on the registry copies (projection extension). **Fix** (extends the Slice-S registry projection).
  - Women's-shelter address gating (K7), phone masking (K8), ADMIN MFA: **AGREE — DEFERRED** — these live on read endpoints (`/needs/open`, `/board`, `/me`) that aren't built yet, and MFA enforcement is app-logic on ADMIN routes. **Fix with those endpoints.**

---

## Part 4 — P2 (Frontend) — **ALL AGREE (deferred)**
- Confirmed: `web/package.json` has no `aws-amplify`/`ui-react`/`router`; `main.tsx` doesn't `Amplify.configure`; `outbox.flush()` does **not** pull `GET /runs/mine` before replay (architecture §8 requires state-pull-first); `App.tsx` is a single mock screen (no `visibilitychange` flush, no real sync, no auth/consent, no role views).
- Justification: all true and recorded as deferred (`BUILD_LOG.md` Slice K). The **`flush()` pull-first** omission is the one I'd rank as a real correctness item (not just missing UI) — the outbox could apply a stale command without first reconciling run state. **Fix `flush()` pull-first now-ish; the rest is the frontend build-out.**

---

## Summary table

| ID | Verdict | Fix priority |
|---|---|---|
| P0-1 publisher crash / missing `lastEventData` | AGREE-BUG | **P0 (deploy-blocker)** |
| P0-2 null `data.orgId` / no receipt outbox | PARTIAL (bug + deferred) | P1 |
| P0-3 pledged not released on receipt | AGREE-BUG (latent) | P0 (with receipt wiring) |
| P0-4 deliver rejects REDIRECTED / recon gaps | AGREE-BUG + deferred | **P0** |
| P0-5 GSI staleness / getStock filter | PARTIAL (bug + deferred) | P1 (getStock now; GSI with queries) |
| P0-6 pickup code discarded | AGREE-DEFERRED | P1 |
| P0-7 intake prompt/schema/trace/evals | AGREE | P1 (with Bedrock) |
| P0-8 Athena/publisher cityId + wvwd | AGREE-BUG | P1 (analytics) |
| P0-9 simulator bypasses lifecycle | AGREE-BUG | P2 |
| P1 infra/CDK | AGREE | deploy session |
| P2 frontend | AGREE | frontend build (flush pull-first sooner) |

**Recommended immediate action (pure-local, no AWS needed):** P0-1, P0-3, P0-4, P0-5(getStock), P0-9, and the frontend `flush()` pull-first — all fixable + testable now. Everything else pairs naturally with deploy or a designed feature.

---

## Fixes applied — 2026-12-18 (commit on `main`)

| ID | Action taken |
|---|---|
| P0-1 | `ClaimService`/`ExpireService`/`RedirectService` now write `lastEventData` (RunClaimed/RunExpired/RunRedirected) + version bump; publisher skips a record with no `lastEventData` (no more KeyError). Tests added. |
| P0-3 | `RunsProjector.received` releases `pledged` (pledged→received; only unpledged portion reduces `remaining`) — remaining stays exact. Test added. |
| P0-4 | `DeliveryService` accepts `REDIRECTED`; `RedirectService` now requires `PICKED_UP` (no CLAIMED bypass); `ReconciliationService` counts `REDIRECTED` and adds the PLEDGE `remaining = requested − pledged − received` drift check. Tests added (deliver-after-redirect, pledge drift). |
| P0-5 | `getStock` counts only `AT_POINT` bundles. (GSI staleness stays deferred — serves not-yet-built query endpoints.) |
| P0-8 | publisher carries `cityId`; `wvwd.sql` excludes receipts after `NeedCancelled`. (Firehose flatten transform stays a deploy gap.) |
| cityId plumbing (re-audit) | `custom:cityId` now flows JWT → `Auth.cityId` → every command (backward-compat aux constructors) → RUN/BUNDLE/USER/POINT/SHELTER items + registry event data; publisher envelope `cityId` populated for all event families, not just Needs. |
| P0-9 | `Simulator` now drives claim → pickup → deliver → confirmReceipt (full lifecycle). |
| Frontend | `Outbox.flush()` pulls server state before replaying (architecture §8). Test added. |

**Deliberately NOT changed (with reason):**
- **P0-2 `data.orgId` null:** the EventBridge envelope's top-level `orgId` is read from the item's authoritative `orgId` attribute and is correct; no projector reads `data.orgId`. Fixing it would add a pre-read per mutation for zero functional gain. (confirmReceipt outbox remains the tracked deferral — needs per-event `eventId`.)
- **P0-5 GSIs, P0-6 pickup code, P0-7 Bedrock wrappers, P1 (all CDK/Lambda-assembly), P2 frontend build-out:** require AWS to validate or serve endpoints not yet built; staged in `DEPLOY-RUNBOOK.md`.

**Verification:** Java 92, Python (publisher 6, + matching/forecast/notification/ai-intake), web 6 — all green.
