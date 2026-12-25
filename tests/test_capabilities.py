"""Tests for PR-0: capability registry, CoachAction envelope, pool config,
parallel build_context, and per-user timezone support."""

from __future__ import annotations

import asyncio
import logging
import time
import uuid
from datetime import date, datetime
from types import SimpleNamespace
from unittest.mock import AsyncMock, MagicMock, patch
from zoneinfo import ZoneInfo

import pytest
from pydantic import TypeAdapter, ValidationError
from pydantic_ai import RunContext, capture_run_messages
from pydantic_ai.messages import (
    ModelMessage,
    ModelRequest,
    ModelResponse,
    TextPart,
    ToolCallPart,
)
from pydantic_ai.models.function import AgentInfo, FunctionModel
from pydantic_ai.toolsets import FunctionToolset
from sqlalchemy import text as sa_text

from backend.agent import coaching
from backend.agent import context as context_mod
from backend.agent.actions import (
    CoachAction,
    DietSettingAction,
    MemoryRemovedAction,
    MemorySavedAction,
    SymptomLoggedAction,
    SymptomProposedAction,
    serialize_actions,
)
from backend.agent.capabilities import (
    CAPABILITY_REGISTRY,
    Capability,
    CapabilityRegistry,
    CoachDeps,
)
from backend.agent.coaching import CoachingAgent, CoachingResult, QueryParsed
from backend.agent.context import ContextBundle, build_context
from backend.agent.memory import ApplyOutcome, MemoryFact, OpResult
from backend.agent.orchestrator import handle_message
from backend.agent.system_one import RoutingJudgment
from backend.config import get_tunables
from backend.core import nutrition_day as nd
from backend.db.models import UserGoal
from backend.db.redis_client import TodayTotals
from backend.db.session import build_engine_kwargs, dispose_engine, get_session
from tests.conftest import DATABASE_URL_PRESET

USER = "user-1"


# ---------------------------------------------------------------------------
# 1. CoachAction discriminated union & serialization
# ---------------------------------------------------------------------------


def test_coach_action_discriminated_union_and_serialization() -> None:
    adapter = TypeAdapter(CoachAction)
    raw = [
        {"kind": "memory_saved", "fact": "Dislikes mushrooms", "fact_kind": "dislike"},
        {"kind": "memory_removed", "fact": "Dislikes mushrooms"},
        {"kind": "diet_setting_changed", "setting": "vegan", "on": True},
    ]
    parsed = [adapter.validate_python(item) for item in raw]
    assert isinstance(parsed[0], MemorySavedAction)
    assert isinstance(parsed[1], MemoryRemovedAction)
    assert isinstance(parsed[2], DietSettingAction)
    assert serialize_actions(parsed) == raw


def test_symptom_logged_action_union_and_serialization() -> None:
    adapter = TypeAdapter(CoachAction)
    raw = [{"kind": "symptom_logged", "symptom_id": "sym-1", "label": "Headache"}]
    parsed = [adapter.validate_python(item) for item in raw]
    assert isinstance(parsed[0], SymptomLoggedAction)
    assert serialize_actions(parsed) == raw
    with pytest.raises(ValidationError):
        SymptomLoggedAction(
            symptom_id="sym-1",
            label="Headache",
            unexpected="boom",  # type: ignore[call-arg]
        )


def test_symptom_proposed_action_union_and_serialization() -> None:
    adapter = TypeAdapter(CoachAction)
    raw = [
        {
            "kind": "symptom_proposed",
            "label": "Burpy",
            "severity": 3,
            "duration_min": None,
            "body_region": "abdomen",
            "body_side": "center",
            "note": "after chips",
        }
    ]
    parsed = [adapter.validate_python(item) for item in raw]
    assert isinstance(parsed[0], SymptomProposedAction)
    assert serialize_actions(parsed) == raw
    blank = adapter.validate_python({"kind": "symptom_proposed"})
    assert blank == SymptomProposedAction()
    with pytest.raises(ValidationError):
        SymptomProposedAction(label="Headache", unexpected="boom")  # type: ignore[call-arg]
    for bad_kwargs in (
        {"label": "Headache", "severity": 0},
        {"label": "Headache", "severity": 11},
        {"label": "Headache", "duration_min": 0},
        {"label": "Headache", "duration_min": 10081},
        {"label": "Headache", "body_side": "left"},
    ):
        with pytest.raises(ValidationError):
            SymptomProposedAction(**bad_kwargs)


def test_symptoms_capability_resolution_gates() -> None:
    cap = CAPABILITY_REGISTRY.get("symptoms")
    assert cap is not None
    assert cap.domain == "symptoms"
    assert cap.feature_flag == "symptom_logging"
    assert cap.always_attach is False

    features_on = SimpleNamespace(
        features=SimpleNamespace(habits_routines=True, symptom_logging=True)
    )
    features_off = SimpleNamespace(
        features=SimpleNamespace(habits_routines=True, symptom_logging=False)
    )
    with (
        patch("backend.agent.capabilities.profile_active", return_value=False),
        patch("backend.agent.capabilities.get_tunables", return_value=features_on),
    ):
        assert [c.name for c in CAPABILITY_REGISTRY.resolve(USER, ("symptoms",))] == [
            "symptoms"
        ]
        assert CAPABILITY_REGISTRY.resolve(None, ("symptoms",)) == []
        assert CAPABILITY_REGISTRY.resolve(USER, ("nutrition",)) == []

    with (
        patch("backend.agent.capabilities.profile_active", return_value=False),
        patch("backend.agent.capabilities.get_tunables", return_value=features_off),
    ):
        assert CAPABILITY_REGISTRY.resolve(USER, ("symptoms",)) == []


def test_coach_action_forbids_extra_fields() -> None:
    with pytest.raises(ValidationError):
        MemorySavedAction(
            fact="Dislikes okra",
            fact_kind="dislike",
            unexpected="boom",  # type: ignore[call-arg]
        )


# ---------------------------------------------------------------------------
# 2. CapabilityRegistry lookup & selective domain loading
# ---------------------------------------------------------------------------


def test_default_registry_contains_memory_capability() -> None:
    memory_cap = CAPABILITY_REGISTRY.get("memory")
    assert memory_cap is not None
    assert memory_cap.domain == "memory"
    assert memory_cap.always_attach is True
    assert memory_cap.feature_flag is None


def test_registry_rejects_duplicate_names() -> None:
    reg = CapabilityRegistry()
    cap = Capability(
        name="demo",
        domain="habits",
        feature_flag=None,
        toolset=FunctionToolset(),
        prompt_rules="rules",
    )
    reg.register(cap)
    with pytest.raises(ValueError, match="already registered"):
        reg.register(cap)


def test_registry_resolves_selective_domains_and_feature_flags() -> None:
    reg = CapabilityRegistry()
    always_cap = Capability(
        name="memory",
        domain="memory",
        feature_flag=None,
        toolset=FunctionToolset(),
        prompt_rules="MEMORY RULES",
        always_attach=True,
        is_enabled=lambda uid: uid == USER,
    )
    habits_cap = Capability(
        name="habits",
        domain="habits",
        feature_flag="habits_routines",
        toolset=FunctionToolset(),
        prompt_rules="HABIT RULES",
        always_attach=False,
        is_enabled=lambda uid: uid is not None,
    )
    reg.register(always_cap)
    reg.register(habits_cap)

    fake_tunables_on = SimpleNamespace(features=SimpleNamespace(habits_routines=True))
    fake_tunables_off = SimpleNamespace(features=SimpleNamespace(habits_routines=False))

    with patch(
        "backend.agent.capabilities.get_tunables", return_value=fake_tunables_on
    ):
        # Ordinary nutrition turn: only always_attach capabilities attach.
        assert [c.name for c in reg.resolve(USER, domains=[])] == ["memory"]
        # Habits turn: both attach.
        assert [c.name for c in reg.resolve(USER, domains=["habits"])] == [
            "memory",
            "habits",
        ]
        # Different user without memory enabled still gets habits when requested.
        assert [c.name for c in reg.resolve("other-user", domains=["habits"])] == [
            "habits"
        ]
        # Anonymous user gets nothing.
        assert reg.resolve(None, domains=["habits", "memory"]) == []

    with patch(
        "backend.agent.capabilities.get_tunables", return_value=fake_tunables_off
    ):
        assert [c.name for c in reg.resolve(USER, domains=["habits"])] == ["memory"]


# ---------------------------------------------------------------------------
# 3. Coaching + memory_tools + orchestrator CoachAction integration
# ---------------------------------------------------------------------------


def _apply_mock(applied: bool = True, reason: str = "") -> AsyncMock:
    async def fake(_user_id, ops, _actor):
        return ApplyOutcome(
            results=[OpResult(op=ops[0], applied=applied, reason=reason)]
        )

    return AsyncMock(side_effect=fake)


async def test_memory_tools_append_typed_actions_on_success_only() -> None:
    calls = 0

    def respond(_messages: list[ModelMessage], _info: AgentInfo) -> ModelResponse:
        nonlocal calls
        calls += 1
        if calls == 1:
            return ModelResponse(
                parts=[
                    ToolCallPart(
                        "remember",
                        {"fact": "Allergic to shellfish", "kind": "restriction"},
                    ),
                    ToolCallPart("set_diet", {"setting": "Gluten-Free", "on": True}),
                ]
            )
        return ModelResponse(parts=[TextPart("Saved your allergy and diet setting.")])

    actions: list[CoachAction] = []
    with (
        patch("backend.agent.capabilities.profile_active", return_value=True),
        patch("backend.agent.memory_tools.apply_ops", _apply_mock(applied=True)),
        coaching._response_agent.override(model=FunctionModel(respond)),
    ):
        reply = await coaching.generate_response(
            "remember I'm allergic to shellfish and gluten free",
            {},
            user_id=USER,
            actions=actions,
        )

    assert reply == "Saved your allergy and diet setting."
    assert actions == [
        MemorySavedAction(fact="Allergic to shellfish", fact_kind="restriction"),
        DietSettingAction(setting="gluten_free", on=True),
    ]


async def test_memory_tools_emit_no_action_when_rejected_or_unchanged() -> None:
    calls = 0

    def respond(_messages: list[ModelMessage], _info: AgentInfo) -> ModelResponse:
        nonlocal calls
        calls += 1
        if calls == 1:
            return ModelResponse(
                parts=[ToolCallPart("set_diet", {"setting": "vegan", "on": False})]
            )
        return ModelResponse(parts=[TextPart("Already off.")])

    actions: list[CoachAction] = []
    with (
        patch("backend.agent.capabilities.profile_active", return_value=True),
        patch(
            "backend.agent.memory_tools.apply_ops",
            _apply_mock(applied=True, reason="no change"),
        ),
        coaching._response_agent.override(model=FunctionModel(respond)),
    ):
        await coaching.generate_response(
            "turn off vegan", {}, user_id=USER, actions=actions
        )

    assert actions == []


async def test_selective_domain_capability_loads_tools_rules_and_context() -> None:
    dummy_toolset: FunctionToolset[CoachDeps] = FunctionToolset()

    @dummy_toolset.tool
    async def check_habit(ctx: RunContext[CoachDeps], title: str) -> str:
        return f"checked {title} for {ctx.deps.user_id}"

    async def provide_habit_ctx(_user_id: str) -> str:
        return "Active habits today: Drink water (done), Walk (pending)."

    reg = CapabilityRegistry()
    reg.register(
        Capability(
            name="habits",
            domain="habits",
            feature_flag=None,
            toolset=dummy_toolset,
            prompt_rules="<habit_rules>Keep habit replies brief.</habit_rules>",
            always_attach=False,
            is_enabled=lambda uid: uid is not None,
            context_provider=provide_habit_ctx,
        )
    )

    seen_tools: list[list[str]] = []

    def respond(_messages: list[ModelMessage], info: AgentInfo) -> ModelResponse:
        seen_tools.append([t.name for t in info.function_tools])
        return ModelResponse(parts=[TextPart("Done.")])

    with (
        patch("backend.agent.coaching.CAPABILITY_REGISTRY", reg),
        patch(
            "backend.agent.coaching.get_coaching_history",
            new_callable=AsyncMock,
            return_value=[],
        ),
        patch(
            "backend.agent.coaching.build_context",
            new_callable=AsyncMock,
            return_value=ContextBundle(today_totals=TodayTotals()),
        ),
        patch(
            "backend.agent.coaching.get_today_totals",
            new_callable=AsyncMock,
            return_value=TodayTotals(),
        ),
        coaching._response_agent.override(model=FunctionModel(respond)),
    ):
        # Ordinary nutrition query: habits domain absent -> zero habit tools or context.
        with (
            patch(
                "backend.agent.coaching.parse_query",
                new_callable=AsyncMock,
                return_value=QueryParsed(time_range="today", domains=[]),
            ),
            capture_run_messages() as nutrition_msgs,
        ):
            await CoachingAgent().handle(USER, "how many calories today?")

        assert seen_tools[-1] == []
        first_nutrition = next(m for m in nutrition_msgs if isinstance(m, ModelRequest))
        assert "<habit_rules>" not in (first_nutrition.instructions or "")
        assert "Active habits today" not in (first_nutrition.instructions or "")

        # Habits query: habits domain present -> toolset, rules, and context attach.
        with (
            patch(
                "backend.agent.coaching.parse_query",
                new_callable=AsyncMock,
                return_value=QueryParsed(time_range="today", domains=["habits"]),
            ),
            capture_run_messages() as habit_msgs,
        ):
            await CoachingAgent().handle(USER, "how are my habits today?")

        assert seen_tools[-1] == ["check_habit"]
        first_habit = next(m for m in habit_msgs if isinstance(m, ModelRequest))
        assert "<habit_rules>" in (first_habit.instructions or "")
        assert "Active habits today: Drink water" in (first_habit.instructions or "")


async def test_coaching_handle_merges_forced_domains_for_symptoms() -> None:
    seen_tools: list[list[str]] = []

    def respond(_messages: list[ModelMessage], info: AgentInfo) -> ModelResponse:
        seen_tools.append([t.name for t in info.function_tools])
        return ModelResponse(parts=[TextPart("Would you like to log that below?")])

    features_on = SimpleNamespace(
        features=SimpleNamespace(habits_routines=True, symptom_logging=True)
    )
    with (
        patch("backend.agent.capabilities.profile_active", return_value=False),
        patch("backend.agent.capabilities.get_tunables", return_value=features_on),
        patch(
            "backend.agent.coaching.get_coaching_history",
            new_callable=AsyncMock,
            return_value=[],
        ),
        patch(
            "backend.agent.coaching.build_context",
            new_callable=AsyncMock,
            return_value=ContextBundle(today_totals=TodayTotals()),
        ),
        patch(
            "backend.agent.coaching.get_today_totals",
            new_callable=AsyncMock,
            return_value=TodayTotals(),
        ),
        patch(
            "backend.agent.coaching.parse_query",
            new_callable=AsyncMock,
            return_value=QueryParsed(time_range="today", domains=[]),
        ),
        coaching._response_agent.override(model=FunctionModel(respond)),
        capture_run_messages() as msgs,
    ):
        result = await CoachingAgent().handle(
            USER, "my head is killing me", forced_domains=("symptoms",)
        )

    assert result.parsed.domains == ["symptoms"]
    assert seen_tools[-1] == ["propose_symptom"]
    first_req = next(m for m in msgs if isinstance(m, ModelRequest))
    assert "<symptoms_rules>" in (first_req.instructions or "")


async def test_orchestrator_emits_serialized_actions_when_present() -> None:
    graph = MagicMock()
    graph.aget_state = AsyncMock(return_value=MagicMock(next=()))
    judgment = RoutingJudgment(
        intent="coaching",
        certainty=0.99,
        raw_choice="coaching",
        reports_food=0.01,
        needs_guidance=0.1,
        latency_ms=100.0,
        model="glide",
        input_tokens=100,
    )
    coaching_result = CoachingResult(
        message="Noted, no mushrooms.",
        parsed=QueryParsed(time_range="today", domains=["memory"]),
        actions=[MemorySavedAction(fact="Dislikes mushrooms", fact_kind="dislike")],
    )

    with (
        patch("backend.agent.orchestrator.build_graph", return_value=graph),
        patch(
            "backend.agent.orchestrator.judge_message",
            new=AsyncMock(return_value=(judgment, None)),
        ),
        patch(
            "backend.agent.orchestrator.consume_llm_credit",
            new=AsyncMock(return_value=True),
        ),
        patch(
            "backend.agent.orchestrator._coaching_agent.handle",
            new_callable=AsyncMock,
            return_value=coaching_result,
        ),
        patch(
            "backend.agent.orchestrator.save_coaching_response",
            new_callable=AsyncMock,
            return_value="resp-1",
        ),
        patch(
            "backend.agent.orchestrator.append_coaching_turns",
            new_callable=AsyncMock,
        ),
        patch("backend.agent.orchestrator.extract_and_store_facts"),
    ):
        response = await handle_message(
            USER, "remember I hate mushrooms", "thread-1", None
        )

    assert response["actions"] == [
        {"kind": "memory_saved", "fact": "Dislikes mushrooms", "fact_kind": "dislike"}
    ]
    assert response["response_id"] == "resp-1"


async def test_orchestrator_emits_symptom_logged_action_without_bespoke_field() -> None:
    graph = MagicMock()
    graph.aget_state = AsyncMock(return_value=MagicMock(next=()))
    judgment = RoutingJudgment(
        intent="coaching",
        certainty=0.99,
        raw_choice="coaching",
        reports_food=0.01,
        needs_guidance=0.1,
        latency_ms=100.0,
        model="glide",
        input_tokens=100,
    )
    coaching_result = CoachingResult(
        message="Logged your headache. Try some water and rest.",
        parsed=QueryParsed(time_range="today", domains=["symptoms"]),
        actions=[SymptomLoggedAction(symptom_id="sym-9", label="headache")],
    )

    with (
        patch("backend.agent.orchestrator.build_graph", return_value=graph),
        patch(
            "backend.agent.orchestrator.judge_message",
            new=AsyncMock(return_value=(judgment, None)),
        ),
        patch(
            "backend.agent.orchestrator.consume_llm_credit",
            new=AsyncMock(return_value=True),
        ),
        patch(
            "backend.agent.orchestrator._coaching_agent.handle",
            new_callable=AsyncMock,
            return_value=coaching_result,
        ),
        patch(
            "backend.agent.orchestrator.save_coaching_response",
            new_callable=AsyncMock,
            return_value="resp-2",
        ),
        patch(
            "backend.agent.orchestrator.append_coaching_turns",
            new_callable=AsyncMock,
        ),
        patch("backend.agent.orchestrator.extract_and_store_facts"),
    ):
        response = await handle_message(USER, "my head is killing me", "thread-2", None)

    assert response["actions"] == [
        {"kind": "symptom_logged", "symptom_id": "sym-9", "label": "headache"}
    ]
    assert "logged_symptom" not in response


# ---------------------------------------------------------------------------
# 4. Parallel build_context()
# ---------------------------------------------------------------------------


async def test_build_context_runs_independent_io_in_parallel() -> None:
    delay_s = 0.15

    async def slow_today(_uid: str) -> TodayTotals:
        await asyncio.sleep(delay_s)
        return TodayTotals(kcal=500, protein_g=40, fiber_g=8, n_meals=1)

    async def slow_profile(_uid: str) -> list[MemoryFact]:
        await asyncio.sleep(delay_s)
        return [MemoryFact(id="1", fact="Likes oats", kind="like", source="stated")]

    async def slow_staples(_uid: str) -> dict[str, list[str]]:
        await asyncio.sleep(delay_s)
        return {"breakfast": ["Oats"]}

    session = MagicMock()

    async def slow_get(_model, _uid):
        await asyncio.sleep(delay_s)
        return None

    exec_result = MagicMock()
    exec_result.scalars.return_value.first.return_value = None
    session.get = AsyncMock(side_effect=slow_get)
    session.execute = AsyncMock(return_value=exec_result)
    session.__aenter__ = AsyncMock(return_value=session)
    session.__aexit__ = AsyncMock(return_value=False)
    session_factory = MagicMock(return_value=session)

    with (
        patch("backend.agent.context.get_today_totals", side_effect=slow_today),
        patch("backend.agent.context.get_session", return_value=session_factory),
        patch("backend.agent.context.profile_active", return_value=True),
        patch("backend.agent.context.load_profile", side_effect=slow_profile),
        patch("backend.agent.context.fetch_staples", side_effect=slow_staples),
    ):
        start = time.perf_counter()
        ctx = await build_context(USER, user_message="how am I doing?")
        elapsed = time.perf_counter() - start

    # 4 independent sleeps of 0.15s = 0.60s if serial; parallel should stay ~0.15s.
    assert elapsed < 0.35, f"build_context ran serially ({elapsed:.2f}s)"
    assert ctx.today_totals.kcal == 500
    assert len(ctx.profile) == 1
    assert ctx.staples == {"breakfast": ["Oats"]}


# ---------------------------------------------------------------------------
# 5. Per-user IANA timezone support in nutrition_day
# ---------------------------------------------------------------------------


def test_resolve_timezone_valid_and_invalid_fallback(
    caplog: pytest.LogCaptureFixture,
) -> None:
    assert nd.resolve_timezone(None) == nd._DAY_TZ
    assert nd.resolve_timezone("   ") == nd._DAY_TZ
    assert nd.resolve_timezone("America/New_York") == ZoneInfo("America/New_York")
    assert nd.resolve_timezone(ZoneInfo("Asia/Tokyo")) == ZoneInfo("Asia/Tokyo")

    with caplog.at_level(logging.WARNING, logger="backend.core.nutrition_day"):
        assert nd.resolve_timezone("Mars/Olympus_Mons") == nd._DAY_TZ
        assert nd.resolve_timezone("../etc/passwd") == nd._DAY_TZ
    assert "Invalid timezone" in caplog.text


def test_nutrition_today_and_bounds_respect_user_timezone() -> None:
    # 2026-06-15 03:30 UTC:
    # - In America/New_York (UTC-4): 2026-06-14 23:30 -> 2026-06-14
    # - In Asia/Tokyo (UTC+9):       2026-06-15 12:30 -> 2026-06-15
    instant = datetime(2026, 6, 15, 3, 30, tzinfo=ZoneInfo("UTC"))
    assert nd.nutrition_today(instant, tz="America/New_York") == date(2026, 6, 14)
    assert nd.nutrition_today(instant, tz="Asia/Tokyo") == date(2026, 6, 15)

    ny_start, ny_end = nd.current_day_bounds(instant, tz="America/New_York")
    assert ny_start <= instant < ny_end
    assert nd.nutrition_today(ny_start, tz="America/New_York") == date(2026, 6, 14)
    assert nd.nutrition_today(ny_end, tz="America/New_York") == date(2026, 6, 15)

    assert nd.sql_day_params(tz="Asia/Tokyo") == {
        "day_tz": "Asia/Tokyo",
        "day_reset_h": nd._DAY_RESET_HOUR,
    }
    assert nd.sql_day_params(tz="Invalid/Zone") == {
        "day_tz": get_tunables().day.timezone,
        "day_reset_h": nd._DAY_RESET_HOUR,
    }


# ---------------------------------------------------------------------------
# 6. DB pool configuration & Supavisor transaction-pool detection
# ---------------------------------------------------------------------------


def test_build_engine_kwargs_supavisor_port_and_env_flag(
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    monkeypatch.delenv("DB_DISABLE_STATEMENT_CACHE", raising=False)
    db_cfg = get_tunables().database

    direct = build_engine_kwargs(
        "postgresql+asyncpg://user:pass@db.example.com:5432/postgres"
    )
    assert direct == {
        "pool_pre_ping": True,
        "pool_size": db_cfg.pool_size,
        "max_overflow": db_cfg.max_overflow,
        "pool_recycle": db_cfg.pool_recycle,
        "pool_timeout": db_cfg.pool_timeout,
    }

    supavisor = build_engine_kwargs(
        "postgresql+asyncpg://user:pass@aws-0-eu-central-1.pooler.supabase.com:6543/postgres"
    )
    assert supavisor["connect_args"] == {"statement_cache_size": 0}
    assert supavisor["pool_pre_ping"] is True

    monkeypatch.setenv("DB_DISABLE_STATEMENT_CACHE", "1")
    forced = build_engine_kwargs("postgresql+asyncpg://user:pass@127.0.0.1:5411/testdb")
    assert forced["connect_args"] == {"statement_cache_size": 0}


@pytest.mark.skipif(
    not DATABASE_URL_PRESET,
    reason="DATABASE_URL not set; skipping live Postgres pool & timezone check",
)
async def test_live_pool_50_concurrent_coroutines_and_user_timezone_column() -> None:
    await dispose_engine()
    try:
        session_factory = get_session()

        async def ping(i: int) -> int:
            async with session_factory() as session:
                res = await session.execute(sa_text("SELECT CAST(:i AS int)"), {"i": i})
                return int(res.scalar_one())

        results = await asyncio.gather(*(ping(i) for i in range(50)))
        assert results == list(range(50))

        uid = str(uuid.uuid4())
        async with session_factory() as session:
            session.add(
                UserGoal(
                    user_id=uid,
                    kcal_goal=2000.0,
                    protein_goal=140.0,
                    fiber_goal=30.0,
                    dietary_prefs={},
                    timezone="America/New_York",
                    streak_days=0,
                )
            )
            await session.commit()

        async with session_factory() as session:
            row = await session.get(UserGoal, uid)
            assert row is not None
            assert row.timezone == "America/New_York"
            await session.delete(row)
            await session.commit()
    finally:
        await dispose_engine()


async def test_micronutrient_short_circuit_skipped_for_non_nutrition_domains() -> None:
    """Habit turns mentioning a nutrient like water must reach the response agent."""

    def respond(_messages: list[ModelMessage], _info: AgentInfo) -> ModelResponse:
        return ModelResponse(parts=[TextPart("Saved your daily water habit.")])

    with (
        patch(
            "backend.agent.coaching.get_coaching_history",
            new_callable=AsyncMock,
            return_value=[],
        ),
        patch(
            "backend.agent.coaching.build_context",
            new_callable=AsyncMock,
            return_value=ContextBundle(today_totals=TodayTotals()),
        ),
        patch(
            "backend.agent.coaching.get_micronutrients_for_range",
            new_callable=AsyncMock,
            return_value={},
        ),
        coaching._response_agent.override(model=FunctionModel(respond)),
    ):
        with patch(
            "backend.agent.coaching.parse_query",
            new_callable=AsyncMock,
            return_value=QueryParsed(
                time_range="today",
                nutrients=["water_g"],
                domains=["habits"],
            ),
        ):
            habit_res = await CoachingAgent().handle(
                USER, "I want to start drinking water everyday"
            )
        assert habit_res.message == "Saved your daily water habit."

        with patch(
            "backend.agent.coaching.parse_query",
            new_callable=AsyncMock,
            return_value=QueryParsed(
                time_range="today",
                nutrients=["water_g"],
                domains=["nutrition"],
            ),
        ):
            nutrition_res = await CoachingAgent().handle(
                USER, "how much water did I drink today?"
            )
        assert "don't have data on water" in nutrition_res.message


# ---------------------------------------------------------------------------
# 7. Hot-path efficiency: single UserGoal & TodayTotals lookup + cached clients
# ---------------------------------------------------------------------------


@pytest.mark.parametrize("has_goal_row", [True, False])
async def test_coaching_turn_reads_user_goal_and_today_totals_at_most_once(
    has_goal_row: bool,
) -> None:
    """A full coaching turn with include_goals + needs_guidance queries UserGoal
    and get_today_totals at most once (down from 3 and 2 respectively)."""
    goal_row = (
        UserGoal(
            user_id=USER,
            kcal_goal=2000.0,
            protein_goal=140.0,
            fiber_goal=30.0,
            dietary_prefs={"vegan": True},
            conditions=["prediabetes"],
            streak_days=4,
        )
        if has_goal_row
        else None
    )

    user_goal_lookups = 0
    today_totals_lookups = 0

    async def counting_get(model, uid):
        nonlocal user_goal_lookups
        if model is UserGoal:
            user_goal_lookups += 1
            return goal_row
        return None

    async def counting_today_totals(_uid: str) -> TodayTotals:
        nonlocal today_totals_lookups
        today_totals_lookups += 1
        return TodayTotals(kcal=900.0, protein_g=60.0, fiber_g=12.0, n_meals=2)

    session = MagicMock()
    session.get = AsyncMock(side_effect=counting_get)
    exec_result = MagicMock()
    exec_result.scalars.return_value.first.return_value = None
    session.execute = AsyncMock(return_value=exec_result)
    session.__aenter__ = AsyncMock(return_value=session)
    session.__aexit__ = AsyncMock(return_value=False)
    session_factory = MagicMock(return_value=session)

    parsed = QueryParsed(
        time_range="today",
        nutrients=[],
        include_goals=True,
        needs_guidance=True,
    )

    with (
        patch("backend.agent.context.get_session", return_value=session_factory),
        patch("backend.agent.coaching.get_session", return_value=session_factory),
        patch(
            "backend.agent.context.get_today_totals", side_effect=counting_today_totals
        ),
        patch(
            "backend.agent.coaching.get_today_totals", side_effect=counting_today_totals
        ),
        patch("backend.agent.context.profile_active", return_value=True),
        patch(
            "backend.agent.context.load_profile",
            new_callable=AsyncMock,
            return_value=[],
        ),
        patch(
            "backend.agent.context.fetch_staples",
            new_callable=AsyncMock,
            return_value={},
        ),
        patch(
            "backend.agent.coaching.get_coaching_history",
            new_callable=AsyncMock,
            return_value=[],
        ),
        patch(
            "backend.agent.coaching.parse_query",
            new_callable=AsyncMock,
            return_value=parsed,
        ),
        patch(
            "backend.agent.coaching.retrieve",
            new_callable=AsyncMock,
            return_value=[],
        ) as retrieve_mock,
        patch(
            "backend.agent.coaching.generate_response",
            new_callable=AsyncMock,
            return_value="Here is your guidance.",
        ) as gen_mock,
    ):
        result = await CoachingAgent().handle(
            USER, "is sugar ok and what should I eat to hit my goals?"
        )

    assert result.message == "Here is your guidance."
    assert user_goal_lookups == 1, (
        f"expected 1 UserGoal lookup, got {user_goal_lookups}"
    )
    assert today_totals_lookups == 1, (
        f"expected 1 today_totals lookup, got {today_totals_lookups}"
    )

    expected_conditions = ["prediabetes"] if has_goal_row else []
    retrieve_mock.assert_awaited_once_with(
        "is sugar ok and what should I eat to hit my goals?", expected_conditions
    )

    _, data = gen_mock.await_args.args
    assert data["today_totals"]["kcal"] == 900.0
    if has_goal_row:
        assert data["goals"] == {
            "kcal_goal": 2000.0,
            "protein_goal": 140.0,
            "fiber_goal": 30.0,
            "dietary_prefs": {"vegan": True},
        }
    else:
        assert "goals" not in data


async def test_get_session_caches_factory_identity_and_clears_on_dispose(
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    monkeypatch.setenv(
        "DATABASE_URL", "postgresql+asyncpg://user:pass@127.0.0.1:5411/testdb"
    )
    await dispose_engine()
    try:
        first = get_session()
        second = get_session()
        assert first is second

        await dispose_engine()
        third = get_session()
        fourth = get_session()
        assert third is fourth
        assert third is not first
    finally:
        await dispose_engine()


async def test_embeddings_client_is_cached_per_api_key(
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    context_mod._embeddings_client.cache_clear()
    created: list[MagicMock] = []

    def fake_embeddings(**_kwargs):
        client = MagicMock()
        client.aembed_query = AsyncMock(return_value=[0.5] * 4)
        created.append(client)
        return client

    try:
        with patch.object(
            context_mod, "GoogleGenerativeAIEmbeddings", side_effect=fake_embeddings
        ):
            monkeypatch.setenv("GOOGLE_API_KEY", "key-a")
            await context_mod._embed_query("first")
            await context_mod._embed_query("second")
            assert len(created) == 1

            monkeypatch.setenv("GOOGLE_API_KEY", "key-b")
            await context_mod._embed_query("third")
            assert len(created) == 2
    finally:
        context_mod._embeddings_client.cache_clear()
