from scorer import Candidate
from explain import explain


def test_explain_mentions_item_and_distance():
    c = Candidate("b", "n2", "BLANKET", 10, 5, 25, "TONIGHT", True, 4.0, 0.0)
    s = explain(c)
    assert "BLANKET" in s and "4" in s and "%" in s
