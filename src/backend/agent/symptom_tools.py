"""Coach tool and extractor for permission-first symptom proposals from chat.

Attached selectively by :data:`backend.agent.capabilities.CAPABILITY_REGISTRY`
only when ``parse_query()`` or routing tags the ``"symptoms"`` domain and
``features.symptom_logging`` is enabled.

Neither path writes to Postgres: both emit a typed
:class:`backend.agent.actions.SymptomProposedAction` so the client renders a
confirmation card and saves only after the user confirms.
"""

from __future__ import annotations

import logging
from typing import Annotated, Protocol

from pydantic import BaseModel, ConfigDict, Field
from pydantic_ai import Agent, RunContext
from pydantic_ai.models.google import GoogleModel, GoogleModelSettings
from pydantic_ai.toolsets import FunctionToolset

from backend.agent.actions import CoachAction, SymptomProposedAction
from backend.agent.cost import record_run_cost
from backend.agent.llm import FLASH_LITE_MODEL
from backend.agent.tools.symptoms import BodyRegion, BodySide, slugify
from backend.config import get_tunables

logger = logging.getLogger(__name__)

_TUNABLES = get_tunables()


class _SymptomDeps(Protocol):
    """Structural deps protocol satisfied by :class:`CoachDeps`."""

    user_id: str | None
    actions: list[CoachAction]


class _SymptomExtraction(BaseModel):
    """Structured symptom extracted from a mixed meal+symptom message."""

    label: str | None = None
    severity: Annotated[int, Field(ge=1, le=10)] | None = None
    duration_min: Annotated[int, Field(ge=1, le=10080)] | None = None
    body_region: BodyRegion | None = None
    body_side: BodySide | None = None
    note: str | None = None

    model_config = ConfigDict(extra="forbid")


# Thinking disabled (extraction-tier) so mixed meal+symptom turns stay fast
# when run in parallel with the meal-logging graph.
_symptom_extract_agent = Agent(
    GoogleModel(FLASH_LITE_MODEL),
    output_type=_SymptomExtraction,
    system_prompt=_TUNABLES.prompts.symptom_extract_system,
    model_settings=GoogleModelSettings(
        google_thinking_config={
            "thinking_budget": _TUNABLES.token_limits.extraction_thinking_budget
        }
    ),
)

symptom_toolset: FunctionToolset[_SymptomDeps] = FunctionToolset()


def _build_proposal(
    *,
    label: str,
    severity: int | None = None,
    duration_min: int | None = None,
    body_region: BodyRegion | None = None,
    body_side: BodySide | None = None,
    note: str | None = None,
) -> SymptomProposedAction | None:
    """Validate and construct a ``SymptomProposedAction``, or None if blank."""
    clean_label = label.strip()
    if not slugify(clean_label):
        return None
    return SymptomProposedAction(
        label=clean_label,
        severity=severity,
        duration_min=duration_min,
        body_region=body_region.value if body_region else None,
        body_side=(body_side or BodySide.CENTER).value if body_region else None,
        note=note,
    )


@symptom_toolset.tool
async def propose_symptom(
    ctx: RunContext[_SymptomDeps],
    label: str,
    severity: Annotated[int, Field(ge=1, le=10)] | None = None,
    duration_min: Annotated[int, Field(ge=1, le=10080)] | None = None,
    note: str | None = None,
    body_region: BodyRegion | None = None,
    body_side: BodySide | None = None,
) -> str:
    """Propose a symptom confirmation card for a symptom the user just reported.

    Call this ONLY on a first-person, present-or-recent symptom statement,
    e.g. "my head is killing me", "been bloated since lunch", "I feel
    nauseous". Do NOT call it for:
      1. A hypothetical or general question, e.g. "does dairy cause
         bloating?", "what foods trigger migraines?".
      2. Recounted history, e.g. "I used to get migraines", "I had
         headaches a lot last year".
      3. A symptom belonging to someone else, e.g. "my wife gets
         migraines".
      4. A negated or resolved statement, e.g. "no headache today", "the
         bloating finally stopped".

    Nothing is saved until the user confirms the card — never claim the
    symptom is already logged, and never ask for a severity number they
    didn't give you.

    Args:
        label: The symptom as a short noun/adjective phrase, e.g. "Headache",
            "Bloating", "Brain fog".
        severity: 1-10, inferred ONLY from words in the user's own
            message that actually carry a severity signal — "mild"/"a
            bit" -> around 3, "bad"/"rough" -> around 6, "awful"/"worst
            ever" -> around 9. Omit this argument entirely (do not pass
            0 or a guessed middle value) when the message carries no
            severity signal; the user can fill it in later.
        duration_min: How long the symptom itself lasted, in minutes, ONLY
            if stated (e.g. "for 2 hours" -> 120, "lasted an hour" -> 60).
            Do NOT treat onset delay after a meal as duration — e.g. "2 hours
            later", "an hour after lunch", or "since breakfast" must leave
            ``duration_min`` omitted (optionally capture it in ``note``).
        note: A short verbatim-ish note capturing extra detail the user
            gave, if any.
        body_region: Where on the body, only if the user named a
            location.
        body_side: Which side/aspect of that region, only if given.

    Returns:
        A short sentence confirming a proposal card was emitted, or saying
        nothing was proposed when the user is signed out or the label is
        unusable.
    """
    if not ctx.deps.user_id:
        return "Nothing was proposed — symptom logging requires a signed-in user."

    action = _build_proposal(
        label=label,
        severity=severity,
        duration_min=duration_min,
        body_region=body_region,
        body_side=body_side,
        note=note,
    )
    if action is None:
        logger.info("propose_symptom: blank label from coach tool call: %r", label)
        return "Nothing was proposed — no usable symptom text was given."

    ctx.deps.actions.append(action)
    return f"Proposed symptom card for user confirmation: {action.label}."


async def extract_symptom_proposal(message: str) -> SymptomProposedAction | None:
    """Extract a pre-filled symptom proposal from a mixed meal+symptom message.

    Runs with thinking disabled on the extraction-tier model so it can execute
    in parallel with the meal-logging graph without adding wall-clock latency.

    Args:
        message: Raw user text flagged as containing a symptom report.

    Returns:
        A populated ``SymptomProposedAction``, or ``None`` if the message is
        blank or does not contain a reportable symptom.
    """
    if not message.strip():
        return None
    result = await _symptom_extract_agent.run(message)
    record_run_cost(result, FLASH_LITE_MODEL, operation="extract_symptom_proposal")
    extracted = result.output
    if not extracted.label:
        return None
    return _build_proposal(
        label=extracted.label,
        severity=extracted.severity,
        duration_min=extracted.duration_min,
        body_region=extracted.body_region,
        body_side=extracted.body_side,
        note=extracted.note,
    )


__all__ = ["extract_symptom_proposal", "propose_symptom", "symptom_toolset"]
