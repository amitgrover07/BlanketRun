"""Deterministic run-matching score (PRD 01 §16.1 AI-2). Pure, no AWS, no LLM."""
from dataclasses import dataclass

URGENCY = {"TONIGHT": 3.0, "48H": 2.0, "WEEK": 1.0}


@dataclass
class Weights:
    urgency: float = 1.0
    unmet: float = 1.0
    underserved: float = 1.0
    cold: float = 1.0
    distance: float = 1.0
    load: float = 1.0


@dataclass
class Candidate:
    bundle_id: str
    need_id: str
    item_type: str
    qty: int
    remaining: int
    requested: int
    urgency: str
    underserved: bool
    distance_km: float
    cold_factor: float


def score(c: Candidate, w: Weights, load: int) -> float:
    unmet_ratio = max(0.0, min(1.0, c.remaining / c.requested)) if c.requested else 0.0
    return (w.urgency * URGENCY.get(c.urgency, 1.0)
            + w.unmet * unmet_ratio
            + w.underserved * (1.0 if c.underserved else 0.0)
            + w.cold * c.cold_factor
            - w.distance * c.distance_km
            - w.load * load)
