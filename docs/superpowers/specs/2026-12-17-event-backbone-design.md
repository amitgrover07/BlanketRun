# Design Spec — Slice F: Stream publisher + event backbone

| | |
|---|---|
| **Date** | 2026-12-17 |
| **Slice** | F (depends on A–E) |
| **Source docs** | `02-architecture.md` §4 (outbox via streams, §4.1 envelope), §8 (stream publisher); `03-aws-implementation-guide.md` §8; ADR-015 |
| **Status** | Approved 2026-12-17 |

## 1. Goal
Replace in-process `projector.apply(...)` with the real transactional-outbox backbone: service writes carry `lastEvent`/`lastEventData`; a stream-publisher Lambda turns DynamoDB-Stream records into EventBridge events; a projector Lambda consumes them. Lambda logic + CDK are written and unit-tested; live deploy deferred (no AWS this session).

## 2. Units

### 2.1 Event envelope + `EventJson` (common-java, + Jackson)
- Add `com.fasterxml.jackson.core:jackson-databind` (2.18.2) to common-java.
- `EventJson.data(Object payload) -> String` — serialize a payload record's fields to a JSON string for `lastEventData`.
- Envelope (architecture §4.1), built by the publisher: `{source, detail-type, detail:{eventId, eventVersion, occurredAt, orgId, data:<parsed lastEventData>}}`.

### 2.2 Stream publisher — Python `services/stream-publisher/app.py`
`record_handler(record, put_entries)` (pure, injectable sink):
- read `NewImage`; if no `lastEvent` → skip (not an event-carrying write).
- build an EventBridge entry: `{"Source": SOURCE, "DetailType": lastEvent, "EventBusName": BUS, "Detail": json.dumps({"eventId":…, "eventVersion":1, "occurredAt": updatedAt|createdAt, "orgId": orgId, "data": json.loads(lastEventData)})}`.
- `handler(event, context)` iterates `event["Records"]`, deserializes DynamoDB images, calls `record_handler`, batches to `events.put_events`. Partial-batch failure reporting + DLQ noted (deferred wiring).
- pytest with constructed records + a list sink; no boto3 calls in the pure path.

### 2.3 Needs service outbox emission (worked example)
`postNeeds`/`updateNeed`/`cancelNeed`/`confirmReceipt` additionally write `lastEvent` (= detail-type) and `lastEventData` (= `EventJson.data(payload)`) onto the Need item. (`confirmReceipt`/`update`/`cancel` use UpdateExpression → add the two fields there.) Test asserts both fields are present and `lastEventData` parses to the expected data.

### 2.4 Projector Lambda adapter — Java `ProjectionHandler` (runs)
`ProjectionHandler(RunsProjector)` with `handle(String detailType, String detailJson)`:
- parse `detailJson` → `data` map; dispatch by `detailType`:
  - `NeedPosted|NeedChanged|NeedCancelled|NeedReceived` → build `NeedEventPayload` → `apply`.
  - `BundleCreated|BundleVoided|BundleAdjusted` → `BundleEventPayload` → `apply`.
  - `UserApproved` → `UserEventPayload` → `apply`.
- unknown detail-type → ignore.
- Jackson for parsing. Test: feed a sample `NeedPosted` and `BundleCreated` detail JSON → assert PLEDGE/ALLOC projected (LocalDynamo).

### 2.5 CDK `amplify/stacks/events-stack.ts`
`buildEventBackbone(stack, tables[])`: EventBridge bus (+archive), SQS DLQ, a Python stream-publisher Lambda, DynamoDB-stream event sources for each table (LATEST, batch 25, report-batch-item-failures, onFailure→DLQ), and an EventBridge rule routing `blanketrun.*` events to the Java projector Lambda. Type-checked, not deployed.

## 3. Tests
- Python: publisher builds a correct entry from an event-carrying record; skips a record with no `lastEvent`; `occurredAt` falls back to createdAt.
- Java: `ProjectionHandler` projects a NeedPosted and a BundleCreated detail JSON (PLEDGE remaining = requested; ALLOC AVAILABLE qtyTotal); unknown type is a no-op.
- Needs: after `postNeeds`, the item has `lastEvent = NeedPosted` and `lastEventData` parsing to the item/qty.

## 4. Success criteria
1. `cd services/stream-publisher && python -m pytest` green.
2. `cd services && ./mvnw test` green (ProjectionHandler + Needs outbox).
3. `cd amplify && npx tsc --noEmit` exit 0.
4. BUILD_LOG updated; envelope contract documented.

## 5. Deferred
Live deploy (streams/EventBridge/Lambda); outbox emission in Inventory/Org/Runs (identical mechanical pattern — documented follow-up); EventBridge Pipes (ADR-015 keeps the Lambda); Powertools/SnapStart; real `eventId` ULID + actor/cityId in the envelope; API/Cognito.
