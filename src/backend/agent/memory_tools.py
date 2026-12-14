"""The coach's in-turn memory tools: remember, forget, set_diet.

Offered to the response agent only for users on the curated profile, and
only called on an explicit request, so an ordinary coaching turn makes no
extra model round trip. Every write goes through agent/memory.py apply_ops
as the "user" actor: these are things the user asked for directly.
"""

from __future__ import annotations

from typing import Protocol

from pydantic_ai import RunContext
from pydantic_ai.toolsets import FunctionToolset

from backend.agent.actions import (
    CoachAction,
    DietSettingAction,
    MemoryRemovedAction,
    MemorySavedAction,
)
from backend.agent.memory import (
    MAX_FACT_CHARS,
    AddFact,
    FactKind,
    MemoryOp,
    RemoveFact,
    SetDietChip,
    apply_ops,
    load_profile,
    normalize_fact,
)


class _HasUserId(Protocol):
    user_id: str | None


def _record_action(deps: object, action: CoachAction | None) -> None:
    """Append ``action`` to ``deps.actions`` when the deps object carries one."""
    if action is None:
        return
    actions = getattr(deps, "actions", None)
    if isinstance(actions, list):
        actions.append(action)


async def _apply_one(user_id: str, op: MemoryOp) -> tuple[bool, str]:
    outcome = await apply_ops(user_id, [op], "user")
    result = outcome.results[0]
    return result.applied, result.reason


async def _remember_fact_with_action(
    user_id: str, fact: str, kind: FactKind
) -> tuple[str, MemorySavedAction | None]:
    text = fact.strip()[:MAX_FACT_CHARS]
    if not text:
        return "Nothing saved: the fact was empty.", None
    applied, reason = await _apply_one(user_id, AddFact(fact=text, kind=kind))
    if applied:
        return (
            f'Saved to the profile: "{text}".',
            MemorySavedAction(fact=text, fact_kind=kind),
        )
    return f"Nothing saved: {reason}.", None


async def remember_fact(user_id: str, fact: str, kind: FactKind) -> str:
    """Store one fact the user asked to have remembered.

    Args:
        user_id: Supabase Auth UUID.
        fact: Short third-person statement, e.g. "Dislikes mushrooms".
        kind: restriction, dislike, like, habit or context.

    Returns:
        A sentence for the model saying what happened.
    """
    message, _ = await _remember_fact_with_action(user_id, fact, kind)
    return message


async def _forget_fact_with_action(
    user_id: str, fact: str
) -> tuple[str, MemoryRemovedAction | None]:
    query = normalize_fact(fact)
    profile = await load_profile(user_id)
    if not query or not profile:
        return "Nothing removed: the profile has no matching fact.", None
    matches = [f for f in profile if normalize_fact(f.fact) == query]
    if not matches:
        matches = [
            f
            for f in profile
            if query in normalize_fact(f.fact) or normalize_fact(f.fact) in query
        ]
    if not matches:
        stored = "; ".join(f.fact for f in profile)
        return (
            f"Nothing removed: no stored fact matches. Stored facts: {stored}.",
            None,
        )
    if len(matches) > 1:
        options = "; ".join(f.fact for f in matches)
        return (
            f"Nothing removed: several facts match ({options}). Ask which one.",
            None,
        )
    applied, reason = await _apply_one(user_id, RemoveFact(id=matches[0].id))
    if applied:
        return (
            f'Removed from the profile: "{matches[0].fact}".',
            MemoryRemovedAction(fact=matches[0].fact),
        )
    return f"Nothing removed: {reason}.", None


async def forget_fact(user_id: str, fact: str) -> str:
    """Remove the stored fact that matches ``fact``.

    Matching is by normalized text: an exact match wins, otherwise the
    query must be contained in (or contain) exactly one stored fact.

    Args:
        user_id: Supabase Auth UUID.
        fact: The fact to remove, as worded in the profile or close to it.

    Returns:
        A sentence for the model saying what happened.
    """
    message, _ = await _forget_fact_with_action(user_id, fact)
    return message


async def _set_diet_setting_with_action(
    user_id: str, setting: str, on: bool
) -> tuple[str, DietSettingAction | None]:
    chip = setting.strip().lower().replace(" ", "_").replace("-", "_")
    applied, reason = await _apply_one(user_id, SetDietChip(chip=chip, on=on))
    state = "on" if on else "off"
    if not applied:
        return f"Nothing changed: {reason}.", None
    if reason == "no change":
        return f"The {chip} diet setting was already {state}.", None
    return (
        f"The {chip} diet setting is now {state}.",
        DietSettingAction(setting=chip, on=on),
    )


async def set_diet_setting(user_id: str, setting: str, on: bool) -> str:
    """Switch one of the app's diet settings on or off.

    Args:
        user_id: Supabase Auth UUID.
        setting: Diet setting key, e.g. "vegetarian" or "gluten_free".
        on: True to switch it on, False to switch it off.

    Returns:
        A sentence for the model saying what happened.
    """
    message, _ = await _set_diet_setting_with_action(user_id, setting, on)
    return message


memory_toolset: FunctionToolset[_HasUserId] = FunctionToolset()


@memory_toolset.tool
async def remember(ctx: RunContext[_HasUserId], fact: str, kind: FactKind) -> str:
    """Save a lasting fact about the user's eating to their profile.

    Args:
        fact: Short third-person statement without a full stop, e.g.
            "Dislikes mushrooms" or "Allergic to peanuts".
        kind: restriction (must never be served), dislike, like, habit or
            context.
    """
    if ctx.deps.user_id is None:
        return "Nothing saved: memory is not available."
    message, action = await _remember_fact_with_action(ctx.deps.user_id, fact, kind)
    _record_action(ctx.deps, action)
    return message


@memory_toolset.tool
async def forget(ctx: RunContext[_HasUserId], fact: str) -> str:
    """Remove a fact from the user's profile.

    Args:
        fact: The fact to remove, worded as it appears in the profile.
    """
    if ctx.deps.user_id is None:
        return "Nothing removed: memory is not available."
    message, action = await _forget_fact_with_action(ctx.deps.user_id, fact)
    _record_action(ctx.deps, action)
    return message


@memory_toolset.tool
async def set_diet(ctx: RunContext[_HasUserId], setting: str, on: bool) -> str:
    """Switch one of the app's diet settings on or off.

    Args:
        setting: One of vegan, vegetarian, pescatarian, keto, paleo,
            gluten_free, dairy_free, no_nuts, low_carb, low_sodium,
            low_sugar, high_protein.
        on: True when the user adopts it, False when they drop it.
    """
    if ctx.deps.user_id is None:
        return "Nothing changed: memory is not available."
    message, action = await _set_diet_setting_with_action(ctx.deps.user_id, setting, on)
    _record_action(ctx.deps, action)
    return message


__all__ = [
    "forget_fact",
    "memory_toolset",
    "remember_fact",
    "set_diet_setting",
]
