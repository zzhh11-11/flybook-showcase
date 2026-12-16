"""The price API exposes the selected prediction model as model_used."""

from app.routers.ml import PricePredictResponse


def test_model_used_round_trips_in_price_response():
    payload = {
        "route": "PEK-SHA",
        "airline": "CA",
        "aircraft": "A320",
        "date": "2026-12-17",
        "predicted_price": 620,
        "factors": {"advance_days": 7},
        "model_used": "rule-based",
    }

    response = PricePredictResponse.model_validate(payload)

    assert response.model_used == "rule-based"
    assert response.model_dump(mode="json", by_alias=True) == payload
    schema = PricePredictResponse.model_json_schema(mode="serialization")
    assert "model_used" in schema["required"]
    assert schema["properties"]["model_used"]["type"] == "string"
