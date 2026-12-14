"""The coach's in-turn habits, routines, and daily-plan tools.

Attached selectively by :data:`backend.agent.capabilities.CAPABILITY_REGISTRY`
only when ``parse_query()`` tags the ``"habits"`` domain and
``features.habits_routines`` is enabled — ordinary nutrition turns load zero
habit tools and pay zero prompt tokens.

Every write delegates to :mod:`backend.habits.service` with ``source="coach"``
and appends a typed :data:`backend.agent.actions.CoachAction` to
``ctx.deps.actions`` on success.
"""

from __future__ import annotations

import asyncio
import re
from collections.abc import Sequence
from datetime import date, time
from typing import Any, Protocol

from pydantic import BaseModel, ConfigDict, Field, ValidationError
from pydantic_ai import RunContext
from pydantic_ai.toolsets import FunctionToolset
from sqlalchemy import select

from backend.agent.actions import (
    CoachAction,
    HabitArchivedAction,
    HabitLoggedAction,
    RoutineHabitItem,
    RoutineSavedAction,
)
from backend.db.models import Habit, Routine
from backend.db.session import get_session
from backend.habits.service import (
    EntryKind,
    HabitCategory,
    HabitCreate,
    HabitUpdate,
    HabitView,
    LogStatus,
    RoutineCreate,
    ScheduleKind,
    create_habits_batch,
    create_routine,
    format_schedule_label,
    get_daily_plan,
    get_today_routine_summary,
    list_routines,
    update_habit,
    upsert_habit_log,
)
from backend.habits.service import archive_habit as archive_habit_service

MAX_BATCH_HABITS = 15

_WS_RE = re.compile(r"\s+")
_HH_MM_RE = re.compile(r"^(\d{1,2}):(\d{2})(?::(\d{2}))?$")


class _RoutineDeps(Protocol):
    """Structural deps protocol satisfied by :class:`CoachDeps`."""

    user_id: str | None
    actions: list[CoachAction]


class HabitDraft(BaseModel):
    """One habit or one-off daily-plan item supplied to ``save_routine_plan``.

    Uses ISO string formats for ``scheduled_date`` (``YYYY-MM-DD``) and
    ``scheduled_time`` (24-hour ``HH:MM``) so tool-call schemas stay simple
    and unambiguous for the LLM.
    """

    title: str = Field(min_length=1, max_length=120)
    schedule_kind: ScheduleKind = "daily"
    entry_kind: EntryKind | None = None
    category: HabitCategory = "custom"
    interval_days: int | None = None
    days_of_week: list[int] | None = None
    day_of_month: int | None = None
    target_per_period: int | None = None
    scheduled_date: str | None = None
    scheduled_time: str | None = None
    notes: str | None = None

    model_config = ConfigDict(extra="forbid")


def normalize_habit_title(title: str) -> str:
    """Normalize a habit or routine title for case-insensitive matching.

    Args:
        title: Raw habit or routine title.

    Returns:
        Lowercased, whitespace-collapsed string with outer punctuation stripped.
    """
    cleaned = title.strip().strip(".!?,;:")
    return _WS_RE.sub(" ", cleaned).lower()


def _parse_iso_date(raw: str | None, field_name: str) -> date | None:
    """Parse an optional ``YYYY-MM-DD`` string into a :class:`date`."""
    if raw is None:
        return None
    cleaned = raw.strip()
    if not cleaned:
        return None
    try:
        return date.fromisoformat(cleaned)
    except ValueError as exc:
        raise ValueError(
            f"{field_name} must be an ISO date YYYY-MM-DD, got {raw!r}."
        ) from exc


def _parse_iso_time(raw: str | None) -> time | None:
    """Parse an optional 24-hour ``HH:MM`` (or ``H:MM``) string into :class:`time`."""
    if raw is None:
        return None
    cleaned = raw.strip()
    if not cleaned:
        return None
    match = _HH_MM_RE.match(cleaned)
    if not match:
        raise ValueError(
            f"scheduled_time must be 24-hour HH:MM (e.g. '07:00'), got {raw!r}."
        )
    hour = int(match.group(1))
    minute = int(match.group(2))
    second = int(match.group(3)) if match.group(3) is not None else 0
    return time(hour=hour, minute=minute, second=second)


def _record_action(deps: object, action: CoachAction | None) -> None:
    """Append ``action`` to ``deps.actions`` when the deps object carries one."""
    if action is None:
        return
    actions = getattr(deps, "actions", None)
    if isinstance(actions, list):
        actions.append(action)


async def _list_active_habits(user_id: str) -> list[HabitView]:
    """Load all non-archived habits for ``user_id`` in display order."""
    session_factory = get_session()
    async with session_factory() as session:
        rows = (
            await session.execute(
                select(Habit, Routine.name)
                .outerjoin(Routine, Habit.routine_id == Routine.id)
                .where(Habit.user_id == user_id, Habit.archived_at.is_(None))
                .order_by(Habit.sort_order.asc(), Habit.created_at.asc())
            )
        ).all()

    return [
        HabitView(
            id=row.id,
            routine_id=row.routine_id,
            routine_name=routine_name,
            entry_kind=row.entry_kind,  # type: ignore[arg-type]
            title=row.title,
            category=row.category,  # type: ignore[arg-type]
            schedule_kind=row.schedule_kind,  # type: ignore[arg-type]
            schedule_label=format_schedule_label(row),
            interval_days=row.interval_days,
            days_of_week=(
                list(row.days_of_week) if row.days_of_week is not None else None
            ),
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
        for row, routine_name in rows
    ]


def _match_active_habit(
    habits: Sequence[HabitView], query: str
) -> tuple[HabitView | None, list[HabitView]]:
    """Find a unique active habit matching ``query`` by normalized title.

    Exact normalized title matches take precedence over substring matches.
    When multiple habits match equally, returns ``(None, candidates)`` so the
    caller asks the user instead of guessing.
    """
    norm_query = normalize_habit_title(query)
    if not norm_query or not habits:
        return None, []

    exact = [h for h in habits if normalize_habit_title(h.title) == norm_query]
    if len(exact) == 1:
        return exact[0], exact
    if len(exact) > 1:
        return None, exact

    substring = [
        h
        for h in habits
        if norm_query in normalize_habit_title(h.title)
        or normalize_habit_title(h.title) in norm_query
    ]
    if len(substring) == 1:
        return substring[0], substring
    return None, substring


def _draft_to_create(
    draft: HabitDraft,
    *,
    routine_id: str | None,
    sort_order: int,
) -> HabitCreate:
    """Validate and convert one :class:`HabitDraft` to :class:`HabitCreate`."""
    resolved_entry_kind: EntryKind = (
        draft.entry_kind
        if draft.entry_kind is not None
        else ("daily_plan" if draft.schedule_kind == "once" else "habit")
    )
    interval_days = (
        None
        if draft.schedule_kind == "daily" and draft.interval_days == 1
        else draft.interval_days
    )
    scheduled_date = _parse_iso_date(draft.scheduled_date, "scheduled_date")
    scheduled_time = _parse_iso_time(draft.scheduled_time)

    return HabitCreate(
        title=draft.title,
        schedule_kind=draft.schedule_kind,
        entry_kind=resolved_entry_kind,
        category=draft.category,
        routine_id=routine_id,
        interval_days=interval_days,
        days_of_week=draft.days_of_week,
        day_of_month=draft.day_of_month,
        target_per_period=draft.target_per_period,
        scheduled_date=scheduled_date,
        scheduled_time=scheduled_time,
        notes=draft.notes,
        source="coach",
        sort_order=sort_order,
    )


async def fetch_routines_for_user(user_id: str, target_date: str | None = None) -> str:
    """Read active habits and scheduled completion state for ``user_id``.

    Args:
        user_id: Supabase Auth UUID.
        target_date: Optional ISO date (``YYYY-MM-DD``); defaults to the user's
            local nutrition today.

    Returns:
        Human-readable summary for the coaching model.
    """
    try:
        parsed_date = _parse_iso_date(target_date, "target_date")
    except ValueError as exc:
        return f"Could not read routines: {exc}"

    plan, all_active = await asyncio.gather(
        get_daily_plan(user_id, target_date=parsed_date),
        _list_active_habits(user_id),
    )
    if not all_active:
        return "No active habits or daily plans yet."

    lines = [
        f"Plan for {plan.date.isoformat()} "
        f"({plan.completed_count}/{plan.total_count} done):"
    ]
    scheduled_ids: set[str] = set()
    if plan.items:
        for item in plan.items:
            h = item.habit
            scheduled_ids.add(h.id)
            state = item.status or "pending"
            progress = (
                f" ({item.period_done}/{item.period_target})"
                if item.period_done is not None and item.period_target is not None
                else ""
            )
            group = f", routine={h.routine_name}" if h.routine_name else ""
            lines.append(
                f"- {h.title} [{h.entry_kind}, {h.schedule_label}, "
                f"{h.category}{group}] — {state}{progress}"
            )
    else:
        lines.append("- Nothing scheduled on this date.")

    unscheduled = [h for h in all_active if h.id not in scheduled_ids]
    if unscheduled:
        lines.append(f"Other active habits (not scheduled on {plan.date.isoformat()}):")
        for h in unscheduled:
            group = f", routine={h.routine_name}" if h.routine_name else ""
            lines.append(
                f"- {h.title} [{h.entry_kind}, {h.schedule_label}, {h.category}{group}]"
            )

    return "\n".join(lines)


async def save_routine_plan_for_user(
    user_id: str,
    habits: Sequence[HabitDraft],
    routine_name: str | None = None,
) -> tuple[str, RoutineSavedAction | None]:
    """Batch create or update 1..15 habits/daily plans for ``user_id``.

    Existing active habits with the same normalized title are updated in place
    instead of duplicated. All newly created habits are written in one batch
    transaction with ``source="coach"``.

    Args:
        user_id: Supabase Auth UUID.
        habits: Sequence of 1..15 :class:`HabitDraft` definitions.
        routine_name: Optional named routine group to attach/create.

    Returns:
        Tuple of ``(model_confirmation_message, RoutineSavedAction | None)``.
    """
    if not habits:
        return "Nothing saved: provide at least one habit or daily plan item.", None
    if len(habits) > MAX_BATCH_HABITS:
        return (
            f"Nothing saved: at most {MAX_BATCH_HABITS} items can be saved in "
            "one batch.",
            None,
        )

    # Deduplicate within the incoming batch by normalized title (last wins).
    deduped_drafts: list[HabitDraft] = []
    seen_pos: dict[str, int] = {}
    for draft in habits:
        key = normalize_habit_title(draft.title)
        if not key:
            return "Nothing saved: every habit must have a non-empty title.", None
        if key in seen_pos:
            deduped_drafts[seen_pos[key]] = draft
        else:
            seen_pos[key] = len(deduped_drafts)
            deduped_drafts.append(draft)

    # Validate every draft up front before creating any routine or writing DB rows.
    validated_creates: list[HabitCreate] = []
    for idx, draft in enumerate(deduped_drafts):
        try:
            validated_creates.append(
                _draft_to_create(draft, routine_id=None, sort_order=idx)
            )
        except (ValueError, ValidationError) as exc:
            return f'Nothing saved: invalid schedule for "{draft.title}": {exc}', None

    cleaned_routine_name = (
        routine_name.strip() if routine_name and routine_name.strip() else None
    )

    active_habits, existing_routines = await asyncio.gather(
        _list_active_habits(user_id),
        list_routines(user_id) if cleaned_routine_name else _empty_routines(),
    )

    resolved_routine_id: str | None = None
    resolved_routine_name: str | None = cleaned_routine_name
    if cleaned_routine_name is not None:
        norm_routine = normalize_habit_title(cleaned_routine_name)
        matched_routine = next(
            (
                r
                for r in existing_routines
                if normalize_habit_title(r.name) == norm_routine
            ),
            None,
        )
        if matched_routine is not None:
            resolved_routine_id = matched_routine.id
            resolved_routine_name = matched_routine.name
        else:
            created_routine = await create_routine(
                user_id, RoutineCreate(name=cleaned_routine_name)
            )
            resolved_routine_id = created_routine.id
            resolved_routine_name = created_routine.name

    active_by_title: dict[str, HabitView] = {}
    for existing in active_habits:
        active_by_title.setdefault(normalize_habit_title(existing.title), existing)

    base_sort = (max((h.sort_order for h in active_habits), default=-1)) + 1

    results_by_slot: dict[int, HabitView] = {}
    to_create: list[tuple[int, HabitCreate]] = []
    updated_count = 0

    for idx, (draft, validated) in enumerate(
        zip(deduped_drafts, validated_creates, strict=True)
    ):
        norm_title = normalize_habit_title(validated.title)
        existing = active_by_title.get(norm_title)
        if existing is not None:
            fields_set = draft.model_fields_set
            update_kwargs: dict[str, Any] = {
                "title": validated.title,
                "schedule_kind": validated.schedule_kind,
                "interval_days": validated.interval_days,
                "days_of_week": validated.days_of_week,
                "day_of_month": validated.day_of_month,
                "target_per_period": validated.target_per_period,
                "scheduled_date": validated.scheduled_date,
            }
            if "entry_kind" in fields_set and draft.entry_kind is not None:
                update_kwargs["entry_kind"] = validated.entry_kind
            elif validated.schedule_kind == "once":
                update_kwargs["entry_kind"] = "daily_plan"
            if "category" in fields_set:
                update_kwargs["category"] = validated.category
            if "scheduled_time" in fields_set:
                update_kwargs["scheduled_time"] = validated.scheduled_time
            if "notes" in fields_set:
                update_kwargs["notes"] = validated.notes
            if resolved_routine_id is not None:
                update_kwargs["routine_id"] = resolved_routine_id

            updated_view = await update_habit(
                user_id, existing.id, HabitUpdate(**update_kwargs)
            )
            if updated_view is not None:
                results_by_slot[idx] = updated_view
                updated_count += 1
        else:
            create_payload = validated.model_copy(
                update={
                    "routine_id": resolved_routine_id,
                    "sort_order": base_sort + len(to_create),
                }
            )
            to_create.append((idx, create_payload))

    created_count = 0
    if to_create:
        created_views = await create_habits_batch(
            user_id, [payload for _, payload in to_create]
        )
        for (slot, _), view in zip(to_create, created_views, strict=True):
            results_by_slot[slot] = view
        created_count = len(created_views)

    saved_views = [
        results_by_slot[i] for i in range(len(deduped_drafts)) if i in results_by_slot
    ]
    if not saved_views:
        return "Nothing saved.", None

    action = RoutineSavedAction(
        routine_name=resolved_routine_name,
        habits=[
            RoutineHabitItem(
                habit_id=h.id,
                title=h.title,
                schedule_label=h.schedule_label,
                entry_kind=h.entry_kind,
                category=h.category,
            )
            for h in saved_views
        ],
    )

    parts: list[str] = []
    if created_count:
        parts.append(f"created {created_count}")
    if updated_count:
        parts.append(f"updated {updated_count}")
    header = "Saved routine"
    if resolved_routine_name:
        header += f' "{resolved_routine_name}"'
    header += f" ({', '.join(parts)}):"
    items_text = "; ".join(f"{h.title} ({h.schedule_label})" for h in saved_views)
    return f"{header} {items_text}.", action


async def _empty_routines() -> list[Any]:
    """Return an empty list so ``asyncio.gather`` stays uniform."""
    return []


async def log_habit_for_user(
    user_id: str,
    habit_title: str,
    status: LogStatus = "done",
    log_date: str | None = None,
) -> tuple[str, HabitLoggedAction | None]:
    """Match an active habit by title and idempotently record its status.

    Args:
        user_id: Supabase Auth UUID.
        habit_title: Full or partial title of the active habit.
        status: ``"done"`` or ``"skipped"``.
        log_date: Optional ISO date (``YYYY-MM-DD``); defaults to today.

    Returns:
        Tuple of ``(model_confirmation_message, HabitLoggedAction | None)``.
    """
    try:
        parsed_date = _parse_iso_date(log_date, "log_date")
    except ValueError as exc:
        return f"Nothing logged: {exc}", None

    active_habits = await _list_active_habits(user_id)
    if not active_habits:
        return "Nothing logged: there are no active habits yet.", None

    matched, candidates = _match_active_habit(active_habits, habit_title)
    if matched is None:
        if len(candidates) > 1:
            options = "; ".join(h.title for h in candidates)
            return (
                f"Nothing logged: several habits match ({options}). "
                "Ask which one without guessing.",
                None,
            )
        available = "; ".join(h.title for h in active_habits)
        return (
            f'Nothing logged: no active habit matches "{habit_title}". '
            f"Active habits: {available}.",
            None,
        )

    log_view = await upsert_habit_log(
        user_id,
        matched.id,
        log_date=parsed_date,
        status=status,
        source="coach",
    )
    if log_view is None:
        return f'Nothing logged: could not update "{matched.title}".', None

    action = HabitLoggedAction(
        habit_id=matched.id,
        title=matched.title,
        log_date=log_view.log_date.isoformat(),
        status=log_view.status,
    )
    return (
        f'Marked "{matched.title}" as {log_view.status} for '
        f"{log_view.log_date.isoformat()}.",
        action,
    )


async def archive_habit_for_user(
    user_id: str, habit_title: str
) -> tuple[str, HabitArchivedAction | None]:
    """Match an active habit by title and archive (pause) it cleanly.

    Preserves all historical ``habit_log`` rows for the heatmap.

    Args:
        user_id: Supabase Auth UUID.
        habit_title: Full or partial title of the active habit to pause.

    Returns:
        Tuple of ``(model_confirmation_message, HabitArchivedAction | None)``.
    """
    active_habits = await _list_active_habits(user_id)
    if not active_habits:
        return "Nothing paused: there are no active habits yet.", None

    matched, candidates = _match_active_habit(active_habits, habit_title)
    if matched is None:
        if len(candidates) > 1:
            options = "; ".join(h.title for h in candidates)
            return (
                f"Nothing paused: several habits match ({options}). "
                "Ask which one without guessing.",
                None,
            )
        available = "; ".join(h.title for h in active_habits)
        return (
            f'Nothing paused: no active habit matches "{habit_title}". '
            f"Active habits: {available}.",
            None,
        )

    archived = await archive_habit_service(user_id, matched.id)
    if archived is None:
        return f'Nothing paused: could not archive "{matched.title}".', None

    action = HabitArchivedAction(habit_id=archived.id, title=archived.title)
    return f'Paused "{archived.title}" (past history preserved).', action


async def get_habits_context(user_id: str) -> str | None:
    """Return the Redis-cached compact summary of today's habits, or ``None``.

    Returns ``None`` when the user has no active habits scheduled today so
    non-habit users pay zero prompt tokens.

    Args:
        user_id: Supabase Auth UUID.

    Returns:
        Compact summary string (``<= 250`` chars) or ``None``.
    """
    summary = await get_today_routine_summary(user_id)
    cleaned = summary.strip()
    return cleaned if cleaned else None


routine_toolset: FunctionToolset[_RoutineDeps] = FunctionToolset()


@routine_toolset.tool
async def get_routines(
    ctx: RunContext[_RoutineDeps], target_date: str | None = None
) -> str:
    """Read the user's active habits, routines, and completion state for a date.

    Args:
        target_date: Optional ISO date ``YYYY-MM-DD``. Defaults to the user's
            local today.
    """
    if ctx.deps.user_id is None:
        return "Routines are not available for anonymous sessions."
    return await fetch_routines_for_user(ctx.deps.user_id, target_date=target_date)


@routine_toolset.tool
async def save_routine_plan(
    ctx: RunContext[_RoutineDeps],
    habits: list[HabitDraft],
    routine_name: str | None = None,
) -> str:
    """Batch create or update 1..15 habits or one-off daily-plan items.

    If an active habit with the same title already exists, updates its
    schedule or time instead of creating a duplicate.

    Args:
        habits: List of 1..15 habit or daily-plan drafts.
        routine_name: Optional named routine group (e.g. ``"Morning routine"``).
    """
    if ctx.deps.user_id is None:
        return "Nothing saved: routines are not available."
    message, action = await save_routine_plan_for_user(
        ctx.deps.user_id, habits, routine_name=routine_name
    )
    _record_action(ctx.deps, action)
    return message


@routine_toolset.tool
async def log_habit_completion(
    ctx: RunContext[_RoutineDeps],
    habit_title: str,
    status: LogStatus = "done",
    log_date: str | None = None,
) -> str:
    """Mark an active habit as done or skipped for today or a specific date.

    Args:
        habit_title: Name (or distinctive phrase) of the active habit.
        status: ``"done"`` (default) or ``"skipped"``.
        log_date: Optional ISO date ``YYYY-MM-DD``. Defaults to today.
    """
    if ctx.deps.user_id is None:
        return "Nothing logged: routines are not available."
    message, action = await log_habit_for_user(
        ctx.deps.user_id, habit_title, status=status, log_date=log_date
    )
    _record_action(ctx.deps, action)
    return message


@routine_toolset.tool
async def archive_habit(ctx: RunContext[_RoutineDeps], habit_title: str) -> str:
    """Pause or remove an active habit while preserving its past history.

    Args:
        habit_title: Name (or distinctive phrase) of the active habit to pause.
    """
    if ctx.deps.user_id is None:
        return "Nothing paused: routines are not available."
    message, action = await archive_habit_for_user(ctx.deps.user_id, habit_title)
    _record_action(ctx.deps, action)
    return message


__all__ = [
    "MAX_BATCH_HABITS",
    "HabitDraft",
    "archive_habit",
    "archive_habit_for_user",
    "fetch_routines_for_user",
    "get_habits_context",
    "get_routines",
    "log_habit_completion",
    "log_habit_for_user",
    "normalize_habit_title",
    "routine_toolset",
    "save_routine_plan",
    "save_routine_plan_for_user",
]
