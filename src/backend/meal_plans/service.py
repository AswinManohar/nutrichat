"""Meal plan lifecycle: draft/undo/accept, meal swap/remove, calendar reads.

Every function takes an explicit :class:`AsyncSession` so the API layer (or
an agent tool) can compose several of these within one transaction. Nothing
here calls an LLM: plan content is supplied by the caller (the agent's
planning tool), and safety checking (``backend.meal_plans.safety``) is a
deterministic string match, not a model call.
"""

from __future__ import annotations

from datetime import UTC, date, datetime, timedelta

from sqlalchemy import select, update
from sqlalchemy.ext.asyncio import AsyncSession

from backend.db.models import MealPlan, PlannedMeal, UserMemory
from backend.meal_plans.models import (
    DayView,
    MealPlanCreate,
    MealPlanView,
    PlannedMealCreate,
    PlannedMealView,
    sum_food_macros,
)
from backend.meal_plans.queries import (
    get_active_draft,
    get_planned_meal_by_id,
    get_planned_meals_for_day,
    get_planned_meals_for_range,
    get_prior_draft,
    meal_plan_to_view,
    planned_meal_to_view,
)
from backend.meal_plans.safety import check_meals_against_new_restriction

# How long an untouched draft (or its undo-target prior draft) lives before
# backend.workers.tasks' cleanup job reclaims it. Not currently exposed in
# tunables.yaml since no other code needs to tune it.
DRAFT_EXPIRY_DAYS = 7


def _food_rows_for_insert(
    meal: PlannedMealCreate, *, plan_id: str, user_id: str
) -> dict:
    """Build the column dict for one ``planned_meal`` insert, including macros."""
    return {
        "plan_id": plan_id,
        "user_id": user_id,
        "date": meal.date,
        "meal_slot": meal.meal_slot,
        "start_time": meal.start_time,
        "end_time": meal.end_time,
        "timezone": meal.timezone,
        "meal_name": meal.meal_name,
        "description": meal.description,
        "foods": [food.model_dump(mode="json") for food in meal.foods],
        "prep_effort": meal.prep_effort,
        "sort_order": meal.sort_order,
        **sum_food_macros(meal.foods),
    }


async def _meals_for_plan(session: AsyncSession, plan_id: str) -> list[PlannedMeal]:
    """Load a plan's non-deleted meals ordered for display."""
    stmt = (
        select(PlannedMeal)
        .where(PlannedMeal.plan_id == plan_id, PlannedMeal.deleted_at.is_(None))
        .order_by(PlannedMeal.date.asc(), PlannedMeal.sort_order.asc())
    )
    return list((await session.scalars(stmt)).all())


async def create_draft(
    session: AsyncSession,
    user_id: str,
    plan: MealPlanCreate,
    why_summary: str | None,
    has_condition_note: bool,
) -> MealPlanView:
    """Create a new draft plan, demoting any existing draft to prior_draft.

    At most one draft and one prior_draft exist per user. If the user
    already has an active draft, it becomes the new ``prior_draft`` (the
    undo target); any draft that was already ``prior_draft`` is soft-deleted
    since only one undo step is kept.

    Args:
        session: Active async session.
        user_id: Supabase Auth UUID.
        plan: Validated :class:`MealPlanCreate` payload (dates and meals).
        why_summary: Short coach-authored rationale for the plan, if any.
        has_condition_note: Whether the plan carries a patient-safety note.

    Returns:
        The newly created :class:`MealPlanView`.
    """
    now = datetime.now(UTC)

    existing_draft = await get_active_draft(session, user_id)
    if existing_draft is not None:
        existing_prior = await get_prior_draft(session, user_id)
        if existing_prior is not None:
            existing_prior.status = "deleted"
            existing_prior.deleted_at = now
        existing_draft.status = "prior_draft"

    new_plan = MealPlan(
        user_id=user_id,
        status="draft",
        start_date=plan.start_date,
        end_date=plan.end_date,
        request_text=plan.request_text,
        why_summary=why_summary,
        has_condition_note=has_condition_note,
        expires_at=now + timedelta(days=DRAFT_EXPIRY_DAYS),
    )
    session.add(new_plan)
    await session.flush()

    meal_rows = [
        PlannedMeal(**_food_rows_for_insert(meal, plan_id=new_plan.id, user_id=user_id))
        for meal in plan.meals
    ]
    session.add_all(meal_rows)
    await session.flush()
    await session.commit()

    meal_views = [planned_meal_to_view(row) for row in meal_rows]
    return meal_plan_to_view(new_plan, meal_views)


async def undo_draft(session: AsyncSession, user_id: str) -> MealPlanView | None:
    """Revert the active draft to the prior draft (one-step undo).

    Args:
        session: Active async session.
        user_id: Supabase Auth UUID.

    Returns:
        The restored draft as :class:`MealPlanView`, or ``None`` if there
        is no prior draft to revert to.
    """
    prior_draft = await get_prior_draft(session, user_id)
    if prior_draft is None:
        return None

    now = datetime.now(UTC)
    current_draft = await get_active_draft(session, user_id)
    if current_draft is not None:
        current_draft.status = "deleted"
        current_draft.deleted_at = now

    prior_draft.status = "draft"
    await session.flush()

    meal_rows = await _meals_for_plan(session, prior_draft.id)
    await session.commit()

    meal_views = [planned_meal_to_view(row) for row in meal_rows]
    return meal_plan_to_view(prior_draft, meal_views)


async def accept_plan(
    session: AsyncSession, user_id: str, plan_id: str, idempotency_key: str
) -> MealPlanView:
    """Accept a draft plan, soft-deleting any prior_draft, idempotently.

    A repeat call with the same ``idempotency_key`` against an already
    accepted plan returns the same result without mutating anything again.

    Args:
        session: Active async session.
        user_id: Supabase Auth UUID.
        plan_id: ``MealPlan`` UUID to accept.
        idempotency_key: Client-supplied key for safe retries.

    Returns:
        The accepted :class:`MealPlanView`.

    Raises:
        ValueError: If no such plan exists for this user, or it is not a
            draft and does not match a prior accept with this key.
    """
    plan_row = (
        await session.scalars(
            select(MealPlan).where(MealPlan.id == plan_id, MealPlan.user_id == user_id)
        )
    ).one_or_none()
    if plan_row is None:
        raise ValueError(f"No meal plan {plan_id} found for user {user_id}.")

    if plan_row.status == "accepted" and plan_row.idempotency_key == idempotency_key:
        meal_rows = await _meals_for_plan(session, plan_row.id)
        return meal_plan_to_view(plan_row, [planned_meal_to_view(r) for r in meal_rows])

    if plan_row.status != "draft":
        raise ValueError(
            f"Meal plan {plan_id} is not a draft (status={plan_row.status})."
        )

    prior_draft = await get_prior_draft(session, user_id)
    if prior_draft is not None:
        prior_draft.status = "deleted"
        prior_draft.deleted_at = datetime.now(UTC)

    plan_row.status = "accepted"
    plan_row.idempotency_key = idempotency_key
    await session.flush()

    meal_rows = await _meals_for_plan(session, plan_row.id)
    await session.commit()
    return meal_plan_to_view(plan_row, [planned_meal_to_view(r) for r in meal_rows])


async def _require_accepted_meal(
    session: AsyncSession, user_id: str, meal_id: str
) -> PlannedMeal:
    """Fetch an owned planned meal and verify its plan is accepted."""
    row = await get_planned_meal_by_id(session, user_id, meal_id)
    if row is None:
        raise ValueError(f"No planned meal {meal_id} found for user {user_id}.")
    plan_row = await session.get(MealPlan, row.plan_id)
    if plan_row is None or plan_row.status != "accepted":
        raise ValueError(f"Planned meal {meal_id} is not part of an accepted plan.")
    return row


async def swap_meal(
    session: AsyncSession, user_id: str, meal_id: str, replacement: PlannedMealCreate
) -> PlannedMealView:
    """Replace one accepted planned meal's content in place.

    The row keeps its ID and its original ``date``/``meal_slot`` (a swap
    changes what is eaten in that slot, not which slot it occupies);
    ``replacement.date`` and ``replacement.meal_slot`` are ignored.

    Args:
        session: Active async session.
        user_id: Supabase Auth UUID.
        meal_id: ``PlannedMeal`` UUID to replace.
        replacement: New content for the meal.

    Returns:
        The updated :class:`PlannedMealView`.

    Raises:
        ValueError: If the meal is not found/owned, or its plan is not
            ``accepted``.
    """
    row = await _require_accepted_meal(session, user_id, meal_id)

    row.start_time = replacement.start_time
    row.end_time = replacement.end_time
    row.timezone = replacement.timezone
    row.meal_name = replacement.meal_name
    row.description = replacement.description
    row.foods = [food.model_dump(mode="json") for food in replacement.foods]
    row.prep_effort = replacement.prep_effort
    row.sort_order = replacement.sort_order
    macros = sum_food_macros(replacement.foods)
    row.kcal = macros["kcal"]
    row.protein_g = macros["protein_g"]
    row.carbs_g = macros["carbs_g"]
    row.fat_g = macros["fat_g"]
    row.fiber_g = macros["fiber_g"]
    row.display_status = "upcoming"
    row.conflict_flag = False
    row.logged_meal_id = None

    await session.flush()
    await session.commit()
    return planned_meal_to_view(row)


async def remove_meal(session: AsyncSession, user_id: str, meal_id: str) -> None:
    """Soft-delete a planned meal from an accepted plan.

    Args:
        session: Active async session.
        user_id: Supabase Auth UUID.
        meal_id: ``PlannedMeal`` UUID to remove.

    Raises:
        ValueError: If the meal is not found/owned, or its plan is not
            ``accepted``.
    """
    row = await _require_accepted_meal(session, user_id, meal_id)
    row.display_status = "removed"
    row.deleted_at = datetime.now(UTC)
    await session.commit()


def _day_totals(
    meals: list[PlannedMealView], *, mindful: bool
) -> tuple[float | None, float | None]:
    """Derive a day's kcal/protein totals from its meals, or (None, None)."""
    if mindful:
        return None, None
    return (
        sum((m.kcal for m in meals), 0.0),
        sum((m.protein_g for m in meals), 0.0),
    )


async def get_calendar_day(
    session: AsyncSession, user_id: str, date: date, tracking_mode: str
) -> DayView:
    """Return all accepted planned meals for one date with derived day totals.

    Args:
        session: Active async session.
        user_id: Supabase Auth UUID.
        date: Local calendar date to fetch.
        tracking_mode: The user's ``UserGoal.tracking_mode``. When
            ``"mindful"``, ``day_kcal``/``day_protein_g`` are ``None``.

    Returns:
        :class:`DayView` for ``date``.
    """
    rows = await get_planned_meals_for_day(session, user_id, date)
    meals = [planned_meal_to_view(row) for row in rows]
    day_kcal, day_protein_g = _day_totals(meals, mindful=tracking_mode == "mindful")
    return DayView(
        date=date, meals=meals, day_kcal=day_kcal, day_protein_g=day_protein_g
    )


async def get_calendar_range(
    session: AsyncSession,
    user_id: str,
    start_date: date,
    end_date: date,
    tracking_mode: str,
) -> list[DayView]:
    """Return a :class:`DayView` per date in ``[start_date, end_date]``.

    Args:
        session: Active async session.
        user_id: Supabase Auth UUID.
        start_date: Range start (inclusive).
        end_date: Range end (inclusive).
        tracking_mode: The user's ``UserGoal.tracking_mode``. When
            ``"mindful"``, each day's totals are ``None``.

    Returns:
        One :class:`DayView` per date, in order, including empty days.
    """
    rows = await get_planned_meals_for_range(session, user_id, start_date, end_date)
    meals_by_date: dict[date, list[PlannedMealView]] = {}
    for row in rows:
        meals_by_date.setdefault(row.date, []).append(planned_meal_to_view(row))

    mindful = tracking_mode == "mindful"
    days: list[DayView] = []
    current = start_date
    while current <= end_date:
        day_meals = meals_by_date.get(current, [])
        day_kcal, day_protein_g = _day_totals(day_meals, mindful=mindful)
        days.append(
            DayView(
                date=current,
                meals=day_meals,
                day_kcal=day_kcal,
                day_protein_g=day_protein_g,
            )
        )
        current += timedelta(days=1)
    return days


async def mark_meal_logged(
    session: AsyncSession, user_id: str, planned_meal_id: str, meal_log_id: str
) -> None:
    """Link a planned meal to a logged meal and mark it ``logged``.

    Args:
        session: Active async session.
        user_id: Supabase Auth UUID.
        planned_meal_id: ``PlannedMeal`` UUID.
        meal_log_id: ``MealLog`` UUID just created for this slot.

    Raises:
        ValueError: If the planned meal is not found/owned.
    """
    row = await get_planned_meal_by_id(session, user_id, planned_meal_id)
    if row is None:
        raise ValueError(f"No planned meal {planned_meal_id} found for user {user_id}.")
    row.logged_meal_id = meal_log_id
    row.display_status = "logged"
    await session.commit()


async def mark_meal_swapped(
    session: AsyncSession, user_id: str, planned_meal_id: str
) -> None:
    """Mark a planned meal ``swapped`` when a different meal was logged in its slot.

    Args:
        session: Active async session.
        user_id: Supabase Auth UUID.
        planned_meal_id: ``PlannedMeal`` UUID.

    Raises:
        ValueError: If the planned meal is not found/owned.
    """
    row = await get_planned_meal_by_id(session, user_id, planned_meal_id)
    if row is None:
        raise ValueError(f"No planned meal {planned_meal_id} found for user {user_id}.")
    row.display_status = "swapped"
    await session.commit()


async def flag_conflicts(
    session: AsyncSession, user_id: str, restrictions: list[UserMemory]
) -> int:
    """Flag upcoming accepted planned meals that conflict with new restrictions.

    Called after a profile restriction change (a new allergy or diet
    setting). "Upcoming" is approximated as today-or-later in UTC, since
    this module has no dependency on the user's timezone resolution.

    Args:
        session: Active async session.
        user_id: Supabase Auth UUID.
        restrictions: Newly added or changed restriction/allergy facts.

    Returns:
        Count of planned meals newly flagged with ``conflict_flag=True``.
    """
    if not restrictions:
        return 0

    today = datetime.now(UTC).date()
    stmt = (
        select(PlannedMeal)
        .join(MealPlan, PlannedMeal.plan_id == MealPlan.id)
        .where(
            PlannedMeal.user_id == user_id,
            PlannedMeal.deleted_at.is_(None),
            PlannedMeal.date >= today,
            MealPlan.status == "accepted",
            MealPlan.deleted_at.is_(None),
        )
    )
    rows = list((await session.scalars(stmt)).all())
    if not rows:
        return 0

    views = [planned_meal_to_view(row) for row in rows]
    flagged_ids: set[str] = set()
    for restriction in restrictions:
        conflicts = check_meals_against_new_restriction(views, restriction)
        for meal_id, _violations in conflicts:
            flagged_ids.add(meal_id)
    if not flagged_ids:
        return 0

    for row in rows:
        if row.id in flagged_ids:
            row.conflict_flag = True
    await session.commit()
    return len(flagged_ids)


async def cleanup_expired_drafts(session: AsyncSession) -> int:
    """Soft-delete draft/prior_draft plans past their ``expires_at``.

    Intended to run as a periodic Celery task; also soft-deletes the
    orphaned ``planned_meal`` rows under each expired plan.

    Args:
        session: Active async session (commits its own transaction).

    Returns:
        Count of meal plans soft-deleted.
    """
    now = datetime.now(UTC)
    expired_ids = (
        await session.scalars(
            select(MealPlan.id).where(
                MealPlan.status.in_(("draft", "prior_draft")),
                MealPlan.deleted_at.is_(None),
                MealPlan.expires_at.is_not(None),
                MealPlan.expires_at < now,
            )
        )
    ).all()
    if not expired_ids:
        return 0

    await session.execute(
        update(MealPlan)
        .where(MealPlan.id.in_(expired_ids))
        .values(status="deleted", deleted_at=now)
    )
    await session.execute(
        update(PlannedMeal)
        .where(PlannedMeal.plan_id.in_(expired_ids), PlannedMeal.deleted_at.is_(None))
        .values(deleted_at=now)
    )
    await session.commit()
    return len(expired_ids)


__all__ = [
    "DRAFT_EXPIRY_DAYS",
    "accept_plan",
    "cleanup_expired_drafts",
    "create_draft",
    "flag_conflicts",
    "get_calendar_day",
    "get_calendar_range",
    "mark_meal_logged",
    "mark_meal_swapped",
    "remove_meal",
    "swap_meal",
    "undo_draft",
]
