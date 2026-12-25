"""Async read queries and ORM-to-view mappers for meal plans.

Every function here takes an explicit :class:`AsyncSession` so callers in
``backend.meal_plans.service`` (and, later, the API and agent-tool layers)
can compose several of these within one transaction.
"""

from __future__ import annotations

from datetime import date

from sqlalchemy import Select, select, tuple_
from sqlalchemy.ext.asyncio import AsyncSession

from backend.db.models import CalendarConnection, MealPlan, PlannedMeal
from backend.meal_plans.models import FoodItem, MealPlanView, PlannedMealView


def planned_meal_to_view(row: PlannedMeal) -> PlannedMealView:
    """Convert a ``PlannedMeal`` ORM row into a validated :class:`PlannedMealView`."""
    return PlannedMealView(
        id=row.id,
        plan_id=row.plan_id,
        date=row.date,
        meal_slot=row.meal_slot,  # type: ignore[arg-type]
        start_time=row.start_time,
        end_time=row.end_time,
        timezone=row.timezone,
        meal_name=row.meal_name,
        description=row.description,
        foods=[FoodItem.model_validate(food) for food in row.foods],
        prep_effort=row.prep_effort,  # type: ignore[arg-type]
        sort_order=row.sort_order,
        kcal=row.kcal or 0.0,
        protein_g=row.protein_g or 0.0,
        carbs_g=row.carbs_g or 0.0,
        fat_g=row.fat_g or 0.0,
        fiber_g=row.fiber_g or 0.0,
        display_status=row.display_status,  # type: ignore[arg-type]
        conflict_flag=row.conflict_flag,
        logged_meal_id=row.logged_meal_id,
    )


def meal_plan_to_view(row: MealPlan, meals: list[PlannedMealView]) -> MealPlanView:
    """Convert a ``MealPlan`` ORM row and its meals into a :class:`MealPlanView`."""
    return MealPlanView(
        id=row.id,
        user_id=row.user_id,
        status=row.status,  # type: ignore[arg-type]
        start_date=row.start_date,
        end_date=row.end_date,
        request_text=row.request_text,
        why_summary=row.why_summary,
        has_condition_note=row.has_condition_note,
        meals=meals,
        created_at=row.created_at,
    )


def _accepted_meals_stmt(user_id: str) -> Select[tuple[PlannedMeal]]:
    """Base query for a user's non-deleted meals within an accepted plan."""
    return (
        select(PlannedMeal)
        .join(MealPlan, PlannedMeal.plan_id == MealPlan.id)
        .where(
            PlannedMeal.user_id == user_id,
            PlannedMeal.deleted_at.is_(None),
            MealPlan.status == "accepted",
            MealPlan.deleted_at.is_(None),
        )
    )


async def get_active_draft(session: AsyncSession, user_id: str) -> MealPlan | None:
    """Fetch the user's current draft plan, if any.

    Args:
        session: Active async session.
        user_id: Supabase Auth UUID.

    Returns:
        The live ``status='draft'`` :class:`MealPlan`, or ``None``.
    """
    stmt = select(MealPlan).where(
        MealPlan.user_id == user_id,
        MealPlan.status == "draft",
        MealPlan.deleted_at.is_(None),
    )
    return (await session.scalars(stmt)).one_or_none()


async def get_prior_draft(session: AsyncSession, user_id: str) -> MealPlan | None:
    """Fetch the user's undo-target prior draft, if any.

    Args:
        session: Active async session.
        user_id: Supabase Auth UUID.

    Returns:
        The live ``status='prior_draft'`` :class:`MealPlan`, or ``None``.
    """
    stmt = select(MealPlan).where(
        MealPlan.user_id == user_id,
        MealPlan.status == "prior_draft",
        MealPlan.deleted_at.is_(None),
    )
    return (await session.scalars(stmt)).one_or_none()


async def get_accepted_plans_in_range(
    session: AsyncSession, user_id: str, start_date: date, end_date: date
) -> list[MealPlan]:
    """Fetch accepted plans whose date span overlaps ``[start_date, end_date]``.

    Args:
        session: Active async session.
        user_id: Supabase Auth UUID.
        start_date: Range start (inclusive).
        end_date: Range end (inclusive).

    Returns:
        Overlapping accepted plans, ordered by ``start_date``.
    """
    stmt = (
        select(MealPlan)
        .where(
            MealPlan.user_id == user_id,
            MealPlan.status == "accepted",
            MealPlan.deleted_at.is_(None),
            MealPlan.start_date <= end_date,
            MealPlan.end_date >= start_date,
        )
        .order_by(MealPlan.start_date.asc())
    )
    return list((await session.scalars(stmt)).all())


async def get_planned_meals_for_day(
    session: AsyncSession, user_id: str, date: date
) -> list[PlannedMeal]:
    """Fetch all non-deleted planned meals for one date, from accepted plans only.

    Args:
        session: Active async session.
        user_id: Supabase Auth UUID.
        date: Local calendar date to fetch.

    Returns:
        Planned meals ordered by ``sort_order`` then ``start_time``.
    """
    stmt = (
        _accepted_meals_stmt(user_id)
        .where(PlannedMeal.date == date)
        .order_by(PlannedMeal.sort_order.asc(), PlannedMeal.start_time.asc())
    )
    return list((await session.scalars(stmt)).all())


async def get_planned_meals_for_range(
    session: AsyncSession, user_id: str, start_date: date, end_date: date
) -> list[PlannedMeal]:
    """Fetch all non-deleted planned meals in a date range, from accepted plans only.

    Args:
        session: Active async session.
        user_id: Supabase Auth UUID.
        start_date: Range start (inclusive).
        end_date: Range end (inclusive).

    Returns:
        Planned meals ordered by ``date``, then ``sort_order``/``start_time``.
    """
    stmt = (
        _accepted_meals_stmt(user_id)
        .where(PlannedMeal.date.between(start_date, end_date))
        .order_by(
            PlannedMeal.date.asc(),
            PlannedMeal.sort_order.asc(),
            PlannedMeal.start_time.asc(),
        )
    )
    return list((await session.scalars(stmt)).all())


async def get_planned_meal_by_id(
    session: AsyncSession, user_id: str, meal_id: str
) -> PlannedMeal | None:
    """Fetch a single owned, non-deleted planned meal by ID.

    Args:
        session: Active async session.
        user_id: Supabase Auth UUID.
        meal_id: ``PlannedMeal`` UUID.

    Returns:
        The :class:`PlannedMeal`, or ``None`` if not found/owned.
    """
    stmt = select(PlannedMeal).where(
        PlannedMeal.id == meal_id,
        PlannedMeal.user_id == user_id,
        PlannedMeal.deleted_at.is_(None),
    )
    return (await session.scalars(stmt)).one_or_none()


async def get_overlapping_accepted_slots(
    session: AsyncSession, user_id: str, date_slot_pairs: list[tuple[date, str]]
) -> list[PlannedMeal]:
    """Fetch accepted planned meals occupying any of the given (date, slot) pairs.

    Used to detect scheduling conflicts before accepting a new draft plan.

    Args:
        session: Active async session.
        user_id: Supabase Auth UUID.
        date_slot_pairs: ``(date, meal_slot)`` pairs to check for occupancy.

    Returns:
        Matching accepted planned meals; empty if ``date_slot_pairs`` is empty.
    """
    if not date_slot_pairs:
        return []
    stmt = _accepted_meals_stmt(user_id).where(
        tuple_(PlannedMeal.date, PlannedMeal.meal_slot).in_(date_slot_pairs)
    )
    return list((await session.scalars(stmt)).all())


async def get_calendar_connection(
    session: AsyncSession, user_id: str
) -> CalendarConnection | None:
    """Fetch the user's active calendar connection, if any.

    Args:
        session: Active async session.
        user_id: Supabase Auth UUID.

    Returns:
        The ``status='active'`` :class:`CalendarConnection`, or ``None``.
    """
    stmt = select(CalendarConnection).where(
        CalendarConnection.user_id == user_id,
        CalendarConnection.status == "active",
    )
    return (await session.scalars(stmt)).one_or_none()


__all__ = [
    "get_accepted_plans_in_range",
    "get_active_draft",
    "get_calendar_connection",
    "get_overlapping_accepted_slots",
    "get_planned_meal_by_id",
    "get_planned_meals_for_day",
    "get_planned_meals_for_range",
    "get_prior_draft",
    "meal_plan_to_view",
    "planned_meal_to_view",
]
