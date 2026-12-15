"""Read-only database queries, ORM-to-view mappers, and cached summary lookups.

Separates read projections and Redis summary caching from write transactions
in :mod:`backend.habits.service`. Every read resolves the user's local
nutrition day from ``UserGoal.timezone`` once per operation.
"""

from __future__ import annotations

from datetime import date, datetime, timedelta

from sqlalchemy import Select, and_, select
from sqlalchemy.ext.asyncio import AsyncSession

from backend.config import get_tunables
from backend.core.nutrition_day import nutrition_today, resolve_timezone
from backend.db.models import Habit, HabitLog, Routine, UserGoal
from backend.db.redis_client import (
    get_cached_habit_summary,
    set_cached_habit_summary,
)
from backend.db.session import get_session
from backend.habits.models import (
    DailyPlanItem,
    DailyPlanView,
    HabitHeatmapView,
    HabitLogView,
    HabitView,
    LogStatus,
    RoutineView,
)
from backend.habits.pulse import (
    DEFAULT_HEATMAP_DAYS,
    MAX_HEATMAP_DAYS,
    build_heatmap_cells,
    evaluate_pulse,
    format_compact_summary,
)
from backend.habits.recurrence import (
    format_schedule_label,
    is_scheduled_on,
    month_bounds,
    week_bounds,
)


def routine_to_view(row: Routine) -> RoutineView:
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


def habit_to_view(row: Habit, routine_name: str | None = None) -> HabitView:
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


def log_to_view(row: HabitLog) -> HabitLogView:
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


def today_from_tz(tz_raw: str | None, now: datetime | None = None) -> tuple[date, str]:
    """Compute local nutrition date and IANA timezone name from a raw timezone."""
    zone = resolve_timezone(tz_raw)
    today = nutrition_today(now=now, tz=zone)
    tz_name = zone.key or get_tunables().day.timezone
    return today, tz_name


async def resolve_user_today(
    session: AsyncSession,
    user_id: str,
    now: datetime | None = None,
) -> tuple[date, str]:
    """Resolve the user's current local nutrition date and IANA timezone name."""
    tz_raw = await session.scalar(
        select(UserGoal.timezone).where(UserGoal.user_id == user_id)
    )
    return today_from_tz(tz_raw, now=now)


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
    return [routine_to_view(r) for r in rows]


def active_habits_stmt(user_id: str) -> Select[tuple[Habit, str | None]]:
    """Return the canonical ordered query for a user's active habits."""
    return (
        select(Habit, Routine.name)
        .outerjoin(Routine, Habit.routine_id == Routine.id)
        .where(Habit.user_id == user_id, Habit.archived_at.is_(None))
        .order_by(Habit.sort_order.asc(), Habit.created_at.asc())
    )


async def list_active_habits(user_id: str) -> list[HabitView]:
    """Load all non-archived habits for ``user_id`` in display order.

    Args:
        user_id: Supabase Auth UUID.

    Returns:
        Ordered list of active :class:`HabitView` items with routine names.
    """
    session_factory = get_session()
    async with session_factory() as session:
        rows = (await session.execute(active_habits_stmt(user_id))).all()
    return [habit_to_view(row, routine_name=name) for row, name in rows]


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
    return habit_to_view(row, routine_name=routine_name)


async def _load_daily_plan(
    user_id: str,
    target_date: date | None = None,
    *,
    now: datetime | None = None,
    resolved_today: tuple[date, str] | None = None,
) -> tuple[DailyPlanView, list[HabitView]]:
    """Load both the scheduled :class:`DailyPlanView` and all active habits once."""
    session_factory = get_session()
    async with session_factory() as session:
        if resolved_today is None:
            today, tz_name = await resolve_user_today(session, user_id, now=now)
        else:
            today, tz_name = resolved_today
        day = target_date or today

        habit_rows = (await session.execute(active_habits_stmt(user_id))).all()

        all_views = [habit_to_view(h, routine_name=rn) for h, rn in habit_rows]
        scheduled = [
            (habit, view)
            for (habit, _), view in zip(habit_rows, all_views, strict=True)
            if is_scheduled_on(habit, day)
        ]
        if not scheduled:
            return DailyPlanView(date=day, timezone=tz_name), all_views

        needs_week = any(h.schedule_kind == "weekly_target" for h, _ in scheduled)
        needs_month = any(
            h.schedule_kind == "monthly" and h.day_of_month is None
            for h, _ in scheduled
        )
        week_start, week_end = week_bounds(day)
        month_start, month_end = month_bounds(day)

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

    for habit, view in scheduled:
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
                habit=view,
                status=status,
                completed_at=day_log.completed_at if day_log is not None else None,
                period_done=period_done,
                period_target=period_target,
            )
        )

    plan = DailyPlanView(
        date=day,
        timezone=tz_name,
        items=items,
        completed_count=completed_count,
        skipped_count=skipped_count,
        total_count=len(items),
    )
    return plan, all_views


async def get_daily_plan(
    user_id: str,
    target_date: date | None = None,
    *,
    now: datetime | None = None,
) -> DailyPlanView:
    """Return all active habits and daily plans scheduled for ``target_date``.

    Args:
        user_id: Supabase Auth UUID.
        target_date: Local calendar date to evaluate; defaults to ``today``.
        now: Optional instant override (for deterministic timezone tests).

    Returns:
        :class:`DailyPlanView` with scheduled items and completion counts.
    """
    plan, _ = await _load_daily_plan(user_id, target_date=target_date, now=now)
    return plan


async def get_daily_plan_with_active(
    user_id: str,
    target_date: date | None = None,
    *,
    now: datetime | None = None,
) -> tuple[DailyPlanView, list[HabitView]]:
    """Return ``(DailyPlanView, all_active_habits)`` in a single DB session.

    Args:
        user_id: Supabase Auth UUID.
        target_date: Local calendar date to evaluate; defaults to ``today``.
        now: Optional instant override.

    Returns:
        Tuple of the scheduled :class:`DailyPlanView` and all active habits.
    """
    return await _load_daily_plan(user_id, target_date=target_date, now=now)


async def get_habits_heatmap(
    user_id: str,
    days: int = DEFAULT_HEATMAP_DAYS,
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
    if days < 1 or days > MAX_HEATMAP_DAYS:
        raise ValueError(f"days must be between 1 and {MAX_HEATMAP_DAYS}.")

    session_factory = get_session()
    async with session_factory() as session:
        today, _ = await resolve_user_today(session, user_id, now=now)

        habit_stmt = active_habits_stmt(user_id)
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

    return [
        HabitHeatmapView(
            habit=habit_to_view(habit, routine_name=routine_name),
            rhythm_label=rhythm_label,
            pulse=pulse,
            cells=build_heatmap_cells(habit, habit_logs, today, days=days),
        )
        for habit, routine_name in habit_pairs
        for habit_logs in (logs_by_habit.get(habit.id, {}),)
        for pulse, rhythm_label in (evaluate_pulse(habit, habit_logs, today),)
    ]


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
        today, tz_name = await resolve_user_today(session, user_id, now=now)

    day_iso = today.isoformat()
    cached = await get_cached_habit_summary(user_id, day_iso)
    if cached is not None:
        return cached

    plan, _ = await _load_daily_plan(
        user_id, target_date=today, resolved_today=(today, tz_name)
    )
    summary = format_compact_summary(plan)
    await set_cached_habit_summary(user_id, day_iso, summary)
    return summary


__all__ = [
    "active_habits_stmt",
    "get_daily_plan",
    "get_daily_plan_with_active",
    "get_habit",
    "get_habits_heatmap",
    "get_today_routine_summary",
    "habit_to_view",
    "list_active_habits",
    "list_routines",
    "log_to_view",
    "resolve_user_today",
    "routine_to_view",
    "today_from_tz",
]
