"""Unit and live-Postgres tests for PR-3: habits capability and routine_toolset."""

from __future__ import annotations

import uuid
from collections.abc import AsyncIterator
from datetime import date, time
from types import SimpleNamespace
from unittest.mock import AsyncMock, patch

import pytest
import pytest_asyncio
from pydantic import TypeAdapter, ValidationError
from pydantic_ai import capture_run_messages
from pydantic_ai.messages import (
    ModelMessage,
    ModelRequest,
    ModelResponse,
    TextPart,
    ToolCallPart,
)
from pydantic_ai.models.function import AgentInfo, FunctionModel
from pydantic_ai.models.test import TestModel
from sqlalchemy import event, func, select, text

from backend.agent import coaching
from backend.agent.actions import (
    CoachAction,
    HabitArchivedAction,
    HabitLoggedAction,
    RoutineHabitItem,
    RoutineSavedAction,
    serialize_actions,
)
from backend.agent.capabilities import CAPABILITY_REGISTRY
from backend.agent.coaching import CoachingAgent, QueryParsed
from backend.agent.context import ContextBundle
from backend.agent.routine_tools import (
    MAX_BATCH_HABITS,
    HabitDraft,
    archive_habit_for_user,
    fetch_routines_for_user,
    get_habits_context,
    log_habit_for_user,
    normalize_habit_title,
    routine_toolset,
    save_routine_plan_for_user,
)
from backend.config import get_tunables
from backend.db import redis_client
from backend.db.models import Habit, HabitLog, Routine, UserGoal
from backend.db.redis_client import TodayTotals
from backend.db.session import dispose_engine, get_session
from tests.conftest import DATABASE_URL_PRESET
from tests.test_context_budget import (
    _CHARS_PER_TOKEN,
    _full_context_prompt,
    _full_data,
    _full_history,
    _full_passages,
    _message_chars,
)

_SKIP_DB = pytest.mark.skipif(
    not DATABASE_URL_PRESET,
    reason="DATABASE_URL not set; skipping live Postgres routine tool tests",
)


@pytest_asyncio.fixture
async def db_user() -> AsyncIterator[str]:
    """Create an isolated UserGoal row and clean it up via CASCADE on teardown."""
    await dispose_engine()
    user_id = str(uuid.uuid4())
    session_factory = get_session()
    async with session_factory() as session:
        session.add(UserGoal(user_id=user_id, timezone="UTC"))
        await session.commit()
    try:
        yield user_id
    finally:
        async with session_factory() as session:
            await session.execute(
                text("DELETE FROM user_goal WHERE user_id = :uid"),
                {"uid": user_id},
            )
            await session.commit()
        await dispose_engine()
        if redis_client._redis_pool is not None:
            await redis_client._redis_pool.aclose()
            redis_client._redis_pool = None


# ---------------------------------------------------------------------------
# 1. CoachAction habit union, normalization, and capability resolution
# ---------------------------------------------------------------------------


def test_habit_actions_discriminated_union_and_forbid_extra() -> None:
    adapter = TypeAdapter(CoachAction)
    raw = [
        {
            "kind": "routine_saved",
            "routine_name": "Morning routine",
            "habits": [
                {
                    "habit_id": "h-1",
                    "title": "Morning water",
                    "schedule_label": "Daily · 07:00",
                    "entry_kind": "habit",
                    "category": "hydration",
                }
            ],
        },
        {
            "kind": "habit_logged",
            "habit_id": "h-1",
            "title": "Morning water",
            "log_date": "2026-12-14",
            "status": "done",
        },
        {
            "kind": "habit_archived",
            "habit_id": "h-1",
            "title": "Morning water",
        },
    ]
    parsed = [adapter.validate_python(item) for item in raw]
    assert isinstance(parsed[0], RoutineSavedAction)
    assert isinstance(parsed[1], HabitLoggedAction)
    assert isinstance(parsed[2], HabitArchivedAction)
    assert serialize_actions(parsed) == raw

    with pytest.raises(ValidationError):
        RoutineHabitItem(
            habit_id="h-1",
            title="Water",
            schedule_label="Daily",
            entry_kind="habit",
            category="hydration",
            extra_field="nope",  # type: ignore[call-arg]
        )


def test_normalize_habit_title() -> None:
    assert normalize_habit_title("  Morning   Water! ") == "morning water"
    assert normalize_habit_title("Evening walk.") == "evening walk"


def test_habits_capability_registered_and_selectively_resolved() -> None:
    cap = CAPABILITY_REGISTRY.get("habits")
    assert cap is not None
    assert cap.domain == "habits"
    assert cap.feature_flag == "habits_routines"
    assert cap.always_attach is False
    assert cap.toolset is routine_toolset
    assert cap.context_provider is get_habits_context
    assert "<habits_rules>" in cap.prompt_rules

    with patch("backend.agent.capabilities.profile_active", return_value=False):
        # Ordinary nutrition query: habits does NOT attach.
        assert CAPABILITY_REGISTRY.resolve("user-1", domains=[]) == []
        assert CAPABILITY_REGISTRY.resolve("user-1", domains=["nutrition"]) == []

        # Habits domain query: habits attaches.
        attached = CAPABILITY_REGISTRY.resolve("user-1", domains=["habits"])
        assert [c.name for c in attached] == ["habits"]

        # Anonymous user: never attaches.
        assert CAPABILITY_REGISTRY.resolve(None, domains=["habits"]) == []

        # Feature flag off: disabled even when habits domain is tagged.
        fake_off = SimpleNamespace(features=SimpleNamespace(habits_routines=False))
        with patch("backend.agent.capabilities.get_tunables", return_value=fake_off):
            assert CAPABILITY_REGISTRY.resolve("user-1", domains=["habits"]) == []


async def test_coaching_agent_selective_loading_and_zero_overhead_on_nutrition() -> (
    None
):
    seen_tools: list[list[str]] = []

    def respond(_messages: list[ModelMessage], info: AgentInfo) -> ModelResponse:
        seen_tools.append(sorted(t.name for t in info.function_tools))
        return ModelResponse(parts=[TextPart("Got it.")])

    with (
        patch("backend.agent.capabilities.profile_active", return_value=False),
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
            "backend.agent.routine_tools.get_today_routine_summary",
            new_callable=AsyncMock,
            return_value="Today's habits (1/2 done): Done: Water. Remaining: Walk.",
        ),
        coaching._response_agent.override(model=FunctionModel(respond)),
    ):
        # 1. Ordinary nutrition turn -> zero habit tools, rules, or summary.
        with (
            patch(
                "backend.agent.coaching.parse_query",
                new_callable=AsyncMock,
                return_value=QueryParsed(time_range="today", domains=["nutrition"]),
            ),
            capture_run_messages() as nutrition_msgs,
        ):
            await CoachingAgent().handle("user-1", "how much protein today?")

        assert seen_tools[-1] == []
        req_nutrition = next(m for m in nutrition_msgs if isinstance(m, ModelRequest))
        assert "<habits_rules>" not in (req_nutrition.instructions or "")
        assert "Today's habits" not in (req_nutrition.instructions or "")

        # 2. Habits turn -> all 4 routine tools + rules + cached summary attach.
        with (
            patch(
                "backend.agent.coaching.parse_query",
                new_callable=AsyncMock,
                return_value=QueryParsed(time_range="today", domains=["habits"]),
            ),
            capture_run_messages() as habit_msgs,
        ):
            await CoachingAgent().handle("user-1", "show my habits today")

        assert seen_tools[-1] == [
            "archive_habit",
            "get_routines",
            "log_habit_completion",
            "save_routine_plan",
        ]
        req_habit = next(m for m in habit_msgs if isinstance(m, ModelRequest))
        assert "<habits_rules>" in (req_habit.instructions or "")
        assert "Today's habits (1/2 done)" in (req_habit.instructions or "")


async def test_context_budget_still_fits_with_habits_capability_and_summary() -> None:
    tunables = get_tunables()
    message = "m" * tunables.token_limits.max_user_input_chars
    habits_summary = "h" * 250
    full_ctx = _full_context_prompt() + "\n\n" + habits_summary

    with (
        patch("backend.agent.capabilities.profile_active", return_value=True),
        coaching._response_agent.override(model=TestModel(call_tools=[])),
        capture_run_messages() as msgs,
    ):
        await coaching.generate_response(
            message,
            _full_data(),
            context_prompt=full_ctx,
            history=_full_history(),
            passages=_full_passages(),
            user_id="user-1",
            domains=["habits"],
        )

    first_request = next(
        i
        for i, m in enumerate(msgs)
        if isinstance(m, ModelRequest) and m.instructions is not None
    )
    sent = msgs[: first_request + 1]
    tokens = sum(_message_chars(m) for m in sent) / _CHARS_PER_TOKEN
    assert tokens <= tunables.token_limits.coaching_max_input_tokens, (
        f"worst-case habits+profile input is ~{tokens:.0f} tokens, over "
        f"{tunables.token_limits.coaching_max_input_tokens} budget"
    )


# ---------------------------------------------------------------------------
# 2. Validation edge cases (no DB writes)
# ---------------------------------------------------------------------------


async def test_save_routine_plan_validation_rejects_bad_batches() -> None:
    msg_empty, act_empty = await save_routine_plan_for_user("user-1", [])
    assert "Nothing saved" in msg_empty
    assert act_empty is None

    too_many = [HabitDraft(title=f"Habit {i}") for i in range(MAX_BATCH_HABITS + 1)]
    msg_many, act_many = await save_routine_plan_for_user("user-1", too_many)
    assert "at most 15" in msg_many
    assert act_many is None

    msg_bad_sched, act_bad_sched = await save_routine_plan_for_user(
        "user-1",
        [HabitDraft(title="Walk", schedule_kind="every_n_days")],
    )
    assert "invalid schedule" in msg_bad_sched
    assert act_bad_sched is None

    msg_bad_time, act_bad_time = await save_routine_plan_for_user(
        "user-1",
        [HabitDraft(title="Water", schedule_kind="daily", scheduled_time="not-a-time")],
    )
    assert "invalid schedule" in msg_bad_time
    assert act_bad_time is None


# ---------------------------------------------------------------------------
# 3. Live Postgres + Redis integration tests
# ---------------------------------------------------------------------------


@_SKIP_DB
async def test_batch_save_all_seven_recurrence_kinds_and_emits_action(
    db_user: str,
) -> None:
    drafts = [
        HabitDraft(
            title="Morning water",
            schedule_kind="daily",
            category="hydration",
            scheduled_time="07:00",
        ),
        HabitDraft(
            title="Desk stretch",
            schedule_kind="weekdays",
            category="movement",
            scheduled_time="11:30",
        ),
        HabitDraft(
            title="Evening walk",
            schedule_kind="every_n_days",
            interval_days=2,
            category="movement",
        ),
        HabitDraft(
            title="Strength training",
            schedule_kind="custom_days",
            days_of_week=[1, 3, 5],
            category="movement",
        ),
        HabitDraft(
            title="Cardio workout",
            schedule_kind="weekly_target",
            target_per_period=3,
            category="movement",
        ),
        HabitDraft(
            title="Review nutrition goals",
            schedule_kind="monthly",
            day_of_month=1,
            category="nutrition",
        ),
        HabitDraft(
            title="Buy groceries",
            schedule_kind="once",
            entry_kind="daily_plan",
            scheduled_date="2026-12-15",
            scheduled_time="18:00",
            category="nutrition",
        ),
    ]

    message, action = await save_routine_plan_for_user(
        db_user, drafts, routine_name="Core routine"
    )
    assert "created 7" in message
    assert isinstance(action, RoutineSavedAction)
    assert action.routine_name == "Core routine"
    assert len(action.habits) == 7

    by_title = {item.title: item for item in action.habits}
    assert by_title["Morning water"].schedule_label == "Daily · 07:00"
    assert by_title["Morning water"].entry_kind == "habit"
    assert by_title["Desk stretch"].schedule_label == "Weekdays · 11:30"
    assert by_title["Evening walk"].schedule_label == "Every other day"
    assert by_title["Strength training"].schedule_label == "Mon, Wed, Fri"
    assert by_title["Cardio workout"].schedule_label == "3x a week"
    assert by_title["Review nutrition goals"].schedule_label == "Monthly · 1st"
    assert by_title["Buy groceries"].schedule_label == "Once · Dec 15 · 18:00"
    assert by_title["Buy groceries"].entry_kind == "daily_plan"

    # Confirm persisted DB rows have source="coach" and belong to one routine.
    session_factory = get_session()
    async with session_factory() as session:
        rows = (
            await session.scalars(select(Habit).where(Habit.user_id == db_user))
        ).all()
        routines = (
            await session.scalars(select(Routine).where(Routine.user_id == db_user))
        ).all()

    assert len(rows) == 7
    assert all(r.source == "coach" for r in rows)
    assert len(routines) == 1
    assert routines[0].name == "Core routine"
    assert all(r.routine_id == routines[0].id for r in rows)


@_SKIP_DB
async def test_save_routine_plan_updates_duplicate_title_instead_of_duplicating(
    db_user: str,
) -> None:
    _, first_action = await save_routine_plan_for_user(
        db_user,
        [
            HabitDraft(
                title="Morning water",
                schedule_kind="daily",
                category="hydration",
                scheduled_time="07:00",
            )
        ],
        routine_name="Morning",
    )
    assert first_action is not None
    original_id = first_action.habits[0].habit_id

    # Re-save with different casing/spacing, new schedule and time; omit category
    # so existing category ("hydration") is preserved.
    message, second_action = await save_routine_plan_for_user(
        db_user,
        [
            HabitDraft(
                title="  morning   water ",
                schedule_kind="weekdays",
                scheduled_time="08:15",
            ),
            HabitDraft(
                title="Evening tea",
                schedule_kind="daily",
                category="mindfulness",
            ),
        ],
        routine_name="morning",
    )
    assert "created 1" in message
    assert "updated 1" in message
    assert second_action is not None
    assert len(second_action.habits) == 2
    assert second_action.habits[0].habit_id == original_id
    assert second_action.habits[0].schedule_label == "Weekdays · 08:15"
    assert second_action.habits[0].category == "hydration"

    session_factory = get_session()
    async with session_factory() as session:
        habit_count = await session.scalar(
            select(func.count()).select_from(Habit).where(Habit.user_id == db_user)
        )
        routine_count = await session.scalar(
            select(func.count()).select_from(Routine).where(Routine.user_id == db_user)
        )
        updated_row = await session.get(Habit, original_id)

    assert habit_count == 2
    assert routine_count == 1
    assert updated_row is not None
    assert updated_row.schedule_kind == "weekdays"
    assert updated_row.scheduled_time == time(8, 15)


@_SKIP_DB
async def test_log_habit_completion_exact_substring_idempotent_and_ambiguous(
    db_user: str,
) -> None:
    await save_routine_plan_for_user(
        db_user,
        [
            HabitDraft(title="Morning water", category="hydration"),
            HabitDraft(title="Evening water", category="hydration"),
            HabitDraft(title="Midday walk", category="movement"),
        ],
    )

    # 1. Exact normalized match -> emits HabitLoggedAction.
    msg_exact, act_exact = await log_habit_for_user(
        db_user, "  morning water ", status="done", log_date="2026-12-14"
    )
    assert "done" in msg_exact
    assert isinstance(act_exact, HabitLoggedAction)
    assert act_exact.title == "Morning water"
    assert act_exact.log_date == "2026-12-14"
    assert act_exact.status == "done"

    # 2. Idempotent re-log on same date updates in place (no duplicate log row).
    _, act_relog = await log_habit_for_user(
        db_user, "Morning water", status="skipped", log_date="2026-12-14"
    )
    assert act_relog is not None
    assert act_relog.status == "skipped"

    session_factory = get_session()
    async with session_factory() as session:
        log_count = await session.scalar(
            select(func.count())
            .select_from(HabitLog)
            .where(HabitLog.habit_id == act_exact.habit_id)
        )
    assert log_count == 1

    # 3. Unique substring match ("walk" -> "Midday walk").
    _, act_sub = await log_habit_for_user(
        db_user, "walk", status="done", log_date="2026-12-14"
    )
    assert act_sub is not None
    assert act_sub.title == "Midday walk"

    # 4. Ambiguous substring ("water" matches both Morning water and Evening water).
    msg_ambig, act_ambig = await log_habit_for_user(
        db_user, "water", status="done", log_date="2026-12-14"
    )
    assert act_ambig is None
    assert "several habits match" in msg_ambig
    assert "Morning water" in msg_ambig
    assert "Evening water" in msg_ambig

    # 5. Missing habit -> refuses cleanly and lists active habits.
    msg_missing, act_missing = await log_habit_for_user(
        db_user, "meditation", status="done"
    )
    assert act_missing is None
    assert "no active habit matches" in msg_missing
    assert "Midday walk" in msg_missing


@_SKIP_DB
async def test_archive_habit_preserves_logs_and_emits_action(db_user: str) -> None:
    _, saved = await save_routine_plan_for_user(
        db_user,
        [HabitDraft(title="Evening stretch", category="movement")],
    )
    assert saved is not None
    habit_id = saved.habits[0].habit_id

    await log_habit_for_user(
        db_user, "Evening stretch", status="done", log_date="2026-12-13"
    )
    await log_habit_for_user(
        db_user, "Evening stretch", status="done", log_date="2026-12-14"
    )

    msg, act = await archive_habit_for_user(db_user, "stretch")
    assert "Paused" in msg
    assert isinstance(act, HabitArchivedAction)
    assert act.habit_id == habit_id
    assert act.title == "Evening stretch"

    # Past logs remain intact in Postgres, while habit is archived.
    session_factory = get_session()
    async with session_factory() as session:
        habit_row = await session.get(Habit, habit_id)
        log_count = await session.scalar(
            select(func.count())
            .select_from(HabitLog)
            .where(HabitLog.habit_id == habit_id)
        )

    assert habit_row is not None
    assert habit_row.archived_at is not None
    assert log_count == 2

    # Archived habit no longer appears in get_routines.
    summary = await fetch_routines_for_user(db_user)
    assert "No active habits" in summary


@_SKIP_DB
async def test_get_habits_context_zero_tokens_when_empty_and_cached_when_active(
    db_user: str,
) -> None:
    # Non-habit user: returns None (0 prompt tokens).
    assert await get_habits_context(db_user) is None

    await save_routine_plan_for_user(
        db_user,
        [
            HabitDraft(
                title="Morning water",
                schedule_kind="daily",
                category="hydration",
                scheduled_time="07:00",
            ),
            HabitDraft(
                title="Evening walk",
                schedule_kind="daily",
                category="movement",
            ),
        ],
    )

    ctx_before = await get_habits_context(db_user)
    assert ctx_before is not None
    assert len(ctx_before) <= 250
    assert "0/2 done" in ctx_before
    assert "Morning water (07:00)" in ctx_before

    # Logging invalidates cache and refreshes the context summary.
    await log_habit_for_user(db_user, "Morning water", status="done")
    ctx_after = await get_habits_context(db_user)
    assert ctx_after is not None
    assert "1/2 done" in ctx_after
    assert "Done: Morning water" in ctx_after


@_SKIP_DB
async def test_toolset_end_to_end_via_generate_response(db_user: str) -> None:
    """Exercise all 4 tools through pydantic-ai + CAPABILITY_REGISTRY."""
    turn = 0

    def respond(_messages: list[ModelMessage], _info: AgentInfo) -> ModelResponse:
        nonlocal turn
        turn += 1
        if turn == 1:
            return ModelResponse(
                parts=[
                    ToolCallPart(
                        "save_routine_plan",
                        {
                            "routine_name": "Evening wind-down",
                            "habits": [
                                {
                                    "title": "Herbal tea",
                                    "schedule_kind": "daily",
                                    "category": "hydration",
                                    "scheduled_time": "21:00",
                                },
                                {
                                    "title": "Read before bed",
                                    "schedule_kind": "every_n_days",
                                    "interval_days": 2,
                                    "category": "mindfulness",
                                },
                                {
                                    "title": "Prep lunchbox",
                                    "schedule_kind": "once",
                                    "scheduled_date": date.today().isoformat(),
                                    "category": "nutrition",
                                },
                            ],
                        },
                    )
                ]
            )
        if turn == 2:
            return ModelResponse(
                parts=[
                    ToolCallPart("get_routines", {}),
                    ToolCallPart(
                        "log_habit_completion",
                        {"habit_title": "Herbal tea", "status": "done"},
                    ),
                    ToolCallPart("archive_habit", {"habit_title": "Read before bed"}),
                ]
            )
        return ModelResponse(parts=[TextPart("Saved your routine and updated today.")])

    actions: list[CoachAction] = []
    with (
        patch("backend.agent.capabilities.profile_active", return_value=False),
        coaching._response_agent.override(model=FunctionModel(respond)),
    ):
        reply = await coaching.generate_response(
            "Set up my evening routine",
            {},
            user_id=db_user,
            domains=["habits"],
            actions=actions,
        )

    assert reply == "Saved your routine and updated today."
    assert len(actions) == 3
    assert isinstance(actions[0], RoutineSavedAction)
    assert actions[0].routine_name == "Evening wind-down"
    assert len(actions[0].habits) == 3
    assert actions[0].habits[2].entry_kind == "daily_plan"
    # Turn 2 executes log_habit_completion and archive_habit concurrently.
    logged = next(a for a in actions[1:] if isinstance(a, HabitLoggedAction))
    archived = next(a for a in actions[1:] if isinstance(a, HabitArchivedAction))
    assert logged.title == "Herbal tea"
    assert logged.status == "done"
    assert archived.title == "Read before bed"


@_SKIP_DB
async def test_save_routine_plan_executes_in_minimal_queries(db_user: str) -> None:
    """Batch save resolves timezone, routines, and habits in one transaction."""
    engine = get_session().kw["bind"]
    queries: list[str] = []

    def _record_sql(
        _conn: object,
        _cursor: object,
        statement: str,
        _params: object,
        _context: object,
        _executemany: object,
    ) -> None:
        queries.append(statement)

    event.listen(engine.sync_engine, "before_cursor_execute", _record_sql)
    try:
        drafts = [
            HabitDraft(title=f"Plan habit {i}", schedule_kind="daily") for i in range(7)
        ]
        _, action = await save_routine_plan_for_user(
            db_user, drafts, routine_name="Morning stack"
        )
        assert action is not None and len(action.habits) == 7
        # 1 tz + 1 active habits + 1 routines + 1 insert routine + 1 multi-row insert
        assert len(queries) <= 5, f"Expected <= 5 SQL queries, got {len(queries)}"

        queries.clear()
        mixed = [
            HabitDraft(title=f"Plan habit {i}", schedule_kind="weekdays")
            for i in range(5)
        ] + [
            HabitDraft(title=f"New habit {i}", schedule_kind="daily") for i in range(2)
        ]
        msg, action2 = await save_routine_plan_for_user(
            db_user, mixed, routine_name="Morning stack"
        )
        assert "created 2" in msg and "updated 5" in msg
        assert action2 is not None and len(action2.habits) == 7
        # 1 tz + 1 active habits + 1 routines + 1 batched update + 1 multi-row insert
        assert len(queries) <= 5, f"Expected <= 5 SQL queries, got {len(queries)}"
    finally:
        event.remove(engine.sync_engine, "before_cursor_execute", _record_sql)
