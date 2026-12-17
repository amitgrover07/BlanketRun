# Matching service (Python)

Deterministic run-matching and mid-route redirect **selection**. Pure logic — no AWS, no LLM in this slice (ADR-008: Matching is Python; the LLM writes only the explanation string, deferred behind a flag).

## Modules
- `scorer.py` — `Weights`, `Candidate`, `score(candidate, weights, load)`. Formula: PRD `01-product-strategy.md` §16.1 (AI-2).
- `matching.py` — `rank(candidates)`, `best_alternative(open, item_type, exclude_need_id)`, `reevaluate(need_id, affected_runs, open_candidates)`.
- `explain.py` — template explanation (Bedrock version deferred).

## Run tests
```
cd services/matching && python -m pytest -q
```

## Cross-lane contract (Python → Java)
A redirect option produced by `reevaluate(...)`:
```json
{ "run_id": "r1", "new_need_id": "n2", "qty": 15, "explanation": "BLANKET x15: 0% of need unmet, 6 km away." }
```
maps onto the Java write (the authenticated principal is supplied by the caller/API layer, never the option):
```
RedirectService.redirect(actorId, actorOrgId, runId = run_id, newNeedId = new_need_id, qtyMin = qty)
```
(`services/runs/.../RedirectService.java`). Only the run's own volunteer (within its org) may redirect it; the write is conditioned on the run's state/needId/version. Ranking is advisory/stateless (Python); the re-pledge is a strong-consistency DynamoDB transaction (Java). Partial/split redirect is not yet supported (full run qty only).

## Deferred wiring
- On `NeedChanged`/`NeedCancelled` decrease: query RunsTable **GSI2** (`NEED#<id>`) for in-flight runs, build `affected_runs` with `over_by`, and open `Candidate`s from AVAILABLE allocs × OPEN pledges, then emit `RedirectSuggested`.
- `distance_km` is currently an input; sourcing coordinates from the Org registry (point/shelter geohash) needs the point/shelter local-copy projections.
- Bedrock explanation; weights from Parameter Store; notifications; API.
