"""Per-zone cold-night demand card: expected need vs stock → gap (PRD 01 §16.1 AI-3)."""
from heuristic import expected_need
from regression import predict


ZONES = {"central": (28.65, 77.23), "south": (28.52, 77.21), "north": (28.72, 77.10)}


def handler(event, context):  # pragma: no cover - nightly Lambda: live Open-Meteo + DynamoDB + EventBridge
    import os
    import boto3
    from weather import fetch
    table = os.environ["FORECAST_TABLE"]
    ddb = boto3.client("dynamodb")
    eb = boto3.client("events")
    for zone, (lat, lng) in ZONES.items():
        days = fetch(lat, lng)
        for c in cold_night_card(zone, base=100, days=days, stock=0):
            ddb.put_item(TableName=table, Item={
                "PK": {"S": f"FORECAST#{zone}"}, "SK": {"S": c["date"]},
                "tmin": {"N": str(c["tmin"])}, "expectedNeed": {"N": str(c["expected_need"])},
                "gap": {"N": str(c["gap"])},
            })
    eb.put_events(Entries=[{"Source": "blanketrun.forecast", "DetailType": "ForecastUpdated",
                            "EventBusName": os.environ.get("BUS_NAME", "blanketrun"),
                            "Detail": '{"type":"ForecastUpdated"}'}])
    return {"ok": True}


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
