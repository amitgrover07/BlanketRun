from routing import route
from throttle import should_send, DEFAULT_LIMIT


def test_redirect_goes_to_volunteer_channel():
    out = route("RedirectSuggested", {"volunteerId": "u1", "orgId": "org1"})
    assert out == [{"channel": "/live/volunteer/u1", "payload": {"type": "RedirectSuggested", "volunteerId": "u1", "orgId": "org1"}}]


def test_need_change_goes_to_org_board():
    out = route("NeedChanged", {"orgId": "org1", "needId": "n1"})
    assert out[0]["channel"] == "/live/org/org1"


def test_unknown_event_routes_nowhere():
    assert route("SomethingInternal", {"orgId": "org1"}) == []


def test_throttle_blocks_over_limit():
    assert should_send(0) is True
    assert should_send(DEFAULT_LIMIT - 1) is True
    assert should_send(DEFAULT_LIMIT) is False          # guardrail G7: <= 3/night
    assert should_send(1, limit=1) is False
