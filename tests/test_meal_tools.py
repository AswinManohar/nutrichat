from __future__ import annotations

from unittest.mock import AsyncMock, patch

import pytest

from backend.agent.tools.meals import (
    FoodEntity,
    ImageClassification,
    classify_intent,
    format_confirmation_card,
)
from backend.agent.tools.usda import NutrientValue, USDAResult

# ---------------------------------------------------------------------------
# Model tests
# ---------------------------------------------------------------------------


def test_food_entity_defaults():
    e = FoodEntity(food_name="egg", qty_g=61.0, unit="piece")
    assert e.confidence == 1.0


def test_food_entity_rejects_zero_qty():
    with pytest.raises(Exception):
        FoodEntity(food_name="egg", qty_g=0.0, unit="piece")


def test_food_entity_rejects_extra_fields():
    with pytest.raises(Exception):
        FoodEntity(food_name="egg", qty_g=61.0, unit="piece", unknown_field="x")


def test_usda_result_has_nutrients():
    r = USDAResult(
        fdc_id=1,
        food_name="egg",
        qty_g=61.0,
        match_confidence=0.9,
        candidates=[],
        kcal=87.0,
        protein_g=6.0,
        carbs_g=0.6,
        fat_g=6.0,
        fiber_g=0.0,
        sugar_g=0.6,
        sat_fat_g=1.6,
        nutrients={"Vitamin C": NutrientValue(amount=0.0, unit="mg")},
    )
    assert r.nutrients["Vitamin C"].amount == 0.0


def test_image_classification_no_food():
    ic = ImageClassification(
        is_food=False, food_items=[], ingredients=[], reason="No food visible"
    )
    assert not ic.is_food


# ---------------------------------------------------------------------------
# classify_intent tests
# ---------------------------------------------------------------------------


def test_classify_intent_confirm():
    assert classify_intent("yes") == "confirm"
    assert classify_intent("Looks good!") == "confirm"
    assert classify_intent("ok log it") == "confirm"


def test_classify_intent_reject():
    assert classify_intent("no") == "reject"
    assert classify_intent("cancel") == "reject"
    assert classify_intent("never mind") == "reject"


def test_classify_intent_correct():
    assert classify_intent("actually 3 eggs") == "correct"
    assert classify_intent("swap oat milk for almond milk") == "correct"


def test_classify_intent_new_meal():
    assert classify_intent("i had mutton curry") == "new_meal"
    assert classify_intent("I ate a banana") == "new_meal"
    assert classify_intent("just had a protein shake") == "new_meal"


def test_classify_intent_new_meal_exclusions_stay_correct():
    # Additive qualifiers keep a lead-in message a correction (merge), not a
    # replacement — so it extends the pending card instead of superseding it.
    assert classify_intent("i had some rice too") == "correct"
    assert classify_intent("i also had a coke") == "correct"
    assert classify_intent("actually i had 200g") == "correct"
    assert classify_intent("i had it as well") == "correct"


def test_classify_intent_confirm_reject_precedence():
    # Confirm/reject still win over a new-meal lead-in.
    assert classify_intent("ok log it") == "confirm"
    assert classify_intent("no") == "reject"


# ---------------------------------------------------------------------------
# format_confirmation_card tests
# ---------------------------------------------------------------------------


def _make_result(fdc_id: int = 172187, kcal: float = 182.0) -> USDAResult:
    return USDAResult(
        fdc_id=fdc_id,
        food_name="Egg, scrambled",
        qty_g=122.0,
        match_confidence=0.9,
        candidates=["Egg, scrambled", "Egg, fried"],
        kcal=kcal,
        protein_g=12.0,
        carbs_g=2.0,
        fat_g=13.0,
        fiber_g=0.0,
        sugar_g=1.0,
        sat_fat_g=3.4,
        nutrients={},
    )


def test_format_card_contains_food_name():
    card = format_confirmation_card([_make_result()])
    assert "Egg, scrambled" in card


def test_format_card_shows_totals():
    card = format_confirmation_card([_make_result(kcal=182.0)])
    assert "Total" in card
    assert "182" in card


def test_format_card_miss_shows_error():
    miss = USDAResult(
        fdc_id=-1,
        food_name="mystery_food",
        qty_g=100.0,
        match_confidence=0.0,
        candidates=[],
        kcal=0.0,
        protein_g=0.0,
        carbs_g=0.0,
        fat_g=0.0,
        fiber_g=0.0,
        sugar_g=0.0,
        sat_fat_g=0.0,
        nutrients={},
    )
    card = format_confirmation_card([miss])
    assert "not found" in card.lower() or "mystery_food" in card


# ---------------------------------------------------------------------------
# log_meal tests
# ---------------------------------------------------------------------------


async def test_log_meal_returns_result():
    results = [_make_result(kcal=182.0)]

    with (
        patch(
            "backend.agent.tools.meals._insert_meal_log", new_callable=AsyncMock
        ) as mock_insert,
        patch("backend.agent.tools.meals.embed_meal_summary"),
    ):
        mock_insert.return_value = "test-meal-uuid"
        from backend.agent.tools.meals import log_meal

        result = await log_meal("user1", results, "breakfast")

    assert result.meal_id == "test-meal-uuid"
    assert result.kcal == pytest.approx(182.0)
    assert result.n_items == 1


async def test_log_meal_excludes_misses():
    miss = USDAResult(
        fdc_id=-1,
        food_name="unknown",
        qty_g=100.0,
        match_confidence=0.0,
        candidates=[],
        kcal=0.0,
        protein_g=0.0,
        carbs_g=0.0,
        fat_g=0.0,
        fiber_g=0.0,
        sugar_g=0.0,
        sat_fat_g=0.0,
        nutrients={},
    )
    good = _make_result(kcal=182.0)

    with (
        patch(
            "backend.agent.tools.meals._insert_meal_log", new_callable=AsyncMock
        ) as mock_insert,
        patch("backend.agent.tools.meals.embed_meal_summary"),
    ):
        mock_insert.return_value = "uuid-2"
        from backend.agent.tools.meals import log_meal

        result = await log_meal("user1", [miss, good], "lunch")

    assert result.n_items == 1
    assert result.kcal == pytest.approx(182.0)


async def test_insert_meal_log_coalesces_null_legacy_macros():
    """Persisted meal_log.entities must never contain null for legacy-required macros.

    Bundled USDA foods like English muffins (167515) have fiber_g=None. Clients
    parse protein_g/carbs_g/fat_g/fiber_g as required numbers and read
    unknown_nutrients to distinguish unknown from measured zero.
    """
    import json
    from unittest.mock import MagicMock

    from backend.agent.tools.meals import _insert_meal_log

    english_muffin = USDAResult(
        fdc_id=167515,
        food_name="English muffins, plain, enriched",
        qty_g=57.0,
        match_confidence=0.95,
        candidates=[],
        kcal=134.0,
        protein_g=4.4,
        carbs_g=None,
        fat_g=1.0,
        fiber_g=None,
        sugar_g=None,
        sat_fat_g=None,
        nutrients={},
    )
    session = MagicMock()
    session.execute = AsyncMock()
    session.commit = AsyncMock()
    ctx = MagicMock()
    ctx.__aenter__ = AsyncMock(return_value=session)
    ctx.__aexit__ = AsyncMock(return_value=False)
    factory = MagicMock(return_value=ctx)

    with patch("backend.agent.tools.meals.get_session", return_value=factory):
        await _insert_meal_log(
            user_id="user-1",
            meal_type="breakfast",
            usda_results=[english_muffin],
            totals={
                "kcal": 134.0,
                "protein_g": 4.4,
                "carbs_g": 0.0,
                "fat_g": 1.0,
                "fiber_g": 0.0,
            },
        )

    _, params = session.execute.call_args.args
    stored_entities = json.loads(params["entities"])
    assert len(stored_entities) == 1
    ent = stored_entities[0]
    assert ent["protein_g"] == 4.4
    assert ent["carbs_g"] == 0.0
    assert ent["fat_g"] == 1.0
    assert ent["fiber_g"] == 0.0
    assert ent["sugar_g"] is None
    assert ent["sat_fat_g"] is None
    assert set(ent["unknown_nutrients"]) == {
        "carbs_g",
        "fiber_g",
        "sugar_g",
        "sat_fat_g",
    }
