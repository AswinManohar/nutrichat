"""Typed side-effect actions emitted by coach tools during a turn.

Tools append actions to ``CoachDeps.actions`` on successful writes. The
orchestrator serializes them onto the ``POST /meals/log`` response under
``"actions"``, giving clients one stable envelope across capabilities.

To add a new action type for a future capability (e.g. ``RoutineSavedAction``
or ``HabitLoggedAction``):
1. Subclass :class:`BaseCoachAction` with a unique ``kind: Literal["..."]``.
2. Add the subclass to the :data:`CoachAction` discriminated union below.
"""

from __future__ import annotations

from collections.abc import Sequence
from typing import Annotated, Any, Literal, Self

from pydantic import BaseModel, ConfigDict, Field, model_validator


class BaseCoachAction(BaseModel):
    """Shared base for every typed action emitted by a coaching tool."""

    model_config = ConfigDict(extra="forbid")


class MemorySavedAction(BaseCoachAction):
    """A preference fact was saved to the user's profile."""

    kind: Literal["memory_saved"] = "memory_saved"
    fact: str
    fact_kind: str


class MemoryRemovedAction(BaseCoachAction):
    """A preference fact was removed from the user's profile."""

    kind: Literal["memory_removed"] = "memory_removed"
    fact: str


class DietSettingAction(BaseCoachAction):
    """A diet setting chip was toggled on or off."""

    kind: Literal["diet_setting_changed"] = "diet_setting_changed"
    setting: str
    on: bool


class RoutineHabitItem(BaseModel):
    """Compact summary of one habit saved in a :class:`RoutineSavedAction`."""

    habit_id: str
    title: str
    schedule_label: str
    entry_kind: str
    category: str

    model_config = ConfigDict(extra="forbid")


class RoutineSavedAction(BaseCoachAction):
    """One or more habits or daily-plan items were created or updated."""

    kind: Literal["routine_saved"] = "routine_saved"
    routine_name: str | None = None
    habits: list[RoutineHabitItem]


class HabitLoggedAction(BaseCoachAction):
    """A habit completion or skip was recorded for a specific date."""

    kind: Literal["habit_logged"] = "habit_logged"
    habit_id: str
    title: str
    log_date: str
    status: str


class HabitArchivedAction(BaseCoachAction):
    """A habit was paused/archived while preserving its log history."""

    kind: Literal["habit_archived"] = "habit_archived"
    habit_id: str
    title: str


# --- Meal planning actions (spec 014) ---


class PlannedMealSummary(BaseModel):
    """Compact summary of one meal in a plan action."""

    planned_meal_id: str
    date: str
    meal_slot: str
    meal_name: str
    prep_effort: str

    model_config = ConfigDict(extra="forbid")


class PlanDraftedAction(BaseCoachAction):
    """A meal plan draft was created or revised."""

    kind: Literal["plan_drafted"] = "plan_drafted"
    plan_id: str
    start_date: str
    end_date: str
    meal_count: int
    why_summary: str | None = None


class PlanAcceptedAction(BaseCoachAction):
    """A meal plan was accepted and is now on the calendar."""

    kind: Literal["plan_accepted"] = "plan_accepted"
    plan_id: str
    start_date: str
    end_date: str
    meals: list[PlannedMealSummary]


class MealSwappedAction(BaseCoachAction):
    """A single planned meal was replaced with a different one."""

    kind: Literal["meal_swapped"] = "meal_swapped"
    planned_meal_id: str
    date: str
    meal_slot: str
    old_meal_name: str
    new_meal_name: str


class MealRemovedAction(BaseCoachAction):
    """A planned meal was removed from an accepted plan."""

    kind: Literal["meal_removed"] = "meal_removed"
    planned_meal_id: str
    date: str
    meal_slot: str
    meal_name: str


class SymptomLoggedAction(BaseCoachAction):
    """A symptom occurrence was logged during the turn."""

    kind: Literal["symptom_logged"] = "symptom_logged"
    symptom_id: str
    label: str


class SymptomProposedAction(BaseCoachAction):
    """A symptom was detected and proposed for user confirmation before saving."""

    kind: Literal["symptom_proposed"] = "symptom_proposed"
    label: str | None = None
    severity: Annotated[int, Field(ge=1, le=10)] | None = None
    duration_min: Annotated[int, Field(ge=1, le=10080)] | None = None
    body_region: str | None = None
    body_side: str | None = None
    note: str | None = None

    @model_validator(mode="after")
    def _require_region_for_side(self) -> Self:
        """Reject ``body_side`` when no ``body_region`` is specified."""
        if self.body_side is not None and self.body_region is None:
            raise ValueError("body_side requires body_region to be set")
        return self


CoachAction = Annotated[
    MemorySavedAction
    | MemoryRemovedAction
    | DietSettingAction
    | RoutineSavedAction
    | HabitLoggedAction
    | HabitArchivedAction
    | PlanDraftedAction
    | PlanAcceptedAction
    | MealSwappedAction
    | MealRemovedAction
    | SymptomLoggedAction
    | SymptomProposedAction,
    Field(discriminator="kind"),
]


def serialize_actions(actions: Sequence[CoachAction]) -> list[dict[str, Any]]:
    """Serialize coach actions into JSON-safe dictionaries.

    Args:
        actions: Coach actions emitted during a turn.

    Returns:
        List of JSON-compatible dicts, each carrying its ``kind`` discriminator.
    """
    return [action.model_dump(mode="json") for action in actions]


__all__ = [
    "BaseCoachAction",
    "CoachAction",
    "DietSettingAction",
    "HabitArchivedAction",
    "HabitLoggedAction",
    "MealRemovedAction",
    "MealSwappedAction",
    "MemoryRemovedAction",
    "MemorySavedAction",
    "PlanAcceptedAction",
    "PlanDraftedAction",
    "PlannedMealSummary",
    "RoutineHabitItem",
    "RoutineSavedAction",
    "SymptomLoggedAction",
    "SymptomProposedAction",
    "serialize_actions",
]
