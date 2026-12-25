"""Post-profile-change hooks for meal planning.

Called after preference memory writes (``apply_ops``) to detect whether
newly added restrictions conflict with upcoming accepted planned meals.
"""

from __future__ import annotations

import logging

from backend.db.session import get_session

logger = logging.getLogger(__name__)


async def check_new_restrictions_against_plans(
    user_id: str,
    new_restriction_facts: list,
) -> int:
    """Flag upcoming planned meals that conflict with newly added restrictions.

    Called after a restriction is added via memory tools, the memory API,
    or the profile curator. Delegates to ``service.flag_conflicts``.

    Args:
        user_id: Supabase Auth UUID.
        new_restriction_facts: UserMemory rows just added with
            ``category == "restriction"``.

    Returns:
        Count of planned meals flagged. Zero if none conflict or no plans.
    """
    if not new_restriction_facts:
        return 0

    try:
        from backend.meal_plans.service import flag_conflicts

        session_factory = get_session()
        async with session_factory() as session:
            flagged = await flag_conflicts(session, user_id, new_restriction_facts)
            if flagged > 0:
                logger.info(
                    "Flagged %d planned meals for user %s after new restriction",
                    flagged,
                    user_id,
                )
            return flagged
    except Exception:
        logger.warning(
            "Failed to check restrictions against plans for user %s",
            user_id,
            exc_info=True,
        )
        return 0


__all__ = [
    "check_new_restrictions_against_plans",
]
