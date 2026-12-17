"""Per-volunteer notification throttle (guardrail G7: <= 3 push/volunteer/night)."""

DEFAULT_LIMIT = 3


def should_send(sent_count: int, limit: int = DEFAULT_LIMIT) -> bool:
    return sent_count < limit
