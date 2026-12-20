import json
from app import record_handler


def rec(image):
    return {"dynamodb": {"NewImage": image}}


def test_builds_entry_for_event_write():
    sink = []
    img = {"lastEvent": {"S": "NeedPosted"},
           "lastEventData": {"S": json.dumps({"needId": "need1", "requested": 25})},
           "orgId": {"S": "org1"}, "createdAt": {"S": "2027-01-01T00:00:00Z"}}
    record_handler(rec(img), sink, source="blanketrun.needs", bus="bus")
    assert len(sink) == 1
    e = sink[0]
    assert e["DetailType"] == "NeedPosted" and e["Source"] == "blanketrun.needs"
    d = json.loads(e["Detail"])
    assert d["orgId"] == "org1" and d["data"]["needId"] == "need1" and d["data"]["requested"] == 25


def test_forwards_city_id():
    sink = []
    img = {"lastEvent": {"S": "RunClaimed"},
           "lastEventData": {"S": json.dumps({"runId": "r1"})},
           "orgId": {"S": "org1"}, "cityId": {"S": "ncr"}, "createdAt": {"S": "2027-01-01T00:00:00Z"}}
    record_handler(rec(img), sink, source="s", bus="b")
    assert json.loads(sink[0]["Detail"])["cityId"] == "ncr"


def test_skips_non_event_write():
    sink = []
    record_handler(rec({"foo": {"S": "bar"}}), sink, source="s", bus="b")
    assert sink == []


def test_skips_event_flag_without_payload():
    sink = []
    img = {"lastEvent": {"S": "RunClaimed"}, "orgId": {"S": "org1"}}  # no lastEventData
    record_handler(rec(img), sink, source="s", bus="b")
    assert sink == []   # must not KeyError / poison the batch


def test_skips_when_event_unchanged_from_old_image():
    sink = []
    same = {"S": json.dumps({"needId": "n1", "requested": 25})}
    rec_same = {"dynamodb": {
        "NewImage": {"lastEvent": {"S": "NeedPosted"}, "lastEventData": same, "orgId": {"S": "org1"}},
        "OldImage": {"lastEvent": {"S": "NeedPosted"}, "lastEventData": same},
    }}
    record_handler(rec_same, sink, source="s", bus="b")
    assert sink == []   # non-event update must not re-emit the stale event


def test_skips_unknown_detail_type_anti_spoof():
    sink = []
    img = {"lastEvent": {"S": "EvilForgedEvent"},
           "lastEventData": {"S": json.dumps({"x": 1})}, "orgId": {"S": "attacker"}}
    record_handler(rec(img), sink, source="s", bus="b")
    assert sink == []   # unknown event names are never forwarded


def test_occurred_at_falls_back_to_created_at():
    sink = []
    img = {"lastEvent": {"S": "NeedPosted"},
           "lastEventData": {"S": json.dumps({"needId": "n"})},
           "createdAt": {"S": "2027-02-02T00:00:00Z"}}
    record_handler(rec(img), sink, source="s", bus="b")
    assert json.loads(sink[0]["Detail"])["occurredAt"] == "2027-02-02T00:00:00Z"


def test_forwards_run_returned():
    sink = []
    img = {"lastEvent": {"S": "RunReturned"},
           "lastEventData": {"S": json.dumps({"runId": "r1"})},
           "orgId": {"S": "org1"}, "createdAt": {"S": "2027-02-02T00:00:00Z"}}
    record_handler(rec(img), sink, source="s", bus="b")
    assert len(sink) == 1 and sink[0]["DetailType"] == "RunReturned"
