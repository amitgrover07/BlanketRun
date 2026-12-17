# Design Spec — Slice G: Forecast service

| | |
|---|---|
| **Date** | 2026-12-17 · **Slice** G (depends A–F) |
| **Docs** | `01` §16.1 (AI-3), §11 OKR3; `02` §9; `03` §13 |
| **Status** | Approved (batch) 2026-12-17 |

## Goal
Cold-night demand forecast per zone: heuristic cold-start + optional regression on history, from Open-Meteo min-temp, producing a stock-gap card (PRD §16.1 AI-3). Python, stdlib only, no live network in tests.

## Units (`services/forecast/`, pytest)
- `heuristic.py` — `expected_need(base, tmin)` = `base * (1 + 0.08 * max(0, 10 - tmin))` (round). Cold-start when no history.
- `regression.py` — `fit(xs, ys)` → `(slope, intercept)` via least squares (stdlib); `predict(model, x)`. Used once history exists; falls back to heuristic if < 3 points.
- `weather.py` — `parse_open_meteo(resp_json)` → `[(date, tmin)]` from the Open-Meteo `daily.temperature_2m_min` shape. `forecast_url(lat, lng)` builds the request URL. Live `fetch` wrapper (urllib) is thin/deferred.
- `forecast.py` — `cold_night_card(zone, base, days, stock)` → per-day `{date, tmin, expected_need, stock, gap}` using regression if a `model` is supplied else heuristic; `gap = max(0, expected_need - stock)`.

## CDK `amplify/stacks/forecast-service.ts` (not deployed)
`buildForecastTable` (ForecastTable PK/SK, TTL, PITR) + a nightly `events.Rule`/Scheduler (cron 15:30 UTC = 21:00 IST) → forecast Lambda (Python) emitting `ForecastUpdated`.

## Tests
heuristic rises as tmin falls / flat above 10°C; regression recovers a known line; parse_open_meteo extracts dates+tmins; cold_night_card computes gap and uses the model when given.

## Success
`cd services/forecast && python -m pytest` green; `tsc` clean.

## Deferred
Live Open-Meteo fetch; real model training/persistence (pickle in S3); IMD cold-wave manual flag; ForecastUpdated → admin board; weights/config.
