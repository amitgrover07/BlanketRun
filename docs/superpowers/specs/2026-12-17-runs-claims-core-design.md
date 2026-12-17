# Design Spec — Slice A: Consistency Core (Runs & Claims)

| | |
|---|---|
| **Date** | 2026-12-17 |
| **Slice** | A (first build increment) |
| **Owner** | Amit |
| **Source docs** | `01-product-strategy.md` §14, `02-architecture.md` §5.3 / §6, `03-aws-implementation-guide.md` §6 / §7 / §10, `04-decision-log.md` ADR-003/004/005/007 |
| **Status** | Approved 2026-12-17 |

## 1. Goal

Prove the product's hard problem (PRD §14, architecture §6): **a bundle can be claimed exactly once under concurrency**, with a conditional pledge against a need, a per-volunteer claim limit, and lease expiry. Backend only. Runs and verifies locally with no AWS account, no Docker, no global installs.

This is the "Spike 1" the PRD discovery plan (§19.3) says to do first, built to production quality rather than thrown away.

## 2. Non-goals (deferred to later slices)

API Gateway, Cognito auth, the other seven microservices, stream publisher, notifications, AppSync Events, AI services, the PWA frontend, and any real AWS deployment. Lease scheduling to EventBridge Scheduler is represented by an interface with a local no-op implementation; the real `SchedulerClient` impl lands when AWS is wired.

## 3. Approach (decided)

**A1: Maven wrapper + embedded DynamoDB Local.**
- `mvnw`/`mvnw.cmd` self-download Maven — no global Maven install.
- `DynamoDBLocal` (`software.amazon.dynamodb:DynamoDBLocal`) runs **inside the JUnit JVM** (SQLite-backed, in-memory). It honors `TransactWriteItems` and condition expressions, so the single-winner guarantee is genuinely exercised, not faked.
- No Docker daemon required.

Rejected: A2 Docker DynamoDB Local (needs Docker Desktop running — blocks in-session verification); A3 in-memory fake of claim logic (proves nothing — the guarantee lives in DynamoDB's conditional writes).

### Known limitation (recorded honestly)
DynamoDB Local is not byte-identical to the cloud service, but conditional-write and transaction-cancellation semantics are faithful, which is exactly what this slice tests. The same handler code runs unchanged against real DynamoDB in a later slice.

## 4. Architecture of this slice

```
services/
  pom.xml                      Maven parent (Java 21), modules: common-java, runs
  mvnw / mvnw.cmd / .mvn/      Maven wrapper (no global install)
  common-java/                 shared utilities + tests
    Keys, Ulid, PickupCode, ApiError, Http, AttributeValues helpers
  runs/                        the consistency core + tests
    ClaimHandler               atomic 4-op TransactWriteItems
    ExpireHandler              conditional lease-expiry transaction
    LeaseScheduler (iface)     + NoopLeaseScheduler (local), real impl deferred
    RunsKeys / item shapes     ALLOC#, PLEDGE#, VOL#, RUN#
amplify/
  stacks/runs-service.ts       CDK: RunsTable (3 GSIs, streams, TTL, PITR) + IdempotencyTable
                               written + tsc-checked, NOT deployed
BUILD_LOG.md                   running record of done / verified / deferred
```

### 4.1 Data model (architecture §5.3, authoritative)
Single `RunsTable`, keys `PK`/`SK`:
- **Allocation** `ALLOC#<bundleId>` / `META` — status (AVAILABLE/CLAIMED/PICKED_UP/DONE/VOID), runId, pointId, items, qtyTotal, geohash, version.
- **Pledge** `PLEDGE#<needId>` / `META` — shelterId, itemType, requested, pledged, received, **remaining** (stored, = requested − pledged − received, because DynamoDB conditions can't do arithmetic), status, version.
- **Volunteer load** `VOL#<userId>` / `META` — activeClaims, maxClaims (default 2), reliabilityScore.
- **Run** `RUN#<runId>` / `META` — volunteerId, bundleId, needId, qty, state, leaseExpiresAt, pickupCodeHash, timeline, GSI1/2 keys, version, lastEvent/lastEventData (for the future stream publisher; written now, consumed later).

GSIs: GSI1 `VOL#<user>`/`state#createdAt`; GSI2 `NEED#<needId>`/`state`; GSI3 `org#city#geohash5`/`AVAILABLE#createdAt` (sparse).

### 4.2 The claim transaction (architecture §6.2, impl-guide §7.2)
One `TransactWriteItems`, all-or-nothing, four ops:
1. Update `ALLOC#<bundle>`: set status=CLAIMED, runId, version+1, REMOVE GSI3 keys — **condition status = AVAILABLE**.
2. Update `PLEDGE#<need>`: pledged+=q, remaining-=q — **condition status = OPEN AND remaining >= q**.
3. Update `VOL#<user>`: activeClaims+=1 — **condition activeClaims < maxClaims**.
4. Put `RUN#<runId>` — **condition attribute_not_exists(PK)**.

On `TransactionCanceledException`, map first `ConditionalCheckFailed` index → code via `conflictCode()`: `{BUNDLE_TAKEN, NEED_FILLED, CLAIM_LIMIT_REACHED, DUPLICATE_RUN}`.

### 4.3 Lease expiry (architecture §6.3, impl-guide §10, ADR-005)
`ExpireHandler` runs a conditional transaction: RUN CLAIMED→EXPIRED (cond state=CLAIMED AND leaseExpiresAt<=now), ALLOC→AVAILABLE (cond runId matches), PLEDGE pledged-=q/remaining+=q, VOL activeClaims-=1. No-op if already picked up. In this slice the schedule *trigger* is abstracted (`LeaseScheduler` interface); tests call `ExpireHandler` directly to prove the state math.

## 5. Testing (impl-guide §6.5 / §17)
- **Unit:** `conflictCode()` mapping for each index; `PickupCode` hash determinism; `Keys`/`RunsKeys` formatting; remaining-math helper.
- **Concurrency (the headline test):** seed one AVAILABLE bundle (qty 10), one OPEN pledge (requested 25), one VOL (activeClaims 0, max 2). Fire 50 parallel `ClaimHandler` invocations via `ExecutorService`. Assert: exactly 1 success, 49 `BUNDLE_TAKEN`, final ALLOC=CLAIMED, pledged=claimed qty, remaining consistent, activeClaims=1.
- **Expiry:** claim then expire; assert ALLOC back to AVAILABLE, remaining restored, activeClaims=0; second expire is a harmless no-op.

## 6. Success criteria
1. `./mvnw -q test` passes (unit + concurrency + expiry) against embedded DynamoDB Local.
2. Concurrency test proves exactly-one-winner across 50 threads.
3. `amplify/stacks/runs-service.ts` type-checks (`tsc --noEmit`) and matches §4.1 schema.
4. `BUILD_LOG.md` records what was built, what was verified (with command output), and what was deferred and why.
5. All committed to git.

## 7. Risks / honest caveats
- DynamoDB Local ≠ cloud byte-for-byte (see §3) — acceptable for the conditional-write guarantee.
- `clientRequestToken`/Powertools idempotency and SnapStart are prod concerns not exercised locally; noted, deferred.
- Real EventBridge Scheduler wiring deferred — the state-transition logic it would trigger is fully tested here.
