"""Track repeated swap/remove patterns and offer them to preference memory.

When a user swaps or removes the same food or meal category at least twice
within 30 days (FR-016), this module detects the pattern and submits it
through preference memory's existing write rules. Meal planning never
maintains a separate preference store.
"""

from __future__ import annotations

import logging
from collections import Counter
from datetime import UTC, datetime, timedelta

from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from backend.db.models import MealPlan, PlannedMeal

logger = logging.getLogger(__name__)

_PATTERN_WINDOW_DAYS = 30
_PATTERN_MIN_COUNT = 2


async def detect_swap_patterns(
    session: AsyncSession,
    user_id: str,
) -> list[str]:
    """Find foods repeatedly swapped or removed in the last 30 days.

    Scans planned meals with ``display_status`` of ``swapped`` or
    ``removed`` within accepted plans from the last 30 days. Returns food
    names that appear at least twice, suitable for offering to preference
    memory as dislikes.

    Args:
        session: Active async session.
        user_id: Supabase Auth UUID.

    Returns:
        Food names that were swapped/removed 2+ times. Empty if none.
    """
    cutoff = datetime.now(UTC) - timedelta(days=_PATTERN_WINDOW_DAYS)

    stmt = (
        select(PlannedMeal)
        .join(MealPlan, PlannedMeal.plan_id == MealPlan.id)
        .where(
            PlannedMeal.user_id == user_id,
            PlannedMeal.display_status.in_(("swapped", "removed")),
            PlannedMeal.updated_at >= cutoff,
            MealPlan.status == "accepted",
            MealPlan.deleted_at.is_(None),
        )
    )
    rows = list((await session.scalars(stmt)).all())

    food_counter: Counter[str] = Counter()
    for row in rows:
        for food in row.foods or []:
            name = food.get("name", "").strip().lower()
            if name:
                food_counter[name] += 1

    return [
        name
        for name, count in food_counter.most_common()
        if count >= _PATTERN_MIN_COUNT
    ]


async def get_swap_dislike_candidates(
    session: AsyncSession,
    user_id: str,
    existing_dislikes: set[str],
) -> list[str]:
    """Return swap patterns not already in the user's dislike list.

    Args:
        session: Active async session.
        user_id: Supabase Auth UUID.
        existing_dislikes: Lowercased food names already marked as dislikes.

    Returns:
        New dislike candidates from swap patterns.
    """
    patterns = await detect_swap_patterns(session, user_id)
    return [p for p in patterns if p not in existing_dislikes]


__all__ = [
    "detect_swap_patterns",
    "get_swap_dislike_candidates",
]
