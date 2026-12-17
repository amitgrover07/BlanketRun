from scorer import Candidate
from matching import rank, best_alternative, reevaluate


def cand(need_id, **kw):
    base = dict(bundle_id="b", need_id=need_id, item_type="BLANKET", qty=10, remaining=25,
                requested=25, urgency="48H", underserved=False, distance_km=0.0, cold_factor=0.0)
    base.update(kw)
    return Candidate(**base)


def test_rank_orders_desc():
    near = cand("n1", distance_km=0)
    far = cand("n2", distance_km=10)
    ordered = rank([far, near])
    assert ordered[0][0].need_id == "n1"


def test_best_alternative_excludes_dropped_and_matches_type():
    c_blanket = cand("n2")
    c_jacket = cand("n3", item_type="JACKET")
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
