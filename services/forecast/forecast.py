"""Per-zone cold-night demand card: expected need vs stock → gap (PRD 01 §16.1 AI-3)."""
from heuristic import expected_need
from regression import predict


def cold_night_card(zone: str, base: float, days, stock: int, model=None):
    """days = [(date, tmin), ...]. Uses the regression `model` (slope, intercept) if given,
    otherwise the cold-start heuristic. Returns one row per day with the stock gap."""
    rows = []
    for date, tmin in days:
        if model is not None:
            need = round(predict(model, tmin))
        else:
            need = expected_need(base, tmin)
        rows.append({
            "zone": zone,
            "date": date,
            "tmin": tmin,
            "expected_need": need,
            "stock": stock,
            "gap": max(0, need - stock),
        })
    return rows
