from scorer import Candidate, Weights, score


def cand(**kw):
    base = dict(bundle_id="b", need_id="n", item_type="BLANKET", qty=10, remaining=25,
                requested=25, urgency="TONIGHT", underserved=False, distance_km=0.0, cold_factor=0.0)
    base.update(kw)
    return Candidate(**base)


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
