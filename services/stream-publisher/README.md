# Stream publisher (Python) — the transactional-outbox backbone

Turns DynamoDB item writes into EventBridge events (ADR-015, architecture §4/§8). No dual-writes: a
service writes **only** to its table, and the event rides on the same item via `lastEvent` /
`lastEventData`. This Lambda reads the table's stream and forwards those as events.

## The outbox contract
A mutating service write includes two extra attributes on the changed item:
- `lastEvent` — the detail-type (e.g. `NeedPosted`), from a server-side allowlist.
- `lastEventData` — `EventJson.data(payload)`: the JSON of the domain payload.

The publisher emits one EventBridge entry per such write:
```json
{
  "Source": "blanketrun.needs",
  "DetailType": "NeedPosted",
  "EventBusName": "blanketrun",
  "Detail": {
    "eventId": "<uuid>",
    "eventVersion": 1,
    "occurredAt": "2027-01-01T00:00:00Z",
    "orgId": "org1",
    "data": { "type": "NeedPosted", "needId": "need1", "requested": 25, "...": "..." }
  }
}
```
Consumed by Java `ProjectionHandler.handle(detailType, detailJson)` (`services/runs/.../ProjectionHandler.java`):
`detail.data` deserializes straight into the matching `*EventPayload` → `RunsProjector.apply(...)`.

## Safety
- **Allowlist** — only known `DetailType`s are forwarded; an item with an unknown `lastEvent` is dropped (anti-spoofing).
- **Chunking** — entries sent in batches of ≤10 (EventBridge `PutEvents` limit).
- **Partial-batch failures** — failed entries' stream SequenceNumbers are returned in `batchItemFailures` so only those records are retried; `onFailure` → SQS DLQ.

## Run tests
```
cd services/stream-publisher && python -m pytest -q
```

## Deferred
Live deploy (CDK in `amplify/stacks/events-stack.ts`); the `ProjectionLambda` entrypoint wrapping `ProjectionHandler`; outbox emission on the remaining mutations (Needs update/cancel/receipt) and in Inventory/Org/Runs — identical mechanical pattern; real ULID `eventId` + actor/cityId in the envelope.
