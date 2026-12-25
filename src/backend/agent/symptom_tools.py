"""Coach tool for proactive symptom logging from ordinary chat.

Attached selectively by :data:`backend.agent.capabilities.CAPABILITY_REGISTRY`
only when ``parse_query()`` tags the ``"symptoms"`` domain and
``features.symptom_logging`` is enabled.

The tool writes through ``backend.agent.tools.symptoms.create_symptom_log``
with ``source="coach"`` — the same insert path the manual API uses — and
appends a typed :class:`backend.agent.actions.SymptomLoggedAction` to
``ctx.deps.actions`` on success.
"""

from __future__ import annotations

import logging
from typing import Annotated, Protocol

from pydantic import Field
from pydantic_ai import RunContext
from pydantic_ai.toolsets import FunctionToolset

from backend.agent.actions import CoachAction, SymptomLoggedAction
from backend.agent.tools.symptoms import (
    BlankSymptomLabelError,
    BodyRegion,
    BodySide,
    BodySite,
    create_symptom_log,
)

logger = logging.getLogger(__name__)


class _SymptomDeps(Protocol):
    """Structural deps protocol satisfied by :class:`CoachDeps`."""

    user_id: str | None
    actions: list[CoachAction]


symptom_toolset: FunctionToolset[_SymptomDeps] = FunctionToolset()


@symptom_toolset.tool
async def log_symptom(
    ctx: RunContext[_SymptomDeps],
    label: str,
    severity: Annotated[int, Field(ge=1, le=10)] | None = None,
    duration_min: Annotated[int, Field(ge=1, le=10080)] | None = None,
    note: str | None = None,
    body_region: BodyRegion | None = None,
    body_side: BodySide | None = None,
) -> str:
    """Log a physical symptom the user just reported about themselves.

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

    Logging is silent — never ask the user for permission before calling
    this, and never ask them for a severity number they didn't give you.

    Args:
        label: The symptom as a short noun phrase, e.g. "headache",
            "bloating", "brain fog".
        severity: 1-10, inferred ONLY from words in the user's own
            message that actually carry a severity signal — "mild"/"a
            bit" -> around 3, "bad"/"rough" -> around 6, "awful"/"worst
            ever" -> around 9. Omit this argument entirely (do not pass
            0 or a guessed middle value) when the message carries no
            severity signal; the user can fill it in later.
        duration_min: How long the symptom has lasted, in minutes, only
            if the user said so (e.g. "for the last hour" -> 60).
        note: A short verbatim-ish note capturing extra detail the user
            gave, if any.
        body_region: Where on the body, only if the user named a
            location.
        body_side: Which side/aspect of that region, only if given.

    Returns:
        A short sentence confirming what was logged, or saying nothing
        was logged when the label was unusable or the write failed. This
        text is shown to no one directly — mention it to the user in at
        most one short clause.
    """
    if not ctx.deps.user_id:
        return "Nothing was logged — symptom logging requires a signed-in user."

    body_sites = None
    if body_region is not None:
        body_sites = [BodySite(region=body_region, side=body_side or BodySide.CENTER)]

    try:
        row = await create_symptom_log(
            ctx.deps.user_id,
            label=label,
            source="coach",
            severity=severity,
            duration_min=duration_min,
            body_sites=body_sites,
            note=note,
        )
    except BlankSymptomLabelError as exc:
        logger.info("log_symptom: blank label from coach tool call: %s", exc)
        return "Nothing was logged — no usable symptom text was given."
    except Exception:  # noqa: BLE001 — a tool failure must not 500 the turn
        logger.exception("log_symptom: create_symptom_log failed for label %r", label)
        return "Nothing was logged — something went wrong saving that."

    ctx.deps.actions.append(
        SymptomLoggedAction(symptom_id=row.symptom_id, label=row.label)
    )
    return f"Logged symptom: {row.label}."


__all__ = ["log_symptom", "symptom_toolset"]
