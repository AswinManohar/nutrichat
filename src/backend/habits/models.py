"""Domain schemas, literals, title normalization, and schedule validation.

Mirrors the PostgreSQL CHECK constraints on ``routine`` and ``habit`` so
invalid payloads fail cleanly at the Pydantic boundary with ``extra="forbid"``.
"""

from __future__ import annotations

import re
from datetime import date, datetime, time
from typing import Literal, Protocol

from pydantic import BaseModel, ConfigDict, Field, field_validator, model_validator

EntryKind = Literal["habit", "daily_plan"]
HabitCategory = Literal[
    "hydration",
    "movement",
    "nutrition",
    "mindfulness",
    "sleep",
    "hygiene",
    "custom",
]
ScheduleKind = Literal[
    "daily",
    "weekdays",
    "every_n_days",
    "custom_days",
    "weekly_target",
    "monthly",
    "once",
]
LogStatus = Literal["done", "skipped"]
HabitSource = Literal["user", "coach"]
CellState = Literal["done", "missed", "rest", "future"]
PulseKind = Literal["steady", "building", "fading", "new"]

SCHEDULE_PARAM_FIELDS: tuple[str, ...] = (
    "interval_days",
    "days_of_week",
    "day_of_month",
    "target_per_period",
    "scheduled_date",
)

_WS_RE = re.compile(r"\s+")
_MAX_TITLE_LEN = 120


class HabitScheduleLike(Protocol):
    """Structural protocol accepted by pure recurrence and pulse helpers."""

    title: str
    schedule_kind: str
    interval_days: int | None
    days_of_week: list[int] | None
    day_of_month: int | None
    target_per_period: int | None
    scheduled_date: date | None
    scheduled_time: time | None
    active_from: date


def normalize_habit_title(title: str) -> str:
    """Normalize a habit or routine title for case-insensitive matching.

    Args:
        title: Raw habit or routine title.

    Returns:
        Lowercased, whitespace-collapsed string with outer punctuation stripped.
    """
    cleaned = title.strip().strip(".!?,;:")
    return _WS_RE.sub(" ", cleaned).lower()


def _clean_text(value: str, *, label: str, max_len: int | None = None) -> str:
    """Strip whitespace and enforce non-blank (and optional max length) text."""
    cleaned = value.strip()
    if not cleaned:
        raise ValueError(f"{label} cannot be blank.")
    if max_len is not None and len(cleaned) > max_len:
        raise ValueError(f"{label} must be at most {max_len} characters.")
    return cleaned


def _validate_schedule(
    *,
    schedule_kind: ScheduleKind,
    interval_days: int | None,
    days_of_week: list[int] | None,
    day_of_month: int | None,
    target_per_period: int | None,
    scheduled_date: date | None,
) -> list[int] | None:
    """Validate that only the parameters legal for ``schedule_kind`` are set.

    Mirrors the PostgreSQL CHECK constraints on ``habit`` so invalid inputs
    fail cleanly at the Pydantic boundary as well as in the database.

    Args:
        schedule_kind: One of the seven supported recurrence modes.
        interval_days: Day step for ``every_n_days`` (>= 2).
        days_of_week: ISO weekdays 1..7 for ``custom_days``.
        day_of_month: Fixed day 1..31 for ``monthly``.
        target_per_period: Flexible count for ``weekly_target`` or ``monthly``.
        scheduled_date: Exact date for ``once``.

    Returns:
        Normalized (sorted, unique) ``days_of_week`` list or ``None``.

    Raises:
        ValueError: If the schedule parameters are inconsistent with
            ``schedule_kind``.
    """
    normalized_days: list[int] | None = None
    if days_of_week is not None:
        if any(d < 1 or d > 7 for d in days_of_week):
            raise ValueError("days_of_week entries must be ISO weekdays 1..7.")
        normalized_days = sorted(set(days_of_week))

    if schedule_kind == "once":
        if scheduled_date is None:
            raise ValueError("schedule_kind='once' requires scheduled_date.")
        if any(
            v is not None
            for v in (interval_days, normalized_days, day_of_month, target_per_period)
        ):
            raise ValueError(
                "schedule_kind='once' does not accept recurring schedule parameters."
            )
        return None

    if scheduled_date is not None:
        raise ValueError("scheduled_date is only valid for schedule_kind='once'.")

    if schedule_kind in ("daily", "weekdays"):
        if any(
            v is not None
            for v in (interval_days, normalized_days, day_of_month, target_per_period)
        ):
            raise ValueError(
                f"schedule_kind={schedule_kind!r} does not accept extra schedule "
                "parameters."
            )
        return None

    if schedule_kind == "every_n_days":
        if interval_days is None or interval_days < 2:
            raise ValueError(
                "schedule_kind='every_n_days' requires interval_days >= 2."
            )
        if any(
            v is not None for v in (normalized_days, day_of_month, target_per_period)
        ):
            raise ValueError("schedule_kind='every_n_days' only accepts interval_days.")
        return None

    if interval_days is not None:
        raise ValueError(
            "interval_days is only valid for schedule_kind='every_n_days'."
        )

    if schedule_kind == "custom_days":
        if not normalized_days:
            raise ValueError(
                "schedule_kind='custom_days' requires at least one day in days_of_week."
            )
        if day_of_month is not None or target_per_period is not None:
            raise ValueError("schedule_kind='custom_days' only accepts days_of_week.")
        return normalized_days

    if normalized_days is not None:
        raise ValueError("days_of_week is only valid for schedule_kind='custom_days'.")

    if schedule_kind == "weekly_target":
        if target_per_period is None or not (1 <= target_per_period <= 7):
            raise ValueError(
                "schedule_kind='weekly_target' requires target_per_period in 1..7."
            )
        if day_of_month is not None:
            raise ValueError(
                "schedule_kind='weekly_target' does not accept day_of_month."
            )
        return None

    if schedule_kind == "monthly":
        has_day = day_of_month is not None
        has_target = target_per_period is not None
        if has_day == has_target:
            raise ValueError(
                "schedule_kind='monthly' requires exactly one of day_of_month or "
                "target_per_period."
            )
        if day_of_month is not None and not (1 <= day_of_month <= 31):
            raise ValueError("day_of_month must be between 1 and 31.")
        if target_per_period is not None and not (1 <= target_per_period <= 31):
            raise ValueError("target_per_period for monthly must be between 1 and 31.")
        return None

    raise ValueError(f"Unsupported schedule_kind: {schedule_kind!r}")


class RoutineCreate(BaseModel):
    """Input payload for creating a named routine group."""

    name: str
    icon: str | None = None
    sort_order: int = 0

    model_config = ConfigDict(extra="forbid")

    @field_validator("name")
    @classmethod
    def _clean_name(cls, value: str) -> str:
        return _clean_text(value, label="Routine name")


class RoutineUpdate(BaseModel):
    """Partial update payload for a routine group."""

    name: str | None = None
    icon: str | None = None
    sort_order: int | None = None
    archived: bool | None = None

    model_config = ConfigDict(extra="forbid")

    @field_validator("name")
    @classmethod
    def _clean_name(cls, value: str | None) -> str | None:
        if value is None:
            return None
        return _clean_text(value, label="Routine name")


class RoutineView(BaseModel):
    """Serialized routine returned by service queries."""

    id: str
    name: str
    icon: str | None = None
    sort_order: int
    archived_at: datetime | None = None
    created_at: datetime
    updated_at: datetime

    model_config = ConfigDict(extra="forbid")


class HabitCreate(BaseModel):
    """Input payload for creating a recurring habit or one-off daily plan."""

    title: str
    schedule_kind: ScheduleKind = "daily"
    entry_kind: EntryKind = "habit"
    category: HabitCategory = "custom"
    routine_id: str | None = None
    interval_days: int | None = None
    days_of_week: list[int] | None = None
    day_of_month: int | None = None
    target_per_period: int | None = None
    scheduled_date: date | None = None
    scheduled_time: time | None = None
    notes: str | None = None
    source: HabitSource = "user"
    active_from: date | None = None
    sort_order: int = 0

    model_config = ConfigDict(extra="forbid")

    @field_validator("title")
    @classmethod
    def _clean_title(cls, value: str) -> str:
        return _clean_text(value, label="Habit title", max_len=_MAX_TITLE_LEN)

    @model_validator(mode="after")
    def _check_schedule(self) -> HabitCreate:
        self.days_of_week = _validate_schedule(
            schedule_kind=self.schedule_kind,
            interval_days=self.interval_days,
            days_of_week=self.days_of_week,
            day_of_month=self.day_of_month,
            target_per_period=self.target_per_period,
            scheduled_date=self.scheduled_date,
        )
        return self


class HabitUpdate(BaseModel):
    """Partial update payload for an existing habit."""

    title: str | None = None
    routine_id: str | None = None
    entry_kind: EntryKind | None = None
    category: HabitCategory | None = None
    schedule_kind: ScheduleKind | None = None
    interval_days: int | None = None
    days_of_week: list[int] | None = None
    day_of_month: int | None = None
    target_per_period: int | None = None
    scheduled_date: date | None = None
    scheduled_time: time | None = None
    notes: str | None = None
    active_from: date | None = None
    sort_order: int | None = None

    model_config = ConfigDict(extra="forbid")

    @field_validator("title")
    @classmethod
    def _clean_title(cls, value: str | None) -> str | None:
        if value is None:
            return None
        return _clean_text(value, label="Habit title", max_len=_MAX_TITLE_LEN)


class HabitView(BaseModel):
    """Serialized habit with human-readable schedule label."""

    id: str
    routine_id: str | None = None
    routine_name: str | None = None
    entry_kind: EntryKind
    title: str
    category: HabitCategory
    schedule_kind: ScheduleKind
    schedule_label: str
    interval_days: int | None = None
    days_of_week: list[int] | None = None
    day_of_month: int | None = None
    target_per_period: int | None = None
    scheduled_date: date | None = None
    scheduled_time: time | None = None
    notes: str | None = None
    source: HabitSource
    active_from: date
    archived_at: datetime | None = None
    sort_order: int = 0

    model_config = ConfigDict(extra="forbid")


class HabitLogView(BaseModel):
    """Serialized single-day completion or skip entry."""

    id: str
    habit_id: str
    log_date: date
    status: LogStatus
    source: HabitSource
    completed_at: datetime
    updated_at: datetime

    model_config = ConfigDict(extra="forbid")


class DailyPlanItem(BaseModel):
    """One habit or daily-plan item scheduled for a target date."""

    habit: HabitView
    status: LogStatus | None = None
    completed_at: datetime | None = None
    period_done: int | None = None
    period_target: int | None = None

    model_config = ConfigDict(extra="forbid")


class DailyPlanView(BaseModel):
    """All scheduled habits and daily plans for one local nutrition date."""

    date: date
    timezone: str
    items: list[DailyPlanItem] = Field(default_factory=list)
    completed_count: int = 0
    skipped_count: int = 0
    total_count: int = 0

    model_config = ConfigDict(extra="forbid")


class HeatmapCell(BaseModel):
    """One day block in a habit's breathing commit heatmap."""

    date: date
    state: CellState

    model_config = ConfigDict(extra="forbid")


class HabitPulse(BaseModel):
    """Deterministic affirmation or gentle fading check-in for one habit."""

    kind: PulseKind
    message: str
    missed_consecutive: int = 0
    can_adjust: bool = False

    model_config = ConfigDict(extra="forbid")


class HabitHeatmapView(BaseModel):
    """Habit header metadata, pulse status, rhythm copy, and heatmap grid."""

    habit: HabitView
    rhythm_label: str
    pulse: HabitPulse
    cells: list[HeatmapCell] = Field(default_factory=list)

    model_config = ConfigDict(extra="forbid")


class RoutinePlanEntry(BaseModel):
    """Validated create/update pair for one item in a routine batch save."""

    create: HabitCreate
    update: HabitUpdate

    model_config = ConfigDict(extra="forbid")


class RoutinePlanSaveResult(BaseModel):
    """Result of a transactional batch routine plan save."""

    routine_name: str | None = None
    habits: list[HabitView] = Field(default_factory=list)
    created_count: int = 0
    updated_count: int = 0

    model_config = ConfigDict(extra="forbid")


__all__ = [
    "SCHEDULE_PARAM_FIELDS",
    "CellState",
    "DailyPlanItem",
    "DailyPlanView",
    "EntryKind",
    "HabitCategory",
    "HabitCreate",
    "HabitHeatmapView",
    "HabitLogView",
    "HabitPulse",
    "HabitScheduleLike",
    "HabitSource",
    "HabitUpdate",
    "HabitView",
    "HeatmapCell",
    "LogStatus",
    "PulseKind",
    "RoutineCreate",
    "RoutinePlanEntry",
    "RoutinePlanSaveResult",
    "RoutineUpdate",
    "RoutineView",
    "ScheduleKind",
    "_validate_schedule",
    "normalize_habit_title",
]
