"""Declarative registry of plug-in coaching capabilities.

Each capability bundles a domain name, optional feature flag, Pydantic AI
``FunctionToolset``, prompt rules, enablement predicate, and optional async
context provider. ``coaching.py`` resolves active capabilities per turn via
:data:`CAPABILITY_REGISTRY`, so future domains (habits, symptoms, mood) plug
in by registering a :class:`Capability` here with zero edits to
``coaching.py`` or ``orchestrator.py``.
"""

from __future__ import annotations

from collections.abc import Awaitable, Callable, Sequence
from dataclasses import dataclass, field
from typing import Any, Literal

from pydantic_ai.toolsets import FunctionToolset

from backend.agent.actions import CoachAction
from backend.agent.memory import profile_active
from backend.agent.memory_tools import memory_toolset
from backend.agent.planning_tools import get_planning_context, planning_toolset
from backend.agent.routine_tools import get_habits_context, routine_toolset
from backend.agent.symptom_tools import symptom_toolset
from backend.config import get_tunables

DomainName = Literal[
    "nutrition", "memory", "habits", "meal_planning", "symptoms", "mood"
]


def _default_is_enabled(user_id: str | None) -> bool:
    """Default predicate: enabled whenever a user_id is present."""
    return user_id is not None


def _memory_enabled(user_id: str | None) -> bool:
    """Enable memory tools only for users on the curated preference profile."""
    return user_id is not None and profile_active(user_id)


@dataclass
class CoachDeps:
    """Per-run dependencies injected into the coaching response agent."""

    context_prompt: str
    passage_block: str = ""
    user_id: str | None = None
    active_rules: tuple[str, ...] = ()
    actions: list[CoachAction] = field(default_factory=list)


@dataclass(frozen=True)
class Capability:
    """One plug-in capability that can attach tools and rules to a turn."""

    name: str
    domain: DomainName
    feature_flag: str | None
    toolset: FunctionToolset[Any]
    prompt_rules: str
    always_attach: bool = False
    is_enabled: Callable[[str | None], bool] = _default_is_enabled
    context_provider: Callable[[str], Awaitable[str | None]] | None = None


class CapabilityRegistry:
    """Registry that resolves which capabilities attach to a coaching turn."""

    def __init__(self) -> None:
        self._capabilities: dict[str, Capability] = {}

    def register(self, capability: Capability) -> Capability:
        """Register a capability under its unique name.

        Args:
            capability: Capability definition to register.

        Returns:
            The registered capability.

        Raises:
            ValueError: If another capability is already registered under the
                same name.
        """
        if capability.name in self._capabilities:
            raise ValueError(f"Capability {capability.name!r} is already registered.")
        self._capabilities[capability.name] = capability
        return capability

    def get(self, name: str) -> Capability | None:
        """Return a registered capability by name, or None if not found."""
        return self._capabilities.get(name)

    def resolve(
        self,
        user_id: str | None,
        domains: Sequence[DomainName] = (),
    ) -> list[Capability]:
        """Return all capabilities active for ``user_id`` and ``domains``.

        A capability attaches when:
        1. Its ``feature_flag`` (if set) is truthy on ``get_tunables().features``.
        2. ``capability.is_enabled(user_id)`` returns True.
        3. Either ``capability.always_attach`` is True or ``capability.domain``
           is in ``domains``.

        Args:
            user_id: Supabase Auth UUID, or None for anonymous/test calls.
            domains: Extra domains tagged by ``parse_query()``.

        Returns:
            Active capabilities in registration order.
        """
        active_domains = frozenset(domains) if domains else frozenset()
        features = get_tunables().features
        resolved: list[Capability] = []
        for cap in self._capabilities.values():
            if not (cap.always_attach or cap.domain in active_domains):
                continue
            if cap.feature_flag is not None and not bool(
                getattr(features, cap.feature_flag, False)
            ):
                continue
            if not cap.is_enabled(user_id):
                continue
            resolved.append(cap)
        return resolved


CAPABILITY_REGISTRY = CapabilityRegistry()

CAPABILITY_REGISTRY.register(
    Capability(
        name="memory",
        domain="memory",
        feature_flag=None,
        toolset=memory_toolset,
        prompt_rules=get_tunables().prompts.coaching_profile_rules.strip(),
        always_attach=True,
        is_enabled=_memory_enabled,
    )
)

CAPABILITY_REGISTRY.register(
    Capability(
        name="habits",
        domain="habits",
        feature_flag="habits_routines",
        toolset=routine_toolset,
        prompt_rules=get_tunables().prompts.coaching_habits_rules.strip(),
        always_attach=False,
        context_provider=get_habits_context,
    )
)

CAPABILITY_REGISTRY.register(
    Capability(
        name="meal_planning",
        domain="meal_planning",
        feature_flag="meal_planning",
        toolset=planning_toolset,
        prompt_rules=get_tunables().prompts.coaching_planning_rules.strip(),
        always_attach=False,
        context_provider=get_planning_context,
    )
)

CAPABILITY_REGISTRY.register(
    Capability(
        name="symptoms",
        domain="symptoms",
        feature_flag="symptom_logging",
        toolset=symptom_toolset,
        prompt_rules=get_tunables().prompts.coaching_symptoms_rules.strip(),
        always_attach=False,
    )
)


__all__ = [
    "CAPABILITY_REGISTRY",
    "Capability",
    "CapabilityRegistry",
    "CoachDeps",
    "DomainName",
]
