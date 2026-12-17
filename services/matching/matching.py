"""Ranking, redirect selection, and mid-route re-evaluation (deterministic)."""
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
    """For each in-flight run with surplus `over_by`, propose the best alternative open need."""
    out = []
    for r in affected_runs:
        alt = best_alternative(open_candidates, r["item_type"], need_id, w)
        out.append({
            "run_id": r["run_id"],
            "new_need_id": alt.need_id if alt else None,
            "qty": r["over_by"],
            "explanation": explain(alt) if alt else "No alternative within range; deliver or return.",
        })
    return out
