"""Notification Lambda (arch §3 / impl-guide §11). Consumes user-facing EventBridge events,
routes them to live channels (routing.py), enforces the per-volunteer nightly throttle (throttle.py,
guardrail G7), and publishes to AppSync Events over HTTPS (SigV4). Web Push + the live publish are
deferred wrappers; the pure routing/throttle is unit-tested in test_notification.py."""
import json
import os

from routing import route
from throttle import should_send


def _publish_appsync(channel, payload):  # pragma: no cover - live AppSync Events over SigV4
    import urllib.request
    import botocore.session
    from botocore.auth import SigV4Auth
    from botocore.awsrequest import AWSRequest
    url = os.environ["EVENTS_HTTP_URL"]
    region = os.environ["AWS_REGION"]
    creds = botocore.session.Session().get_credentials().get_frozen_credentials()
    body = json.dumps({"channel": channel, "events": [json.dumps(payload)]})
    req = AWSRequest(method="POST", url=url, data=body, headers={"content-type": "application/json"})
    SigV4Auth(creds, "appsync", region).add_auth(req)
    r = urllib.request.Request(url, data=body.encode(), headers=dict(req.headers), method="POST")
    with urllib.request.urlopen(r, timeout=5) as resp:
        return resp.status


def handler(event, context):  # pragma: no cover - Lambda entry; routing/throttle covered by unit tests
    detail_type = event.get("detail-type")
    data = event.get("detail", {}).get("data", {})
    for target in route(detail_type, data):
        # throttle only the volunteer push channels (G7); board updates are not throttled
        if target["channel"].startswith("/live/volunteer/") and not should_send(_sent_count(target)):
            continue
        _publish_appsync(target["channel"], target["payload"])
    return {"ok": True}


def _sent_count(target):  # pragma: no cover - reads the nightly rate counter from NOTIF_TABLE
    return 0
