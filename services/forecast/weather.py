"""Open-Meteo access: URL builder + response parser (pure). Live fetch is a thin wrapper."""


def forecast_url(lat: float, lng: float) -> str:
    return (f"https://api.open-meteo.com/v1/forecast?latitude={lat}&longitude={lng}"
            f"&daily=temperature_2m_min&timezone=Asia%2FKolkata")


def parse_open_meteo(resp_json: dict):
    daily = resp_json.get("daily", {})
    dates = daily.get("time", [])
    tmins = daily.get("temperature_2m_min", [])
    return list(zip(dates, tmins))


def fetch(lat: float, lng: float):  # pragma: no cover - live network, deferred
    import json
    import urllib.request
    with urllib.request.urlopen(forecast_url(lat, lng), timeout=10) as r:
        return parse_open_meteo(json.loads(r.read()))
