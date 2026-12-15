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

import re
from collections.abc import Sequence
from datetime import date, time
from typing import Any, Protocol

from pydantic import BaseModel, ConfigDict, Field, ValidationError
from pydantic_ai import RunContext
from pydantic_ai.toolsets import FunctionToolset

from backend.agent.actions import (
    CoachAction,
    HabitArchivedAction,
    HabitLoggedAction,
    RoutineHabitItem,
    RoutineSavedAction,
)
from backend.habits.models import (
    EntryKind,
    HabitCategory,
    HabitCreate,
    HabitUpdate,
    HabitView,
    LogStatus,
    RoutinePlanEntry,
    ScheduleKind,
    normalize_habit_title,
)
from backend.habits.service import (
    archive_habit as archive_habit_service,
)
from backend.habits.service import (
    get_daily_plan_with_active,
    get_today_routine_summary,
    list_active_habits,
    save_routine_plan_batch,
    upsert_habit_log,
)

MAX_BATCH_HABITS = 15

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


async def _resolve_unique_active_habit(
    user_id: str, query: str, verb: str
) -> tuple[HabitView | None, str | None]:
    """Resolve a single active habit by title or return a refusal message."""
    active_habits = await list_active_habits(user_id)
    if not active_habits:
        return None, f"Nothing {verb}: there are no active habits yet."

    matched, candidates = _match_active_habit(active_habits, query)
    if matched is not None:
        return matched, None

    if len(candidates) > 1:
        options = "; ".join(h.title for h in candidates)
        return (
            None,
            f"Nothing {verb}: several habits match ({options}). "
            "Ask which one without guessing.",
        )
    available = "; ".join(h.title for h in active_habits)
    return (
        None,
        f'Nothing {verb}: no active habit matches "{query}". '
        f"Active habits: {available}.",
    )


def _draft_to_plan_entry(draft: HabitDraft, sort_order: int) -> RoutinePlanEntry:
    """Validate one :class:`HabitDraft` into a create/update plan entry."""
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
    create = HabitCreate(
        title=draft.title,
        schedule_kind=draft.schedule_kind,
        entry_kind=resolved_entry_kind,
        category=draft.category,
        interval_days=interval_days,
        days_of_week=draft.days_of_week,
        day_of_month=draft.day_of_month,
        target_per_period=draft.target_per_period,
        scheduled_date=_parse_iso_date(draft.scheduled_date, "scheduled_date"),
        scheduled_time=_parse_iso_time(draft.scheduled_time),
        notes=draft.notes,
        source="coach",
        sort_order=sort_order,
    )

    fields_set = draft.model_fields_set
    update_kwargs: dict[str, Any] = {
        "title": create.title,
        "schedule_kind": create.schedule_kind,
        "interval_days": create.interval_days,
        "days_of_week": create.days_of_week,
        "day_of_month": create.day_of_month,
        "target_per_period": create.target_per_period,
        "scheduled_date": create.scheduled_date,
    }
    if "entry_kind" in fields_set and draft.entry_kind is not None:
        update_kwargs["entry_kind"] = create.entry_kind
    elif create.schedule_kind == "once":
        update_kwargs["entry_kind"] = "daily_plan"
    if "category" in fields_set:
        update_kwargs["category"] = create.category
    if "scheduled_time" in fields_set:
        update_kwargs["scheduled_time"] = create.scheduled_time
    if "notes" in fields_set:
        update_kwargs["notes"] = create.notes

    return RoutinePlanEntry(create=create, update=HabitUpdate(**update_kwargs))


def _format_habit_bullet(habit: HabitView) -> str:
    """Format a single habit bullet prefix shared by scheduled and unscheduled rows."""
    group = f", routine={habit.routine_name}" if habit.routine_name else ""
    return (
        f"- {habit.title} [{habit.entry_kind}, {habit.schedule_label}, "
        f"{habit.category}{group}]"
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

    plan, all_active = await get_daily_plan_with_active(
        user_id, target_date=parsed_date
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
            scheduled_ids.add(item.habit.id)
            state = item.status or "pending"
            progress = (
                f" ({item.period_done}/{item.period_target})"
                if item.period_done is not None and item.period_target is not None
                else ""
            )
            lines.append(f"{_format_habit_bullet(item.habit)} — {state}{progress}")
    else:
        lines.append("- Nothing scheduled on this date.")

    unscheduled = [h for h in all_active if h.id not in scheduled_ids]
    if unscheduled:
        lines.append(f"Other active habits (not scheduled on {plan.date.isoformat()}):")
        lines.extend(_format_habit_bullet(h) for h in unscheduled)

    return "\n".join(lines)


async def save_routine_plan_for_user(
    user_id: str,
    habits: Sequence[HabitDraft],
    routine_name: str | None = None,
) -> tuple[str, RoutineSavedAction | None]:
    """Batch create or update 1..15 habits/daily plans for ``user_id``.

    Existing active habits with the same normalized title are updated in place
    instead of duplicated. All writes execute inside a single transaction with
    ``source="coach"``.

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

    # Validate every draft up front before opening a DB transaction.
    entries: list[RoutinePlanEntry] = []
    for idx, draft in enumerate(deduped_drafts):
        try:
            entries.append(_draft_to_plan_entry(draft, sort_order=idx))
        except (ValueError, ValidationError) as exc:
            return f'Nothing saved: invalid schedule for "{draft.title}": {exc}', None

    saved = await save_routine_plan_batch(user_id, entries, routine_name=routine_name)
    if not saved.habits:
        return "Nothing saved.", None

    action = RoutineSavedAction(
        routine_name=saved.routine_name,
        habits=[
            RoutineHabitItem(
                habit_id=h.id,
                title=h.title,
                schedule_label=h.schedule_label,
                entry_kind=h.entry_kind,
                category=h.category,
            )
            for h in saved.habits
        ],
    )

    parts: list[str] = []
    if saved.created_count:
        parts.append(f"created {saved.created_count}")
    if saved.updated_count:
        parts.append(f"updated {saved.updated_count}")
    header = "Saved routine"
    if saved.routine_name:
        header += f' "{saved.routine_name}"'
    header += f" ({', '.join(parts)}):"
    items_text = "; ".join(f"{h.title} ({h.schedule_label})" for h in saved.habits)
    return f"{header} {items_text}.", action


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

    matched, error_msg = await _resolve_unique_active_habit(
        user_id, habit_title, verb="logged"
    )
    if matched is None:
        return error_msg or "Nothing logged.", None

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
    matched, error_msg = await _resolve_unique_active_habit(
        user_id, habit_title, verb="paused"
    )
    if matched is None:
        return error_msg or "Nothing paused.", None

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
