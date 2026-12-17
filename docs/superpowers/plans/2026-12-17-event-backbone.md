# Stream Publisher + Event Backbone — Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: superpowers:executing-plans. Checkbox steps.

**Goal:** Transactional-outbox event backbone — stream-publisher Lambda + projector Lambda adapter + Needs outbox emission, all unit-tested; CDK wiring type-checked (not deployed).

## Global Constraints
- Python 3.11 (`python -m pytest`); stdlib only in the pure publisher path.
- Java: add `jackson-databind` 2.18.2 to common-java (shared). `./mvnw` from `services/`.
- Envelope per architecture §4.1. Event detail-type = the item's `lastEvent`.
- After each task append a BUILD_LOG entry in the same commit. Conventional Commits.

---

### Task 1: EventJson helper + Jackson (common-java)
**Files:**
- Modify `services/common-java/pom.xml` (add jackson-databind 2.18.2)
- Create `services/common-java/src/main/java/org/blanketrun/common/EventJson.java`
- Test `services/common-java/src/test/java/org/blanketrun/common/EventJsonTest.java`

- [ ] **Step 1 (test first):**
```java
package org.blanketrun.common;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
class EventJsonTest {
  @Test void serializesPayloadFields() {
    var p = new NeedEventPayload(NeedEventPayload.POSTED, "need1", "sh1", "org1", "BLANKET", 25, 0, 1);
    String json = EventJson.data(p);
    assertTrue(json.contains("\"needId\":\"need1\""));
    assertTrue(json.contains("\"requested\":25"));
  }
}
```
- [ ] **Step 2:** `./mvnw -q -pl common-java test -Dtest=EventJsonTest -Dsurefire.failIfNoSpecifiedTests=false` → fail.
- [ ] **Step 3:** Add jackson-databind dep. Implement:
```java
package org.blanketrun.common;
import com.fasterxml.jackson.databind.ObjectMapper;
public final class EventJson {
  private static final ObjectMapper M = new ObjectMapper();
  private EventJson() {}
  public static String data(Object payload) {
    try { return M.writeValueAsString(payload); }
    catch (Exception e) { throw new IllegalStateException("event serialize failed", e); }
  }
}
```
  (Jackson serializes record accessors; `type` etc. included — harmless. The projector reads named fields.)
- [ ] **Step 4:** `./mvnw -q -pl common-java install` → test passes, installs jar+test-jar.
- [ ] **Step 5:** Commit `feat: EventJson helper + jackson (common-java)`.

---

### Task 2: Stream publisher (Python, TDD)
**Files:**
- Create `services/stream-publisher/app.py`
- Create `services/stream-publisher/pytest.ini` (`[pytest]\ntestpaths = tests\npythonpath = .`)
- Create `services/stream-publisher/tests/test_publisher.py`

- [ ] **Step 1 (test first):**
```python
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
    assert d["orgId"] == "org1" and d["data"]["needId"] == "need1"
def test_skips_non_event_write():
    sink = []
    record_handler(rec({"foo": {"S": "bar"}}), sink, source="s", bus="b")
    assert sink == []
```
- [ ] **Step 2:** `cd services/stream-publisher && python -m pytest -q` → fail.
- [ ] **Step 3:** Implement `app.py` (pure `record_handler` + an AWS `handler` that batches). Deserialize DynamoDB `{"S":..}`/`{"N":..}` minimally for the fields used:
```python
import json, uuid

def _v(av):
    if "S" in av: return av["S"]
    if "N" in av: return int(av["N"]) if av["N"].lstrip("-").isdigit() else float(av["N"])
    return None

def record_handler(record, sink, source, bus):
    img = record.get("dynamodb", {}).get("NewImage") or {}
    if "lastEvent" not in img:
        return
    detail = {
        "eventId": str(uuid.uuid4()),
        "eventVersion": 1,
        "occurredAt": _v(img.get("updatedAt") or img.get("createdAt") or {"S": ""}),
        "orgId": _v(img.get("orgId", {"S": None})),
        "data": json.loads(_v(img["lastEventData"])),
    }
    sink.append({"Source": source, "DetailType": _v(img["lastEvent"]),
                 "EventBusName": bus, "Detail": json.dumps(detail)})

def handler(event, context):
    import os, boto3
    client = boto3.client("events")
    entries = []
    for r in event.get("Records", []):
        record_handler(r, entries, os.environ["EVENT_SOURCE"], os.environ["BUS_NAME"])
    if entries:
        client.put_events(Entries=entries)
    return {"batchItemFailures": []}
```
- [ ] **Step 4:** `python -m pytest -q` → pass.
- [ ] **Step 5:** Commit `feat: DynamoDB-stream publisher lambda (python)`.

---

### Task 3: Needs outbox emission (TDD)
**Files:**
- Modify `services/needs/src/main/java/org/blanketrun/needs/NeedsService.java`
- Modify `services/needs/src/test/java/org/blanketrun/needs/NeedsServiceTest.java`

- [ ] **Step 1 (test first):** add to NeedsServiceTest:
```java
@Test void postWritesOutboxFields() {
  var out = svc.postNeeds(new PostNeedsCommand("sh1", "org1", "del",
      java.util.List.of(new NeedLine("BLANKET", "ADULT", 25, "TONIGHT"))));
  var item = getNeed("sh1", out.get(0).needId());
  assertEquals("NeedPosted", item.get("lastEvent").s());
  assertTrue(item.get("lastEventData").s().contains("\"requested\":25"));
}
```
- [ ] **Step 2:** Run → fail (no lastEvent field).
- [ ] **Step 3:** In `NeedsService`: for each emitted payload, set `lastEvent` + `lastEventData` on the item.
  - `postNeeds`: add `Map.entry("lastEvent", s(NeedEventPayload.POSTED))` and `Map.entry("lastEventData", s(EventJson.data(payload)))` to the PutItem (build the payload before the put).
  - `applyVersioned`/`confirmReceipt`: extend the UpdateExpression with `, lastEvent = :le, lastEventData = :led` and add those values (serialize the returned payload after building it — restructure so the payload is built, then written; simplest: do the update, then a second lightweight UpdateItem setting the two fields, OR include them in the same update using the known detail-type and a pre-serialized data map). Use the same-update approach: pass detailType + a data JSON built from the known fields.
  (Import `org.blanketrun.common.EventJson`.)
- [ ] **Step 4:** `./mvnw -q -pl needs -am test -Dsurefire.failIfNoSpecifiedTests=false` → green.
- [ ] **Step 5:** `./mvnw -q install -DskipTests`. Commit `feat: Needs service writes transactional-outbox fields`.

---

### Task 4: Projector Lambda adapter (Java, TDD)
**Files:**
- Modify `services/runs/pom.xml` (jackson already via common-java; ensure available)
- Create `services/runs/src/main/java/org/blanketrun/runs/ProjectionHandler.java`
- Test `services/runs/src/test/java/org/blanketrun/runs/ProjectionHandlerTest.java`

**Interface:** `ProjectionHandler(RunsProjector)` with `void handle(String detailType, String detailJson)`.

- [ ] **Step 1 (test first):** `ProjectionHandlerTest` (local): build `detailJson = {"orgId":"org1","data":{...}}` for NeedPosted (needId,shelterId,orgId,itemType,requested,receivedDelta,version) → handle → assert PLEDGE remaining=requested; same for BundleCreated (bundleId,orgId,pointId,qtyTotal,version) → ALLOC AVAILABLE; unknown type → no-op (no throw).
- [ ] **Step 2:** Run → compile fail.
- [ ] **Step 3:** Implement: parse `detailJson` with Jackson to a tree; read `data` node; `switch(detailType)` building the right payload (pull fields with defaults) → `projector.apply(payload)`. Unknown → return.
- [ ] **Step 4:** `./mvnw -q -pl runs -am test -Dtest=ProjectionHandlerTest -Dsurefire.failIfNoSpecifiedTests=false` → green.
- [ ] **Step 5:** Commit `feat: ProjectionHandler (EventBridge event -> RunsProjector)`.

---

### Task 5: CDK events-stack (type-checked, not deployed)
**Files:** Create `amplify/stacks/events-stack.ts`
- [ ] **Step 1:** `buildEventBackbone(stack, deps)` using aws-cdk-lib: `events.EventBus`, `sqs.Queue` (DLQ), a `lambda.Function` (PYTHON_3_12, code from `services/stream-publisher`), `lambda.StartingPosition.LATEST` `DynamoEventSource` per table with `reportBatchItemFailures`, `onFailure` DLQ, and an `events.Rule` (source prefix `blanketrun.`) → Java projector `lambda.Function`. Grant `bus.grantPutEventsTo(publisher)`. (Imports: aws-cdk-lib/aws-lambda, aws-lambda-event-sources, aws-events, aws-events-targets, aws-sqs, aws-dynamodb.)
- [ ] **Step 2:** `cd amplify && npm install aws-cdk-lib@2.173.2 || true; npx tsc --noEmit` → exit 0. (event-source + lambda types ship with aws-cdk-lib.)
- [ ] **Step 3:** Commit `feat: CDK event backbone (streams -> publisher -> bus -> projector), not deployed`.

---

### Task 6: Close-out + envelope contract
**Files:** Create `services/stream-publisher/README.md`; modify `BUILD_LOG.md`.
- [ ] **Step 1:** README: the envelope JSON (architecture §4.1), the outbox contract (`lastEvent`/`lastEventData` on items → publisher → bus → `ProjectionHandler`), and the deferred follow-up (Inventory/Org/Runs outbox emission, live deploy).
- [ ] **Step 2:** Run all: `cd services/stream-publisher && python -m pytest -q`; `cd services/matching && python -m pytest -q`; `cd services && ./mvnw -q test`; `cd amplify && npx tsc --noEmit`. Capture totals.
- [ ] **Step 3:** Append "Slice F — DONE" to BUILD_LOG. Commit `docs: slice F close-out + envelope contract`.

## Self-Review
- Spec §2.1 EventJson → Task 1; §2.2 publisher → Task 2; §2.3 Needs outbox → Task 3; §2.4 ProjectionHandler → Task 4; §2.5 CDK → Task 5; contract → Task 6. ✓
- Build order: EventJson (Task 1) before Needs outbox (Task 3) and before install. ✓
- Types: `EventJson.data(Object)`, `ProjectionHandler.handle(String,String)`, publisher `record_handler(record, sink, source, bus)`. ✓
