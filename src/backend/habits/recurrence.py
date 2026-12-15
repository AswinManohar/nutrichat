"""Pure 7-mode habit recurrence math, period bounds, and schedule labels.

Zero database, Redis, or LLM dependencies — every function is deterministic
and operates on any object satisfying :class:`HabitScheduleLike`.
"""

from __future__ import annotations

import calendar
from datetime import date, timedelta

from backend.habits.models import HabitScheduleLike

_WEEKDAY_SHORT: tuple[str, ...] = (
    "Mon",
    "Tue",
    "Wed",
    "Thu",
    "Fri",
    "Sat",
    "Sun",
)


def _ordinal(n: int) -> str:
    """Format a positive integer as an English ordinal (1st, 2nd, 3rd, 11th)."""
    if 11 <= (n % 100) <= 13:
        suffix = "th"
    else:
        suffix = {1: "st", 2: "nd", 3: "rd"}.get(n % 10, "th")
    return f"{n}{suffix}"


def clamped_monthly_day(year: int, month: int, day_of_month: int) -> int:
    """Clamp ``day_of_month`` to the actual number of days in ``(year, month)``.

    Args:
        year: Calendar year.
        month: Calendar month (1..12).
        day_of_month: Target day of month (1..31).

    Returns:
        Effective day of month within ``1..days_in_month``.
    """
    return min(day_of_month, calendar.monthrange(year, month)[1])


def week_bounds(target_date: date) -> tuple[date, date]:
    """Return inclusive ``(monday, sunday)`` ISO week bounds for ``target_date``.

    Args:
        target_date: Local calendar date.

    Returns:
        Tuple of ``(week_start, week_end)`` where ``week_start`` is Monday.
    """
    start = target_date - timedelta(days=target_date.isoweekday() - 1)
    return start, start + timedelta(days=6)


def month_bounds(target_date: date) -> tuple[date, date]:
    """Return inclusive ``(first_day, last_day)`` month bounds for ``target_date``.

    Args:
        target_date: Local calendar date.

    Returns:
        Tuple of ``(month_start, month_end)``.
    """
    last_day = calendar.monthrange(target_date.year, target_date.month)[1]
    return target_date.replace(day=1), target_date.replace(day=last_day)


def is_flexible_frequency(habit: HabitScheduleLike) -> bool:
    """Return True for period-target habits without fixed scheduled weekdays.

    Args:
        habit: Habit ORM row, :class:`HabitView`, or compatible object.

    Returns:
        True for ``weekly_target`` or flexible ``monthly`` habits.
    """
    return habit.schedule_kind == "weekly_target" or (
        habit.schedule_kind == "monthly" and habit.day_of_month is None
    )


def is_scheduled_on(habit: HabitScheduleLike, target_date: date) -> bool:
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
            effective_day = clamped_monthly_day(
                target_date.year, target_date.month, habit.day_of_month
            )
            return target_date.day == effective_day
        return habit.target_per_period is not None
    return False


def iter_scheduled_dates(
    habit: HabitScheduleLike, start: date, end: date
) -> list[date]:
    """Return all dates in ``[start, end]`` where ``is_scheduled_on`` is True.

    Args:
        habit: Habit ORM row, :class:`HabitView`, or compatible object.
        start: Inclusive start date.
        end: Inclusive end date.

    Returns:
        Chronological list of scheduled dates within ``[start, end]``.
    """
    if end < start:
        return []
    days: list[date] = []
    cur = start
    while cur <= end:
        if is_scheduled_on(habit, cur):
            days.append(cur)
        cur += timedelta(days=1)
    return days


def format_schedule_label(habit: HabitScheduleLike) -> str:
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


__all__ = [
    "clamped_monthly_day",
    "format_schedule_label",
    "is_flexible_frequency",
    "is_scheduled_on",
    "iter_scheduled_dates",
    "month_bounds",
    "week_bounds",
]
