"""AI-1 Kambal parser (PRD 01 §16.1, impl-guide 03 §12): free text -> structured need draft.

The LLM call is injected (`model_fn`) so the pipeline — PII stripping, grounding, and the
anti-hallucination guardrails — is fully unit-tested without Bedrock. Human-in-the-loop: this
returns a draft to confirm; nothing is saved here.
"""
import re

ITEM_TYPES = ["BLANKET", "JACKET", "SWEATER", "SHAWL", "SOCKS", "CAP", "MAT", "GLOVES"]
ABS_MAX_QTY = 1000          # hard ceiling even when headcount is unknown
MIN_EVIDENCE_LEN = 3        # evidence must be a meaningful span, not a stray char

# Indian mobile numbers allowing interior spaces / hyphens / dots between digit runs.
_PHONE = re.compile(r"(?:\+?91[\s\-.]?)?[6-9]\d(?:[\s\-.]?\d){8}")
_EMAIL = re.compile(r"[A-Za-z0-9._%+\-]+@[A-Za-z0-9.\-]+\.[A-Za-z]{2,}")


def strip_pii(text: str) -> str:
    masked = _EMAIL.sub("[email]", text)
    masked = _PHONE.sub("[phone]", masked)
    return masked[:1000]


def apply_guardrails(draft: dict, source_text: str) -> dict:
    """Keep only grounded, sanity-checked items (anti-hallucination G11):
    - evidence must be present AND fully contained in the source text (fail-closed);
    - qty must not exceed 3x headcount (when known) nor an absolute ceiling."""
    lowered = source_text.lower()
    hc = draft.get("headcount")
    cap = 3 * hc if hc else ABS_MAX_QTY
    kept = []
    for it in draft.get("items", []):
        ev = (it.get("evidence") or "").strip().lower()
        if len(ev) < MIN_EVIDENCE_LEN or ev not in lowered:
            continue  # ungrounded -> drop
        if it.get("qty", 0) > cap or it.get("qty", 0) < 1:
            continue  # quantity out of sane bounds -> drop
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
