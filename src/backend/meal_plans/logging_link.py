"""Link logged meals to planned meals for one-tap logging and auto-matching.

When a meal is logged (via "Log this" or plain chat logging), this module
checks for a planned meal in the same ``(user, date, meal_slot)`` and
updates its ``display_status`` to either ``logged`` (matching planned meal)
or ``swapped`` (different meal logged in that slot).

Called from the meal logging path in ``backend.agent.tools.meals`` after
a successful ``log_meal``. Zero-cost for users with no active plans.
"""

from __future__ import annotations

import logging
from datetime import date

from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from backend.db.models import MealPlan, PlannedMeal

logger = logging.getLogger(__name__)


async def link_logged_meal(
    session: AsyncSession,
    user_id: str,
    meal_log_id: str,
    meal_type: str,
    log_date: date,
    logged_label: str | None = None,
    planned_meal_id: str | None = None,
) -> str | None:
    """Link a just-logged meal to its planned counterpart, if any.

    When ``planned_meal_id`` is provided (from "Log this" one-tap flow),
    links directly. Otherwise, searches for a matching planned meal by
    ``(user, date, meal_slot)`` and decides whether it was logged or swapped.

    Args:
        session: Active async session.
        user_id: Supabase Auth UUID.
        meal_log_id: The just-created MealLog UUID.
        meal_type: The logged meal's type (breakfast/lunch/dinner/snack).
        log_date: The date the meal was logged for.
        logged_label: The label of the logged meal (for swap detection).
        planned_meal_id: Explicit planned meal ID from "Log this" flow.

    Returns:
        The planned meal ID that was linked, or None if no match.
    """
    if meal_type == "unspecified":
        return None

    if planned_meal_id:
        row = (
            await session.scalars(
                select(PlannedMeal).where(
                    PlannedMeal.id == planned_meal_id,
                    PlannedMeal.user_id == user_id,
                    PlannedMeal.deleted_at.is_(None),
                )
            )
        ).one_or_none()
        if row is not None:
            row.logged_meal_id = meal_log_id
            row.display_status = "logged"
            await session.commit()
            return row.id
        return None

    stmt = (
        select(PlannedMeal)
        .join(MealPlan, PlannedMeal.plan_id == MealPlan.id)
        .where(
            PlannedMeal.user_id == user_id,
            PlannedMeal.date == log_date,
            PlannedMeal.meal_slot == meal_type,
            PlannedMeal.deleted_at.is_(None),
            PlannedMeal.display_status == "upcoming",
            MealPlan.status == "accepted",
            MealPlan.deleted_at.is_(None),
        )
    )
    row = (await session.scalars(stmt)).first()
    if row is None:
        return None

    if _is_matching_meal(row, logged_label):
        row.logged_meal_id = meal_log_id
        row.display_status = "logged"
    else:
        row.display_status = "swapped"

    await session.commit()
    return row.id


def _is_matching_meal(planned: PlannedMeal, logged_label: str | None) -> bool:
    """Decide whether a logged meal matches the planned meal or is a swap.

    Uses simple name overlap. If the logged label contains any word from
    the planned meal name (3+ chars), consider it a match. Otherwise it's
    a swap. No label means direct log (assumed match).
    """
    if logged_label is None:
        return True

    planned_words = set(
        w.lower() for w in (planned.meal_name or "").split() if len(w) >= 3
    )
    logged_words = set(w.lower() for w in logged_label.split() if len(w) >= 3)

    if not planned_words or not logged_words:
        return True

    return bool(planned_words & logged_words)


__all__ = [
    "link_logged_meal",
]
