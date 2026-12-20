"""DynamoDB-Stream publisher (ADR-015 / impl-guide 03 §8).

Turns item writes that carry `lastEvent` / `lastEventData` into EventBridge events.
The pure `record_handler` is unit-tested with constructed records; `handler` is the Lambda entry.
"""
import json
import uuid

# Anti-spoofing: only known domain event names are ever forwarded. An item carrying an
# unrecognised `lastEvent` is dropped rather than echoed onto the bus.
ALLOWED_DETAIL_TYPES = {
    "NeedPosted", "NeedChanged", "NeedCancelled", "NeedReceived",
    "BundleCreated", "BundleVoided", "BundleAdjusted", "UserApproved",
    "ShelterRegistered", "CollectionPointRegistered",
    "RunClaimed", "RunReleased", "RunExpired", "RunPickedUp",
    "RunDelivered", "RunRedirected", "RunReturned", "RunNeedsAttention",
}

EVENTBRIDGE_MAX_ENTRIES = 10  # PutEvents hard limit per call


def _v(av):
    if av is None:
        return None
    if "S" in av:
        return av["S"]
    if "N" in av:
        n = av["N"]
        return int(n) if n.lstrip("-").isdigit() else float(n)
    return None


def record_handler(record, sink, source, bus):
    """Append one EventBridge entry per event-carrying stream record. No AWS calls."""
    dynamo = record.get("dynamodb", {})
    img = dynamo.get("NewImage") or {}
    if "lastEvent" not in img:
        return  # not an event-carrying write
    if "lastEventData" not in img:
        return  # event flag without a payload (e.g. a legacy write) -> skip, never crash the batch
    # Skip writes that did not change the event (e.g. a mutation that left lastEventData untouched):
    # otherwise a non-event update would re-emit the previous, stale event.
    old = dynamo.get("OldImage") or {}
    if "lastEventData" in old and _v(old.get("lastEventData")) == _v(img.get("lastEventData")):
        return
    detail_type = _v(img["lastEvent"])
    if detail_type not in ALLOWED_DETAIL_TYPES:
        return  # anti-spoofing: never forward an unknown event name
    occurred = _v(img.get("updatedAt")) or _v(img.get("createdAt"))
    detail = {
        "eventId": str(uuid.uuid4()),
        "eventVersion": 1,
        "occurredAt": occurred,
        "orgId": _v(img.get("orgId")),
        "cityId": _v(img.get("cityId")),
        "data": json.loads(_v(img["lastEventData"])),
    }
    sink.append({
        "Source": source,
        "DetailType": detail_type,
        "EventBusName": bus,
        "Detail": json.dumps(detail),
    })


def handler(event, context):
    import os
    import boto3
    client = boto3.client("events")
    source = os.environ["EVENT_SOURCE"]
    bus = os.environ["BUS_NAME"]

    # pair each entry with its record's stream sequence number for partial-batch failure reporting
    pairs = []
    for r in event.get("Records", []):
        tmp = []
        record_handler(r, tmp, source, bus)
        seq = r.get("dynamodb", {}).get("SequenceNumber")
        for e in tmp:
            pairs.append((seq, e))

    failures = []
    for i in range(0, len(pairs), EVENTBRIDGE_MAX_ENTRIES):
        chunk = pairs[i:i + EVENTBRIDGE_MAX_ENTRIES]
        resp = client.put_events(Entries=[e for _, e in chunk])
        if resp.get("FailedEntryCount"):
            for (seq, _entry), res in zip(chunk, resp.get("Entries", [])):
                if res.get("ErrorCode") and seq:
                    failures.append({"itemIdentifier": seq})
    # dedupe (a record can map to a single entry here, but guard anyway)
    seen = set()
    unique = [f for f in failures if not (f["itemIdentifier"] in seen or seen.add(f["itemIdentifier"]))]
    return {"batchItemFailures": unique}
