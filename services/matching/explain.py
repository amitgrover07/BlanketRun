"""Template explanation for a matched run. LLM/Bedrock explanation deferred behind a flag."""


def explain(c) -> str:
    pct = round(100 * (c.remaining / c.requested)) if c.requested else 0
    tag = "underserved shelter, " if c.underserved else ""
    return f"{c.item_type} x{c.qty}: {tag}{pct}% of need unmet, {c.distance_km:g} km away."
