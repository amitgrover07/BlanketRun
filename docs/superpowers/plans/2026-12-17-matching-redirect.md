# Matching + Mid-route Redirect — Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: superpowers:executing-plans. Checkbox steps.

**Goal:** Deterministic Python ranking/redirect-selection + the Java redirect re-pledge transaction.

**Architecture:** Python `services/matching/` (pure, pytest) for scoring/ranking; Java `RedirectService` in `runs` for the atomic re-pledge.

## Global Constraints
- Python 3.11 (`python -m pytest`); no third-party runtime deps (stdlib dataclasses only). pytest already installed.
- Java: same version floors; `./mvnw` from `services/`.
- Weights are code defaults (Parameter Store deferred).
- After each task append a BUILD_LOG entry in the same commit. Conventional Commits.

---

### Task 1: Python scorer (TDD)
**Files:**
- Create `services/matching/scorer.py`
- Create `services/matching/tests/test_scorer.py`
- Create `services/matching/pytest.ini` (`[pytest]\ntestpaths = tests`)

- [ ] **Step 1 (test first):** `test_scorer.py`:
```python
from scorer import Candidate, Weights, score
def cand(**kw):
    base = dict(bundle_id="b", need_id="n", item_type="BLANKET", qty=10, remaining=25,
                requested=25, urgency="TONIGHT", underserved=False, distance_km=0.0, cold_factor=0.0)
    base.update(kw); return Candidate(**base)
def test_urgency_raises_score():
    assert score(cand(urgency="TONIGHT"), Weights(), 0) > score(cand(urgency="WEEK"), Weights(), 0)
def test_distance_lowers_score():
    assert score(cand(distance_km=0), Weights(), 0) > score(cand(distance_km=5), Weights(), 0)
def test_load_lowers_score():
    assert score(cand(), Weights(), 0) > score(cand(), Weights(), 3)
def test_underserved_raises_score():
    assert score(cand(underserved=True), Weights(), 0) > score(cand(underserved=False), Weights(), 0)
def test_unmet_ratio_raises_score():
    assert score(cand(remaining=25, requested=25), Weights(), 0) > score(cand(remaining=5, requested=25), Weights(), 0)
def test_cold_raises_score():
    assert score(cand(cold_factor=1.0), Weights(), 0) > score(cand(cold_factor=0.0), Weights(), 0)
```
- [ ] **Step 2:** `cd services/matching && python -m pytest -q` → fail (no module).
- [ ] **Step 3:** Implement `scorer.py`:
```python
from dataclasses import dataclass
URGENCY = {"TONIGHT": 3.0, "48H": 2.0, "WEEK": 1.0}
@dataclass
class Weights:
    urgency: float = 1.0; unmet: float = 1.0; underserved: float = 1.0
    cold: float = 1.0; distance: float = 1.0; load: float = 1.0
@dataclass
class Candidate:
    bundle_id: str; need_id: str; item_type: str; qty: int; remaining: int; requested: int
    urgency: str; underserved: bool; distance_km: float; cold_factor: float
def score(c: "Candidate", w: "Weights", load: int) -> float:
    unmet_ratio = max(0.0, min(1.0, c.remaining / c.requested)) if c.requested else 0.0
    return (w.urgency * URGENCY.get(c.urgency, 1.0)
            + w.unmet * unmet_ratio
            + w.underserved * (1.0 if c.underserved else 0.0)
            + w.cold * c.cold_factor
            - w.distance * c.distance_km
            - w.load * load)
```
- [ ] **Step 4:** `python -m pytest -q` → pass.
- [ ] **Step 5:** Commit `feat: deterministic matching scorer (python)`.

---

### Task 2: Python rank + best_alternative + reevaluate (TDD)
**Files:**
- Create `services/matching/matching.py`
- Create `services/matching/tests/test_matching.py`

- [ ] **Step 1 (test first):** `test_matching.py`:
```python
from scorer import Candidate, Weights
from matching import rank, best_alternative, reevaluate
def cand(need_id, **kw):
    base = dict(bundle_id="b", need_id=need_id, item_type="BLANKET", qty=10, remaining=25,
                requested=25, urgency="48H", underserved=False, distance_km=0.0, cold_factor=0.0)
    base.update(kw); return Candidate(**base)
def test_rank_orders_desc():
    near = cand("n1", distance_km=0); far = cand("n2", distance_km=10)
    ordered = rank([far, near])
    assert ordered[0][0].need_id == "n1"
def test_best_alternative_excludes_dropped_and_matches_type():
    c_blanket = cand("n2"); c_jacket = cand("n3", item_type="JACKET")
    alt = best_alternative([c_blanket, c_jacket], item_type="BLANKET", exclude_need_id="n1")
    assert alt.need_id == "n2"
def test_best_alternative_none_when_nothing_fits():
    assert best_alternative([cand("n1")], item_type="BLANKET", exclude_need_id="n1") is None
def test_reevaluate_produces_option():
    runs = [{"run_id": "r1", "item_type": "BLANKET", "over_by": 15}]
    opts = reevaluate("n1", runs, [cand("n2")])
    assert opts[0]["new_need_id"] == "n2" and opts[0]["qty"] == 15 and opts[0]["run_id"] == "r1"
def test_reevaluate_empty_when_no_alt():
    opts = reevaluate("n1", [{"run_id": "r1", "item_type": "BLANKET", "over_by": 15}], [])
    assert opts[0]["new_need_id"] is None
```
- [ ] **Step 2:** `python -m pytest -q` → fail.
- [ ] **Step 3:** Implement `matching.py`:
```python
from scorer import Candidate, Weights, score
from explain import explain
def rank(candidates, w: Weights = Weights(), load: int = 0):
    scored = [(c, score(c, w, load)) for c in candidates]
    scored.sort(key=lambda t: t[1], reverse=True)
    return scored
def best_alternative(open_candidates, item_type, exclude_need_id, w: Weights = Weights(), load: int = 0):
    eligible = [c for c in open_candidates if c.item_type == item_type and c.need_id != exclude_need_id]
    ranked = rank(eligible, w, load)
    return ranked[0][0] if ranked else None
def reevaluate(need_id, affected_runs, open_candidates, w: Weights = Weights()):
    out = []
    for r in affected_runs:
        alt = best_alternative(open_candidates, r["item_type"], need_id, w)
        out.append({"run_id": r["run_id"],
                    "new_need_id": alt.need_id if alt else None,
                    "qty": r["over_by"],
                    "explanation": explain(alt) if alt else "No alternative within range; deliver or return."})
    return out
```
- [ ] **Step 4:** `python -m pytest -q` → pass (needs explain.py from Task 3; write a stub now returning "" if ordering Task 3 later — OR do Task 3 first). NOTE: implement `explain.py` (Task 3) before running.
- [ ] **Step 5:** Commit `feat: matching rank/best_alternative/reevaluate (python)` (fold Task 3 if done together).

---

### Task 3: Python explain template (TDD)
**Files:**
- Create `services/matching/explain.py`
- Create `services/matching/tests/test_explain.py`

- [ ] **Step 1 (test first):**
```python
from scorer import Candidate
from explain import explain
def test_explain_mentions_item_and_distance():
    c = Candidate("b","n2","BLANKET",10,5,25,"TONIGHT",True,4.0,0.0)
    s = explain(c)
    assert "BLANKET" in s and "4" in s and "%" in s
```
- [ ] **Step 2:** Run → fail.
- [ ] **Step 3:** Implement:
```python
def explain(c) -> str:
    pct = round(100 * (c.remaining / c.requested)) if c.requested else 0
    tag = "underserved shelter, " if c.underserved else ""
    return f"{c.item_type} x{c.qty}: {tag}{pct}% of need unmet, {c.distance_km:g} km away."
```
- [ ] **Step 4:** Run `python -m pytest -q` (whole suite) → pass.
- [ ] **Step 5:** Commit `feat: matching explanation template (python)`.

> Build order note: implement Task 3 before running Task 2 (matching imports explain).

---

### Task 4: Java RedirectService (TDD)
**Files:**
- Create `services/runs/src/main/java/org/blanketrun/runs/RedirectService.java`
- Test `services/runs/src/test/java/org/blanketrun/runs/RedirectServiceTest.java`

**Interface:** `RedirectService(DynamoDbClient, String table)` with `void redirect(String runId, String newNeedId, int qtyMin)`.

- [ ] **Step 1 (test first):** `RedirectServiceTest` (local): seed ALLOC#b1 CLAIMED org1; PLEDGE#n1 {pledged 10, remaining 15, orgId org1, OPEN}; PLEDGE#n2 {pledged 0, remaining 30, orgId org1, OPEN}; RUN#r1 {state PICKED_UP, bundleId b1, needId n1, volunteerId u1, orgId org1, qty 10}. `redirect("r1","n2",0)` →
  - PLEDGE#n1 pledged 0, remaining 25 (restored).
  - PLEDGE#n2 pledged 10, remaining 20.
  - RUN#r1 needId n2, state REDIRECTED.
  Also: cross-org new need (n3 orgId org2) → ApiError 409; new need without room (n4 remaining 5, qty 10) → 409.
- [ ] **Step 2:** Run → compile fail.
- [ ] **Step 3:** Implement per spec §3.5 (read RUN; TransactWriteItems: old PLEDGE pledged-=q/remaining+=q cond attribute_exists; new PLEDGE pledged+=q/remaining-=q cond `#s=:open AND remaining>=:q AND orgId=:org`; RUN SET needId=:new, GSI2PK=:g2, #st=:red; names {#s:status,#st:state}; catch TransactionCanceledException → ApiError 409 REDIRECT_TARGET_UNAVAILABLE). q = run.qty if qtyMin<=0 else min(run.qty, qtyMin).
- [ ] **Step 4:** Run `./mvnw -q -pl runs -am test -Dtest=RedirectServiceTest -Dsurefire.failIfNoSpecifiedTests=false` → green.
- [ ] **Step 5:** Commit `feat: RedirectService atomic re-pledge (mid-route redirect write)`.

---

### Task 5: Close-out + cross-lane contract
**Files:** Modify `BUILD_LOG.md`; create `services/matching/README.md` (the contract).
- [ ] **Step 1:** `README.md`: document Candidate shape, that `reevaluate(...)` options `{run_id,new_need_id,qty}` feed Java `RedirectService.redirect(runId,newNeedId,qtyMin)`, and the deferred wiring (event trigger, GSI2 finder, Bedrock explanation, geo).
- [ ] **Step 2:** Run both suites: `cd services/matching && python -m pytest -q` and `cd services && ./mvnw -q test`. Capture totals.
- [ ] **Step 3:** Append "Slice E — DONE" to BUILD_LOG (python test count, java total, deferred). Commit `docs: slice E close-out + matching contract`.

## Self-Review
- Spec §3.1 scorer → Task 1; §3.2 matching → Task 2; §3.3 explain → Task 3; §3.5 RedirectService → Task 4; §3.4 contract → Task 5. ✓
- Build order: explain (Task 3) before matching run (Task 2) — noted. ✓
- No placeholders; full code shown. ✓
- Types: `Candidate`/`Weights`/`score` consistent; `RedirectService.redirect(String,String,int)`. ✓
