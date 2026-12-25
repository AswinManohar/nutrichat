"""Pydantic boundary schemas for meal plans, planned meals, and day views.

Mirrors the PostgreSQL CHECK constraints on ``meal_plan`` and
``planned_meal`` so invalid payloads fail cleanly at the Pydantic boundary
with ``extra="forbid"``, the same pattern as ``backend.habits.models``.
"""

from __future__ import annotations

from collections.abc import Sequence
from datetime import date, datetime, time
from typing import Literal

from pydantic import BaseModel, ConfigDict, Field, field_validator, model_validator

MealSlot = Literal["breakfast", "lunch", "snack", "dinner"]
PrepEffort = Literal["quick", "standard", "batch"]
PlanStatus = Literal["draft", "prior_draft", "accepted", "deleted"]
DisplayStatus = Literal["upcoming", "logged", "swapped", "removed"]

_MAX_PLAN_DAYS = 7


def _clean_nonblank(value: str, *, label: str) -> str:
    """Strip whitespace and enforce non-blank text."""
    cleaned = value.strip()
    if not cleaned:
        raise ValueError(f"{label} cannot be blank.")
    return cleaned


class FoodItem(BaseModel):
    """One structured, grounded food item within a planned meal.

    Mirrors the shape used for logged meals so a planned meal's ``foods``
    can be checked for allergens and later logged with one tap.
    """

    name: str
    amount_g: float
    kcal: float
    protein_g: float
    carbs_g: float
    fat_g: float
    fiber_g: float
    fdc_id: int | None = None
    nutrients: dict[str, float] = Field(default_factory=dict)

    model_config = ConfigDict(extra="forbid")

    @field_validator("name")
    @classmethod
    def _clean_name(cls, value: str) -> str:
        return _clean_nonblank(value, label="Food name")


class PlannedMealCreate(BaseModel):
    """Input payload for one scheduled meal slot within a meal plan."""

    date: date
    meal_slot: MealSlot
    start_time: time
    end_time: time | None = None
    timezone: str
    meal_name: str
    description: str | None = None
    foods: list[FoodItem] = Field(default_factory=list)
    prep_effort: PrepEffort = "standard"
    sort_order: int = 0

    model_config = ConfigDict(extra="forbid")

    @field_validator("meal_name")
    @classmethod
    def _clean_meal_name(cls, value: str) -> str:
        return _clean_nonblank(value, label="Meal name")


class PlannedMealView(BaseModel):
    """Serialized planned meal, as read by queries and the API layer."""

    id: str
    plan_id: str
    date: date
    meal_slot: MealSlot
    start_time: time
    end_time: time | None = None
    timezone: str
    meal_name: str
    description: str | None = None
    foods: list[FoodItem] = Field(default_factory=list)
    prep_effort: PrepEffort
    sort_order: int
    kcal: float
    protein_g: float
    carbs_g: float
    fat_g: float
    fiber_g: float
    display_status: DisplayStatus
    conflict_flag: bool
    logged_meal_id: str | None = None

    model_config = ConfigDict(extra="forbid")


class MealPlanCreate(BaseModel):
    """Input payload for creating a new meal plan covering 1-7 days."""

    start_date: date
    end_date: date
    request_text: str | None = None
    meals: list[PlannedMealCreate] = Field(default_factory=list)

    model_config = ConfigDict(extra="forbid")

    @model_validator(mode="after")
    def _check_date_range(self) -> MealPlanCreate:
        if self.start_date > self.end_date:
            raise ValueError("start_date must be on or before end_date.")
        if (self.end_date - self.start_date).days > _MAX_PLAN_DAYS - 1:
            raise ValueError(f"A meal plan can span at most {_MAX_PLAN_DAYS} days.")
        return self


class MealPlanView(BaseModel):
    """Serialized meal plan with its planned meals, as read by queries."""

    id: str
    user_id: str
    status: PlanStatus
    start_date: date
    end_date: date
    request_text: str | None = None
    why_summary: str | None = None
    has_condition_note: bool = False
    meals: list[PlannedMealView] = Field(default_factory=list)
    created_at: datetime

    model_config = ConfigDict(extra="forbid")


class DayView(BaseModel):
    """All accepted planned meals for one calendar date, with derived totals."""

    date: date
    meals: list[PlannedMealView] = Field(default_factory=list)
    day_kcal: float | None = None
    day_protein_g: float | None = None

    model_config = ConfigDict(extra="forbid")


class SafetyViolation(BaseModel):
    """One deterministic allergen or restriction conflict found in a plan."""

    food_name: str
    ingredient: str
    rule_kind: str
    rule_value: str

    model_config = ConfigDict(extra="forbid")


def sum_food_macros(foods: Sequence[FoodItem]) -> dict[str, float]:
    """Sum kcal and macro grams across a meal's structured food items.

    Args:
        foods: Structured food items for one planned meal.

    Returns:
        Dict with keys ``kcal``, ``protein_g``, ``carbs_g``, ``fat_g``,
        ``fiber_g``; each ``0.0`` when ``foods`` is empty.
    """
    return {
        "kcal": sum((f.kcal for f in foods), 0.0),
        "protein_g": sum((f.protein_g for f in foods), 0.0),
        "carbs_g": sum((f.carbs_g for f in foods), 0.0),
        "fat_g": sum((f.fat_g for f in foods), 0.0),
        "fiber_g": sum((f.fiber_g for f in foods), 0.0),
    }


__all__ = [
    "DayView",
    "DisplayStatus",
    "FoodItem",
    "MealPlanCreate",
    "MealPlanView",
    "MealSlot",
    "PlanStatus",
    "PlannedMealCreate",
    "PlannedMealView",
    "PrepEffort",
    "SafetyViolation",
    "sum_food_macros",
]
