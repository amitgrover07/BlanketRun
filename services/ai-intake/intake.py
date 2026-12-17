"""AI-1 Kambal parser (PRD 01 §16.1, impl-guide 03 §12): free text -> structured need draft.

The LLM call is injected (`model_fn`) so the pipeline — PII stripping, grounding, and the
anti-hallucination guardrails — is fully unit-tested without Bedrock. Human-in-the-loop: this
returns a draft to confirm; nothing is saved here.
"""
import re

ITEM_TYPES = ["BLANKET", "JACKET", "SWEATER", "SHAWL", "SOCKS", "CAP", "MAT", "GLOVES"]
_PHONE = re.compile(r"(\+?91[\-\s]?)?[6-9]\d{9}")


def strip_pii(text: str) -> str:
    return _PHONE.sub("[phone]", text)[:1000]


def apply_guardrails(draft: dict, source_text: str) -> dict:
    """Drop items whose evidence isn't in the source (hallucination, G11) or whose qty exceeds
    3x the headcount (quantity sanity)."""
    lowered = source_text.lower()
    hc = draft.get("headcount")
    kept = []
    for it in draft.get("items", []):
        ev = (it.get("evidence") or "").lower()[:12]
        if ev and ev not in lowered:
            continue
        if hc and it.get("qty", 0) > 3 * hc:
            continue
        kept.append(it)
    draft["items"] = kept
    return draft


def parse(text: str, model_fn) -> dict:
    clean = strip_pii(text)
    draft = model_fn(clean)
    return apply_guardrails(draft, clean)


def bedrock_model(clean_text: str):  # pragma: no cover - live Bedrock, deferred
    import json
    import os
    import boto3
    brt = boto3.client("bedrock-runtime")
    model_id = os.environ["MODEL_ID"]
    schema = {"type": "object", "properties": {
        "headcount": {"type": ["integer", "null"]},
        "urgency": {"type": "string", "enum": ["TONIGHT", "48H", "WEEK"]},
        "items": {"type": "array", "items": {"type": "object", "properties": {
            "type": {"type": "string", "enum": ITEM_TYPES},
            "qty": {"type": "integer", "minimum": 1, "maximum": 1000},
            "evidence": {"type": "string"}}, "required": ["type", "qty", "evidence"]}},
        "confidence": {"type": "number"}}, "required": ["urgency", "items", "confidence"]}
    resp = brt.converse(
        modelId=model_id,
        messages=[{"role": "user", "content": [{"text": clean_text}]}],
        toolConfig={"tools": [{"toolSpec": {"name": "record_need",
                    "inputSchema": {"json": schema}}}],
                    "toolChoice": {"tool": {"name": "record_need"}}},
        inferenceConfig={"maxTokens": 600, "temperature": 0})
    for c in resp["output"]["message"]["content"]:
        if "toolUse" in c:
            return c["toolUse"]["input"]
    return {"urgency": "WEEK", "items": [], "confidence": 0.0}


def handler(event, context):  # pragma: no cover - Lambda entry, deferred
    import json
    body = json.loads(event["body"])
    draft = parse(body["text"], bedrock_model)
    return {"statusCode": 200, "headers": {"content-type": "application/json"},
            "body": json.dumps({"draft": draft})}
