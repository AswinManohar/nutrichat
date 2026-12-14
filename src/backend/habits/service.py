"""Domain models, recurrence engine, HabitPulse evaluator, and CRUD service.

Keeps all recurrence and pulse math pure and deterministic (zero LLM cost).
Database reads and writes resolve each user's local nutrition day from
``UserGoal.timezone`` via :func:`backend.core.nutrition_day.nutrition_today`
and maintain the per-day Redis summary cache with write-through invalidation.
"""

from __future__ import annotations

import calendar
import math
from collections.abc import Mapping, Sequence
from datetime import UTC, date, datetime, time, timedelta
from typing import Literal, Protocol

from pydantic import BaseModel, ConfigDict, Field, field_validator, model_validator
from sqlalchemy import and_, delete, func, select
from sqlalchemy.dialects.postgresql import insert as pg_insert
from sqlalchemy.ext.asyncio import AsyncSession

from backend.config import get_tunables
from backend.core.nutrition_day import nutrition_today, resolve_timezone
from backend.db.models import Habit, HabitLog, Routine, UserGoal
from backend.db.redis_client import (
    get_cached_habit_summary,
    invalidate_habit_summary,
    set_cached_habit_summary,
)
from backend.db.session import get_session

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

_WEEKDAY_SHORT: tuple[str, ...] = (
    "Mon",
    "Tue",
    "Wed",
    "Thu",
    "Fri",
    "Sat",
    "Sun",
)
_SUMMARY_MAX_CHARS = 250
_DEFAULT_HEATMAP_DAYS = 42
_MAX_HEATMAP_DAYS = 112
_NEW_HABIT_MAX_AGE_DAYS = 4
_FADING_CALENDAR_DAYS = 10
_FADING_CONSECUTIVE_OCCURRENCES = 4
_STEADY_WINDOW_DAYS = 14
_STEADY_MIN_RATE = 0.75
_SCHEDULE_PARAM_FIELDS = (
    "interval_days",
    "days_of_week",
    "day_of_month",
    "target_per_period",
    "scheduled_date",
)


class _HabitScheduleLike(Protocol):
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

    if schedule_kind == "daily" or schedule_kind == "weekdays":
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


# ---------------------------------------------------------------------------
# Pydantic boundary models (strict extra="forbid")
# ---------------------------------------------------------------------------


class RoutineCreate(BaseModel):
    """Input payload for creating a named routine group."""

    name: str
    icon: str | None = None
    sort_order: int = 0

    model_config = ConfigDict(extra="forbid")

    @field_validator("name")
    @classmethod
    def _clean_name(cls, value: str) -> str:
        cleaned = value.strip()
        if not cleaned:
            raise ValueError("Routine name cannot be blank.")
        return cleaned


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
        cleaned = value.strip()
        if not cleaned:
            raise ValueError("Routine name cannot be blank.")
        return cleaned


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
        cleaned = value.strip()
        if not cleaned:
            raise ValueError("Habit title cannot be blank.")
        if len(cleaned) > 120:
            raise ValueError("Habit title must be at most 120 characters.")
        return cleaned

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
        cleaned = value.strip()
        if not cleaned:
            raise ValueError("Habit title cannot be blank.")
        if len(cleaned) > 120:
            raise ValueError("Habit title must be at most 120 characters.")
        return cleaned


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


# ---------------------------------------------------------------------------
# Pure recurrence, formatting, HabitPulse, and heatmap functions
# ---------------------------------------------------------------------------


def _ordinal(n: int) -> str:
    """Format a positive integer as an English ordinal (1st, 2nd, 3rd, 11th)."""
    if 11 <= (n % 100) <= 13:
        suffix = "th"
    else:
        suffix = {1: "st", 2: "nd", 3: "rd"}.get(n % 10, "th")
    return f"{n}{suffix}"


def _clamped_monthly_day(year: int, month: int, day_of_month: int) -> int:
    """Clamp ``day_of_month`` to the actual number of days in ``(year, month)``."""
    return min(day_of_month, calendar.monthrange(year, month)[1])


def is_scheduled_on(habit: _HabitScheduleLike, target_date: date) -> bool:
    """Return whether ``habit`` is scheduled on ``target_date``.

    Handles all seven ``schedule_kind`` values deterministically:
    - ``once``: exact match against ``scheduled_date``.
    - ``daily``: every day on or after ``active_from``.
    - ``weekdays``: Monday (1) through Friday (5) on or after ``active_from``.
    - ``every_n_days``: anchored to ``active_from`` via modulo ``interval_days``.
    - ``custom_days``: ISO weekday (1..7) contained in ``days_of_week``.
    - ``weekly_target``: eligible on any day on or after ``active_from``.
    - ``monthly``: fixed ``day_of_month`` clamped to the month's length (e.g.
      31 -> Feb 28 / Feb 29), or any day for flexible ``target_per_period``.

    Args:
        habit: Habit ORM row, :class:`HabitView`, or compatible object.
        target_date: Calendar date in the user's local timezone.

    Returns:
        True if the habit is scheduled/eligible on ``target_date``.
    """
    kind = habit.schedule_kind
    if kind == "once":
        return habit.scheduled_date == target_date

    if target_date < habit.active_from:
        return False

    if kind == "daily":
        return True
    if kind == "weekdays":
        return 1 <= target_date.isoweekday() <= 5
    if kind == "every_n_days":
        interval = habit.interval_days
        if interval is None or interval < 2:
            return False
        return (target_date - habit.active_from).days % interval == 0
    if kind == "custom_days":
        days = habit.days_of_week or ()
        return target_date.isoweekday() in days
    if kind == "weekly_target":
        return True
    if kind == "monthly":
        if habit.day_of_month is not None:
            effective_day = _clamped_monthly_day(
                target_date.year, target_date.month, habit.day_of_month
            )
            return target_date.day == effective_day
        return habit.target_per_period is not None
    return False


def format_schedule_label(habit: _HabitScheduleLike) -> str:
    """Return a concise human-readable frequency label for a habit.

    Examples: ``"Daily · 07:00"``, ``"Every other day"``, ``"Every 3 days"``,
    ``"Mon, Wed, Fri"``, ``"3x a week"``, ``"Monthly · 1st"``,
    ``"Once · Dec 15"``.

    Args:
        habit: Habit ORM row, :class:`HabitView`, or compatible object.

    Returns:
        Human-readable schedule summary string.
    """
    kind = habit.schedule_kind
    if kind == "daily":
        base = "Daily"
    elif kind == "weekdays":
        base = "Weekdays"
    elif kind == "every_n_days":
        interval = habit.interval_days or 2
        base = "Every other day" if interval == 2 else f"Every {interval} days"
    elif kind == "custom_days":
        days = sorted(set(habit.days_of_week or ()))
        base = ", ".join(_WEEKDAY_SHORT[d - 1] for d in days if 1 <= d <= 7)
    elif kind == "weekly_target":
        target = habit.target_per_period or 1
        base = f"{target}x a week"
    elif kind == "monthly":
        if habit.day_of_month is not None:
            base = f"Monthly · {_ordinal(habit.day_of_month)}"
        else:
            target = habit.target_per_period or 1
            base = f"{target}x a month"
    elif kind == "once":
        if habit.scheduled_date is not None:
            d = habit.scheduled_date
            base = f"Once · {d.strftime('%b')} {d.day}"
        else:
            base = "Once"
    else:
        base = kind

    if habit.scheduled_time is not None:
        return f"{base} · {habit.scheduled_time.strftime('%H:%M')}"
    return base


def _is_flexible_frequency(habit: _HabitScheduleLike) -> bool:
    """Return True for period-target habits without fixed scheduled weekdays."""
    return habit.schedule_kind == "weekly_target" or (
        habit.schedule_kind == "monthly" and habit.day_of_month is None
    )


def _iter_scheduled_dates(
    habit: _HabitScheduleLike, start: date, end: date
) -> list[date]:
    """Return all dates in ``[start, end]`` where ``is_scheduled_on`` is True."""
    if end < start:
        return []
    days: list[date] = []
    cur = start
    while cur <= end:
        if is_scheduled_on(habit, cur):
            days.append(cur)
        cur += timedelta(days=1)
    return days


def _format_rhythm_label(
    habit: _HabitScheduleLike,
    logs_by_date: Mapping[date, LogStatus],
    today: date,
    pulse_kind: PulseKind,
) -> str:
    """Build a plain-English rhythm label for a habit card header."""
    kind = habit.schedule_kind
    if kind == "daily":
        win_start = max(habit.active_from, today - timedelta(days=6))
        total = max((today - win_start).days + 1, 1)
        done = sum(
            1
            for offset in range(total)
            if logs_by_date.get(win_start + timedelta(days=offset)) == "done"
        )
        return f"Daily · {done} of {total} this week"

    if kind == "weekdays":
        week_start = today - timedelta(days=today.isoweekday() - 1)
        win_start = max(habit.active_from, week_start)
        scheduled = _iter_scheduled_dates(habit, win_start, today)
        done = sum(1 for d in scheduled if logs_by_date.get(d) == "done")
        denom = max(len(scheduled), 1)
        return f"Weekdays · {done} of {denom} this week"

    if kind == "every_n_days":
        base = format_schedule_label(habit).split(" · ")[0]
        if pulse_kind == "steady":
            return f"{base} · On rhythm"
        win_start = max(habit.active_from, today - timedelta(days=13))
        scheduled = _iter_scheduled_dates(habit, win_start, today)
        done = sum(1 for d in scheduled if logs_by_date.get(d) == "done")
        denom = max(len(scheduled), 1)
        return f"{base} · {done} of {denom} recent"

    if kind == "custom_days":
        base = format_schedule_label(habit).split(" · ")[0]
        week_start = today - timedelta(days=today.isoweekday() - 1)
        week_end = week_start + timedelta(days=6)
        scheduled = _iter_scheduled_dates(
            habit, max(habit.active_from, week_start), week_end
        )
        done = sum(1 for d in scheduled if logs_by_date.get(d) == "done")
        denom = max(len(scheduled), 1)
        return f"{base} · {done} of {denom} this week"

    if kind == "weekly_target":
        target = habit.target_per_period or 1
        week_start = today - timedelta(days=today.isoweekday() - 1)
        done = sum(
            1
            for d, status in logs_by_date.items()
            if status == "done" and week_start <= d <= today
        )
        return f"{target}x a week · {done} of {target} done"

    if kind == "monthly":
        month_name = today.strftime("%b")
        done = sum(
            1
            for d, status in logs_by_date.items()
            if status == "done"
            and d.year == today.year
            and d.month == today.month
            and d <= today
        )
        if habit.day_of_month is not None:
            if done >= 1:
                return f"Monthly · Done for {month_name}"
            due_day = _clamped_monthly_day(today.year, today.month, habit.day_of_month)
            return f"Monthly · Due {month_name} {due_day}"
        target = habit.target_per_period or 1
        return f"{target}x a month · {done} of {target} in {month_name}"

    if kind == "once":
        base = format_schedule_label(habit).split(" · ")
        prefix = " · ".join(base[:2])
        if habit.scheduled_date is not None and (
            logs_by_date.get(habit.scheduled_date) == "done"
        ):
            return f"{prefix} · Done"
        return prefix

    return format_schedule_label(habit)


def _count_consecutive_missed_past(
    scheduled_past: Sequence[date],
    logs_by_date: Mapping[date, LogStatus],
) -> int:
    """Count consecutive uncompleted occurrences walking backward from the end."""
    missed = 0
    for d in reversed(scheduled_past):
        if logs_by_date.get(d) == "done":
            break
        missed += 1
    return missed


def evaluate_pulse(
    habit: _HabitScheduleLike,
    logs_by_date: Mapping[date, LogStatus],
    today: date,
) -> tuple[HabitPulse, str]:
    """Deterministically evaluate a habit's ``HabitPulse`` and rhythm label.

    Zero LLM cost. Evaluates four states:
    - ``new``: habit started fewer than 4 days ago (or upcoming one-off).
    - ``fading``: 0 completions across the last 4+ consecutive scheduled
      occurrences (or >= 10 calendar days for ``daily`` / ``weekly_target``).
    - ``steady``: >= 75% of recent scheduled occurrences completed over the
      last 14 days (or current weekly/monthly target hit).
    - ``building``: active habit still building consistency.

    Args:
        habit: Habit ORM row, :class:`HabitView`, or compatible object.
        logs_by_date: Mapping of ``log_date -> status`` for this habit.
        today: Current nutrition date in the user's local timezone.

    Returns:
        Tuple of ``(HabitPulse, human_rhythm_label)``.
    """
    kind = habit.schedule_kind
    age_days = (today - habit.active_from).days
    done_dates = sorted(
        d for d, status in logs_by_date.items() if status == "done" and d <= today
    )

    # 1. One-off daily plan item
    if kind == "once":
        scheduled = habit.scheduled_date
        if scheduled is not None and logs_by_date.get(scheduled) == "done":
            pulse = HabitPulse(
                kind="steady",
                message=f"Completed {habit.title} as planned.",
                missed_consecutive=0,
                can_adjust=False,
            )
        elif scheduled is None or today <= scheduled:
            pulse = HabitPulse(
                kind="new",
                message=f"Planned for {format_schedule_label(habit)}.",
                missed_consecutive=0,
                can_adjust=False,
            )
        elif (today - scheduled).days >= _FADING_CONSECUTIVE_OCCURRENCES:
            pulse = HabitPulse(
                kind="fading",
                message=(
                    "This plan passed without being checked off. Still want to "
                    "keep it, or reschedule?"
                ),
                missed_consecutive=1,
                can_adjust=True,
            )
        else:
            pulse = HabitPulse(
                kind="building",
                message="Still open if you want to check it off or move it.",
                missed_consecutive=1,
                can_adjust=False,
            )
        return pulse, _format_rhythm_label(habit, logs_by_date, today, pulse.kind)

    # 2. Brand-new recurring habit (< 4 days old)
    if age_days < _NEW_HABIT_MAX_AGE_DAYS:
        pulse = HabitPulse(
            kind="new",
            message=f"Just getting started with {habit.title}.",
            missed_consecutive=0,
            can_adjust=False,
        )
        return pulse, _format_rhythm_label(habit, logs_by_date, today, pulse.kind)

    # 3. Weekly target (flexible N times per week)
    if kind == "weekly_target":
        target = habit.target_per_period or 1
        active_done = [d for d in done_dates if d >= habit.active_from]
        days_since_done = (today - active_done[-1]).days if active_done else age_days
        week_start = today - timedelta(days=today.isoweekday() - 1)
        week_done = sum(1 for d in active_done if week_start <= d <= today)
        win14_start = max(habit.active_from, today - timedelta(days=13))
        win14_done = sum(1 for d in active_done if win14_start <= d <= today)
        win14_expected = max(
            1, math.ceil(target * (((today - win14_start).days + 1) / 7.0))
        )

        if days_since_done >= _FADING_CALENDAR_DAYS:
            pulse = HabitPulse(
                kind="fading",
                message=(
                    f"Skipped for {days_since_done} days. Still want to keep "
                    "this, or adjust the schedule?"
                ),
                missed_consecutive=days_since_done,
                can_adjust=True,
            )
        elif week_done >= target or (win14_done / win14_expected >= _STEADY_MIN_RATE):
            pulse = HabitPulse(
                kind="steady",
                message=f"You are keeping this up well. {habit.title} is sticking.",
                missed_consecutive=0,
                can_adjust=False,
            )
        else:
            remaining = max(target - week_done, 0)
            pulse = HabitPulse(
                kind="building",
                message=(
                    f"{week_done} of {target} done this week. "
                    f"{remaining} more hits your goal."
                ),
                missed_consecutive=0,
                can_adjust=False,
            )
        return pulse, _format_rhythm_label(habit, logs_by_date, today, pulse.kind)

    # 4. Monthly (fixed day_of_month or flexible target_per_period)
    if kind == "monthly":
        active_done = [d for d in done_dates if d >= habit.active_from]
        month_done = sum(
            1 for d in active_done if d.year == today.year and d.month == today.month
        )
        if habit.day_of_month is not None:
            lookback_start = max(habit.active_from, today - timedelta(days=185))
            past_end = today - timedelta(days=1)
            scheduled_past = _iter_scheduled_dates(habit, lookback_start, past_end)
            missed_past = (
                0
                if logs_by_date.get(today) == "done"
                else _count_consecutive_missed_past(scheduled_past, logs_by_date)
            )
            recent_occ = list(scheduled_past)
            if is_scheduled_on(habit, today) and logs_by_date.get(today) == "done":
                recent_occ.append(today)
            done_occ = sum(1 for d in recent_occ if logs_by_date.get(d) == "done")

            if missed_past >= _FADING_CONSECUTIVE_OCCURRENCES:
                pulse = HabitPulse(
                    kind="fading",
                    message=(
                        f"Missed the last {missed_past} scheduled times. Still "
                        "want to keep this, or adjust the schedule?"
                    ),
                    missed_consecutive=missed_past,
                    can_adjust=True,
                )
            elif month_done >= 1 or (
                recent_occ and (done_occ / len(recent_occ)) >= _STEADY_MIN_RATE
            ):
                pulse = HabitPulse(
                    kind="steady",
                    message=(
                        f"You are keeping this up well. {habit.title} is sticking."
                    ),
                    missed_consecutive=0,
                    can_adjust=False,
                )
            else:
                pulse = HabitPulse(
                    kind="building",
                    message=f"Building momentum on {habit.title}.",
                    missed_consecutive=missed_past,
                    can_adjust=False,
                )
        else:
            target = habit.target_per_period or 1
            days_since_done = (
                (today - active_done[-1]).days if active_done else age_days
            )
            if month_done >= target:
                pulse = HabitPulse(
                    kind="steady",
                    message=(
                        f"You are keeping this up well. {habit.title} is sticking."
                    ),
                    missed_consecutive=0,
                    can_adjust=False,
                )
            elif days_since_done >= 35 and age_days >= 35:
                pulse = HabitPulse(
                    kind="fading",
                    message=(
                        f"Skipped for {days_since_done} days. Still want to keep "
                        "this, or adjust the schedule?"
                    ),
                    missed_consecutive=days_since_done,
                    can_adjust=True,
                )
            else:
                remaining = max(target - month_done, 0)
                pulse = HabitPulse(
                    kind="building",
                    message=(
                        f"{month_done} of {target} done this month. "
                        f"{remaining} more hits your goal."
                    ),
                    missed_consecutive=0,
                    can_adjust=False,
                )
        return pulse, _format_rhythm_label(habit, logs_by_date, today, pulse.kind)

    # 5. Occurrence-scheduled recurring habits: daily, weekdays, every_n_days,
    #    custom_days.
    past_end = today - timedelta(days=1)
    lookback_start = max(habit.active_from, today - timedelta(days=90))
    scheduled_past = _iter_scheduled_dates(habit, lookback_start, past_end)
    today_done = logs_by_date.get(today) == "done"

    if today_done:
        missed_consecutive = 0
    else:
        missed_consecutive = _count_consecutive_missed_past(
            scheduled_past, logs_by_date
        )

    is_fading = False
    fading_message = ""
    if kind == "daily":
        if missed_consecutive >= _FADING_CALENDAR_DAYS:
            is_fading = True
            fading_message = (
                f"Skipped for {missed_consecutive} days. Still want to keep "
                "this, or adjust the schedule?"
            )
    elif missed_consecutive >= _FADING_CONSECUTIVE_OCCURRENCES:
        is_fading = True
        fading_message = (
            f"Missed the last {missed_consecutive} scheduled times. Still want "
            "to keep this, or adjust the schedule?"
        )

    if is_fading:
        pulse = HabitPulse(
            kind="fading",
            message=fading_message,
            missed_consecutive=missed_consecutive,
            can_adjust=True,
        )
        return pulse, _format_rhythm_label(habit, logs_by_date, today, pulse.kind)

    # Evaluate completion rate over the last 14 days (past scheduled days, plus
    # today if already completed so an active morning doesn't drop a steady
    # habit into building).
    win_start = max(habit.active_from, today - timedelta(days=_STEADY_WINDOW_DAYS - 1))
    win_scheduled = _iter_scheduled_dates(habit, win_start, past_end)
    if is_scheduled_on(habit, today) and today_done:
        win_scheduled.append(today)

    win_done = sum(1 for d in win_scheduled if logs_by_date.get(d) == "done")
    if win_scheduled and (win_done / len(win_scheduled)) >= _STEADY_MIN_RATE:
        pulse = HabitPulse(
            kind="steady",
            message=f"You are keeping this up well. {habit.title} is sticking.",
            missed_consecutive=0,
            can_adjust=False,
        )
    else:
        pulse = HabitPulse(
            kind="building",
            message=f"Building momentum on {habit.title}.",
            missed_consecutive=missed_consecutive,
            can_adjust=False,
        )
    return pulse, _format_rhythm_label(habit, logs_by_date, today, pulse.kind)


def build_heatmap_cells(
    habit: _HabitScheduleLike,
    logs_by_date: Mapping[date, LogStatus],
    today: date,
    days: int = _DEFAULT_HEATMAP_DAYS,
    end_date: date | None = None,
) -> list[HeatmapCell]:
    """Build chronological heatmap cells ending at ``end_date`` (default ``today``).

    Unscheduled days (off-days on ``every_n_days`` / ``weekdays`` /
    ``custom_days`` / fixed ``monthly``, pre-``active_from`` days, intentionally
    ``skipped`` days, and unlogged days on flexible ``weekly_target`` or
    flexible ``monthly`` habits) are marked ``"rest"`` so grids never display
    false misses.

    Args:
        habit: Habit ORM row, :class:`HabitView`, or compatible object.
        logs_by_date: Mapping of ``log_date -> status`` for this habit.
        today: Current nutrition date in the user's local timezone.
        days: Number of consecutive days to return (default 42, max 112).
        end_date: Optional final cell date (defaults to ``today``). Passing a
            date after ``today`` marks trailing cells as ``"future"``.

    Returns:
        Chronological list of ``days`` :class:`HeatmapCell` items.

    Raises:
        ValueError: If ``days`` is outside ``1..112``.
    """
    if days < 1 or days > _MAX_HEATMAP_DAYS:
        raise ValueError(f"days must be between 1 and {_MAX_HEATMAP_DAYS}.")

    last = end_date or today
    start = last - timedelta(days=days - 1)
    flexible = _is_flexible_frequency(habit)
    cells: list[HeatmapCell] = []

    for offset in range(days):
        d = start + timedelta(days=offset)
        if d > today:
            state: CellState = "future"
        elif logs_by_date.get(d) == "done":
            state = "done"
        elif logs_by_date.get(d) == "skipped":
            state = "rest"
        elif habit.schedule_kind == "once":
            state = "missed" if d == habit.scheduled_date else "rest"
        elif d < habit.active_from or flexible:
            state = "rest"
        elif is_scheduled_on(habit, d):
            state = "missed"
        else:
            state = "rest"
        cells.append(HeatmapCell(date=d, state=state))

    return cells


# ---------------------------------------------------------------------------
# Internal mappers & helpers
# ---------------------------------------------------------------------------


def _routine_to_view(row: Routine) -> RoutineView:
    """Convert a ``Routine`` ORM row into a validated :class:`RoutineView`."""
    return RoutineView(
        id=row.id,
        name=row.name,
        icon=row.icon,
        sort_order=row.sort_order,
        archived_at=row.archived_at,
        created_at=row.created_at,
        updated_at=row.updated_at,
    )


def _habit_to_view(row: Habit, routine_name: str | None = None) -> HabitView:
    """Convert a ``Habit`` ORM row into a validated :class:`HabitView`."""
    return HabitView(
        id=row.id,
        routine_id=row.routine_id,
        routine_name=routine_name,
        entry_kind=row.entry_kind,  # type: ignore[arg-type]
        title=row.title,
        category=row.category,  # type: ignore[arg-type]
        schedule_kind=row.schedule_kind,  # type: ignore[arg-type]
        schedule_label=format_schedule_label(row),
        interval_days=row.interval_days,
        days_of_week=list(row.days_of_week) if row.days_of_week is not None else None,
        day_of_month=row.day_of_month,
        target_per_period=row.target_per_period,
        scheduled_date=row.scheduled_date,
        scheduled_time=row.scheduled_time,
        notes=row.notes,
        source=row.source,  # type: ignore[arg-type]
        active_from=row.active_from,
        archived_at=row.archived_at,
        sort_order=row.sort_order,
    )


def _log_to_view(row: HabitLog) -> HabitLogView:
    """Convert a ``HabitLog`` ORM row into a validated :class:`HabitLogView`."""
    return HabitLogView(
        id=row.id,
        habit_id=row.habit_id,
        log_date=row.log_date,
        status=row.status,  # type: ignore[arg-type]
        source=row.source,  # type: ignore[arg-type]
        completed_at=row.completed_at,
        updated_at=row.updated_at,
    )


async def _resolve_user_today(
    session: AsyncSession,
    user_id: str,
    now: datetime | None = None,
) -> tuple[date, str]:
    """Resolve the user's current local nutrition date and IANA timezone name."""
    tz_raw = await session.scalar(
        select(UserGoal.timezone).where(UserGoal.user_id == user_id)
    )
    zone = resolve_timezone(tz_raw)
    today = nutrition_today(now=now, tz=zone)
    tz_name = zone.key or get_tunables().day.timezone
    return today, tz_name


async def _verify_routine_ownership(
    session: AsyncSession, user_id: str, routine_ids: set[str]
) -> dict[str, str]:
    """Verify every routine ID belongs to ``user_id`` and return ``{id: name}``."""
    if not routine_ids:
        return {}
    rows = (
        await session.execute(
            select(Routine.id, Routine.name).where(
                Routine.user_id == user_id,
                Routine.id.in_(routine_ids),
            )
        )
    ).all()
    found = {row_id: name for row_id, name in rows}
    missing = routine_ids - found.keys()
    if missing:
        raise ValueError(f"Routine not found for user: {sorted(missing)[0]}")
    return found


def _format_compact_summary(plan: DailyPlanView) -> str:
    """Render a compact ``<= 250`` char summary of today's routine for the coach."""
    if plan.total_count == 0:
        return ""

    done_titles = [item.habit.title for item in plan.items if item.status == "done"]
    open_labels: list[str] = []
    for item in plan.items:
        if item.status is not None:
            continue
        if item.habit.scheduled_time is not None:
            open_labels.append(
                f"{item.habit.title} ({item.habit.scheduled_time.strftime('%H:%M')})"
            )
        else:
            open_labels.append(item.habit.title)

    parts = [f"Today's habits ({plan.completed_count}/{plan.total_count} done):"]
    if done_titles:
        parts.append("Done: " + ", ".join(done_titles) + ".")
    if open_labels:
        parts.append("Remaining: " + ", ".join(open_labels) + ".")
    summary = " ".join(parts)
    if len(summary) <= _SUMMARY_MAX_CHARS:
        return summary
    return summary[: _SUMMARY_MAX_CHARS - 1].rstrip() + "\u2026"


# ---------------------------------------------------------------------------
# Async CRUD & query service functions
# ---------------------------------------------------------------------------


async def create_routine(user_id: str, data: RoutineCreate) -> RoutineView:
    """Create a named routine group for ``user_id`` and invalidate today's cache.

    Args:
        user_id: Supabase Auth UUID.
        data: Validated :class:`RoutineCreate` payload.

    Returns:
        The newly created :class:`RoutineView`.
    """
    session_factory = get_session()
    async with session_factory() as session:
        today, _ = await _resolve_user_today(session, user_id)
        row = Routine(
            user_id=user_id,
            name=data.name,
            icon=data.icon,
            sort_order=data.sort_order,
        )
        session.add(row)
        await session.commit()
        await session.refresh(row)

    await invalidate_habit_summary(user_id, today.isoformat())
    return _routine_to_view(row)


async def update_routine(
    user_id: str, routine_id: str, data: RoutineUpdate
) -> RoutineView | None:
    """Update a routine owned by ``user_id``; returns ``None`` if not found.

    Args:
        user_id: Supabase Auth UUID.
        routine_id: Routine UUID.
        data: Partial :class:`RoutineUpdate` payload.

    Returns:
        Updated :class:`RoutineView`, or ``None`` if not owned/found.
    """
    session_factory = get_session()
    async with session_factory() as session:
        row = await session.scalar(
            select(Routine).where(
                Routine.id == routine_id,
                Routine.user_id == user_id,
            )
        )
        if row is None:
            return None

        today, _ = await _resolve_user_today(session, user_id)
        fields = data.model_fields_set
        if "name" in fields and data.name is not None:
            row.name = data.name
        if "icon" in fields:
            row.icon = data.icon
        if "sort_order" in fields and data.sort_order is not None:
            row.sort_order = data.sort_order
        if "archived" in fields and data.archived is not None:
            row.archived_at = datetime.now(UTC) if data.archived else None

        await session.commit()
        await session.refresh(row)

    await invalidate_habit_summary(user_id, today.isoformat())
    return _routine_to_view(row)


async def list_routines(
    user_id: str, *, include_archived: bool = False
) -> list[RoutineView]:
    """List routines for ``user_id`` ordered by ``(sort_order, created_at)``.

    Args:
        user_id: Supabase Auth UUID.
        include_archived: When False (default), excludes archived routines.

    Returns:
        Ordered list of :class:`RoutineView`.
    """
    session_factory = get_session()
    async with session_factory() as session:
        stmt = select(Routine).where(Routine.user_id == user_id)
        if not include_archived:
            stmt = stmt.where(Routine.archived_at.is_(None))
        stmt = stmt.order_by(Routine.sort_order.asc(), Routine.created_at.asc())
        rows = (await session.scalars(stmt)).all()
    return [_routine_to_view(r) for r in rows]


async def create_habit(user_id: str, data: HabitCreate) -> HabitView:
    """Create a single habit or one-off daily plan for ``user_id``.

    Args:
        user_id: Supabase Auth UUID.
        data: Validated :class:`HabitCreate` payload.

    Returns:
        The newly created :class:`HabitView`.

    Raises:
        ValueError: If ``data.routine_id`` does not belong to ``user_id``.
    """
    created = await create_habits_batch(user_id, [data])
    return created[0]


async def create_habits_batch(
    user_id: str, items: Sequence[HabitCreate]
) -> list[HabitView]:
    """Create multiple habits in a single transaction and invalidate cache once.

    Args:
        user_id: Supabase Auth UUID.
        items: Sequence of validated :class:`HabitCreate` payloads.

    Returns:
        Created :class:`HabitView` list in the same order as ``items``.

    Raises:
        ValueError: If any referenced ``routine_id`` does not belong to
            ``user_id``.
    """
    if not items:
        return []

    session_factory = get_session()
    async with session_factory() as session:
        today, _ = await _resolve_user_today(session, user_id)
        routine_ids = {item.routine_id for item in items if item.routine_id is not None}
        routine_names = await _verify_routine_ownership(session, user_id, routine_ids)

        rows: list[Habit] = []
        for item in items:
            active_from = item.active_from
            if active_from is None:
                active_from = (
                    item.scheduled_date
                    if item.schedule_kind == "once" and item.scheduled_date is not None
                    else today
                )
            row = Habit(
                user_id=user_id,
                routine_id=item.routine_id,
                entry_kind=item.entry_kind,
                title=item.title,
                category=item.category,
                schedule_kind=item.schedule_kind,
                interval_days=item.interval_days,
                days_of_week=item.days_of_week,
                day_of_month=item.day_of_month,
                target_per_period=item.target_per_period,
                scheduled_date=item.scheduled_date,
                scheduled_time=item.scheduled_time,
                notes=item.notes,
                source=item.source,
                active_from=active_from,
                sort_order=item.sort_order,
            )
            session.add(row)
            rows.append(row)

        await session.commit()
        for row in rows:
            await session.refresh(row)

    await invalidate_habit_summary(user_id, today.isoformat())
    return [
        _habit_to_view(
            row,
            routine_name=routine_names.get(row.routine_id) if row.routine_id else None,
        )
        for row in rows
    ]


async def get_habit(user_id: str, habit_id: str) -> HabitView | None:
    """Fetch a single habit owned by ``user_id``, or ``None`` if not found.

    Args:
        user_id: Supabase Auth UUID.
        habit_id: Habit UUID.

    Returns:
        :class:`HabitView` or ``None``.
    """
    session_factory = get_session()
    async with session_factory() as session:
        result = (
            await session.execute(
                select(Habit, Routine.name)
                .outerjoin(Routine, Habit.routine_id == Routine.id)
                .where(Habit.id == habit_id, Habit.user_id == user_id)
            )
        ).first()
    if result is None:
        return None
    row, routine_name = result
    return _habit_to_view(row, routine_name=routine_name)


async def update_habit(
    user_id: str, habit_id: str, data: HabitUpdate
) -> HabitView | None:
    """Update a habit owned by ``user_id``, enforcing valid recurrence rules.

    When ``schedule_kind`` changes, schedule parameter fields not explicitly
    provided in ``data`` are automatically cleared before validation so callers
    can switch schedules cleanly (e.g. from ``every_n_days`` to ``daily``).

    Args:
        user_id: Supabase Auth UUID.
        habit_id: Habit UUID.
        data: Partial :class:`HabitUpdate` payload.

    Returns:
        Updated :class:`HabitView`, or ``None`` if not found/owned.

    Raises:
        ValueError: If the resulting schedule parameters are invalid or
            ``routine_id`` does not belong to ``user_id``.
    """
    session_factory = get_session()
    async with session_factory() as session:
        row = await session.scalar(
            select(Habit).where(Habit.id == habit_id, Habit.user_id == user_id)
        )
        if row is None:
            return None

        today, _ = await _resolve_user_today(session, user_id)
        fields = data.model_fields_set

        routine_name: str | None = None
        if "routine_id" in fields:
            if data.routine_id is not None:
                found = await _verify_routine_ownership(
                    session, user_id, {data.routine_id}
                )
                routine_name = found[data.routine_id]
            row.routine_id = data.routine_id
        elif row.routine_id is not None:
            routine_name = await session.scalar(
                select(Routine.name).where(Routine.id == row.routine_id)
            )

        new_kind: ScheduleKind = (
            data.schedule_kind
            if ("schedule_kind" in fields and data.schedule_kind is not None)
            else row.schedule_kind  # type: ignore[assignment]
        )
        kind_changed = new_kind != row.schedule_kind

        schedule_vals: dict[str, object] = {}
        for param in _SCHEDULE_PARAM_FIELDS:
            if param in fields:
                schedule_vals[param] = getattr(data, param)
            elif kind_changed:
                schedule_vals[param] = None
            else:
                schedule_vals[param] = getattr(row, param)

        normalized_days = _validate_schedule(
            schedule_kind=new_kind,
            interval_days=schedule_vals["interval_days"],  # type: ignore[arg-type]
            days_of_week=schedule_vals["days_of_week"],  # type: ignore[arg-type]
            day_of_month=schedule_vals["day_of_month"],  # type: ignore[arg-type]
            target_per_period=schedule_vals["target_per_period"],  # type: ignore[arg-type]
            scheduled_date=schedule_vals["scheduled_date"],  # type: ignore[arg-type]
        )

        row.schedule_kind = new_kind
        row.interval_days = schedule_vals["interval_days"]  # type: ignore[assignment]
        row.days_of_week = normalized_days
        row.day_of_month = schedule_vals["day_of_month"]  # type: ignore[assignment]
        row.target_per_period = schedule_vals["target_per_period"]  # type: ignore[assignment]
        row.scheduled_date = schedule_vals["scheduled_date"]  # type: ignore[assignment]

        if "title" in fields and data.title is not None:
            row.title = data.title
        if "entry_kind" in fields and data.entry_kind is not None:
            row.entry_kind = data.entry_kind
        if "category" in fields and data.category is not None:
            row.category = data.category
        if "scheduled_time" in fields:
            row.scheduled_time = data.scheduled_time
        if "notes" in fields:
            row.notes = data.notes
        if "active_from" in fields and data.active_from is not None:
            row.active_from = data.active_from
        if "sort_order" in fields and data.sort_order is not None:
            row.sort_order = data.sort_order

        await session.commit()
        await session.refresh(row)

    await invalidate_habit_summary(user_id, today.isoformat())
    return _habit_to_view(row, routine_name=routine_name)


async def archive_habit(user_id: str, habit_id: str) -> HabitView | None:
    """Soft-archive (pause) a habit without deleting its ``habit_log`` history.

    Args:
        user_id: Supabase Auth UUID.
        habit_id: Habit UUID.

    Returns:
        Archived :class:`HabitView`, or ``None`` if not found/owned.
    """
    session_factory = get_session()
    async with session_factory() as session:
        row = await session.scalar(
            select(Habit).where(Habit.id == habit_id, Habit.user_id == user_id)
        )
        if row is None:
            return None

        today, _ = await _resolve_user_today(session, user_id)
        if row.archived_at is None:
            row.archived_at = datetime.now(UTC)
            await session.commit()
            await session.refresh(row)

        routine_name = (
            await session.scalar(
                select(Routine.name).where(Routine.id == row.routine_id)
            )
            if row.routine_id is not None
            else None
        )

    await invalidate_habit_summary(user_id, today.isoformat())
    return _habit_to_view(row, routine_name=routine_name)


async def upsert_habit_log(
    user_id: str,
    habit_id: str,
    log_date: date | None = None,
    *,
    status: LogStatus = "done",
    source: HabitSource = "user",
) -> HabitLogView | None:
    """Idempotently record or update a habit's completion status for one date.

    Uses PostgreSQL ``INSERT ... ON CONFLICT (habit_id, log_date) DO UPDATE``
    so duplicate taps, retries, and coach tool calls never create duplicate
    rows.

    Args:
        user_id: Supabase Auth UUID.
        habit_id: Habit UUID.
        log_date: Target local calendar date; defaults to user's
            ``nutrition_today``.
        status: ``"done"`` or ``"skipped"``.
        source: ``"user"`` or ``"coach"``.

    Returns:
        Upserted :class:`HabitLogView`, or ``None`` if ``habit_id`` is not
        owned by ``user_id``.
    """
    session_factory = get_session()
    async with session_factory() as session:
        owned = await session.scalar(
            select(Habit.id).where(Habit.id == habit_id, Habit.user_id == user_id)
        )
        if owned is None:
            return None

        today, _ = await _resolve_user_today(session, user_id)
        day = log_date or today

        stmt = (
            pg_insert(HabitLog)
            .values(
                user_id=user_id,
                habit_id=habit_id,
                log_date=day,
                status=status,
                source=source,
            )
            .on_conflict_do_update(
                index_elements=[HabitLog.habit_id, HabitLog.log_date],
                set_={
                    "status": status,
                    "source": source,
                    "updated_at": func.now(),
                },
            )
            .returning(HabitLog)
        )
        row = (await session.scalars(stmt)).one()
        await session.commit()

    await invalidate_habit_summary(user_id, day.isoformat())
    if day != today:
        await invalidate_habit_summary(user_id, today.isoformat())
    return _log_to_view(row)


async def delete_habit_log(
    user_id: str,
    habit_id: str,
    log_date: date | None = None,
) -> bool:
    """Delete a habit's log row for ``log_date`` (uncheck) and invalidate cache.

    Args:
        user_id: Supabase Auth UUID.
        habit_id: Habit UUID.
        log_date: Target local calendar date; defaults to user's
            ``nutrition_today``.

    Returns:
        True if a log row was deleted, False if no matching row existed.
    """
    session_factory = get_session()
    async with session_factory() as session:
        today, _ = await _resolve_user_today(session, user_id)
        day = log_date or today

        result = await session.execute(
            delete(HabitLog).where(
                HabitLog.user_id == user_id,
                HabitLog.habit_id == habit_id,
                HabitLog.log_date == day,
            )
        )
        await session.commit()
        deleted = (result.rowcount or 0) > 0

    await invalidate_habit_summary(user_id, day.isoformat())
    if day != today:
        await invalidate_habit_summary(user_id, today.isoformat())
    return deleted


async def get_daily_plan(
    user_id: str,
    target_date: date | None = None,
    *,
    now: datetime | None = None,
) -> DailyPlanView:
    """Return all active habits and daily plans scheduled for ``target_date``.

    Args:
        user_id: Supabase Auth UUID.
        target_date: Local calendar date to evaluate; defaults to the user's
            ``nutrition_today``.
        now: Optional instant override (for deterministic timezone tests).

    Returns:
        :class:`DailyPlanView` with scheduled items and completion counts.
    """
    session_factory = get_session()
    async with session_factory() as session:
        today, tz_name = await _resolve_user_today(session, user_id, now=now)
        day = target_date or today

        habit_rows = (
            await session.execute(
                select(Habit, Routine.name)
                .outerjoin(Routine, Habit.routine_id == Routine.id)
                .where(Habit.user_id == user_id, Habit.archived_at.is_(None))
                .order_by(Habit.sort_order.asc(), Habit.created_at.asc())
            )
        ).all()

        scheduled_pairs = [
            (habit, routine_name)
            for habit, routine_name in habit_rows
            if is_scheduled_on(habit, day)
        ]

        if not scheduled_pairs:
            return DailyPlanView(date=day, timezone=tz_name)

        needs_week = any(h.schedule_kind == "weekly_target" for h, _ in scheduled_pairs)
        needs_month = any(
            h.schedule_kind == "monthly" and h.day_of_month is None
            for h, _ in scheduled_pairs
        )

        week_start = day - timedelta(days=day.isoweekday() - 1)
        week_end = week_start + timedelta(days=6)
        month_start = day.replace(day=1)
        month_end = day.replace(day=calendar.monthrange(day.year, day.month)[1])

        range_start = day
        range_end = day
        if needs_week:
            range_start = min(range_start, week_start)
            range_end = max(range_end, week_end)
        if needs_month:
            range_start = min(range_start, month_start)
            range_end = max(range_end, month_end)

        log_rows = (
            await session.scalars(
                select(HabitLog).where(
                    and_(
                        HabitLog.user_id == user_id,
                        HabitLog.log_date >= range_start,
                        HabitLog.log_date <= range_end,
                    )
                )
            )
        ).all()

    logs_on_day: dict[str, HabitLog] = {}
    done_dates_by_habit: dict[str, list[date]] = {}
    for log in log_rows:
        if log.log_date == day:
            logs_on_day[log.habit_id] = log
        if log.status == "done":
            done_dates_by_habit.setdefault(log.habit_id, []).append(log.log_date)

    items: list[DailyPlanItem] = []
    completed_count = 0
    skipped_count = 0

    for habit, routine_name in scheduled_pairs:
        day_log = logs_on_day.get(habit.id)
        status: LogStatus | None = (
            day_log.status  # type: ignore[assignment]
            if day_log is not None
            else None
        )
        if status == "done":
            completed_count += 1
        elif status == "skipped":
            skipped_count += 1

        period_done: int | None = None
        period_target: int | None = None
        if habit.schedule_kind == "weekly_target" and habit.target_per_period:
            period_target = habit.target_per_period
            period_done = sum(
                1
                for d in done_dates_by_habit.get(habit.id, ())
                if week_start <= d <= week_end
            )
        elif (
            habit.schedule_kind == "monthly"
            and habit.day_of_month is None
            and habit.target_per_period
        ):
            period_target = habit.target_per_period
            period_done = sum(
                1
                for d in done_dates_by_habit.get(habit.id, ())
                if month_start <= d <= month_end
            )

        items.append(
            DailyPlanItem(
                habit=_habit_to_view(habit, routine_name=routine_name),
                status=status,
                completed_at=day_log.completed_at if day_log is not None else None,
                period_done=period_done,
                period_target=period_target,
            )
        )

    return DailyPlanView(
        date=day,
        timezone=tz_name,
        items=items,
        completed_count=completed_count,
        skipped_count=skipped_count,
        total_count=len(items),
    )


async def get_habits_heatmap(
    user_id: str,
    days: int = _DEFAULT_HEATMAP_DAYS,
    *,
    include_once: bool = False,
    now: datetime | None = None,
) -> list[HabitHeatmapView]:
    """Return active habits with rhythm copy, ``HabitPulse``, and heatmap cells.

    Executes one indexed scan on ``habit_log`` via ``ix_habit_log_user_date``.

    Args:
        user_id: Supabase Auth UUID.
        days: Heatmap window length in days (default 42, max 112).
        include_once: When False (default), excludes one-off ``daily_plan``
            entries from the recurring habits heatmap.
        now: Optional instant override (for deterministic timezone tests).

    Returns:
        Ordered list of :class:`HabitHeatmapView`.

    Raises:
        ValueError: If ``days`` is outside ``1..112``.
    """
    if days < 1 or days > _MAX_HEATMAP_DAYS:
        raise ValueError(f"days must be between 1 and {_MAX_HEATMAP_DAYS}.")

    session_factory = get_session()
    async with session_factory() as session:
        today, _ = await _resolve_user_today(session, user_id, now=now)

        habit_stmt = (
            select(Habit, Routine.name)
            .outerjoin(Routine, Habit.routine_id == Routine.id)
            .where(Habit.user_id == user_id, Habit.archived_at.is_(None))
            .order_by(Habit.sort_order.asc(), Habit.created_at.asc())
        )
        if not include_once:
            habit_stmt = habit_stmt.where(Habit.schedule_kind != "once")

        habit_pairs = (await session.execute(habit_stmt)).all()
        if not habit_pairs:
            return []

        has_monthly = any(h.schedule_kind == "monthly" for h, _ in habit_pairs)
        fetch_days = max(days, 185) if has_monthly else days
        start_date = today - timedelta(days=fetch_days - 1)

        log_rows = (
            await session.execute(
                select(HabitLog.habit_id, HabitLog.log_date, HabitLog.status).where(
                    HabitLog.user_id == user_id,
                    HabitLog.log_date >= start_date,
                    HabitLog.log_date <= today,
                )
            )
        ).all()

    logs_by_habit: dict[str, dict[date, LogStatus]] = {}
    for habit_id, log_date, status in log_rows:
        logs_by_habit.setdefault(habit_id, {})[log_date] = status  # type: ignore[assignment]

    views: list[HabitHeatmapView] = []
    for habit, routine_name in habit_pairs:
        habit_logs = logs_by_habit.get(habit.id, {})
        pulse, rhythm_label = evaluate_pulse(habit, habit_logs, today)
        cells = build_heatmap_cells(habit, habit_logs, today, days=days)
        views.append(
            HabitHeatmapView(
                habit=_habit_to_view(habit, routine_name=routine_name),
                rhythm_label=rhythm_label,
                pulse=pulse,
                cells=cells,
            )
        )
    return views


async def get_today_routine_summary(
    user_id: str,
    *,
    now: datetime | None = None,
) -> str:
    """Return a compact ``<= 250`` char summary of today's routine (Redis-cached).

    Cached under ``habits:summary:{user_id}:{date}`` for 24 hours and
    invalidated automatically on every habit, routine, or log write.

    Args:
        user_id: Supabase Auth UUID.
        now: Optional instant override (for deterministic timezone tests).

    Returns:
        Compact summary string (``<= 250`` chars), or ``""`` when the user has
        no habits scheduled today.
    """
    session_factory = get_session()
    async with session_factory() as session:
        today, _ = await _resolve_user_today(session, user_id, now=now)

    day_iso = today.isoformat()
    cached = await get_cached_habit_summary(user_id, day_iso)
    if cached is not None:
        return cached

    plan = await get_daily_plan(user_id, target_date=today, now=now)
    summary = _format_compact_summary(plan)
    await set_cached_habit_summary(user_id, day_iso, summary)
    return summary
