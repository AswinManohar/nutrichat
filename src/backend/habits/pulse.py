"""Pure deterministic HabitPulse evaluator, heatmap builder, and summary copy.

Zero LLM cost and zero database dependencies. Evaluates rhythm labels,
four-state ``HabitPulse`` check-ins, breathing heatmap cells, and compact
``<= 250`` character coach context summaries.
"""

from __future__ import annotations

import math
from collections.abc import Mapping, Sequence
from datetime import date, timedelta

from backend.habits.models import (
    CellState,
    DailyPlanView,
    HabitPulse,
    HabitScheduleLike,
    HeatmapCell,
    LogStatus,
    PulseKind,
)
from backend.habits.recurrence import (
    clamped_monthly_day,
    format_schedule_label,
    is_flexible_frequency,
    is_scheduled_on,
    iter_scheduled_dates,
    week_bounds,
)

DEFAULT_HEATMAP_DAYS = 42
MAX_HEATMAP_DAYS = 112
SUMMARY_MAX_CHARS = 250

_NEW_HABIT_MAX_AGE_DAYS = 4
_FADING_CALENDAR_DAYS = 10
_FADING_CONSECUTIVE_OCCURRENCES = 4
_STEADY_WINDOW_DAYS = 14
_STEADY_MIN_RATE = 0.75
_MONTHLY_FLEX_FADING_DAYS = 35


def _steady_pulse(title: str) -> HabitPulse:
    """Build the standard steady-state affirmation pulse."""
    return HabitPulse(
        kind="steady",
        message=f"You are keeping this up well. {title} is sticking.",
        missed_consecutive=0,
        can_adjust=False,
    )


def _fading_days_pulse(days_missed: int) -> HabitPulse:
    """Build a fading check-in pulse expressed in elapsed calendar days."""
    return HabitPulse(
        kind="fading",
        message=(
            f"Skipped for {days_missed} days. Still want to keep "
            "this, or adjust the schedule?"
        ),
        missed_consecutive=days_missed,
        can_adjust=True,
    )


def _fading_occurrences_pulse(missed: int) -> HabitPulse:
    """Build a fading check-in pulse expressed in missed scheduled occurrences."""
    return HabitPulse(
        kind="fading",
        message=(
            f"Missed the last {missed} scheduled times. Still want "
            "to keep this, or adjust the schedule?"
        ),
        missed_consecutive=missed,
        can_adjust=True,
    )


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


def _format_rhythm_label(
    habit: HabitScheduleLike,
    logs_by_date: Mapping[date, LogStatus],
    today: date,
    pulse_kind: PulseKind,
) -> str:
    """Build a plain-English rhythm label for a habit card header."""
    kind = habit.schedule_kind
    week_start, week_end = week_bounds(today)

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
        scheduled = iter_scheduled_dates(
            habit, max(habit.active_from, week_start), today
        )
        done = sum(1 for d in scheduled if logs_by_date.get(d) == "done")
        return f"Weekdays · {done} of {max(len(scheduled), 1)} this week"

    if kind == "every_n_days":
        base = format_schedule_label(habit).split(" · ")[0]
        if pulse_kind == "steady":
            return f"{base} · On rhythm"
        win_start = max(habit.active_from, today - timedelta(days=13))
        scheduled = iter_scheduled_dates(habit, win_start, today)
        done = sum(1 for d in scheduled if logs_by_date.get(d) == "done")
        return f"{base} · {done} of {max(len(scheduled), 1)} recent"

    if kind == "custom_days":
        base = format_schedule_label(habit).split(" · ")[0]
        scheduled = iter_scheduled_dates(
            habit, max(habit.active_from, week_start), week_end
        )
        done = sum(1 for d in scheduled if logs_by_date.get(d) == "done")
        return f"{base} · {done} of {max(len(scheduled), 1)} this week"

    if kind == "weekly_target":
        target = habit.target_per_period or 1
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
            due_day = clamped_monthly_day(today.year, today.month, habit.day_of_month)
            return f"Monthly · Due {month_name} {due_day}"
        target = habit.target_per_period or 1
        return f"{target}x a month · {done} of {target} in {month_name}"

    if kind == "once":
        prefix = " · ".join(format_schedule_label(habit).split(" · ")[:2])
        if (
            habit.scheduled_date is not None
            and logs_by_date.get(habit.scheduled_date) == "done"
        ):
            return f"{prefix} · Done"
        return prefix

    return format_schedule_label(habit)


def _eval_once_pulse(
    habit: HabitScheduleLike, logs_by_date: Mapping[date, LogStatus], today: date
) -> HabitPulse:
    """Evaluate pulse for a one-off daily plan item."""
    scheduled = habit.scheduled_date
    if scheduled is not None and logs_by_date.get(scheduled) == "done":
        return HabitPulse(
            kind="steady",
            message=f"Completed {habit.title} as planned.",
            missed_consecutive=0,
            can_adjust=False,
        )
    if scheduled is None or today <= scheduled:
        return HabitPulse(
            kind="new",
            message=f"Planned for {format_schedule_label(habit)}.",
            missed_consecutive=0,
            can_adjust=False,
        )
    if (today - scheduled).days >= _FADING_CONSECUTIVE_OCCURRENCES:
        return HabitPulse(
            kind="fading",
            message=(
                "This plan passed without being checked off. Still want to "
                "keep it, or reschedule?"
            ),
            missed_consecutive=1,
            can_adjust=True,
        )
    return HabitPulse(
        kind="building",
        message="Still open if you want to check it off or move it.",
        missed_consecutive=1,
        can_adjust=False,
    )


def _eval_weekly_pulse(
    habit: HabitScheduleLike,
    active_done: Sequence[date],
    today: date,
    age_days: int,
) -> HabitPulse:
    """Evaluate pulse for a flexible ``weekly_target`` habit."""
    target = habit.target_per_period or 1
    days_since_done = (today - active_done[-1]).days if active_done else age_days
    week_start, _ = week_bounds(today)
    week_done = sum(1 for d in active_done if week_start <= d <= today)
    win14_start = max(habit.active_from, today - timedelta(days=13))
    win14_done = sum(1 for d in active_done if win14_start <= d <= today)
    win14_expected = max(
        1, math.ceil(target * (((today - win14_start).days + 1) / 7.0))
    )

    if days_since_done >= _FADING_CALENDAR_DAYS:
        return _fading_days_pulse(days_since_done)
    if week_done >= target or (win14_done / win14_expected >= _STEADY_MIN_RATE):
        return _steady_pulse(habit.title)
    remaining = max(target - week_done, 0)
    return HabitPulse(
        kind="building",
        message=(
            f"{week_done} of {target} done this week. {remaining} more hits your goal."
        ),
        missed_consecutive=0,
        can_adjust=False,
    )


def _eval_monthly_pulse(
    habit: HabitScheduleLike,
    logs_by_date: Mapping[date, LogStatus],
    active_done: Sequence[date],
    today: date,
    age_days: int,
) -> HabitPulse:
    """Evaluate pulse for a fixed or flexible ``monthly`` habit."""
    month_done = sum(
        1 for d in active_done if d.year == today.year and d.month == today.month
    )
    if habit.day_of_month is not None:
        lookback_start = max(habit.active_from, today - timedelta(days=185))
        past_end = today - timedelta(days=1)
        scheduled_past = iter_scheduled_dates(habit, lookback_start, past_end)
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
            return _fading_occurrences_pulse(missed_past)
        if month_done >= 1 or (
            recent_occ and (done_occ / len(recent_occ)) >= _STEADY_MIN_RATE
        ):
            return _steady_pulse(habit.title)
        return HabitPulse(
            kind="building",
            message=f"Building momentum on {habit.title}.",
            missed_consecutive=missed_past,
            can_adjust=False,
        )

    target = habit.target_per_period or 1
    days_since_done = (today - active_done[-1]).days if active_done else age_days
    if month_done >= target:
        return _steady_pulse(habit.title)
    if (
        days_since_done >= _MONTHLY_FLEX_FADING_DAYS
        and age_days >= _MONTHLY_FLEX_FADING_DAYS
    ):
        return _fading_days_pulse(days_since_done)
    remaining = max(target - month_done, 0)
    return HabitPulse(
        kind="building",
        message=(
            f"{month_done} of {target} done this month. "
            f"{remaining} more hits your goal."
        ),
        missed_consecutive=0,
        can_adjust=False,
    )


def _eval_occurrence_pulse(
    habit: HabitScheduleLike,
    logs_by_date: Mapping[date, LogStatus],
    today: date,
) -> HabitPulse:
    """Evaluate pulse for daily, weekdays, every_n_days, and custom_days habits."""
    past_end = today - timedelta(days=1)
    lookback_start = max(habit.active_from, today - timedelta(days=90))
    scheduled_past = iter_scheduled_dates(habit, lookback_start, past_end)
    today_done = logs_by_date.get(today) == "done"

    missed_consecutive = (
        0
        if today_done
        else _count_consecutive_missed_past(scheduled_past, logs_by_date)
    )
    if habit.schedule_kind == "daily":
        if missed_consecutive >= _FADING_CALENDAR_DAYS:
            return _fading_days_pulse(missed_consecutive)
    elif missed_consecutive >= _FADING_CONSECUTIVE_OCCURRENCES:
        return _fading_occurrences_pulse(missed_consecutive)

    # Include today only when already completed so an unlogged morning doesn't
    # drop a steady habit into building.
    win_start = max(habit.active_from, today - timedelta(days=_STEADY_WINDOW_DAYS - 1))
    win_scheduled = iter_scheduled_dates(habit, win_start, past_end)
    if is_scheduled_on(habit, today) and today_done:
        win_scheduled.append(today)

    win_done = sum(1 for d in win_scheduled if logs_by_date.get(d) == "done")
    if win_scheduled and (win_done / len(win_scheduled)) >= _STEADY_MIN_RATE:
        return _steady_pulse(habit.title)
    return HabitPulse(
        kind="building",
        message=f"Building momentum on {habit.title}.",
        missed_consecutive=missed_consecutive,
        can_adjust=False,
    )


def evaluate_pulse(
    habit: HabitScheduleLike,
    logs_by_date: Mapping[date, LogStatus],
    today: date,
) -> tuple[HabitPulse, str]:
    """Deterministically evaluate a habit's ``HabitPulse`` and rhythm label.

    Zero LLM cost. Evaluates four states: ``new``, ``fading``, ``steady``,
    and ``building``.

    Args:
        habit: Habit ORM row, :class:`HabitView`, or compatible object.
        logs_by_date: Mapping of ``log_date -> status`` for this habit.
        today: Current nutrition date in the user's local timezone.

    Returns:
        Tuple of ``(HabitPulse, human_rhythm_label)``.
    """
    kind = habit.schedule_kind
    age_days = (today - habit.active_from).days

    if kind == "once":
        pulse = _eval_once_pulse(habit, logs_by_date, today)
    elif age_days < _NEW_HABIT_MAX_AGE_DAYS:
        pulse = HabitPulse(
            kind="new",
            message=f"Just getting started with {habit.title}.",
            missed_consecutive=0,
            can_adjust=False,
        )
    elif kind == "weekly_target":
        active_done = sorted(
            d
            for d, status in logs_by_date.items()
            if status == "done" and habit.active_from <= d <= today
        )
        pulse = _eval_weekly_pulse(habit, active_done, today, age_days)
    elif kind == "monthly":
        active_done = sorted(
            d
            for d, status in logs_by_date.items()
            if status == "done" and habit.active_from <= d <= today
        )
        pulse = _eval_monthly_pulse(habit, logs_by_date, active_done, today, age_days)
    else:
        pulse = _eval_occurrence_pulse(habit, logs_by_date, today)

    return pulse, _format_rhythm_label(habit, logs_by_date, today, pulse.kind)


def build_heatmap_cells(
    habit: HabitScheduleLike,
    logs_by_date: Mapping[date, LogStatus],
    today: date,
    days: int = DEFAULT_HEATMAP_DAYS,
    end_date: date | None = None,
) -> list[HeatmapCell]:
    """Build chronological heatmap cells ending at ``end_date`` (default ``today``).

    Unscheduled off-days, pre-``active_from`` days, intentionally ``skipped``
    days, and unlogged days on flexible ``weekly_target`` / ``monthly`` habits
    are marked ``"rest"`` so grids never display false misses.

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
    if days < 1 or days > MAX_HEATMAP_DAYS:
        raise ValueError(f"days must be between 1 and {MAX_HEATMAP_DAYS}.")

    last = end_date or today
    start = last - timedelta(days=days - 1)
    flexible = is_flexible_frequency(habit)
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


def format_compact_summary(plan: DailyPlanView) -> str:
    """Render a compact ``<= 250`` char summary of today's routine for the coach.

    Args:
        plan: Resolved :class:`DailyPlanView` for the user's local today.

    Returns:
        Compact summary string (``<= 250`` chars), or ``""`` when empty.
    """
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
    if len(summary) <= SUMMARY_MAX_CHARS:
        return summary
    return summary[: SUMMARY_MAX_CHARS - 1].rstrip() + "\u2026"


__all__ = [
    "DEFAULT_HEATMAP_DAYS",
    "MAX_HEATMAP_DAYS",
    "SUMMARY_MAX_CHARS",
    "build_heatmap_cells",
    "evaluate_pulse",
    "format_compact_summary",
]
