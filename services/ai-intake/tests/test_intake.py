from intake import strip_pii, apply_guardrails, parse, ITEM_TYPES


def test_strip_pii_masks_phone():
    assert "[phone]" in strip_pii("call me 9876543210 for 25 kambal")
    assert "9876543210" not in strip_pii("9876543210")


def test_guardrails_drop_item_without_evidence():
    text = "aaj 40 log, 25 kambal chahiye"
    draft = {"headcount": 40, "urgency": "TONIGHT", "confidence": 0.9,
             "items": [{"type": "BLANKET", "qty": 25, "evidence": "25 kambal"},
                       {"type": "JACKET", "qty": 10, "evidence": "10 jacket"}]}  # not in text
    out = apply_guardrails(draft, text)
    types = {i["type"] for i in out["items"]}
    assert types == {"BLANKET"}


def test_guardrails_drop_item_with_empty_evidence():
    text = "aaj 40 log, 25 kambal chahiye"
    draft = {"headcount": 40, "urgency": "TONIGHT", "confidence": 0.9,
             "items": [{"type": "BLANKET", "qty": 25, "evidence": ""}]}   # fail-closed
    assert apply_guardrails(draft, text)["items"] == []


def test_guardrails_absolute_cap_without_headcount():
    text = "bahut saare kambal chahiye 5000 kambal"
    draft = {"urgency": "WEEK", "confidence": 0.5,
             "items": [{"type": "BLANKET", "qty": 5000, "evidence": "5000 kambal"}]}
    assert apply_guardrails(draft, text)["items"] == []   # > ABS_MAX_QTY, no headcount


def test_strip_pii_masks_separated_phone_and_email():
    masked = strip_pii("ring 98765 43210 or me@x.org")
    assert "98765" not in masked and "me@x.org" not in masked


def test_guardrails_drop_qty_over_3x_headcount():
    text = "40 log, 250 kambal"
    draft = {"headcount": 40, "urgency": "TONIGHT", "confidence": 0.9,
             "items": [{"type": "BLANKET", "qty": 250, "evidence": "250 kambal"}]}
    out = apply_guardrails(draft, text)
    assert out["items"] == []        # 250 > 3*40


def test_parse_strips_pii_and_applies_guardrails():
    captured = {}

    def fake_model(clean_text):
        captured["seen"] = clean_text
        return {"headcount": 40, "urgency": "TONIGHT", "confidence": 0.95,
                "items": [{"type": "BLANKET", "qty": 25, "evidence": "25 kambal"}]}

    draft = parse("9876543210 aaj 40 log, 25 kambal chahiye", fake_model)
    assert "[phone]" in captured["seen"]            # model never sees the phone number
    assert draft["items"][0]["type"] == "BLANKET" and draft["items"][0]["qty"] == 25


def test_item_types_are_known():
    assert "BLANKET" in ITEM_TYPES and "JACKET" in ITEM_TYPES
