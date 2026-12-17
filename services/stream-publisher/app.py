"""DynamoDB-Stream publisher (ADR-015 / impl-guide 03 §8).

Turns item writes that carry `lastEvent` / `lastEventData` into EventBridge events.
The pure `record_handler` is unit-tested with constructed records; `handler` is the Lambda entry.
"""
import json
import uuid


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
    img = record.get("dynamodb", {}).get("NewImage") or {}
    if "lastEvent" not in img:
        return  # not an event-carrying write
    occurred = _v(img.get("updatedAt")) or _v(img.get("createdAt"))
    detail = {
        "eventId": str(uuid.uuid4()),
        "eventVersion": 1,
        "occurredAt": occurred,
        "orgId": _v(img.get("orgId")),
        "data": json.loads(_v(img["lastEventData"])),
    }
    sink.append({
        "Source": source,
        "DetailType": _v(img["lastEvent"]),
        "EventBusName": bus,
        "Detail": json.dumps(detail),
    })


def handler(event, context):
    import os
    import boto3
    client = boto3.client("events")
    entries = []
    for r in event.get("Records", []):
        record_handler(r, entries, os.environ["EVENT_SOURCE"], os.environ["BUS_NAME"])
    if entries:
        client.put_events(Entries=entries)
    return {"batchItemFailures": []}
