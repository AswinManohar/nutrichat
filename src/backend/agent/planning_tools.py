"""The coach's in-turn meal planning tools.

Attached selectively by :data:`backend.agent.capabilities.CAPABILITY_REGISTRY`
only when ``parse_query()`` tags the ``"meal_planning"`` domain and
``features.meal_planning`` is enabled.

Every write delegates to :mod:`backend.meal_plans.service` and appends a
typed :data:`backend.agent.actions.CoachAction` to ``ctx.deps.actions``
on success.
"""

from __future__ import annotations

from datetime import date, time, timedelta
from typing import Protocol

from pydantic import BaseModel, ConfigDict, Field, ValidationError
from pydantic_ai import RunContext
from pydantic_ai.toolsets import FunctionToolset

from backend.agent.actions import (
    CoachAction,
    MealRemovedAction,
    MealSwappedAction,
    PlanAcceptedAction,
    PlanDraftedAction,
    PlannedMealSummary,
)
from backend.db.session import get_session
from backend.meal_plans.models import (
    FoodItem,
    MealPlanCreate,
    MealSlot,
    PlannedMealCreate,
    PrepEffort,
)
from backend.meal_plans.queries import get_active_draft, get_calendar_connection
from backend.meal_plans.safety import check_plan_safety
from backend.meal_plans.schedule import (
    advise_meal_slots,
    format_schedule_context,
    get_busy_windows,
)
from backend.meal_plans.service import (
    accept_plan as accept_plan_service,
)
from backend.meal_plans.service import (
    create_draft,
    get_calendar_day,
    remove_meal,
    swap_meal,
)
from backend.meal_plans.token_crypto import CalendarTokenError, ensure_fresh_token

MAX_PLAN_MEALS = 28


class _PlanningDeps(Protocol):
    """Structural deps protocol satisfied by :class:`CoachDeps`."""

    user_id: str | None
    actions: list[CoachAction]


def _record_action(deps: object, action: CoachAction | None) -> None:
    """Append ``action`` to ``deps.actions`` when the deps object carries one."""
    if action is None:
        return
    actions = getattr(deps, "actions", None)
    if isinstance(actions, list):
        actions.append(action)


class FoodDraft(BaseModel):
    """One structured food item within a planned meal draft."""

    name: str = Field(min_length=1, max_length=200)
    amount_g: float
    kcal: float
    protein_g: float
    carbs_g: float
    fat_g: float
    fiber_g: float

    model_config = ConfigDict(extra="forbid")


class MealDraft(BaseModel):
    """One planned meal slot supplied to ``draft_meal_plan``."""

    date: str
    meal_slot: MealSlot
    start_time: str
    timezone: str
    meal_name: str = Field(min_length=1, max_length=200)
    description: str | None = None
    foods: list[FoodDraft] = Field(default_factory=list)
    prep_effort: PrepEffort = "standard"

    model_config = ConfigDict(extra="forbid")


def _parse_date(raw: str) -> date:
    return date.fromisoformat(raw.strip())


def _parse_time(raw: str) -> time:
    parts = raw.strip().split(":")
    return time(hour=int(parts[0]), minute=int(parts[1]))


def _draft_to_create(draft: MealDraft, sort_order: int) -> PlannedMealCreate:
    """Validate one :class:`MealDraft` into a :class:`PlannedMealCreate`."""
    return PlannedMealCreate(
        date=_parse_date(draft.date),
        meal_slot=draft.meal_slot,
        start_time=_parse_time(draft.start_time),
        timezone=draft.timezone,
        meal_name=draft.meal_name,
        description=draft.description,
        foods=[
            FoodItem(
                name=f.name,
                amount_g=f.amount_g,
                kcal=f.kcal,
                protein_g=f.protein_g,
                carbs_g=f.carbs_g,
                fat_g=f.fat_g,
                fiber_g=f.fiber_g,
            )
            for f in draft.foods
        ],
        prep_effort=draft.prep_effort,
        sort_order=sort_order,
    )


async def _get_user_restrictions(user_id: str) -> list:
    """Load restriction/allergy facts from the user's preference profile."""
    # Avoid circular import: memory module imports from config which may
    # import capabilities.
    from backend.agent.memory import get_live_profile

    profile = await get_live_profile(user_id)
    if profile is None:
        return []
    return [f for f in profile.facts if f.category == "restriction"]


planning_toolset: FunctionToolset[_PlanningDeps] = FunctionToolset()


@planning_toolset.tool
async def draft_meal_plan(
    ctx: RunContext[_PlanningDeps],
    start_date: str,
    end_date: str,
    meals: list[MealDraft],
    request_text: str | None = None,
) -> str:
    """Create or revise a multi-day meal plan draft (1-7 days).

    If a draft already exists it becomes the undo target. Include every
    meal for every day in the plan. Each meal must have structured foods
    with nutrient estimates.

    Args:
        start_date: First date of the plan, ISO ``YYYY-MM-DD``.
        end_date: Last date of the plan, ISO ``YYYY-MM-DD``.
        meals: 1..28 planned meals across the date range.
        request_text: The user's original request text, if any.
    """
    if ctx.deps.user_id is None:
        return "Meal planning is not available for anonymous sessions."
    if not meals:
        return "Nothing drafted: provide at least one meal."
    if len(meals) > MAX_PLAN_MEALS:
        return f"Nothing drafted: at most {MAX_PLAN_MEALS} meals per plan."

    try:
        parsed_start = _parse_date(start_date)
        parsed_end = _parse_date(end_date)
    except ValueError:
        return "Nothing drafted: dates must be ISO YYYY-MM-DD."

    try:
        meal_creates = [_draft_to_create(m, idx) for idx, m in enumerate(meals)]
    except (ValueError, ValidationError) as exc:
        return f"Nothing drafted: invalid meal data: {exc}"

    restrictions = await _get_user_restrictions(ctx.deps.user_id)
    violations = check_plan_safety(meal_creates, restrictions)
    if violations:
        items = "; ".join(
            f"{v.food_name} conflicts with {v.rule_value}" for v in violations[:5]
        )
        return (
            f"Nothing drafted: safety check failed. {items}. "
            "Remove conflicting foods and try again."
        )

    plan_create = MealPlanCreate(
        start_date=parsed_start,
        end_date=parsed_end,
        request_text=request_text,
        meals=meal_creates,
    )

    async with get_session()() as session:
        plan_view = await create_draft(
            session,
            ctx.deps.user_id,
            plan_create,
            why_summary=None,
            has_condition_note=bool(restrictions),
        )

    action = PlanDraftedAction(
        plan_id=plan_view.id,
        start_date=plan_view.start_date.isoformat(),
        end_date=plan_view.end_date.isoformat(),
        meal_count=len(plan_view.meals),
    )
    _record_action(ctx.deps, action)

    return (
        f"Draft created: {len(plan_view.meals)} meals from "
        f"{plan_view.start_date.isoformat()} to {plan_view.end_date.isoformat()}. "
        "Ask the user to review and accept."
    )


@planning_toolset.tool
async def accept_plan(ctx: RunContext[_PlanningDeps]) -> str:
    """Accept the user's current draft meal plan, locking it onto the calendar.

    Call only after the user confirms they are happy with the draft.
    """
    if ctx.deps.user_id is None:
        return "Meal planning is not available for anonymous sessions."

    import uuid as _uuid

    async with get_session()() as session:
        draft = await get_active_draft(session, ctx.deps.user_id)
        if draft is None:
            return "Nothing to accept: no active draft."

        plan_view = await accept_plan_service(
            session, ctx.deps.user_id, draft.id, idempotency_key=str(_uuid.uuid4())
        )

    action = PlanAcceptedAction(
        plan_id=plan_view.id,
        start_date=plan_view.start_date.isoformat(),
        end_date=plan_view.end_date.isoformat(),
        meals=[
            PlannedMealSummary(
                planned_meal_id=m.id,
                date=m.date.isoformat(),
                meal_slot=m.meal_slot,
                meal_name=m.meal_name,
                prep_effort=m.prep_effort,
            )
            for m in plan_view.meals
        ],
    )
    _record_action(ctx.deps, action)

    await _auto_sync_plan(ctx.deps.user_id, plan_view.id)

    return (
        f"Plan accepted: {len(plan_view.meals)} meals from "
        f"{plan_view.start_date.isoformat()} to {plan_view.end_date.isoformat()} "
        "are now on the calendar."
    )


async def _auto_sync_plan(user_id: str, plan_id: str) -> None:
    """Best-effort sync of an accepted plan to Google Calendar."""
    try:
        from backend.meal_plans.calendar_sync import sync_plan_meals

        async with get_session()() as session:
            conn = await get_calendar_connection(session, user_id)
            if (
                conn is None
                or conn.mode != "google"
                or conn.status != "active"
                or not conn.access_token_encrypted
                or not conn.mealsy_calendar_id
            ):
                return
            access_token = await ensure_fresh_token(session, conn)
            await sync_plan_meals(
                session,
                user_id,
                plan_id,
                access_token,
                conn.mealsy_calendar_id,
                goals_mode=True,
            )
    except Exception:
        import logging

        logging.getLogger(__name__).debug(
            "Auto-sync skipped for user %s", user_id, exc_info=True
        )


@planning_toolset.tool
async def swap_planned_meal(
    ctx: RunContext[_PlanningDeps],
    planned_meal_id: str,
    replacement: MealDraft,
) -> str:
    """Replace one meal on an accepted plan with a different meal.

    The meal keeps its date and slot; only the food content changes.

    Args:
        planned_meal_id: UUID of the planned meal to replace.
        replacement: The new meal content.
    """
    if ctx.deps.user_id is None:
        return "Meal planning is not available for anonymous sessions."

    try:
        replacement_create = _draft_to_create(replacement, sort_order=0)
    except (ValueError, ValidationError) as exc:
        return f"Nothing swapped: invalid meal data: {exc}"

    restrictions = await _get_user_restrictions(ctx.deps.user_id)
    violations = check_plan_safety([replacement_create], restrictions)
    if violations:
        items = "; ".join(
            f"{v.food_name} conflicts with {v.rule_value}" for v in violations[:3]
        )
        return f"Nothing swapped: safety check failed. {items}."

    try:
        async with get_session()() as session:
            meal_view = await swap_meal(
                session, ctx.deps.user_id, planned_meal_id, replacement_create
            )
    except ValueError as exc:
        return f"Nothing swapped: {exc}"

    action = MealSwappedAction(
        planned_meal_id=meal_view.id,
        date=meal_view.date.isoformat(),
        meal_slot=meal_view.meal_slot,
        old_meal_name="(previous)",
        new_meal_name=meal_view.meal_name,
    )
    _record_action(ctx.deps, action)

    return f'Swapped meal to "{meal_view.meal_name}" on {meal_view.date.isoformat()}.'


@planning_toolset.tool
async def remove_planned_meal(
    ctx: RunContext[_PlanningDeps], planned_meal_id: str
) -> str:
    """Remove a planned meal from an accepted plan.

    Args:
        planned_meal_id: UUID of the planned meal to remove.
    """
    if ctx.deps.user_id is None:
        return "Meal planning is not available for anonymous sessions."

    try:
        async with get_session()() as session:
            # Read the meal before removing so we can populate the action.
            from backend.meal_plans.queries import get_planned_meal_by_id

            row = await get_planned_meal_by_id(
                session, ctx.deps.user_id, planned_meal_id
            )
            if row is None:
                return "Nothing removed: planned meal not found."
            meal_name = row.meal_name
            meal_date = row.date.isoformat()
            meal_slot = row.meal_slot

            await remove_meal(session, ctx.deps.user_id, planned_meal_id)
    except ValueError as exc:
        return f"Nothing removed: {exc}"

    action = MealRemovedAction(
        planned_meal_id=planned_meal_id,
        date=meal_date,
        meal_slot=meal_slot,
        meal_name=meal_name,
    )
    _record_action(ctx.deps, action)

    return f'Removed "{meal_name}" from {meal_date}.'


@planning_toolset.tool
async def get_plan_calendar(
    ctx: RunContext[_PlanningDeps], target_date: str | None = None
) -> str:
    """Read the user's accepted planned meals for a specific date.

    Args:
        target_date: ISO date ``YYYY-MM-DD``. Defaults to today.
    """
    if ctx.deps.user_id is None:
        return "Meal planning is not available for anonymous sessions."

    try:
        parsed = _parse_date(target_date) if target_date else date.today()
    except ValueError:
        return "Invalid date: use YYYY-MM-DD."

    async with get_session()() as session:
        day_view = await get_calendar_day(
            session, ctx.deps.user_id, parsed, tracking_mode="goals"
        )

    if not day_view.meals:
        return f"No planned meals for {parsed.isoformat()}."

    lines = [f"Planned meals for {parsed.isoformat()}:"]
    for m in day_view.meals:
        status = f" [{m.display_status}]" if m.display_status != "upcoming" else ""
        conflict = " [CONFLICT]" if m.conflict_flag else ""
        lines.append(
            f"- {m.meal_slot} {m.start_time.strftime('%H:%M')}: "
            f"{m.meal_name} ({m.kcal:.0f} kcal, {m.protein_g:.0f}g protein)"
            f"{status}{conflict}"
        )
    if day_view.day_kcal is not None:
        lines.append(
            f"Day total: {day_view.day_kcal:.0f} kcal, "
            f"{day_view.day_protein_g:.0f}g protein"
        )
    return "\n".join(lines)


@planning_toolset.tool
async def check_schedule_availability(
    ctx: RunContext[_PlanningDeps],
    start_date: str,
    end_date: str,
    slots: list[str] | None = None,
) -> str:
    """Check the user's calendar for busy times before drafting a plan.

    Only works when the user has enabled schedule reading on their calendar
    connection. Returns advice on which meal slots need adjustment.

    Args:
        start_date: First date to check, ISO ``YYYY-MM-DD``.
        end_date: Last date to check, ISO ``YYYY-MM-DD``.
        slots: Meal slots to check. Defaults to breakfast, lunch, dinner.
    """
    if ctx.deps.user_id is None:
        return "Schedule reading is not available for anonymous sessions."

    try:
        parsed_start = _parse_date(start_date)
        parsed_end = _parse_date(end_date)
    except ValueError:
        return "Invalid dates: use YYYY-MM-DD."

    async with get_session()() as session:
        conn = await get_calendar_connection(session, ctx.deps.user_id)

        if conn is None or conn.mode == "in_app" or not conn.schedule_reading:
            return "Schedule reading is not enabled. Using default meal times."

        if not conn.access_token_encrypted:
            return (
                "Calendar is connected but access token is missing. "
                "Using default meal times."
            )

        try:
            access_token = await ensure_fresh_token(session, conn)
        except CalendarTokenError:
            return (
                "Calendar token expired and could not be refreshed. "
                "Using default meal times."
            )

    windows = await get_busy_windows(
        access_token=access_token,
        calendar_ids=["primary"],
        exclude_calendar_id=conn.mealsy_calendar_id,
        start_date=parsed_start,
        end_date=parsed_end,
        timezone="UTC",
    )

    if not windows:
        return "No busy blocks found. All meal slots are open."

    check_slots = slots or ["breakfast", "lunch", "dinner"]
    all_advice = []
    current = parsed_start
    while current <= parsed_end:
        day_advice = advise_meal_slots(windows, current, check_slots)
        all_advice.extend(day_advice)
        current += timedelta(days=1)

    context = format_schedule_context(all_advice)
    if context is None:
        return "Schedule checked. All requested meal slots are open."
    return context


async def get_planning_context(user_id: str) -> str | None:
    """Return a compact summary of the user's active draft or today's plan.

    Returns ``None`` when the user has no draft and no accepted meals
    today, so non-planning users pay zero prompt tokens.

    Args:
        user_id: Supabase Auth UUID.

    Returns:
        Compact summary string or ``None``.
    """
    async with get_session()() as session:
        draft = await get_active_draft(session, user_id)
        if draft is not None:
            return (
                f"Active draft: {draft.start_date.isoformat()} to "
                f"{draft.end_date.isoformat()} (ask user to review/accept)"
            )

        today = date.today()
        day_view = await get_calendar_day(
            session, user_id, today, tracking_mode="goals"
        )
        if day_view.meals:
            upcoming = [m for m in day_view.meals if m.display_status == "upcoming"]
            if upcoming:
                return (
                    f"Today's plan: {len(upcoming)} upcoming meals "
                    f"({', '.join(m.meal_slot for m in upcoming)})"
                )
    return None


__all__ = [
    "FoodDraft",
    "MAX_PLAN_MEALS",
    "MealDraft",
    "get_plan_calendar",
    "get_planning_context",
    "planning_toolset",
]
