"""Unit tests for the permission-first symptom proposal tool and extractor.

Calls `propose_symptom` directly with a stubbed RunContext and verifies it
never writes to Postgres. `extract_symptom_proposal` is tested with a
`FunctionModel` override — no real model or database calls.
"""

from __future__ import annotations

from types import SimpleNamespace
from unittest.mock import patch

from pydantic_ai.messages import ModelMessage, ModelResponse, ToolCallPart
from pydantic_ai.models.function import AgentInfo, FunctionModel

from backend.agent import symptom_tools
from backend.agent.actions import SymptomProposedAction
from backend.agent.capabilities import CoachDeps
from backend.agent.symptom_tools import extract_symptom_proposal, propose_symptom
from backend.agent.tools.symptoms import BodyRegion, BodySide


def _ctx(deps: CoachDeps | None = None) -> SimpleNamespace:
    return SimpleNamespace(deps=deps or CoachDeps(context_prompt="", user_id="user-1"))


async def test_propose_symptom_emits_action_without_db_write():
    deps = CoachDeps(context_prompt="", user_id="user-1")
    with patch("backend.agent.tools.symptoms.create_symptom_log") as create_mock:
        result = await propose_symptom(_ctx(deps), label="  headache  ", severity=6)

    create_mock.assert_not_called()
    assert result == "Proposed symptom card for user confirmation: headache."
    assert deps.actions == [
        SymptomProposedAction(
            label="headache",
            severity=6,
            duration_min=None,
            body_region=None,
            body_side=None,
            note=None,
        )
    ]


async def test_no_severity_signal_keeps_null_severity():
    deps = CoachDeps(context_prompt="", user_id="user-1")
    await propose_symptom(_ctx(deps), label="bloating")

    assert deps.actions == [SymptomProposedAction(label="bloating", severity=None)]


async def test_anonymous_user_returns_nothing_proposed():
    deps = CoachDeps(context_prompt="", user_id=None)
    result = await propose_symptom(_ctx(deps), label="headache")

    assert "nothing was proposed" in result.lower()
    assert deps.actions == []


async def test_blank_label_returns_error_string_without_raising():
    deps = CoachDeps(context_prompt="", user_id="user-1")
    result = await propose_symptom(_ctx(deps), label="!!!")

    assert "nothing was proposed" in result.lower()
    assert deps.actions == []


async def test_body_region_without_side_defaults_to_center():
    deps = CoachDeps(context_prompt="", user_id="user-1")
    await propose_symptom(_ctx(deps), label="knee pain", body_region=BodyRegion.KNEE)

    assert deps.actions == [
        SymptomProposedAction(
            label="knee pain",
            body_region="knee",
            body_side="center",
        )
    ]


async def test_duration_note_and_body_side_pass_through():
    deps = CoachDeps(context_prompt="", user_id="user-1")
    await propose_symptom(
        _ctx(deps),
        label="migraine",
        severity=7,
        duration_min=90,
        note="started after espresso",
        body_region=BodyRegion.HEAD,
        body_side=BodySide.LEFT,
    )

    assert deps.actions == [
        SymptomProposedAction(
            label="migraine",
            severity=7,
            duration_min=90,
            body_region="head",
            body_side="left",
            note="started after espresso",
        )
    ]


def test_toolset_registers_propose_symptom_and_not_log_symptom():
    assert "propose_symptom" in symptom_tools.symptom_toolset.tools
    assert "log_symptom" not in symptom_tools.symptom_toolset.tools


async def test_extract_symptom_proposal_returns_prefilled_action():
    def respond(_messages: list[ModelMessage], info: AgentInfo) -> ModelResponse:
        tool_name = info.output_tools[0].name
        return ModelResponse(
            parts=[
                ToolCallPart(
                    tool_name,
                    {
                        "label": "Burpy",
                        "severity": 3,
                        "body_region": "abdomen",
                        "note": "after chips for breakfast",
                    },
                )
            ]
        )

    with symptom_tools._symptom_extract_agent.override(model=FunctionModel(respond)):
        proposal = await extract_symptom_proposal(
            "I had chips for breakfast and now I feel a bit burpy"
        )

    assert proposal == SymptomProposedAction(
        label="Burpy",
        severity=3,
        body_region="abdomen",
        body_side="center",
        note="after chips for breakfast",
    )


async def test_extract_symptom_proposal_returns_none_for_blank_or_null_label():
    assert await extract_symptom_proposal("   ") is None

    def respond(_messages: list[ModelMessage], info: AgentInfo) -> ModelResponse:
        tool_name = info.output_tools[0].name
        return ModelResponse(parts=[ToolCallPart(tool_name, {"label": None})])

    with symptom_tools._symptom_extract_agent.override(model=FunctionModel(respond)):
        assert await extract_symptom_proposal("no headache today") is None
