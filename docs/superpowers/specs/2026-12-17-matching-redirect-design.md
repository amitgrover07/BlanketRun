# Design Spec — Slice E: Matching + mid-route redirect

| | |
|---|---|
| **Date** | 2026-12-17 |
| **Slice** | E (depends on A–D) |
| **Source docs** | `01-product-strategy.md` §16.1 (AI-2), §7.3, §14.2; `02-architecture.md` §3 (Matching svc, Python), §7 (mid-route), §9; ADR-008 |
| **Status** | Approved 2026-12-17 |

## 1. Goal
Deterministic ranked run suggestions (Python, per ADR-008) and the mid-route redirect write path (Java, consistency core). Ranking is advisory/stateless; re-pledging is a DynamoDB transaction.

## 2. Two lanes
- **Python `services/matching/`** — pure scoring + ranking + redirect selection + explanation template. pytest, no AWS.
- **Java `runs`** — `RedirectService` atomic re-pledge transaction.
They meet at a documented contract (§3.4).

## 3. Units

### 3.1 Python `scorer.py`
- `@dataclass Weights(urgency=1.0, unmet=1.0, underserved=1.0, cold=1.0, distance=1.0, load=1.0)` (defaults; Parameter Store deferred).
- `@dataclass Candidate(bundle_id, need_id, item_type, qty, remaining, requested, urgency, underserved, distance_km, cold_factor)`.
- `URGENCY = {"TONIGHT":3.0,"48H":2.0,"WEEK":1.0}`.
- `score(c: Candidate, w: Weights, load: int) -> float`:
  `w.urgency*URGENCY[c.urgency] + w.unmet*unmet_ratio + w.underserved*(1 if c.underserved else 0) + w.cold*c.cold_factor − w.distance*c.distance_km − w.load*load`
  where `unmet_ratio = (requested - received...) ` → here `remaining/requested` clamped [0,1] (fraction still unmet).
- Pure, deterministic, total-order stable.

### 3.2 Python `matching.py`
- `rank(candidates, w=Weights(), load=0) -> list[tuple[Candidate, float]]` sorted by score desc, stable.
- `best_alternative(open_candidates, item_type, exclude_need_id, w=Weights(), load=0) -> Candidate | None` — highest-scoring candidate with matching item_type and need_id != exclude_need_id.
- `reevaluate(need_id, affected_runs, open_candidates, w=Weights()) -> list[dict]` — for each affected run carrying `over_by` surplus, produce `{"run_id", "new_need_id", "qty", "explanation"}` using `best_alternative`; empty option if none.

### 3.3 Python `explain.py`
- `explain(c: Candidate) -> str` template, e.g. `"{item} x{qty} to {need}: {pct}% of need unmet, {dist} km"`. (LLM/Bedrock behind a flag — deferred.)

### 3.4 Cross-lane contract (documented, not code)
A redirect option `{run_id, new_need_id, qty}` from `reevaluate` is the exact input to Java `RedirectService.redirect(runId, newNeedId, qtyMin)`.

### 3.5 Java `RedirectService` (runs)
`RedirectService(DynamoDbClient, String table)` with `void redirect(String runId, String newNeedId, int qtyMin)`:
- read RUN (must be CLAIMED or PICKED_UP) → get oldNeedId, volunteerId, orgId, qty.
- atomic `TransactWriteItems`:
  1. old PLEDGE: `pledged -= q, remaining += q` (cond attribute_exists).
  2. new PLEDGE: `pledged += q, remaining -= q` (cond `status = OPEN AND remaining >= q AND orgId = :org`).
  3. RUN: `SET needId = :new, GSI2PK = NEED#new, state = REDIRECTED`.
- on `TransactionCanceledException` → `ApiError(409, "REDIRECT_TARGET_UNAVAILABLE", ...)`.
- `q = min(run.qty, qtyMin if >0 else run.qty)`.

## 4. Tests
- **Python (pytest):** score rises with urgency / unmet / underserved / cold; falls with distance / load; rank orders desc; best_alternative matches item_type and excludes the dropped need, returns None when nothing fits; reevaluate yields a redirect option for a surplus run and empty when no alternative.
- **Java (JUnit + LocalDynamo):** redirect moves q from old→new pledge (old remaining restored, new decremented), RUN state REDIRECTED + needId updated; cross-org new need → 409; new need without room → 409.

## 5. Success criteria
1. `cd services/matching && python -m pytest` green.
2. `cd services && ./mvnw test` green incl. RedirectService.
3. Cross-lane contract documented; BUILD_LOG updated.

## 6. Deferred
On-NeedChanged auto-trigger + GSI2 run-finder wiring + `RedirectSuggested` event emission; real Bedrock explanation; distance sourcing from Org registry geo (needs point/shelter projections); notifications; API; Parameter Store weights.
