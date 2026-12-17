import json
from heuristic import expected_need
from regression import fit, predict
from weather import parse_open_meteo, forecast_url
from forecast import cold_night_card


def test_heuristic_rises_as_temp_falls():
    assert expected_need(100, 2) > expected_need(100, 8) > expected_need(100, 10)


def test_heuristic_flat_above_10():
    assert expected_need(100, 10) == 100 == expected_need(100, 15)


def test_regression_recovers_line():
    xs = [0, 1, 2, 3]
    ys = [1, 3, 5, 7]            # y = 2x + 1
    slope, intercept = fit(xs, ys)
    assert round(slope, 6) == 2.0 and round(intercept, 6) == 1.0
    assert round(predict((slope, intercept), 4), 6) == 9.0


def test_parse_open_meteo():
    resp = {"daily": {"time": ["2027-01-01", "2027-01-02"],
                      "temperature_2m_min": [4.1, 2.3]}}
    assert parse_open_meteo(resp) == [("2027-01-01", 4.1), ("2027-01-02", 2.3)]


def test_forecast_url_has_coords_and_param():
    url = forecast_url(28.61, 77.21)
    assert "latitude=28.61" in url and "temperature_2m_min" in url


def test_cold_night_card_computes_gap_heuristic():
    days = [("2027-01-01", 4.0)]   # expected = 100*(1+0.08*6)=148
    card = cold_night_card("central", base=100, days=days, stock=120)
    assert card[0]["expected_need"] == 148 and card[0]["gap"] == 28


def test_cold_night_card_uses_model_when_given():
    days = [("2027-01-01", 4.0)]
    card = cold_night_card("central", base=100, days=days, stock=0, model=(10.0, 50.0))  # 10*4+50=90
    assert card[0]["expected_need"] == 90 and card[0]["gap"] == 90
