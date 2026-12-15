"""Async DB mutations, batch transactions, and public habits service facade.

Write operations resolve each user's local nutrition day from
``UserGoal.timezone`` and maintain write-through Redis cache invalidation.
All public domain models, recurrence helpers, pulse/heatmap evaluators, and
read queries are re-exported in ``__all__`` for backwards-compatible imports.
"""

from __future__ import annotations

from collections.abc import Sequence
from datetime import UTC, date, datetime
from typing import Any

from sqlalchemy import delete, func, select, update
from sqlalchemy.dialects.postgresql import insert as pg_insert
from sqlalchemy.ext.asyncio import AsyncSession

from backend.db.models import Habit, HabitLog, Routine, UserGoal
from backend.db.redis_client import invalidate_habit_summary
from backend.db.session import get_session
from backend.habits.models import (
    SCHEDULE_PARAM_FIELDS,
    CellState,
    DailyPlanItem,
    DailyPlanView,
    EntryKind,
    HabitCategory,
    HabitCreate,
    HabitHeatmapView,
    HabitLogView,
    HabitPulse,
    HabitSource,
    HabitUpdate,
    HabitView,
    HeatmapCell,
    LogStatus,
    PulseKind,
    RoutineCreate,
    RoutinePlanEntry,
    RoutinePlanSaveResult,
    RoutineUpdate,
    RoutineView,
    ScheduleKind,
    _validate_schedule,
    normalize_habit_title,
)
from backend.habits.pulse import (
    build_heatmap_cells,
    evaluate_pulse,
    format_compact_summary,
)
from backend.habits.queries import (
    active_habits_stmt,
    get_daily_plan,
    get_daily_plan_with_active,
    get_habit,
    get_habits_heatmap,
    get_today_routine_summary,
    habit_to_view,
    list_active_habits,
    list_routines,
    log_to_view,
    resolve_user_today,
    routine_to_view,
    today_from_tz,
)
from backend.habits.recurrence import (
    format_schedule_label,
    is_scheduled_on,
    month_bounds,
    week_bounds,
)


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


def _habit_insert_dict(
    user_id: str,
    item: HabitCreate,
    today: date,
    *,
    routine_id: str | None = None,
    sort_order: int | None = None,
) -> dict[str, Any]:
    """Build a column dict for a single row in a bulk ``habit`` insert."""
    active_from = item.active_from
    if active_from is None:
        active_from = (
            item.scheduled_date
            if item.schedule_kind == "once" and item.scheduled_date is not None
            else today
        )
    return {
        "user_id": user_id,
        "routine_id": item.routine_id if routine_id is None else routine_id,
        "entry_kind": item.entry_kind,
        "title": item.title,
        "category": item.category,
        "schedule_kind": item.schedule_kind,
        "interval_days": item.interval_days,
        "days_of_week": item.days_of_week,
        "day_of_month": item.day_of_month,
        "target_per_period": item.target_per_period,
        "scheduled_date": item.scheduled_date,
        "scheduled_time": item.scheduled_time,
        "notes": item.notes,
        "source": item.source,
        "active_from": active_from,
        "sort_order": item.sort_order if sort_order is None else sort_order,
    }


def _apply_habit_update(row: Habit, data: HabitUpdate) -> None:
    """Validate and apply partial ``HabitUpdate`` fields to an attached ``Habit``."""
    fields = data.model_fields_set
    new_kind: ScheduleKind = (
        data.schedule_kind
        if ("schedule_kind" in fields and data.schedule_kind is not None)
        else row.schedule_kind  # type: ignore[assignment]
    )
    kind_changed = new_kind != row.schedule_kind

    schedule_vals: dict[str, Any] = {
        param: (
            getattr(data, param)
            if param in fields
            else (None if kind_changed else getattr(row, param))
        )
        for param in SCHEDULE_PARAM_FIELDS
    }
    normalized_days = _validate_schedule(
        schedule_kind=new_kind,
        interval_days=schedule_vals["interval_days"],
        days_of_week=schedule_vals["days_of_week"],
        day_of_month=schedule_vals["day_of_month"],
        target_per_period=schedule_vals["target_per_period"],
        scheduled_date=schedule_vals["scheduled_date"],
    )

    row.schedule_kind = new_kind
    row.interval_days = schedule_vals["interval_days"]
    row.days_of_week = normalized_days
    row.day_of_month = schedule_vals["day_of_month"]
    row.target_per_period = schedule_vals["target_per_period"]
    row.scheduled_date = schedule_vals["scheduled_date"]

    for attr in ("title", "entry_kind", "category", "active_from", "sort_order"):
        if attr in fields and getattr(data, attr) is not None:
            setattr(row, attr, getattr(data, attr))
    for nullable_attr in ("scheduled_time", "notes"):
        if nullable_attr in fields:
            setattr(row, nullable_attr, getattr(data, nullable_attr))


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
        today, _ = await resolve_user_today(session, user_id)
        row = (
            await session.scalars(
                pg_insert(Routine)
                .values(
                    user_id=user_id,
                    name=data.name,
                    icon=data.icon,
                    sort_order=data.sort_order,
                )
                .returning(Routine)
            )
        ).one()
        view = routine_to_view(row)
        await session.commit()

    await invalidate_habit_summary(user_id, today.isoformat())
    return view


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
        result = (
            await session.execute(
                select(Routine, UserGoal.timezone)
                .outerjoin(UserGoal, UserGoal.user_id == Routine.user_id)
                .where(Routine.id == routine_id, Routine.user_id == user_id)
            )
        ).first()
        if result is None:
            return None

        row, tz_raw = result
        today, _ = today_from_tz(tz_raw)
        fields = data.model_fields_set
        values: dict[str, Any] = {}
        if "name" in fields and data.name is not None:
            values["name"] = data.name
        if "icon" in fields:
            values["icon"] = data.icon
        if "sort_order" in fields and data.sort_order is not None:
            values["sort_order"] = data.sort_order
        if "archived" in fields and data.archived is not None:
            values["archived_at"] = datetime.now(UTC) if data.archived else None

        if values:
            updated = (
                await session.scalars(
                    update(Routine)
                    .where(Routine.id == routine_id, Routine.user_id == user_id)
                    .values(**values, updated_at=func.now())
                    .returning(Routine)
                    .execution_options(populate_existing=True)
                )
            ).one()
            view = routine_to_view(updated)
            await session.commit()
        else:
            view = routine_to_view(row)

    await invalidate_habit_summary(user_id, today.isoformat())
    return view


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
    return (await create_habits_batch(user_id, [data]))[0]


async def create_habits_batch(
    user_id: str, items: Sequence[HabitCreate]
) -> list[HabitView]:
    """Create multiple habits in one multi-row INSERT and invalidate cache once.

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
        today, _ = await resolve_user_today(session, user_id)
        routine_ids = {item.routine_id for item in items if item.routine_id is not None}
        routine_names = await _verify_routine_ownership(session, user_id, routine_ids)

        payloads = [_habit_insert_dict(user_id, item, today) for item in items]
        inserted = (
            await session.scalars(pg_insert(Habit).values(payloads).returning(Habit))
        ).all()
        views = [
            habit_to_view(
                row,
                routine_name=(
                    routine_names.get(row.routine_id) if row.routine_id else None
                ),
            )
            for row in inserted
        ]
        await session.commit()

    await invalidate_habit_summary(user_id, today.isoformat())
    return views


async def _find_or_create_routine(
    session: AsyncSession, user_id: str, routine_name: str
) -> tuple[str, str]:
    """Match an active routine by normalized name or insert a new one."""
    existing = (
        await session.scalars(
            select(Routine)
            .where(Routine.user_id == user_id, Routine.archived_at.is_(None))
            .order_by(Routine.sort_order.asc(), Routine.created_at.asc())
        )
    ).all()
    norm = normalize_habit_title(routine_name)
    matched = next((r for r in existing if normalize_habit_title(r.name) == norm), None)
    if matched is not None:
        return matched.id, matched.name
    created = (
        await session.scalars(
            pg_insert(Routine)
            .values(user_id=user_id, name=routine_name)
            .returning(Routine)
        )
    ).one()
    return created.id, created.name


async def save_routine_plan_batch(
    user_id: str,
    entries: Sequence[RoutinePlanEntry],
    *,
    routine_name: str | None = None,
) -> RoutinePlanSaveResult:
    """Upsert a batch of habits/plans and optional routine in one transaction.

    Args:
        user_id: Supabase Auth UUID.
        entries: Deduplicated, validated :class:`RoutinePlanEntry` sequence.
        routine_name: Optional routine group name to match or create.

    Returns:
        :class:`RoutinePlanSaveResult` preserving input slot order.
    """
    if not entries:
        return RoutinePlanSaveResult(routine_name=routine_name)

    cleaned_name = routine_name.strip() if routine_name else ""
    cleaned_routine = cleaned_name or None

    session_factory = get_session()
    async with session_factory() as session:
        today, _ = await resolve_user_today(session, user_id)
        active_rows = (await session.execute(active_habits_stmt(user_id))).all()

        resolved_id: str | None = None
        resolved_name: str | None = None
        if cleaned_routine is not None:
            resolved_id, resolved_name = await _find_or_create_routine(
                session, user_id, cleaned_routine
            )

        active_by_title: dict[str, tuple[Habit, str | None]] = {}
        max_sort = -1
        for habit_row, r_name in active_rows:
            active_by_title.setdefault(
                normalize_habit_title(habit_row.title), (habit_row, r_name)
            )
            max_sort = max(max_sort, habit_row.sort_order)
        base_sort = max_sort + 1

        updated_slots: list[tuple[int, Habit, str | None]] = []
        create_slots: list[int] = []
        insert_payloads: list[dict[str, Any]] = []

        for idx, entry in enumerate(entries):
            existing = active_by_title.get(normalize_habit_title(entry.create.title))
            if existing is not None:
                row, existing_r_name = existing
                _apply_habit_update(row, entry.update)
                if resolved_id is not None:
                    row.routine_id = resolved_id
                    view_r_name = resolved_name
                else:
                    view_r_name = existing_r_name
                updated_slots.append((idx, row, view_r_name))
            else:
                create_slots.append(idx)
                insert_payloads.append(
                    _habit_insert_dict(
                        user_id,
                        entry.create,
                        today,
                        routine_id=resolved_id,
                        sort_order=base_sort + len(insert_payloads),
                    )
                )

        results_by_slot: dict[int, HabitView] = {}
        if updated_slots:
            await session.flush()
            for slot, row, r_name in updated_slots:
                results_by_slot[slot] = habit_to_view(row, routine_name=r_name)

        if insert_payloads:
            inserted = (
                await session.scalars(
                    pg_insert(Habit).values(insert_payloads).returning(Habit)
                )
            ).all()
            for slot, row in zip(create_slots, inserted, strict=True):
                results_by_slot[slot] = habit_to_view(row, routine_name=resolved_name)

        await session.commit()

    await invalidate_habit_summary(user_id, today.isoformat())
    return RoutinePlanSaveResult(
        routine_name=resolved_name,
        habits=[
            results_by_slot[i] for i in range(len(entries)) if i in results_by_slot
        ],
        created_count=len(create_slots),
        updated_count=len(updated_slots),
    )


async def _fetch_habit_with_tz(
    session: AsyncSession, user_id: str, habit_id: str
) -> tuple[Habit, str | None, str | None] | None:
    """Fetch a single owned ``Habit``, its optional routine name, and timezone."""
    result = (
        await session.execute(
            select(Habit, Routine.name, UserGoal.timezone)
            .outerjoin(Routine, Habit.routine_id == Routine.id)
            .outerjoin(UserGoal, UserGoal.user_id == Habit.user_id)
            .where(Habit.id == habit_id, Habit.user_id == user_id)
        )
    ).first()
    if result is None:
        return None
    return result[0], result[1], result[2]


async def update_habit(
    user_id: str, habit_id: str, data: HabitUpdate
) -> HabitView | None:
    """Update a habit owned by ``user_id``, enforcing valid recurrence rules.

    Args:
        user_id: Supabase Auth UUID.
        habit_id: Habit UUID.
        data: Partial :class:`HabitUpdate` payload.

    Returns:
        Updated :class:`HabitView`, or ``None`` if not found/owned.

    Raises:
        ValueError: If schedule parameters are invalid or ``routine_id`` is
            not owned by ``user_id``.
    """
    session_factory = get_session()
    async with session_factory() as session:
        fetched = await _fetch_habit_with_tz(session, user_id, habit_id)
        if fetched is None:
            return None

        row, routine_name, tz_raw = fetched
        today, _ = today_from_tz(tz_raw)

        if "routine_id" in data.model_fields_set:
            if data.routine_id is not None:
                found = await _verify_routine_ownership(
                    session, user_id, {data.routine_id}
                )
                routine_name = found[data.routine_id]
            else:
                routine_name = None
            row.routine_id = data.routine_id

        _apply_habit_update(row, data)
        await session.flush()
        view = habit_to_view(row, routine_name=routine_name)
        await session.commit()

    await invalidate_habit_summary(user_id, today.isoformat())
    return view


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
        fetched = await _fetch_habit_with_tz(session, user_id, habit_id)
        if fetched is None:
            return None

        row, routine_name, tz_raw = fetched
        today, _ = today_from_tz(tz_raw)
        if row.archived_at is None:
            row.archived_at = datetime.now(UTC)
            await session.flush()
            view = habit_to_view(row, routine_name=routine_name)
            await session.commit()
        else:
            view = habit_to_view(row, routine_name=routine_name)

    await invalidate_habit_summary(user_id, today.isoformat())
    return view


async def upsert_habit_log(
    user_id: str,
    habit_id: str,
    log_date: date | None = None,
    *,
    status: LogStatus = "done",
    source: HabitSource = "user",
) -> HabitLogView | None:
    """Idempotently record or update a habit's completion status for one date.

    Args:
        user_id: Supabase Auth UUID.
        habit_id: Habit UUID.
        log_date: Target local calendar date; defaults to user's ``today``.
        status: ``"done"`` or ``"skipped"``.
        source: ``"user"`` or ``"coach"``.

    Returns:
        Upserted :class:`HabitLogView`, or ``None`` if not owned by ``user_id``.
    """
    session_factory = get_session()
    async with session_factory() as session:
        result = (
            await session.execute(
                select(Habit.id, UserGoal.timezone)
                .outerjoin(UserGoal, UserGoal.user_id == Habit.user_id)
                .where(Habit.id == habit_id, Habit.user_id == user_id)
            )
        ).first()
        if result is None:
            return None

        _, tz_raw = result
        today, _ = today_from_tz(tz_raw)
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
                set_={"status": status, "source": source, "updated_at": func.now()},
            )
            .returning(HabitLog)
        )
        row = (await session.scalars(stmt)).one()
        view = log_to_view(row)
        await session.commit()

    await invalidate_habit_summary(user_id, day.isoformat())
    if day != today:
        await invalidate_habit_summary(user_id, today.isoformat())
    return view


async def delete_habit_log(
    user_id: str,
    habit_id: str,
    log_date: date | None = None,
) -> bool:
    """Delete a habit's log row for ``log_date`` (uncheck) and invalidate cache.

    Args:
        user_id: Supabase Auth UUID.
        habit_id: Habit UUID.
        log_date: Target local calendar date; defaults to user's ``today``.

    Returns:
        True if a log row was deleted, False if no matching row existed.
    """
    session_factory = get_session()
    async with session_factory() as session:
        today, _ = await resolve_user_today(session, user_id)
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


__all__ = [
    "CellState",
    "DailyPlanItem",
    "DailyPlanView",
    "EntryKind",
    "HabitCategory",
    "HabitCreate",
    "HabitHeatmapView",
    "HabitLogView",
    "HabitPulse",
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
    "archive_habit",
    "build_heatmap_cells",
    "create_habit",
    "create_habits_batch",
    "create_routine",
    "delete_habit_log",
    "evaluate_pulse",
    "format_compact_summary",
    "format_schedule_label",
    "get_daily_plan",
    "get_daily_plan_with_active",
    "get_habit",
    "get_habits_heatmap",
    "get_today_routine_summary",
    "is_scheduled_on",
    "list_active_habits",
    "list_routines",
    "month_bounds",
    "normalize_habit_title",
    "save_routine_plan_batch",
    "update_habit",
    "update_routine",
    "upsert_habit_log",
    "week_bounds",
]
