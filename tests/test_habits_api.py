"""Unit and live-Postgres/Redis tests for /habits and /routines REST endpoints."""

from __future__ import annotations

import asyncio
import math
import time
import uuid
from collections.abc import AsyncIterator, Callable
from datetime import date, timedelta
from unittest.mock import AsyncMock, patch

import httpx
import pytest
import pytest_asyncio
from fastapi import FastAPI
from fastapi.testclient import TestClient
from sqlalchemy import text

from backend.api import habits as habits_api
from backend.db import redis_client
from backend.db.models import HabitLog, UserGoal
from backend.db.session import dispose_engine, get_session
from backend.main import app as main_app
from backend.ratelimit import RateLimitResult
from tests.conftest import DATABASE_URL_PRESET

_SKIP_DB = pytest.mark.skipif(
    not DATABASE_URL_PRESET,
    reason="DATABASE_URL not set; skipping live Postgres tests",
)

_DUMMY_UUID = "11111111-1111-4111-8111-111111111111"


def _auth(user_id: str) -> dict[str, str]:
    """Build the header used by tests.auth_helpers.with_header_auth."""
    return {"X-Debug-User-Id": user_id}


def _make_async_client(
    app_factory: Callable[..., FastAPI],
) -> httpx.AsyncClient:
    """Build an AsyncClient backed by the habits/routines router with header auth."""
    app = app_factory(habits_api.router, header_auth=True)
    transport = httpx.ASGITransport(app=app)
    return httpx.AsyncClient(transport=transport, base_url="http://test")


@pytest_asyncio.fixture
async def db_users() -> AsyncIterator[tuple[str, str]]:
    """Create two isolated UserGoal rows and clean them up via CASCADE on teardown."""
    user_a = str(uuid.uuid4())
    user_b = str(uuid.uuid4())
    session_factory = get_session()
    async with session_factory() as session:
        session.add(UserGoal(user_id=user_a, timezone="UTC"))
        session.add(UserGoal(user_id=user_b, timezone="UTC"))
        await session.commit()
    try:
        yield user_a, user_b
    finally:
        async with session_factory() as session:
            await session.execute(
                text("DELETE FROM user_goal WHERE user_id IN (:ua, :ub)"),
                {"ua": user_a, "ub": user_b},
            )
            await session.commit()
        await dispose_engine()
        if redis_client._redis_pool is not None:
            await redis_client._redis_pool.aclose()
            redis_client._redis_pool = None


# ---------------------------------------------------------------------------
# Offline router wiring, auth, validation, UUID, and rate-limit tests
# ---------------------------------------------------------------------------


class TestRouterWiringAuthAndValidation:
    def test_main_app_mounts_habits_and_routines_routes(self) -> None:
        paths = {route.path for route in main_app.routes}
        expected = {
            "/habits/plan",
            "/habits/heatmap",
            "/habits",
            "/habits/{habit_id}",
            "/habits/{habit_id}/logs/{log_date}",
            "/routines",
            "/routines/{routine_id}",
        }
        assert expected.issubset(paths)

    def test_endpoints_require_auth(self, app_factory: Callable[..., FastAPI]) -> None:
        anon = TestClient(app_factory(habits_api.router, user_id=None))
        assert anon.get("/habits/plan").status_code == 401
        assert anon.get("/habits/heatmap").status_code == 401
        assert anon.get("/habits").status_code == 401
        assert anon.post("/habits", json={"title": "Water"}).status_code == 401
        assert (
            anon.patch(f"/habits/{_DUMMY_UUID}", json={"title": "X"}).status_code == 401
        )
        assert anon.delete(f"/habits/{_DUMMY_UUID}").status_code == 401
        assert anon.put(f"/habits/{_DUMMY_UUID}/logs/2026-12-14").status_code == 401
        assert anon.delete(f"/habits/{_DUMMY_UUID}/logs/2026-12-14").status_code == 401
        assert anon.get("/routines").status_code == 401
        assert anon.post("/routines", json={"name": "Morning"}).status_code == 401
        assert (
            anon.patch(f"/routines/{_DUMMY_UUID}", json={"name": "Evening"}).status_code
            == 401
        )

    @pytest.mark.parametrize(
        "payload",
        [
            {"title": "   ", "schedule_kind": "daily"},
            {"title": "x" * 121, "schedule_kind": "daily"},
            {"title": "Daily bad extra", "schedule_kind": "daily", "interval_days": 2},
            {"title": "Every N missing", "schedule_kind": "every_n_days"},
            {
                "title": "Every N too small",
                "schedule_kind": "every_n_days",
                "interval_days": 1,
            },
            {
                "title": "Custom empty",
                "schedule_kind": "custom_days",
                "days_of_week": [],
            },
            {
                "title": "Custom out of range",
                "schedule_kind": "custom_days",
                "days_of_week": [0, 8],
            },
            {
                "title": "Weekly bad target",
                "schedule_kind": "weekly_target",
                "target_per_period": 8,
            },
            {"title": "Monthly neither", "schedule_kind": "monthly"},
            {
                "title": "Monthly both",
                "schedule_kind": "monthly",
                "day_of_month": 1,
                "target_per_period": 2,
            },
            {"title": "Once missing date", "schedule_kind": "once"},
            {
                "title": "Spoofed coach source",
                "schedule_kind": "daily",
                "source": "coach",
            },
            {
                "title": "Unknown field forbidden",
                "schedule_kind": "daily",
                "unexpected": True,
            },
            {
                "title": "Bad routine UUID",
                "schedule_kind": "daily",
                "routine_id": "not-a-uuid",
            },
        ],
    )
    def test_create_habit_rejects_invalid_payloads_with_422(
        self,
        app_factory: Callable[..., FastAPI],
        payload: dict[str, object],
    ) -> None:
        client = TestClient(app_factory(habits_api.router, header_auth=True))
        with patch(
            "backend.ratelimit.check_rate_limit",
            new_callable=AsyncMock,
            return_value=RateLimitResult(allowed=True, remaining=59),
        ):
            resp = client.post("/habits", json=payload, headers=_auth(_DUMMY_UUID))
        assert resp.status_code == 422

    def test_malformed_uuids_and_query_bounds_return_422(
        self, app_factory: Callable[..., FastAPI]
    ) -> None:
        client = TestClient(app_factory(habits_api.router, header_auth=True))
        with patch(
            "backend.ratelimit.check_rate_limit",
            new_callable=AsyncMock,
            return_value=RateLimitResult(allowed=True, remaining=59),
        ):
            headers = _auth(_DUMMY_UUID)
            assert (
                client.patch(
                    "/habits/not-a-uuid", json={"title": "Updated"}, headers=headers
                ).status_code
                == 422
            )
            assert (
                client.delete("/habits/not-a-uuid", headers=headers).status_code == 422
            )
            assert (
                client.put(
                    "/habits/not-a-uuid/logs/2026-12-14",
                    json={"status": "done"},
                    headers=headers,
                ).status_code
                == 422
            )
            assert (
                client.delete(
                    "/habits/not-a-uuid/logs/2026-12-14", headers=headers
                ).status_code
                == 422
            )
            assert (
                client.put(
                    f"/habits/{_DUMMY_UUID}/logs/not-a-date",
                    json={"status": "done"},
                    headers=headers,
                ).status_code
                == 422
            )
            assert (
                client.put(
                    f"/habits/{_DUMMY_UUID}/logs/2026-12-14",
                    json={"status": "maybe"},
                    headers=headers,
                ).status_code
                == 422
            )
            assert (
                client.patch(
                    "/routines/not-a-uuid", json={"name": "Night"}, headers=headers
                ).status_code
                == 422
            )
            assert (
                client.get("/habits/heatmap?days=3", headers=headers).status_code == 422
            )
            assert (
                client.get("/habits/heatmap?days=113", headers=headers).status_code
                == 422
            )
            assert (
                client.get("/habits/heatmap?weeks=0", headers=headers).status_code
                == 422
            )
            assert (
                client.get("/habits/heatmap?weeks=17", headers=headers).status_code
                == 422
            )

    def test_rate_limiter_returns_429_with_retry_after(
        self, app_factory: Callable[..., FastAPI]
    ) -> None:
        client = TestClient(app_factory(habits_api.router, header_auth=True))
        with patch(
            "backend.ratelimit.check_rate_limit",
            new_callable=AsyncMock,
            return_value=RateLimitResult(allowed=False, remaining=0, retry_after_s=17),
        ):
            resp = client.get("/habits/plan", headers=_auth(_DUMMY_UUID))
        assert resp.status_code == 429
        assert resp.headers["Retry-After"] == "17"


# ---------------------------------------------------------------------------
# Live Postgres + Redis CRUD, logs, heatmap, routines, isolation, and perf
# ---------------------------------------------------------------------------


@_SKIP_DB
class TestHabitsApiLive:
    async def test_crud_all_seven_recurrence_kinds(
        self,
        app_factory: Callable[..., FastAPI],
        db_users: tuple[str, str],
    ) -> None:
        user_a, _ = db_users
        headers = _auth(user_a)
        anchor = date(2026, 12, 14)  # Monday

        payloads: list[dict[str, object]] = [
            {
                "title": "Drink 500ml water",
                "category": "hydration",
                "schedule_kind": "daily",
                "scheduled_time": "07:00:00",
                "active_from": anchor.isoformat(),
            },
            {
                "title": "Morning stretch",
                "category": "movement",
                "schedule_kind": "weekdays",
                "active_from": anchor.isoformat(),
            },
            {
                "title": "Evening walk",
                "category": "movement",
                "schedule_kind": "every_n_days",
                "interval_days": 2,
                "active_from": anchor.isoformat(),
            },
            {
                "title": "Strength circuit",
                "category": "movement",
                "schedule_kind": "custom_days",
                "days_of_week": [5, 1, 3],
                "active_from": anchor.isoformat(),
            },
            {
                "title": "Cardio session",
                "category": "movement",
                "schedule_kind": "weekly_target",
                "target_per_period": 3,
                "active_from": anchor.isoformat(),
            },
            {
                "title": "Monthly body check-in",
                "category": "mindfulness",
                "schedule_kind": "monthly",
                "day_of_month": 14,
                "active_from": anchor.isoformat(),
            },
            {
                "title": "Prep weekly groceries",
                "entry_kind": "daily_plan",
                "category": "nutrition",
                "schedule_kind": "once",
                "scheduled_date": anchor.isoformat(),
            },
        ]

        async with _make_async_client(app_factory) as client:
            created_ids: list[str] = []
            for payload in payloads:
                resp = await client.post("/habits", json=payload, headers=headers)
                assert resp.status_code == 201, resp.text
                body = resp.json()
                assert body["source"] == "user"
                assert body["schedule_kind"] == payload["schedule_kind"]
                if payload["schedule_kind"] == "custom_days":
                    assert body["days_of_week"] == [1, 3, 5]
                created_ids.append(body["id"])

            # GET /habits lists all 7 active habits
            list_resp = await client.get("/habits", headers=headers)
            assert list_resp.status_code == 200
            assert len(list_resp.json()) == 7

            # GET /habits/plan?date=2026-12-14 (Monday, day 14) schedules all 7
            plan_resp = await client.get(
                f"/habits/plan?date={anchor.isoformat()}", headers=headers
            )
            assert plan_resp.status_code == 200
            plan = plan_resp.json()
            assert plan["date"] == anchor.isoformat()
            assert plan["total_count"] == 7

            # Next day (Tue Dec 15): daily, weekdays, weekly_target = 3 items
            next_day = (anchor + timedelta(days=1)).isoformat()
            plan_next = await client.get(
                f"/habits/plan?date={next_day}", headers=headers
            )
            assert plan_next.status_code == 200
            assert plan_next.json()["total_count"] == 3

            # PATCH: switch every_n_days -> daily cleanly (auto-clears interval_days)
            every_n_id = created_ids[2]
            patch_resp = await client.patch(
                f"/habits/{every_n_id}",
                json={"title": "Daily walk", "schedule_kind": "daily"},
                headers=headers,
            )
            assert patch_resp.status_code == 200
            patched = patch_resp.json()
            assert patched["title"] == "Daily walk"
            assert patched["schedule_kind"] == "daily"
            assert patched["interval_days"] is None

            # PATCH with invalid schedule combo returns 422 (never 500)
            bad_patch = await client.patch(
                f"/habits/{every_n_id}",
                json={"schedule_kind": "weekly_target"},
                headers=headers,
            )
            assert bad_patch.status_code == 422

            # DELETE soft-archives without erasing from include_archived=true
            del_resp = await client.delete(f"/habits/{every_n_id}", headers=headers)
            assert del_resp.status_code == 204

            active_resp = await client.get("/habits", headers=headers)
            assert len(active_resp.json()) == 6

            all_resp = await client.get(
                "/habits?include_archived=true", headers=headers
            )
            assert len(all_resp.json()) == 7
            archived_item = next(h for h in all_resp.json() if h["id"] == every_n_id)
            assert archived_item["archived_at"] is not None

    async def test_idempotent_logs_and_heatmap_cell_transitions(
        self,
        app_factory: Callable[..., FastAPI],
        db_users: tuple[str, str],
    ) -> None:
        user_a, _ = db_users
        headers = _auth(user_a)
        today = date.today()
        anchor = today - timedelta(days=10)  # Even offset -> today is scheduled!

        async with _make_async_client(app_factory) as client:
            # Create one daily habit and one alternate-day habit
            daily_resp = await client.post(
                "/habits",
                json={
                    "title": "Hydrate",
                    "schedule_kind": "daily",
                    "active_from": anchor.isoformat(),
                },
                headers=headers,
            )
            assert daily_resp.status_code == 201
            daily_id = daily_resp.json()["id"]

            alt_resp = await client.post(
                "/habits",
                json={
                    "title": "Alternate run",
                    "schedule_kind": "every_n_days",
                    "interval_days": 2,
                    "active_from": anchor.isoformat(),
                },
                headers=headers,
            )
            assert alt_resp.status_code == 201
            alt_id = alt_resp.json()["id"]

            day_iso = today.isoformat()
            # 1) Empty body PUT defaults to done
            put1 = await client.put(
                f"/habits/{daily_id}/logs/{day_iso}", headers=headers
            )
            assert put1.status_code == 200
            log1 = put1.json()
            assert log1["status"] == "done"

            # 2) Repeat PUT done -> idempotent (same row id)
            put2 = await client.put(
                f"/habits/{daily_id}/logs/{day_iso}",
                json={"status": "done"},
                headers=headers,
            )
            assert put2.status_code == 200
            assert put2.json()["id"] == log1["id"]
            assert put2.json()["status"] == "done"

            # Heatmap with ?weeks=16 returns 112 cells, today is "done"
            hm_weeks = await client.get("/habits/heatmap?weeks=16", headers=headers)
            assert hm_weeks.status_code == 200
            hm_body = hm_weeks.json()
            assert "habits" in hm_body
            daily_hm = next(
                h for h in hm_body["habits"] if h["habit"]["id"] == daily_id
            )
            alt_hm = next(h for h in hm_body["habits"] if h["habit"]["id"] == alt_id)
            assert len(daily_hm["cells"]) == 112
            assert daily_hm["cells"][-1] == {"date": day_iso, "state": "done"}
            # Alternate habit: yesterday (offset 9) is an off-day -> "rest"
            yesterday_iso = (today - timedelta(days=1)).isoformat()
            assert alt_hm["cells"][-2] == {"date": yesterday_iso, "state": "rest"}

            # 3) Transition done -> skipped (same row id, cell becomes "rest")
            put3 = await client.put(
                f"/habits/{daily_id}/logs/{day_iso}",
                json={"status": "skipped"},
                headers=headers,
            )
            assert put3.status_code == 200
            assert put3.json()["id"] == log1["id"]
            assert put3.json()["status"] == "skipped"

            hm_skip = await client.get("/habits/heatmap?days=42", headers=headers)
            assert hm_skip.status_code == 200
            daily_hm_skip = next(
                h for h in hm_skip.json()["habits"] if h["habit"]["id"] == daily_id
            )
            assert len(daily_hm_skip["cells"]) == 42
            assert daily_hm_skip["cells"][-1] == {"date": day_iso, "state": "rest"}

            # 4) DELETE unchecks -> cell flips cleanly to "missed"
            del_log = await client.delete(
                f"/habits/{daily_id}/logs/{day_iso}", headers=headers
            )
            assert del_log.status_code == 204

            # Idempotent second DELETE still succeeds cleanly
            del_log_again = await client.delete(
                f"/habits/{daily_id}/logs/{day_iso}", headers=headers
            )
            assert del_log_again.status_code == 204

            hm_after = await client.get("/habits/heatmap?days=42", headers=headers)
            daily_hm_after = next(
                h for h in hm_after.json()["habits"] if h["habit"]["id"] == daily_id
            )
            assert daily_hm_after["cells"][-1] == {"date": day_iso, "state": "missed"}

    async def test_cross_user_isolation(
        self,
        app_factory: Callable[..., FastAPI],
        db_users: tuple[str, str],
    ) -> None:
        user_a, user_b = db_users
        headers_a = _auth(user_a)
        headers_b = _auth(user_b)
        today_iso = date.today().isoformat()

        async with _make_async_client(app_factory) as client:
            routine_a = (
                await client.post(
                    "/routines",
                    json={"name": "Morning", "icon": "sun"},
                    headers=headers_a,
                )
            ).json()
            habit_a = (
                await client.post(
                    "/habits",
                    json={
                        "title": "Secret morning habit",
                        "schedule_kind": "daily",
                        "routine_id": routine_a["id"],
                    },
                    headers=headers_a,
                )
            ).json()
            hid = habit_a["id"]
            rid = routine_a["id"]

            # User B cannot mutate or log User A's habit or routine (all 404)
            assert (
                await client.patch(
                    f"/habits/{hid}", json={"title": "Hijacked"}, headers=headers_b
                )
            ).status_code == 404
            assert (
                await client.delete(f"/habits/{hid}", headers=headers_b)
            ).status_code == 404
            assert (
                await client.put(
                    f"/habits/{hid}/logs/{today_iso}",
                    json={"status": "done"},
                    headers=headers_b,
                )
            ).status_code == 404
            assert (
                await client.delete(
                    f"/habits/{hid}/logs/{today_iso}", headers=headers_b
                )
            ).status_code == 404
            assert (
                await client.patch(
                    f"/routines/{rid}", json={"name": "Stolen"}, headers=headers_b
                )
            ).status_code == 404
            # User B cannot attach a habit to User A's routine
            assert (
                await client.post(
                    "/habits",
                    json={
                        "title": "Mine",
                        "schedule_kind": "daily",
                        "routine_id": rid,
                    },
                    headers=headers_b,
                )
            ).status_code == 404

            # User B sees none of User A's data in list, plan, heatmap, or routines
            assert (await client.get("/habits", headers=headers_b)).json() == []
            assert (await client.get("/routines", headers=headers_b)).json() == []
            plan_b = (
                await client.get(f"/habits/plan?date={today_iso}", headers=headers_b)
            ).json()
            assert plan_b["items"] == []
            assert plan_b["total_count"] == 0
            hm_b = (
                await client.get("/habits/heatmap?days=42", headers=headers_b)
            ).json()
            assert hm_b == {"habits": []}

    async def test_routines_crud_and_habit_assignment(
        self,
        app_factory: Callable[..., FastAPI],
        db_users: tuple[str, str],
    ) -> None:
        user_a, _ = db_users
        headers = _auth(user_a)

        async with _make_async_client(app_factory) as client:
            create_r = await client.post(
                "/routines",
                json={"name": "Morning", "icon": "sun", "sort_order": 1},
                headers=headers,
            )
            assert create_r.status_code == 201
            routine = create_r.json()
            assert routine["name"] == "Morning"
            assert routine["icon"] == "sun"

            # Create habit linked to routine
            create_h = await client.post(
                "/habits",
                json={
                    "title": "Sunlight walk",
                    "schedule_kind": "daily",
                    "routine_id": routine["id"],
                },
                headers=headers,
            )
            assert create_h.status_code == 201
            habit = create_h.json()
            assert habit["routine_id"] == routine["id"]
            assert habit["routine_name"] == "Morning"

            # Rename routine via PATCH -> habit listing reflects new name
            patch_r = await client.patch(
                f"/routines/{routine['id']}",
                json={"name": "AM Ritual", "sort_order": 0},
                headers=headers,
            )
            assert patch_r.status_code == 200
            assert patch_r.json()["name"] == "AM Ritual"

            listed = (await client.get("/habits", headers=headers)).json()
            assert listed[0]["routine_name"] == "AM Ritual"

            # Detach habit from routine via PATCH routine_id=null
            detach = await client.patch(
                f"/habits/{habit['id']}",
                json={"routine_id": None},
                headers=headers,
            )
            assert detach.status_code == 200
            assert detach.json()["routine_id"] is None
            assert detach.json()["routine_name"] is None

            # Archive routine -> hidden from default GET /routines
            arch_r = await client.patch(
                f"/routines/{routine['id']}",
                json={"archived": True},
                headers=headers,
            )
            assert arch_r.status_code == 200
            assert arch_r.json()["archived_at"] is not None
            assert (await client.get("/routines", headers=headers)).json() == []
            assert (
                len(
                    (
                        await client.get(
                            "/routines?include_archived=true", headers=headers
                        )
                    ).json()
                )
                == 1
            )

    async def test_heatmap_p95_under_100ms_and_concurrent_plan_reads(
        self,
        app_factory: Callable[..., FastAPI],
        db_users: tuple[str, str],
    ) -> None:
        """Perf: 20 sequential 112-day heatmaps (<100ms p95) and 20 concurrent plans."""
        user_a, _ = db_users
        headers = _auth(user_a)
        today = date.today()
        anchor = today - timedelta(days=111)

        async with _make_async_client(app_factory) as client:
            habit_ids: list[str] = []
            for idx in range(10):
                resp = await client.post(
                    "/habits",
                    json={
                        "title": f"Perf habit {idx}",
                        "schedule_kind": "daily" if idx % 2 == 0 else "every_n_days",
                        "interval_days": None if idx % 2 == 0 else 2,
                        "active_from": anchor.isoformat(),
                    },
                    headers=headers,
                )
                assert resp.status_code == 201
                habit_ids.append(resp.json()["id"])

            # Seed 10 habits x 112 days = 1,120 log rows directly for fast setup
            session_factory = get_session()
            async with session_factory() as session:
                session.add_all(
                    [
                        HabitLog(
                            user_id=user_a,
                            habit_id=hid,
                            log_date=anchor + timedelta(days=d),
                            status="done",
                            source="user",
                        )
                        for hid in habit_ids
                        for d in range(112)
                    ]
                )
                await session.commit()

            # Warm up pool + Redis connection
            warm = await client.get("/habits/heatmap?days=112", headers=headers)
            assert warm.status_code == 200
            assert len(warm.json()["habits"]) == 10
            assert len(warm.json()["habits"][0]["cells"]) == 112

            # 20 sequential GET /habits/heatmap?days=112
            latencies_ms: list[float] = []
            for _ in range(20):
                t0 = time.perf_counter()
                resp = await client.get("/habits/heatmap?days=112", headers=headers)
                elapsed_ms = (time.perf_counter() - t0) * 1000.0
                assert resp.status_code == 200
                latencies_ms.append(elapsed_ms)

            latencies_ms.sort()
            p95_idx = min(
                math.ceil(0.95 * len(latencies_ms)) - 1, len(latencies_ms) - 1
            )
            p95_ms = latencies_ms[p95_idx]
            assert p95_ms < 100.0, (
                f"GET /habits/heatmap?days=112 p95={p95_ms:.2f}ms exceeded 100ms "
                f"(samples={[round(x, 2) for x in latencies_ms]})"
            )

            # 20 concurrent GET /habits/plan calls -> zero 5xx errors
            plan_responses = await asyncio.gather(
                *[client.get("/habits/plan", headers=headers) for _ in range(20)]
            )
            assert all(r.status_code == 200 for r in plan_responses)
            assert all(r.json()["total_count"] >= 5 for r in plan_responses)
