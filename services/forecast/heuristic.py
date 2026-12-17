"""Cold-start demand heuristic (PRD 01 §16.1 AI-3): demand climbs as the night gets colder."""


def expected_need(base: float, tmin: float) -> int:
    return round(base * (1 + 0.08 * max(0.0, 10.0 - tmin)))
