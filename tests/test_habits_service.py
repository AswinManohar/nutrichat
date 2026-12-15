"""Unit and live-Postgres/Redis tests for backend.habits.service."""

from __future__ import annotations

import uuid
from collections.abc import AsyncIterator
from datetime import UTC, date, datetime, time, timedelta
from types import SimpleNamespace
from unittest.mock import AsyncMock, patch

import pytest
import pytest_asyncio
from pydantic import ValidationError
from redis.exceptions import RedisError
from sqlalchemy import event, func, select, text
from sqlalchemy.exc import IntegrityError

from backend.db import redis_client
from backend.db.models import HabitLog, UserGoal
from backend.db.session import dispose_engine, get_session
from backend.habits.service import (
    HabitCreate,
    HabitUpdate,
    LogStatus,
    RoutineCreate,
    RoutineUpdate,
    archive_habit,
    build_heatmap_cells,
    create_habit,
    create_habits_batch,
    create_routine,
    delete_habit_log,
    evaluate_pulse,
    format_schedule_label,
    get_daily_plan,
    get_habit,
    get_habits_heatmap,
    get_today_routine_summary,
    is_scheduled_on,
    list_routines,
    update_habit,
    update_routine,
    upsert_habit_log,
)
from tests.conftest import DATABASE_URL_PRESET

_SKIP_DB = pytest.mark.skipif(
    not DATABASE_URL_PRESET,
    reason="DATABASE_URL not set; skipping live Postgres tests",
)


def _stub_habit(
    *,
    title: str = "Drink water",
    schedule_kind: str = "daily",
    interval_days: int | None = None,
    days_of_week: list[int] | None = None,
    day_of_month: int | None = None,
    target_per_period: int | None = None,
    scheduled_date: date | None = None,
    scheduled_time: time | None = None,
    active_from: date = date(2026, 12, 1),
) -> SimpleNamespace:
    return SimpleNamespace(
        title=title,
        schedule_kind=schedule_kind,
        interval_days=interval_days,
        days_of_week=days_of_week,
        day_of_month=day_of_month,
        target_per_period=target_per_period,
        scheduled_date=scheduled_date,
        scheduled_time=scheduled_time,
        active_from=active_from,
    )


@pytest_asyncio.fixture
async def db_user() -> AsyncIterator[str]:
    """Create an isolated UserGoal row and clean it up via CASCADE on teardown."""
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
# Pure recurrence engine & label formatting (all 7 schedule kinds)
# ---------------------------------------------------------------------------


class TestRecurrenceEngine:
    def test_daily(self) -> None:
        h = _stub_habit(schedule_kind="daily", active_from=date(2026, 12, 10))
        assert not is_scheduled_on(h, date(2026, 12, 9))
        assert is_scheduled_on(h, date(2026, 12, 10))
        assert is_scheduled_on(h, date(2026, 12, 15))
        assert format_schedule_label(h) == "Daily"

        h_timed = _stub_habit(schedule_kind="daily", scheduled_time=time(7, 0))
        assert format_schedule_label(h_timed) == "Daily · 07:00"

    def test_weekdays(self) -> None:
        # 2026-12-14 is Monday (isoweekday == 1)
        h = _stub_habit(schedule_kind="weekdays", active_from=date(2026, 12, 1))
        for offset in range(5):
            assert is_scheduled_on(h, date(2026, 12, 14) + timedelta(days=offset))
        assert not is_scheduled_on(h, date(2026, 12, 19))  # Saturday
        assert not is_scheduled_on(h, date(2026, 12, 20))  # Sunday
        assert format_schedule_label(h) == "Weekdays"

    def test_every_n_days_anchoring(self) -> None:
        h2 = _stub_habit(
            schedule_kind="every_n_days",
            interval_days=2,
            active_from=date(2026, 12, 1),
        )
        assert not is_scheduled_on(h2, date(2026, 11, 30))
        assert is_scheduled_on(h2, date(2026, 12, 1))
        assert not is_scheduled_on(h2, date(2026, 12, 2))
        assert is_scheduled_on(h2, date(2026, 12, 3))
        assert not is_scheduled_on(h2, date(2026, 12, 4))
        assert format_schedule_label(h2) == "Every other day"

        h3 = _stub_habit(
            schedule_kind="every_n_days",
            interval_days=3,
            active_from=date(2026, 12, 2),
        )
        assert is_scheduled_on(h3, date(2026, 12, 2))
        assert not is_scheduled_on(h3, date(2026, 12, 3))
        assert not is_scheduled_on(h3, date(2026, 12, 4))
        assert is_scheduled_on(h3, date(2026, 12, 5))
        assert format_schedule_label(h3) == "Every 3 days"

    def test_custom_days(self) -> None:
        h = _stub_habit(
            schedule_kind="custom_days",
            days_of_week=[5, 1, 3],
            active_from=date(2026, 12, 1),
        )
        assert is_scheduled_on(h, date(2026, 12, 14))  # Mon
        assert not is_scheduled_on(h, date(2026, 12, 15))  # Tue
        assert is_scheduled_on(h, date(2026, 12, 16))  # Wed
        assert not is_scheduled_on(h, date(2026, 12, 17))  # Thu
        assert is_scheduled_on(h, date(2026, 12, 18))  # Fri
        assert format_schedule_label(h) == "Mon, Wed, Fri"

    def test_weekly_target(self) -> None:
        h = _stub_habit(
            schedule_kind="weekly_target",
            target_per_period=3,
            active_from=date(2026, 12, 10),
        )
        assert not is_scheduled_on(h, date(2026, 12, 9))
        assert is_scheduled_on(h, date(2026, 12, 10))
        assert is_scheduled_on(h, date(2026, 12, 13))
        assert format_schedule_label(h) == "3x a week"

    def test_monthly_fixed_day_leap_year_and_short_month_clamping(self) -> None:
        h31 = _stub_habit(
            schedule_kind="monthly",
            day_of_month=31,
            active_from=date(2024, 1, 1),
        )
        # 2024 is a leap year -> Feb clamps 31 to 29
        assert not is_scheduled_on(h31, date(2024, 2, 28))
        assert is_scheduled_on(h31, date(2024, 2, 29))
        # 2026 is not a leap year -> Feb clamps 31 to 28
        assert is_scheduled_on(h31, date(2026, 2, 28))
        # April has 30 days -> clamps 31 to 30
        assert not is_scheduled_on(h31, date(2026, 4, 29))
        assert is_scheduled_on(h31, date(2026, 4, 30))
        # January has 31 days -> exact 31
        assert not is_scheduled_on(h31, date(2026, 1, 30))
        assert is_scheduled_on(h31, date(2026, 1, 31))
        assert format_schedule_label(h31) == "Monthly · 31st"

        h1 = _stub_habit(schedule_kind="monthly", day_of_month=1)
        assert format_schedule_label(h1) == "Monthly · 1st"
        h12 = _stub_habit(schedule_kind="monthly", day_of_month=12)
        assert format_schedule_label(h12) == "Monthly · 12th"

    def test_monthly_flexible_target(self) -> None:
        h = _stub_habit(
            schedule_kind="monthly",
            target_per_period=4,
            active_from=date(2026, 12, 1),
        )
        assert is_scheduled_on(h, date(2026, 12, 14))
        assert format_schedule_label(h) == "4x a month"

    def test_once(self) -> None:
        h = _stub_habit(
            schedule_kind="once",
            scheduled_date=date(2026, 12, 15),
            active_from=date(2026, 12, 14),
        )
        assert not is_scheduled_on(h, date(2026, 12, 14))
        assert is_scheduled_on(h, date(2026, 12, 15))
        assert not is_scheduled_on(h, date(2026, 12, 16))
        assert format_schedule_label(h) == "Once · Dec 15"


# ---------------------------------------------------------------------------
# Pydantic boundary validation
# ---------------------------------------------------------------------------


class TestPydanticValidation:
    def test_rejects_extra_fields(self) -> None:
        with pytest.raises(ValidationError):
            HabitCreate(title="Hydrate", schedule_kind="daily", duration_mins=30)  # type: ignore[call-arg]

    def test_rejects_illegal_schedule_combinations(self) -> None:
        with pytest.raises(ValidationError):
            HabitCreate(title="Once without date", schedule_kind="once")
        with pytest.raises(ValidationError):
            HabitCreate(
                title="Daily with date",
                schedule_kind="daily",
                scheduled_date=date(2026, 12, 14),
            )
        with pytest.raises(ValidationError):
            HabitCreate(
                title="Interval 1", schedule_kind="every_n_days", interval_days=1
            )
        with pytest.raises(ValidationError):
            HabitCreate(
                title="Empty days", schedule_kind="custom_days", days_of_week=[]
            )
        with pytest.raises(ValidationError):
            HabitCreate(
                title="Invalid weekday", schedule_kind="custom_days", days_of_week=[8]
            )
        with pytest.raises(ValidationError):
            HabitCreate(
                title="Weekly 8", schedule_kind="weekly_target", target_per_period=8
            )
        with pytest.raises(ValidationError):
            HabitCreate(
                title="Monthly both",
                schedule_kind="monthly",
                day_of_month=1,
                target_per_period=2,
            )
        with pytest.raises(ValidationError):
            HabitCreate(title="Monthly neither", schedule_kind="monthly")
        with pytest.raises(ValidationError):
            HabitCreate(title="   ", schedule_kind="daily")
        with pytest.raises(ValidationError):
            HabitCreate(title="a" * 121, schedule_kind="daily")

    def test_normalizes_custom_days(self) -> None:
        model = HabitCreate(
            title="Lift", schedule_kind="custom_days", days_of_week=[5, 1, 3, 1]
        )
        assert model.days_of_week == [1, 3, 5]


# ---------------------------------------------------------------------------
# HabitPulse state machine (all 4 states)
# ---------------------------------------------------------------------------


class TestHabitPulse:
    def test_new_state_under_four_days(self) -> None:
        today = date(2026, 12, 14)
        h = _stub_habit(
            title="Morning stretch",
            schedule_kind="daily",
            active_from=today - timedelta(days=2),
        )
        pulse, rhythm = evaluate_pulse(h, {}, today)
        assert pulse.kind == "new"
        assert not pulse.can_adjust
        assert "Daily" in rhythm

    def test_steady_state_daily_and_morning_grace(self) -> None:
        today = date(2026, 12, 14)
        h = _stub_habit(
            title="Morning hydration",
            schedule_kind="daily",
            active_from=today - timedelta(days=14),
        )
        # 12 of 13 past days done (>= 75%); today not yet logged -> still steady
        logs: dict[date, LogStatus] = {
            today - timedelta(days=d): "done" for d in range(1, 13)
        }
        pulse, rhythm = evaluate_pulse(h, logs, today)
        assert pulse.kind == "steady"
        assert not pulse.can_adjust
        assert "Morning hydration" in pulse.message
        assert rhythm == "Daily · 6 of 7 this week"

    def test_building_state_daily_and_weekly(self) -> None:
        today = date(2026, 12, 16)  # Wednesday
        h_daily = _stub_habit(
            title="Evening walk",
            schedule_kind="daily",
            active_from=today - timedelta(days=10),
        )
        # 5 of 10 past days done (50%) and missed only last 5 days (< 10)
        logs_daily: dict[date, LogStatus] = {
            today - timedelta(days=d): "done" for d in range(6, 11)
        }
        pulse_d, _ = evaluate_pulse(h_daily, logs_daily, today)
        assert pulse_d.kind == "building"
        assert not pulse_d.can_adjust

        h_weekly = _stub_habit(
            title="Strength training",
            schedule_kind="weekly_target",
            target_per_period=3,
            active_from=today - timedelta(days=14),
        )
        logs_weekly: dict[date, LogStatus] = {
            date(2026, 12, 14): "done",
            date(2026, 12, 15): "done",
        }
        pulse_w, rhythm_w = evaluate_pulse(h_weekly, logs_weekly, today)
        assert pulse_w.kind == "building"
        assert "2 of 3" in pulse_w.message
        assert rhythm_w == "3x a week · 2 of 3 done"

    def test_fading_state_daily_10_days_and_alternate_4_occurrences(self) -> None:
        today = date(2026, 12, 14)
        h_daily = _stub_habit(
            title="Journal",
            schedule_kind="daily",
            active_from=today - timedelta(days=14),
        )
        # Done 12 days ago, skipped/unlogged for the last 10+ days
        logs_daily: dict[date, LogStatus] = {
            today - timedelta(days=12): "done",
            today - timedelta(days=5): "skipped",
        }
        pulse_d, _ = evaluate_pulse(h_daily, logs_daily, today)
        assert pulse_d.kind == "fading"
        assert pulse_d.can_adjust
        assert pulse_d.missed_consecutive >= 10
        assert "Still want to keep this" in pulse_d.message

        # Alternate-day habit: missed 4 consecutive scheduled occurrences (-8,-6,-4,-2)
        h_alt = _stub_habit(
            title="Run",
            schedule_kind="every_n_days",
            interval_days=2,
            active_from=today - timedelta(days=10),
        )
        logs_alt: dict[date, LogStatus] = {today - timedelta(days=10): "done"}
        pulse_a, _ = evaluate_pulse(h_alt, logs_alt, today)
        assert pulse_a.kind == "fading"
        assert pulse_a.can_adjust
        assert pulse_a.missed_consecutive == 4

        # Checking off today immediately recovers from fading
        logs_alt[today] = "done"
        pulse_recovered, _ = evaluate_pulse(h_alt, logs_alt, today)
        assert pulse_recovered.kind != "fading"
        assert pulse_recovered.missed_consecutive == 0

    def test_fading_state_weekly_target_10_days(self) -> None:
        today = date(2026, 12, 20)
        h = _stub_habit(
            title="Swim",
            schedule_kind="weekly_target",
            target_per_period=2,
            active_from=date(2026, 12, 1),
        )
        logs: dict[date, LogStatus] = {date(2026, 12, 5): "done"}
        pulse, _ = evaluate_pulse(h, logs, today)
        assert pulse.kind == "fading"
        assert pulse.can_adjust
        assert pulse.missed_consecutive == 15

    def test_steady_weekly_target_and_monthly_rhythm(self) -> None:
        today = date(2026, 12, 16)
        h_w = _stub_habit(
            title="Pilates",
            schedule_kind="weekly_target",
            target_per_period=2,
            active_from=date(2026, 12, 1),
        )
        pulse_w, rhythm_w = evaluate_pulse(
            h_w,
            {date(2026, 12, 14): "done", date(2026, 12, 16): "done"},
            today,
        )
        assert pulse_w.kind == "steady"
        assert rhythm_w == "2x a week · 2 of 2 done"

        h_m = _stub_habit(
            title="Review goals",
            schedule_kind="monthly",
            day_of_month=1,
            active_from=date(2026, 10, 1),
        )
        pulse_m, rhythm_m = evaluate_pulse(h_m, {date(2026, 12, 1): "done"}, today)
        assert pulse_m.kind == "steady"
        assert rhythm_m == "Monthly · Done for Dec"


# ---------------------------------------------------------------------------
# Heatmap cells (rest days, future days, skipped days, 42 & 112 day grids)
# ---------------------------------------------------------------------------


class TestHeatmapCells:
    def test_default_42_days_and_112_days(self) -> None:
        today = date(2026, 12, 14)
        h = _stub_habit(schedule_kind="daily", active_from=date(2026, 8, 1))
        cells_42 = build_heatmap_cells(h, {}, today)
        assert len(cells_42) == 42
        assert cells_42[-1].date == today
        assert cells_42[0].date == today - timedelta(days=41)

        cells_112 = build_heatmap_cells(h, {}, today, days=112)
        assert len(cells_112) == 112

        with pytest.raises(ValueError):
            build_heatmap_cells(h, {}, today, days=0)
        with pytest.raises(ValueError):
            build_heatmap_cells(h, {}, today, days=113)

    def test_alternate_day_marks_off_days_as_rest(self) -> None:
        today = date(2026, 12, 10)
        h = _stub_habit(
            schedule_kind="every_n_days",
            interval_days=2,
            active_from=date(2026, 12, 4),
        )
        logs: dict[date, LogStatus] = {
            date(2026, 12, 4): "done",
            date(2026, 12, 8): "skipped",
        }
        cells = build_heatmap_cells(
            h, logs, today, days=10, end_date=date(2026, 12, 12)
        )
        by_date = {c.date: c.state for c in cells}

        assert by_date[date(2026, 12, 3)] == "rest"  # before active_from
        assert by_date[date(2026, 12, 4)] == "done"  # scheduled & done
        assert by_date[date(2026, 12, 5)] == "rest"  # off-day
        assert by_date[date(2026, 12, 6)] == "missed"  # scheduled & unlogged
        assert by_date[date(2026, 12, 7)] == "rest"  # off-day
        assert by_date[date(2026, 12, 8)] == "rest"  # explicitly skipped
        assert by_date[date(2026, 12, 9)] == "rest"  # off-day
        assert by_date[date(2026, 12, 10)] == "missed"  # today scheduled & unlogged
        assert by_date[date(2026, 12, 11)] == "future"
        assert by_date[date(2026, 12, 12)] == "future"

    def test_weekly_target_never_marks_false_misses(self) -> None:
        today = date(2026, 12, 14)
        h = _stub_habit(
            schedule_kind="weekly_target",
            target_per_period=3,
            active_from=date(2026, 11, 1),
        )
        logs: dict[date, LogStatus] = {
            date(2026, 12, 10): "done",
            date(2026, 12, 12): "done",
        }
        cells = build_heatmap_cells(h, logs, today, days=14)
        states = {c.state for c in cells}
        assert "missed" not in states
        assert sum(1 for c in cells if c.state == "done") == 2
        assert sum(1 for c in cells if c.state == "rest") == 12


# ---------------------------------------------------------------------------
# Live PostgreSQL CHECK constraints, CRUD, idempotency, archive, TZ, Redis
# ---------------------------------------------------------------------------


@_SKIP_DB
class TestHabitsDatabaseAndRedis:
    @pytest.mark.asyncio
    async def test_postgres_check_constraints_reject_invalid_rows(
        self, db_user: str
    ) -> None:
        session_factory = get_session()
        bad_inserts = [
            # Blank routine name
            (
                "INSERT INTO routine (user_id, name) VALUES (:uid, '   ')",
                {"uid": db_user},
            ),
            # Blank habit title
            (
                "INSERT INTO habit (user_id, title, schedule_kind, active_from) "
                "VALUES (:uid, '  ', 'daily', '2026-12-14')",
                {"uid": db_user},
            ),
            # once without scheduled_date
            (
                "INSERT INTO habit (user_id, title, schedule_kind, active_from) "
                "VALUES (:uid, 'Task', 'once', '2026-12-14')",
                {"uid": db_user},
            ),
            # daily with scheduled_date
            (
                "INSERT INTO habit (user_id, title, schedule_kind, scheduled_date, "
                "active_from) VALUES (:uid, 'Water', 'daily', '2026-12-14', "
                "'2026-12-14')",
                {"uid": db_user},
            ),
            # every_n_days with interval_days = 1
            (
                "INSERT INTO habit (user_id, title, schedule_kind, interval_days, "
                "active_from) VALUES (:uid, 'Walk', 'every_n_days', 1, '2026-12-14')",
                {"uid": db_user},
            ),
            # custom_days with empty array
            (
                "INSERT INTO habit (user_id, title, schedule_kind, days_of_week, "
                "active_from) VALUES (:uid, 'Run', 'custom_days', '{}'::smallint[], "
                "'2026-12-14')",
                {"uid": db_user},
            ),
            # custom_days with weekday 8
            (
                "INSERT INTO habit (user_id, title, schedule_kind, days_of_week, "
                "active_from) VALUES (:uid, 'Run', 'custom_days', "
                "ARRAY[1, 8]::smallint[], '2026-12-14')",
                {"uid": db_user},
            ),
            # weekly_target out of 1..7
            (
                "INSERT INTO habit (user_id, title, schedule_kind, "
                "target_per_period, active_from) VALUES (:uid, 'Gym', "
                "'weekly_target', 8, '2026-12-14')",
                {"uid": db_user},
            ),
            # monthly with both day_of_month and target_per_period
            (
                "INSERT INTO habit (user_id, title, schedule_kind, day_of_month, "
                "target_per_period, active_from) VALUES (:uid, 'Review', 'monthly', "
                "1, 2, '2026-12-14')",
                {"uid": db_user},
            ),
            # monthly with neither set
            (
                "INSERT INTO habit (user_id, title, schedule_kind, active_from) "
                "VALUES (:uid, 'Review', 'monthly', '2026-12-14')",
                {"uid": db_user},
            ),
        ]

        for sql, params in bad_inserts:
            async with session_factory() as session:
                with pytest.raises(IntegrityError, match="."):
                    await session.execute(text(sql), params)
                    await session.commit()
                await session.rollback()

    @pytest.mark.asyncio
    async def test_routine_and_habit_crud_and_batch(self, db_user: str) -> None:
        routine = await create_routine(
            db_user, RoutineCreate(name="Morning", icon="sun", sort_order=1)
        )
        assert routine.name == "Morning"
        assert routine.icon == "sun"

        updated_r = await update_routine(
            db_user, routine.id, RoutineUpdate(name="Morning Flow")
        )
        assert updated_r is not None
        assert updated_r.name == "Morning Flow"
        assert len(await list_routines(db_user)) == 1

        habits = await create_habits_batch(
            db_user,
            [
                HabitCreate(
                    title="Drink 500ml water",
                    routine_id=routine.id,
                    category="hydration",
                    schedule_kind="daily",
                    scheduled_time=time(7, 0),
                    active_from=date(2026, 12, 1),
                    sort_order=1,
                ),
                HabitCreate(
                    title="Brisk walk",
                    routine_id=routine.id,
                    category="movement",
                    schedule_kind="every_n_days",
                    interval_days=2,
                    active_from=date(2026, 12, 1),
                    sort_order=2,
                ),
                HabitCreate(
                    title="Workout",
                    category="movement",
                    schedule_kind="weekly_target",
                    target_per_period=3,
                    active_from=date(2026, 12, 1),
                    sort_order=3,
                ),
                HabitCreate(
                    title="Prep groceries",
                    entry_kind="daily_plan",
                    category="nutrition",
                    schedule_kind="once",
                    scheduled_date=date(2026, 12, 15),
                    sort_order=4,
                ),
            ],
        )
        assert len(habits) == 4
        assert habits[0].routine_name == "Morning Flow"
        assert habits[0].schedule_label == "Daily · 07:00"
        assert habits[1].schedule_label == "Every other day"

        # Update habit: switch schedule_kind from every_n_days -> custom_days
        switched = await update_habit(
            db_user,
            habits[1].id,
            HabitUpdate(schedule_kind="custom_days", days_of_week=[1, 3, 5]),
        )
        assert switched is not None
        assert switched.schedule_kind == "custom_days"
        assert switched.interval_days is None
        assert switched.days_of_week == [1, 3, 5]
        assert switched.schedule_label == "Mon, Wed, Fri"

        fetched = await get_habit(db_user, habits[1].id)
        assert fetched is not None
        assert fetched.schedule_kind == "custom_days"

        # Cross-user isolation
        other_user = str(uuid.uuid4())
        assert await get_habit(other_user, habits[0].id) is None
        assert await archive_habit(other_user, habits[0].id) is None
        assert (
            await upsert_habit_log(other_user, habits[0].id, date(2026, 12, 14)) is None
        )

    @pytest.mark.asyncio
    async def test_idempotent_upsert_delete_and_archive_preserves_history(
        self, db_user: str
    ) -> None:
        day = date(2026, 12, 14)
        habit = await create_habit(
            db_user,
            HabitCreate(
                title="Take vitamin D",
                category="nutrition",
                schedule_kind="daily",
                active_from=date(2026, 12, 1),
            ),
        )

        # Idempotent upsert: same (habit_id, log_date) twice -> single row
        first = await upsert_habit_log(db_user, habit.id, day, status="done")
        second = await upsert_habit_log(
            db_user, habit.id, day, status="skipped", source="coach"
        )
        third = await upsert_habit_log(db_user, habit.id, day, status="done")
        assert first is not None and second is not None and third is not None
        assert first.id == second.id == third.id
        assert third.status == "done"

        session_factory = get_session()
        async with session_factory() as session:
            count = await session.scalar(
                select(func.count(HabitLog.id)).where(
                    HabitLog.habit_id == habit.id, HabitLog.log_date == day
                )
            )
            assert count == 1

        # Also log yesterday so we can confirm archive preserves history
        yesterday = day - timedelta(days=1)
        await upsert_habit_log(db_user, habit.id, yesterday, status="done")

        # Delete today's log -> cell flips from done to missed
        assert await delete_habit_log(db_user, habit.id, day) is True
        assert await delete_habit_log(db_user, habit.id, day) is False

        heatmaps = await get_habits_heatmap(
            db_user, days=14, now=datetime(2026, 12, 14, 15, 0, tzinfo=UTC)
        )
        assert len(heatmaps) == 1
        by_date = {c.date: c.state for c in heatmaps[0].cells}
        assert by_date[day] == "missed"
        assert by_date[yesterday] == "done"

        # Archive habit -> excluded from daily plan & heatmap, history intact
        archived = await archive_habit(db_user, habit.id)
        assert archived is not None and archived.archived_at is not None

        plan = await get_daily_plan(db_user, target_date=day)
        assert plan.total_count == 0
        assert await get_habits_heatmap(db_user, days=14) == []

        async with session_factory() as session:
            preserved = await session.scalar(
                select(func.count(HabitLog.id)).where(HabitLog.habit_id == habit.id)
            )
            assert preserved == 1

    @pytest.mark.asyncio
    async def test_timezone_day_boundaries(self) -> None:
        """Two users at the same UTC instant resolve different local nutrition days."""
        honolulu_uid = str(uuid.uuid4())
        tokyo_uid = str(uuid.uuid4())
        session_factory = get_session()
        async with session_factory() as session:
            session.add(UserGoal(user_id=honolulu_uid, timezone="Pacific/Honolulu"))
            session.add(UserGoal(user_id=tokyo_uid, timezone="Asia/Tokyo"))
            await session.commit()

        try:
            # 2026-12-14 20:00 UTC ->
            #   Pacific/Honolulu (UTC-10): 2026-12-14 10:00 -> nutrition day 2026-12-14
            #   Asia/Tokyo (UTC+9):        2026-12-15 05:00 -> nutrition day 2026-12-15
            instant = datetime(2026, 12, 14, 20, 0, tzinfo=UTC)

            await create_habit(
                honolulu_uid,
                HabitCreate(
                    title="Honolulu plan",
                    entry_kind="daily_plan",
                    schedule_kind="once",
                    scheduled_date=date(2026, 12, 14),
                ),
            )
            await create_habit(
                tokyo_uid,
                HabitCreate(
                    title="Tokyo plan",
                    entry_kind="daily_plan",
                    schedule_kind="once",
                    scheduled_date=date(2026, 12, 15),
                ),
            )

            plan_h = await get_daily_plan(honolulu_uid, now=instant)
            plan_t = await get_daily_plan(tokyo_uid, now=instant)

            assert plan_h.date == date(2026, 12, 14)
            assert plan_h.timezone == "Pacific/Honolulu"
            assert [i.habit.title for i in plan_h.items] == ["Honolulu plan"]

            assert plan_t.date == date(2026, 12, 15)
            assert plan_t.timezone == "Asia/Tokyo"
            assert [i.habit.title for i in plan_t.items] == ["Tokyo plan"]
        finally:
            async with session_factory() as session:
                await session.execute(
                    text("DELETE FROM user_goal WHERE user_id IN (:u1, :u2)"),
                    {"u1": honolulu_uid, "u2": tokyo_uid},
                )
                await session.commit()
            await dispose_engine()
            if redis_client._redis_pool is not None:
                await redis_client._redis_pool.aclose()
                redis_client._redis_pool = None

    @pytest.mark.asyncio
    async def test_redis_summary_cache_cap_and_invalidation(self, db_user: str) -> None:
        now = datetime.now(UTC)
        today_iso = (await get_daily_plan(db_user, now=now)).date.isoformat()

        # Empty user caches ""
        empty_summary = await get_today_routine_summary(db_user, now=now)
        assert empty_summary == ""
        assert await redis_client.get_cached_habit_summary(db_user, today_iso) == ""

        # Creating habits invalidates cache
        habits = await create_habits_batch(
            db_user,
            [
                HabitCreate(
                    title="Drink 500ml water",
                    schedule_kind="daily",
                    scheduled_time=time(7, 0),
                    active_from=date(2026, 1, 1),
                ),
                HabitCreate(
                    title="Walk outside after lunch for sunlight and gentle steps",
                    schedule_kind="daily",
                    active_from=date(2026, 1, 1),
                ),
                HabitCreate(
                    title="Stretch shoulders and hips before bed for better sleep",
                    schedule_kind="daily",
                    active_from=date(2026, 1, 1),
                ),
                HabitCreate(
                    title="Prepare protein-rich breakfast overnight oats in advance",
                    schedule_kind="daily",
                    active_from=date(2026, 1, 1),
                ),
            ],
        )
        assert await redis_client.get_cached_habit_summary(db_user, today_iso) is None

        summary_before = await get_today_routine_summary(db_user, now=now)
        assert "0/4 done" in summary_before
        assert len(summary_before) <= 250
        assert (
            await redis_client.get_cached_habit_summary(db_user, today_iso)
            == summary_before
        )

        # Logging a habit invalidates cache and refreshes count
        await upsert_habit_log(db_user, habits[0].id, status="done")
        assert await redis_client.get_cached_habit_summary(db_user, today_iso) is None

        summary_after = await get_today_routine_summary(db_user, now=now)
        assert "1/4 done" in summary_after
        assert len(summary_after) <= 250

        # Archiving invalidates cache
        await archive_habit(db_user, habits[3].id)
        assert await redis_client.get_cached_habit_summary(db_user, today_iso) is None
        summary_archived = await get_today_routine_summary(db_user, now=now)
        assert "1/3 done" in summary_archived

    @pytest.mark.asyncio
    async def test_redis_error_degrades_gracefully(self, db_user: str) -> None:
        broken_client = AsyncMock()
        broken_client.get.side_effect = RedisError("connection lost")
        broken_client.set.side_effect = RedisError("connection lost")
        broken_client.delete.side_effect = RedisError("connection lost")

        with patch.object(redis_client, "get_redis", return_value=broken_client):
            assert (
                await redis_client.get_cached_habit_summary(db_user, "2026-12-14")
                is None
            )
            await redis_client.set_cached_habit_summary(db_user, "2026-12-14", "ok")
            await redis_client.invalidate_habit_summary(db_user, "2026-12-14")

    @pytest.mark.asyncio
    async def test_create_habits_batch_uses_constant_query_count(
        self, db_user: str
    ) -> None:
        """Multi-row INSERT ... RETURNING avoids per-row INSERT and refresh SELECTs."""
        routine = await create_routine(db_user, RoutineCreate(name="Batch Group"))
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
            created = await create_habits_batch(
                db_user,
                [
                    HabitCreate(
                        title=f"Habit {i}",
                        routine_id=routine.id,
                        schedule_kind="daily",
                    )
                    for i in range(7)
                ],
            )
        finally:
            event.remove(engine.sync_engine, "before_cursor_execute", _record_sql)

        assert len(created) == 7
        assert all(h.routine_name == "Batch Group" for h in created)
        # 1 tz SELECT + 1 routine ownership SELECT + 1 multi-row INSERT RETURNING
        assert len(queries) <= 3, f"Expected <= 3 SQL queries, got {len(queries)}"
