"""Unit tests for meal planning: safety checker, boundary models, actions."""

from __future__ import annotations

from datetime import date, time
from types import SimpleNamespace

import pytest
from pydantic import ValidationError

from backend.agent.actions import (
    MealRemovedAction,
    MealSwappedAction,
    PlanAcceptedAction,
    PlanDraftedAction,
    PlannedMealSummary,
    serialize_actions,
)
from backend.meal_plans.models import (
    FoodItem,
    MealPlanCreate,
    PlannedMealCreate,
    PlannedMealView,
    sum_food_macros,
)
from backend.meal_plans.safety import (
    check_meals_against_new_restriction,
    check_plan_safety,
)


def _food(name: str, **kwargs: float) -> FoodItem:
    defaults = dict(
        amount_g=100, kcal=200, protein_g=10, carbs_g=20, fat_g=5, fiber_g=3
    )
    defaults.update(kwargs)
    return FoodItem(name=name, **defaults)


def _meal(name: str, foods: list[FoodItem] | None = None) -> PlannedMealCreate:
    return PlannedMealCreate(
        date=date(2026, 12, 26),
        meal_slot="lunch",
        start_time=time(12, 0),
        timezone="Europe/Oslo",
        meal_name=name,
        foods=foods or [],
    )


def _restriction(fact: str) -> SimpleNamespace:
    return SimpleNamespace(fact=fact, category="restriction")


# ---------------------------------------------------------------------------
# Safety checker: allergens
# ---------------------------------------------------------------------------


class TestAllergenSafety:
    def test_peanut_allergy_flagged(self) -> None:
        meals = [_meal("Pad Thai", [_food("peanut sauce"), _food("rice noodles")])]
        violations = check_plan_safety(meals, [_restriction("peanut allergy")])
        assert len(violations) == 1
        assert violations[0].food_name == "peanut sauce"
        assert violations[0].rule_kind == "allergy"

    def test_nut_allergy_excludes_coconut(self) -> None:
        meals = [_meal("Curry", [_food("coconut milk"), _food("walnut pieces")])]
        violations = check_plan_safety(meals, [_restriction("nut allergy")])
        names = {v.food_name for v in violations}
        assert "walnut pieces" in names
        assert "coconut milk" not in names

    def test_nut_allergy_excludes_nutmeg(self) -> None:
        meals = [_meal("Spiced Latte", [_food("nutmeg powder")])]
        violations = check_plan_safety(meals, [_restriction("nut allergy")])
        assert len(violations) == 0

    def test_no_restrictions_no_violations(self) -> None:
        meals = [_meal("Salad", [_food("lettuce"), _food("tomato")])]
        assert check_plan_safety(meals, []) == []

    def test_allergic_to_shellfish(self) -> None:
        meals = [_meal("Dinner", [_food("shellfish paella")])]
        violations = check_plan_safety(meals, [_restriction("allergic to shellfish")])
        assert len(violations) == 1
        assert violations[0].ingredient == "shellfish"


# ---------------------------------------------------------------------------
# Safety checker: dietary restrictions
# ---------------------------------------------------------------------------


class TestDietaryRestrictions:
    def test_gluten_free(self) -> None:
        meals = [_meal("Pasta", [_food("wheat pasta"), _food("tomato sauce")])]
        violations = check_plan_safety(meals, [_restriction("gluten free")])
        assert len(violations) == 1
        assert violations[0].food_name == "wheat pasta"

    def test_celiac_catches_barley(self) -> None:
        meals = [_meal("Soup", [_food("barley soup")])]
        violations = check_plan_safety(meals, [_restriction("celiac disease")])
        assert len(violations) == 1

    def test_dairy_free(self) -> None:
        meals = [_meal("Omelette", [_food("cheese omelette"), _food("egg")])]
        violations = check_plan_safety(meals, [_restriction("dairy free")])
        assert len(violations) == 1
        assert violations[0].food_name == "cheese omelette"

    def test_lactose_catches_yogurt(self) -> None:
        meals = [_meal("Snack", [_food("greek yogurt")])]
        violations = check_plan_safety(meals, [_restriction("lactose intolerant")])
        assert len(violations) == 1

    def test_vegetarian(self) -> None:
        meals = [_meal("Dinner", [_food("grilled chicken"), _food("rice")])]
        violations = check_plan_safety(meals, [_restriction("vegetarian")])
        assert len(violations) == 1
        assert violations[0].food_name == "grilled chicken"

    def test_vegan_catches_dairy_and_meat(self) -> None:
        meals = [
            _meal("Lunch", [_food("chicken breast"), _food("cheese"), _food("salad")])
        ]
        violations = check_plan_safety(meals, [_restriction("vegan")])
        names = {v.food_name for v in violations}
        assert "chicken breast" in names
        assert "cheese" in names
        assert "salad" not in names

    def test_vegan_catches_egg_and_honey(self) -> None:
        meals = [_meal("Breakfast", [_food("scrambled eggs"), _food("honey toast")])]
        violations = check_plan_safety(meals, [_restriction("vegan")])
        assert len(violations) == 2


# ---------------------------------------------------------------------------
# Safety checker: check_meals_against_new_restriction
# ---------------------------------------------------------------------------


class TestNewRestrictionCheck:
    def test_flags_conflicting_accepted_meals(self) -> None:
        view = PlannedMealView(
            id="m1",
            plan_id="p1",
            date=date(2026, 12, 27),
            meal_slot="lunch",
            start_time=time(12, 0),
            timezone="UTC",
            meal_name="Chicken Wrap",
            foods=[_food("chicken breast")],
            prep_effort="quick",
            sort_order=0,
            kcal=300,
            protein_g=30,
            carbs_g=20,
            fat_g=10,
            fiber_g=2,
            display_status="upcoming",
            conflict_flag=False,
        )
        results = check_meals_against_new_restriction(
            [view], _restriction("vegetarian")
        )
        assert len(results) == 1
        assert results[0][0] == "m1"

    def test_safe_meals_not_flagged(self) -> None:
        view = PlannedMealView(
            id="m2",
            plan_id="p1",
            date=date(2026, 12, 27),
            meal_slot="lunch",
            start_time=time(12, 0),
            timezone="UTC",
            meal_name="Veggie Bowl",
            foods=[_food("rice"), _food("beans")],
            prep_effort="quick",
            sort_order=0,
            kcal=400,
            protein_g=15,
            carbs_g=60,
            fat_g=5,
            fiber_g=10,
            display_status="upcoming",
            conflict_flag=False,
        )
        results = check_meals_against_new_restriction(
            [view], _restriction("vegetarian")
        )
        assert results == []


# ---------------------------------------------------------------------------
# Boundary models
# ---------------------------------------------------------------------------


class TestMealPlanCreate:
    def test_valid_range(self) -> None:
        plan = MealPlanCreate(
            start_date=date(2026, 12, 26), end_date=date(2026, 12, 28)
        )
        assert (plan.end_date - plan.start_date).days == 2

    def test_single_day(self) -> None:
        plan = MealPlanCreate(
            start_date=date(2026, 12, 26), end_date=date(2026, 12, 26)
        )
        assert plan.start_date == plan.end_date

    def test_start_after_end_rejected(self) -> None:
        with pytest.raises(ValidationError, match="start_date must be on or before"):
            MealPlanCreate(start_date=date(2026, 12, 28), end_date=date(2026, 12, 26))

    def test_more_than_7_days_rejected(self) -> None:
        with pytest.raises(ValidationError, match="at most 7 days"):
            MealPlanCreate(start_date=date(2026, 12, 20), end_date=date(2026, 12, 27))

    def test_exactly_7_days_ok(self) -> None:
        plan = MealPlanCreate(
            start_date=date(2026, 12, 20), end_date=date(2026, 12, 26)
        )
        assert (plan.end_date - plan.start_date).days == 6


class TestFoodItem:
    def test_blank_name_rejected(self) -> None:
        with pytest.raises(ValidationError, match="cannot be blank"):
            FoodItem(
                name="  ",
                amount_g=100,
                kcal=200,
                protein_g=10,
                carbs_g=20,
                fat_g=5,
                fiber_g=3,
            )

    def test_extra_fields_rejected(self) -> None:
        with pytest.raises(ValidationError):
            FoodItem(
                name="rice",
                amount_g=100,
                kcal=200,
                protein_g=10,
                carbs_g=20,
                fat_g=5,
                fiber_g=3,
                unknown_field=True,
            )


class TestSumFoodMacros:
    def test_sums_correctly(self) -> None:
        foods = [_food("a", kcal=100, protein_g=10), _food("b", kcal=200, protein_g=20)]
        result = sum_food_macros(foods)
        assert result["kcal"] == 300.0
        assert result["protein_g"] == 30.0

    def test_empty_list(self) -> None:
        result = sum_food_macros([])
        assert result["kcal"] == 0.0
        assert result["protein_g"] == 0.0


# ---------------------------------------------------------------------------
# CoachAction serialization
# ---------------------------------------------------------------------------


class TestPlanningActions:
    def test_plan_drafted_roundtrip(self) -> None:
        action = PlanDraftedAction(
            plan_id="p1", start_date="2026-12-26", end_date="2026-12-28", meal_count=6
        )
        data = serialize_actions([action])
        assert data[0]["kind"] == "plan_drafted"
        assert data[0]["meal_count"] == 6

    def test_plan_accepted_with_meals(self) -> None:
        action = PlanAcceptedAction(
            plan_id="p1",
            start_date="2026-12-26",
            end_date="2026-12-28",
            meals=[
                PlannedMealSummary(
                    planned_meal_id="m1",
                    date="2026-12-26",
                    meal_slot="breakfast",
                    meal_name="Oatmeal",
                    prep_effort="quick",
                )
            ],
        )
        data = serialize_actions([action])
        assert data[0]["kind"] == "plan_accepted"
        assert len(data[0]["meals"]) == 1

    def test_meal_swapped(self) -> None:
        action = MealSwappedAction(
            planned_meal_id="m1",
            date="2026-12-26",
            meal_slot="lunch",
            old_meal_name="Pasta",
            new_meal_name="Salad",
        )
        data = serialize_actions([action])
        assert data[0]["kind"] == "meal_swapped"

    def test_meal_removed(self) -> None:
        action = MealRemovedAction(
            planned_meal_id="m1",
            date="2026-12-26",
            meal_slot="dinner",
            meal_name="Pizza",
        )
        data = serialize_actions([action])
        assert data[0]["kind"] == "meal_removed"
