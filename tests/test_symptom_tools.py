"""Unit tests for the coach's log_symptom tool.

Calls `log_symptom` directly with a stubbed RunContext — no real model,
no real database. `create_symptom_log` (the shared write path, already
covered by tests/test_symptoms.py and tests/test_symptoms_api.py) is
mocked here so these tests stay about the tool's own contract: what it
passes through, what it omits, and how it fails.
"""

from __future__ import annotations

from types import SimpleNamespace
from unittest.mock import AsyncMock, patch

from backend.agent.actions import SymptomLoggedAction
from backend.agent.capabilities import CoachDeps
from backend.agent.symptom_tools import log_symptom
from backend.agent.tools.symptoms import BlankSymptomLabelError, BodyRegion, BodySide
from backend.db.models import SymptomLog


def _ctx(deps: CoachDeps | None = None) -> SimpleNamespace:
    return SimpleNamespace(deps=deps or CoachDeps(context_prompt="", user_id="user-1"))


def _row(**overrides) -> SymptomLog:
    defaults = dict(
        symptom_id="sym-1",
        user_id="user-1",
        symptom_slug="headache",
        label="headache",
        severity=None,
        logged_on=None,
        source="coach",
    )
    defaults.update(overrides)
    return SymptomLog(**defaults)


async def test_first_person_statement_with_severity_word_writes_mapped_severity():
    deps = CoachDeps(context_prompt="", user_id="user-1")
    with patch(
        "backend.agent.symptom_tools.create_symptom_log",
        new_callable=AsyncMock,
        return_value=_row(label="headache", severity=6),
    ) as create_mock:
        result = await log_symptom(_ctx(deps), label="headache", severity=6)

    create_mock.assert_awaited_once_with(
        "user-1",
        label="headache",
        source="coach",
        severity=6,
        duration_min=None,
        body_sites=None,
        note=None,
    )
    assert "headache" in result
    assert deps.actions == [SymptomLoggedAction(symptom_id="sym-1", label="headache")]


async def test_no_severity_signal_writes_null_severity():
    """Headline case: omitting severity must reach create_symptom_log as
    None, never a fabricated 0 or mid-scale default."""
    deps = CoachDeps(context_prompt="", user_id="user-1")
    with patch(
        "backend.agent.symptom_tools.create_symptom_log",
        new_callable=AsyncMock,
        return_value=_row(label="bloating", severity=None),
    ) as create_mock:
        await log_symptom(_ctx(deps), label="bloating")

    assert create_mock.await_args.kwargs["severity"] is None
    assert create_mock.await_args.kwargs["source"] == "coach"


async def test_logged_id_and_label_append_symptom_logged_action():
    deps = CoachDeps(context_prompt="", user_id="user-1")
    with patch(
        "backend.agent.symptom_tools.create_symptom_log",
        new_callable=AsyncMock,
        return_value=_row(symptom_id="sym-42", label="brain fog"),
    ):
        await log_symptom(_ctx(deps), label="brain fog")

    assert deps.actions == [SymptomLoggedAction(symptom_id="sym-42", label="brain fog")]


async def test_anonymous_user_returns_nothing_logged_without_writing():
    deps = CoachDeps(context_prompt="", user_id=None)
    with patch(
        "backend.agent.symptom_tools.create_symptom_log",
        new_callable=AsyncMock,
    ) as create_mock:
        result = await log_symptom(_ctx(deps), label="headache")

    create_mock.assert_not_awaited()
    assert "nothing" in result.lower()
    assert deps.actions == []


async def test_blank_label_returns_nothing_logged_and_writes_no_row():
    deps = CoachDeps(context_prompt="", user_id="user-1")
    with patch(
        "backend.agent.symptom_tools.create_symptom_log",
        new_callable=AsyncMock,
        side_effect=BlankSymptomLabelError(
            "Label '' has no identifiable symptom text."
        ),
    ) as create_mock:
        result = await log_symptom(_ctx(deps), label="!!!")

    create_mock.assert_awaited_once()
    assert "nothing" in result.lower() or "no" in result.lower()
    assert deps.actions == []


async def test_database_failure_returns_nothing_logged_and_does_not_raise():
    deps = CoachDeps(context_prompt="", user_id="user-1")
    with patch(
        "backend.agent.symptom_tools.create_symptom_log",
        new_callable=AsyncMock,
        side_effect=RuntimeError("connection reset"),
    ):
        result = await log_symptom(_ctx(deps), label="nausea")

    assert "nothing" in result.lower() or "went wrong" in result.lower()
    assert deps.actions == []


async def test_body_region_without_side_defaults_to_center():
    deps = CoachDeps(context_prompt="", user_id="user-1")
    with patch(
        "backend.agent.symptom_tools.create_symptom_log",
        new_callable=AsyncMock,
        return_value=_row(label="knee pain"),
    ) as create_mock:
        await log_symptom(_ctx(deps), label="knee pain", body_region=BodyRegion.KNEE)

    sites = create_mock.await_args.kwargs["body_sites"]
    assert sites[0].region == BodyRegion.KNEE
    assert sites[0].side == BodySide.CENTER


async def test_duration_note_and_body_side_pass_through():
    deps = CoachDeps(context_prompt="", user_id="user-1")
    with patch(
        "backend.agent.symptom_tools.create_symptom_log",
        new_callable=AsyncMock,
        return_value=_row(label="migraine", severity=7),
    ) as create_mock:
        await log_symptom(
            _ctx(deps),
            label="migraine",
            severity=7,
            duration_min=90,
            note="started after espresso",
            body_region=BodyRegion.HEAD,
            body_side=BodySide.LEFT,
        )

    kwargs = create_mock.await_args.kwargs
    assert kwargs["duration_min"] == 90
    assert kwargs["note"] == "started after espresso"
    assert kwargs["body_sites"][0].region == BodyRegion.HEAD
    assert kwargs["body_sites"][0].side == BodySide.LEFT
