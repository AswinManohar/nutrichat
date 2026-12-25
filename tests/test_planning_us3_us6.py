"""Tests for US3-US6: schedule, logging link, swap patterns, profile hooks."""

from __future__ import annotations

from datetime import date, datetime, time, timedelta
from types import SimpleNamespace
from unittest.mock import AsyncMock, MagicMock, patch

import pytest

from backend.meal_plans.schedule import (
    BusyWindow,
    SlotAdvice,
    advise_meal_slots,
    format_schedule_context,
)
from backend.meal_plans.logging_link import _is_matching_meal


# ---------------------------------------------------------------------------
# Schedule advice (US4)
# ---------------------------------------------------------------------------


class TestAdviceMealSlots:
    """Unit tests for advise_meal_slots without any I/O."""

    def test_all_open_no_busy(self) -> None:
        advice = advise_meal_slots([], date(2026, 12, 25), ["breakfast", "lunch"])
        assert len(advice) == 2
        assert all(not a.blocked for a in advice)
        assert all(not a.force_quick for a in advice)
        assert all(a.reason is None for a in advice)

    def test_busy_during_breakfast_shifts(self) -> None:
        windows = [
            BusyWindow(
                start=datetime(2026, 12, 25, 7, 30),
                end=datetime(2026, 12, 25, 8, 30),
            ),
        ]
        advice = advise_meal_slots(windows, date(2026, 12, 25), ["breakfast"])
        assert len(advice) == 1
        a = advice[0]
        assert a.meal_slot == "breakfast"
        assert a.suggested_time is not None
        assert a.force_quick is True
        assert a.reason is not None

    def test_fully_blocked_slot(self) -> None:
        windows = [
            BusyWindow(
                start=datetime(2026, 12, 25, 5, 0),
                end=datetime(2026, 12, 25, 12, 0),
            ),
        ]
        advice = advise_meal_slots(windows, date(2026, 12, 25), ["breakfast"])
        assert len(advice) == 1
        assert advice[0].blocked is True
        assert advice[0].suggested_time is None

    def test_unknown_slot_passes_through(self) -> None:
        advice = advise_meal_slots([], date(2026, 12, 25), ["midnight_snack"])
        assert len(advice) == 1
        assert not advice[0].blocked
        assert advice[0].suggested_time is None

    def test_dinner_open(self) -> None:
        windows = [
            BusyWindow(
                start=datetime(2026, 12, 25, 8, 0),
                end=datetime(2026, 12, 25, 9, 0),
            ),
        ]
        advice = advise_meal_slots(windows, date(2026, 12, 25), ["dinner"])
        assert len(advice) == 1
        assert not advice[0].blocked
        assert advice[0].suggested_time is not None

    def test_user_custom_time(self) -> None:
        advice = advise_meal_slots(
            [],
            date(2026, 12, 25),
            ["breakfast"],
            user_meal_times={"breakfast": time(6, 30)},
        )
        assert advice[0].suggested_time == time(6, 30)


class TestFormatScheduleContext:
    """Tests for format_schedule_context."""

    def test_no_adjustments_returns_none(self) -> None:
        advice = [
            SlotAdvice(
                date=date(2026, 12, 25),
                meal_slot="lunch",
                suggested_time=time(12, 0),
                force_quick=False,
                blocked=False,
                reason=None,
            ),
        ]
        assert format_schedule_context(advice) is None

    def test_with_adjustments(self) -> None:
        advice = [
            SlotAdvice(
                date=date(2026, 12, 25),
                meal_slot="breakfast",
                suggested_time=time(10, 0),
                force_quick=True,
                blocked=False,
                reason="Breakfast window is busy; shifted to 10:00.",
            ),
        ]
        result = format_schedule_context(advice)
        assert result is not None
        assert "Schedule notes:" in result
        assert "2026-12-25" in result
        assert "10:00" in result

    def test_empty_list(self) -> None:
        assert format_schedule_context([]) is None


# ---------------------------------------------------------------------------
# Logging link matching (US5)
# ---------------------------------------------------------------------------


class TestIsMatchingMeal:
    """Unit tests for _is_matching_meal word overlap logic."""

    def _make_planned(self, name: str) -> SimpleNamespace:
        return SimpleNamespace(meal_name=name)

    def test_no_label_means_match(self) -> None:
        assert _is_matching_meal(self._make_planned("Chicken biryani"), None) is True

    def test_exact_match(self) -> None:
        assert (
            _is_matching_meal(
                self._make_planned("Chicken biryani"), "chicken biryani"
            )
            is True
        )

    def test_partial_overlap(self) -> None:
        assert (
            _is_matching_meal(
                self._make_planned("Chicken biryani"), "grilled chicken"
            )
            is True
        )

    def test_no_overlap_is_swap(self) -> None:
        assert (
            _is_matching_meal(
                self._make_planned("Chicken biryani"), "veggie pasta"
            )
            is False
        )

    def test_short_words_ignored(self) -> None:
        assert (
            _is_matching_meal(
                self._make_planned("an egg"), "an egg"
            )
            is True
        )

    def test_empty_planned_name(self) -> None:
        assert _is_matching_meal(self._make_planned(""), "anything") is True

    def test_empty_logged_label(self) -> None:
        assert _is_matching_meal(self._make_planned("Chicken"), "") is True


# ---------------------------------------------------------------------------
# Swap pattern detection (US6)
# ---------------------------------------------------------------------------


class TestSwapPatterns:
    """Test swap pattern detection logic (no DB)."""

    def test_counter_logic(self) -> None:
        from collections import Counter

        foods = [
            [{"name": "Peanut butter"}],
            [{"name": "Peanut butter"}],
            [{"name": "Oatmeal"}],
        ]
        counter: Counter[str] = Counter()
        for food_list in foods:
            for f in food_list:
                name = f["name"].strip().lower()
                if name:
                    counter[name] += 1
        repeated = [n for n, c in counter.most_common() if c >= 2]
        assert repeated == ["peanut butter"]

    def test_no_patterns_on_empty(self) -> None:
        from collections import Counter

        counter: Counter[str] = Counter()
        assert [n for n, c in counter.most_common() if c >= 2] == []


# ---------------------------------------------------------------------------
# Profile hooks (US6 - mid-week conflict detection)
# ---------------------------------------------------------------------------


class TestProfileHooks:
    """Test that profile hooks don't block on errors."""

    @pytest.mark.asyncio
    async def test_no_restrictions_returns_zero(self) -> None:
        from backend.meal_plans.profile_hooks import (
            check_new_restrictions_against_plans,
        )

        result = await check_new_restrictions_against_plans("user-123", [])
        assert result == 0

    @pytest.mark.asyncio
    async def test_error_returns_zero(self) -> None:
        from backend.meal_plans.profile_hooks import (
            check_new_restrictions_against_plans,
        )

        fake_restriction = SimpleNamespace(category="restriction", value="peanuts")
        with patch(
            "backend.meal_plans.profile_hooks.get_session",
            side_effect=RuntimeError("db down"),
        ):
            result = await check_new_restrictions_against_plans(
                "user-123", [fake_restriction]
            )
        assert result == 0


# ---------------------------------------------------------------------------
# Calendar sync event body (US3 - no network)
# ---------------------------------------------------------------------------


class TestCalendarSyncEventBody:
    """Test event body building without hitting Google Calendar."""

    def test_event_body_structure(self) -> None:
        from backend.meal_plans.calendar_sync import _event_body

        meal = SimpleNamespace(
            id="meal-1",
            date=date(2026, 12, 26),
            meal_slot="lunch",
            meal_name="Chicken salad",
            start_time=time(12, 0),
            end_time=time(12, 30),
            timezone="America/New_York",
            foods=[{"name": "Chicken breast"}, {"name": "Mixed greens"}],
            prep_effort="quick",
            kcal=350.0,
            protein_g=35.0,
        )
        body = _event_body(meal, goals_mode=True, app_base_url="https://app.mealsy")
        assert body["summary"] == "Lunch: Chicken salad"
        assert "transparent" == body["transparency"]
        assert body["reminders"]["overrides"] == []
        assert "Chicken breast" in body["description"]
        assert "Quick" in body["description"]
        assert "350 kcal" in body["description"]
        assert "app.mealsy" in body["description"]

    def test_event_body_no_goals(self) -> None:
        from backend.meal_plans.calendar_sync import _event_body

        meal = SimpleNamespace(
            id="meal-2",
            date=date(2026, 12, 26),
            meal_slot="dinner",
            meal_name="Pasta",
            start_time=time(19, 0),
            end_time=None,
            timezone="UTC",
            foods=[],
            prep_effort=None,
            kcal=500.0,
            protein_g=20.0,
        )
        body = _event_body(meal, goals_mode=False, app_base_url="https://app.mealsy")
        assert "500 kcal" not in body["description"]


# ---------------------------------------------------------------------------
# Schedule advice integration: multi-day with mixed results (US4)
# ---------------------------------------------------------------------------


class TestMultiDaySchedule:
    """Multi-day advice covering open, shifted, and blocked slots."""

    def test_mixed_days(self) -> None:
        windows = [
            BusyWindow(
                start=datetime(2026, 12, 26, 12, 0),
                end=datetime(2026, 12, 26, 13, 0),
            ),
            BusyWindow(
                start=datetime(2026, 12, 27, 5, 0),
                end=datetime(2026, 12, 27, 23, 0),
            ),
        ]
        all_advice: list[SlotAdvice] = []
        for d in [date(2026, 12, 25), date(2026, 12, 26), date(2026, 12, 27)]:
            all_advice.extend(
                advise_meal_slots(windows, d, ["lunch"])
            )
        assert len(all_advice) == 3
        assert not all_advice[0].blocked  # Dec 25: no busy
        assert all_advice[1].force_quick  # Dec 26: lunch shifted
        assert all_advice[2].blocked  # Dec 27: fully busy

    def test_format_excludes_open_slots(self) -> None:
        advice = [
            SlotAdvice(
                date=date(2026, 12, 25),
                meal_slot="lunch",
                suggested_time=time(12, 0),
                force_quick=False,
                blocked=False,
                reason=None,
            ),
            SlotAdvice(
                date=date(2026, 12, 26),
                meal_slot="lunch",
                suggested_time=time(14, 0),
                force_quick=True,
                blocked=False,
                reason="Lunch shifted to 14:00.",
            ),
        ]
        result = format_schedule_context(advice)
        assert result is not None
        assert "2026-12-25" not in result
        assert "2026-12-26" in result
