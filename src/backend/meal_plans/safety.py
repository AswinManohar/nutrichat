"""Deterministic allergen and dietary-restriction checking for meal plans.

Zero LLM calls: every check here is a plain string match against the
user's curated restriction facts (``backend.agent.memory``). This is the
safety-critical path for meal planning, so correctness matters more than
cleverness — keep the keyword lists explicit and easy to audit.
"""

from __future__ import annotations

import re
from collections.abc import Sequence
from dataclasses import dataclass

from backend.db.models import UserMemory
from backend.meal_plans.models import (
    FoodItem,
    PlannedMealCreate,
    PlannedMealView,
    SafetyViolation,
)

# "nut allergy" / "allergic to nuts" matches the substring "nut" in a food
# name, which would otherwise false-positive on these common words.
_NUT_FALSE_POSITIVES: tuple[str, ...] = ("coconut", "nutmeg")

_GLUTEN_KEYWORDS: tuple[str, ...] = ("gluten", "wheat", "barley", "rye", "spelt")
_DAIRY_KEYWORDS: tuple[str, ...] = (
    "milk",
    "cheese",
    "yogurt",
    "yoghurt",
    "cream",
    "butter",
    "ghee",
    "paneer",
    "whey",
    "casein",
)
_VEGETARIAN_KEYWORDS: tuple[str, ...] = (
    "chicken",
    "beef",
    "pork",
    "lamb",
    "fish",
    "shrimp",
    "prawn",
    "crab",
    "lobster",
    "meat",
    "bacon",
    "ham",
    "sausage",
)
_VEGAN_EXTRA_KEYWORDS: tuple[str, ...] = ("egg", "eggs", "honey")

# "<word> allergy/allergic/allergies" (e.g. "peanut allergy").
_ALLERGY_WORD_BEFORE_RE = re.compile(r"\b([a-z]+)\s+allerg(?:y|ies|ic)?\b")
# "allergic to <word>" (e.g. "allergic to shellfish").
_ALLERGY_WORD_AFTER_RE = re.compile(r"\ballergic\s+to\s+([a-z]+)\b")

_WS_RE = re.compile(r"\s+")


@dataclass(frozen=True)
class _Rule:
    """One keyword rule derived from a single restriction/allergy fact."""

    rule_kind: str
    rule_value: str
    keywords: tuple[str, ...]
    exclusions: tuple[str, ...] = ()


def _normalize(text: str) -> str:
    """Lowercase and collapse whitespace for substring matching."""
    return _WS_RE.sub(" ", text.strip().lower())


def _extract_allergy_keyword(normalized_fact: str) -> str | None:
    """Pull the named allergen out of a free-text allergy fact, if any."""
    if "allerg" not in normalized_fact:
        return None
    after_match = _ALLERGY_WORD_AFTER_RE.search(normalized_fact)
    if after_match is not None:
        return after_match.group(1)
    before_match = _ALLERGY_WORD_BEFORE_RE.search(normalized_fact)
    if before_match is not None:
        return before_match.group(1)
    return None


def _rules_for_fact(fact: UserMemory) -> list[_Rule]:
    """Derive the keyword rule(s) a single restriction/allergy fact implies."""
    normalized = _normalize(fact.fact)
    rules: list[_Rule] = []

    allergen = _extract_allergy_keyword(normalized)
    if allergen is not None:
        exclusions = _NUT_FALSE_POSITIVES if allergen.rstrip("s") == "nut" else ()
        rules.append(
            _Rule(
                rule_kind="allergy",
                rule_value=fact.fact,
                keywords=(allergen,),
                exclusions=exclusions,
            )
        )

    if "gluten" in normalized or "celiac" in normalized or "coeliac" in normalized:
        rules.append(
            _Rule(
                rule_kind="restriction",
                rule_value=fact.fact,
                keywords=_GLUTEN_KEYWORDS,
            )
        )
    if "dairy" in normalized or "lactose" in normalized:
        rules.append(
            _Rule(
                rule_kind="restriction",
                rule_value=fact.fact,
                keywords=_DAIRY_KEYWORDS,
            )
        )
    if "vegan" in normalized:
        rules.append(
            _Rule(
                rule_kind="restriction",
                rule_value=fact.fact,
                keywords=_VEGETARIAN_KEYWORDS + _DAIRY_KEYWORDS + _VEGAN_EXTRA_KEYWORDS,
            )
        )
    elif "vegetarian" in normalized:
        rules.append(
            _Rule(
                rule_kind="restriction",
                rule_value=fact.fact,
                keywords=_VEGETARIAN_KEYWORDS,
            )
        )

    return rules


def _contains_keyword(
    normalized_text: str, keyword: str, exclusions: tuple[str, ...]
) -> bool:
    """Whether ``keyword`` appears in ``normalized_text``, honoring exclusions."""
    cleaned = normalized_text
    for excluded in exclusions:
        cleaned = cleaned.replace(excluded, " ")
    return keyword in cleaned


def _check_foods(
    foods: Sequence[FoodItem], rules: Sequence[_Rule]
) -> list[SafetyViolation]:
    """Check one meal's structured food items against a set of keyword rules.

    Only ``FoodItem.name`` carries free text to scan: ``nutrients`` holds
    numeric nutrient amounts (e.g. sodium_mg), not ingredient names, so
    there is nothing textual to check there.
    """
    violations: list[SafetyViolation] = []
    for food in foods:
        normalized_name = _normalize(food.name)
        for rule in rules:
            matched = next(
                (
                    kw
                    for kw in rule.keywords
                    if _contains_keyword(normalized_name, kw, rule.exclusions)
                ),
                None,
            )
            if matched is not None:
                violations.append(
                    SafetyViolation(
                        food_name=food.name,
                        ingredient=matched,
                        rule_kind=rule.rule_kind,
                        rule_value=rule.rule_value,
                    )
                )
    return violations


def check_plan_safety(
    meals: list[PlannedMealCreate], restrictions: list[UserMemory]
) -> list[SafetyViolation]:
    """Check every meal's food items against the user's restriction facts.

    Deterministic string matching only — no LLM call. An empty result
    means the plan is safe to show the user as-is.

    Args:
        meals: Planned meals with structured food items to check.
        restrictions: The user's live restriction/allergy facts (typically
            ``category == "restriction"`` rows from the preference profile).

    Returns:
        All :class:`SafetyViolation` found across every meal. Empty if none.
    """
    rules = [rule for fact in restrictions for rule in _rules_for_fact(fact)]
    if not rules:
        return []
    violations: list[SafetyViolation] = []
    for meal in meals:
        violations.extend(_check_foods(meal.foods, rules))
    return violations


def check_meals_against_new_restriction(
    meals: list[PlannedMealView], restriction: UserMemory
) -> list[tuple[str, list[SafetyViolation]]]:
    """Check existing accepted planned meals against one newly added restriction.

    Used when a user states a new allergy or restriction, to find meals
    already on their accepted calendar that now conflict with it.

    Args:
        meals: Accepted planned meals to re-check (e.g. all upcoming ones).
        restriction: The single new restriction/allergy fact just saved.

    Returns:
        ``(planned_meal_id, violations)`` pairs for meals that conflict;
        meals with no violations are omitted.
    """
    rules = _rules_for_fact(restriction)
    if not rules:
        return []
    results: list[tuple[str, list[SafetyViolation]]] = []
    for meal in meals:
        violations = _check_foods(meal.foods, rules)
        if violations:
            results.append((meal.id, violations))
    return results


__all__ = [
    "check_meals_against_new_restriction",
    "check_plan_safety",
]
