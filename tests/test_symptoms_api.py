"""Integration tests for the symptom-logging API against a live Postgres.

These exercise behavior end-to-end (ownership, soft delete, PATCH partial-
update semantics, ordering, severity-band boundaries) rather than mocking
the session, because those are exactly the places a mock can hide a bug.
Skipped unless DATABASE_URL was deliberately set (see
tests/conftest.py::DATABASE_URL_PRESET and CLAUDE.md's throwaway-db recipe).

Uses httpx.AsyncClient over ASGITransport, not fastapi.testclient.TestClient:
TestClient drives the app from its own internal event loop, which doesn't
match the loop pytest-asyncio gives each async test its DB setup/teardown
runs on, and asyncpg connections can't cross event loops.
"""

from __future__ import annotations

import uuid
from collections.abc import AsyncGenerator
from datetime import UTC, datetime, timedelta

import pytest
from fastapi import FastAPI
from httpx import ASGITransport, AsyncClient
from sqlalchemy import delete

from backend.api import symptoms as symptoms_api
from backend.core.nutrition_day import nutrition_today
from backend.db.models import SymptomLog, UserGoal
from backend.db.session import dispose_engine, get_session
from tests.conftest import DATABASE_URL_PRESET

pytestmark = [
    pytest.mark.integration,
    pytest.mark.skipif(not DATABASE_URL_PRESET, reason="DATABASE_URL not set"),
]


@pytest.fixture(autouse=True)
async def _fresh_engine_per_test() -> AsyncGenerator[None]:
    """Dispose the cached engine after every test so none crosses a loop."""
    yield
    await dispose_engine()


@pytest.fixture
async def owner() -> AsyncGenerator[str]:
    """Create a throwaway user_goal row (symptom_log's owning FK) and clean up."""
    user_id = str(uuid.uuid4())
    session_factory = get_session()
    async with session_factory() as db:
        db.add(UserGoal(user_id=user_id))
        await db.commit()
    yield user_id
    async with session_factory() as db:
        await db.execute(delete(UserGoal).where(UserGoal.user_id == user_id))
        await db.commit()


def _client_for(user_id: str) -> AsyncClient:
    app = FastAPI()
    app.include_router(symptoms_api.router)
    app.dependency_overrides[symptoms_api.get_current_user_id] = lambda: user_id
    return AsyncClient(transport=ASGITransport(app=app), base_url="http://test")


async def test_create_defaults_logged_on_and_source(owner: str) -> None:
    async with _client_for(owner) as client:
        resp = await client.post("/symptoms", json={"label": "Headache"})
    assert resp.status_code == 201
    body = resp.json()
    assert body["source"] == "app"
    assert body["logged_on"] == nutrition_today().isoformat()
    assert body["symptom_slug"] == "headache"
    assert body["severity"] is None
    assert body["severity_band"] is None


async def test_create_blank_slug_label_is_422_not_500(owner: str) -> None:
    async with _client_for(owner) as client:
        resp = await client.post("/symptoms", json={"label": "???"})
    assert resp.status_code == 422


async def test_create_cannot_override_source(owner: str) -> None:
    async with _client_for(owner) as client:
        resp = await client.post(
            "/symptoms", json={"label": "Nausea", "source": "coach"}
        )
    # source isn't a field on the request model at all -> rejected by
    # extra="forbid", never silently accepted.
    assert resp.status_code == 422


@pytest.mark.parametrize(
    "severity,expected_band",
    [
        (1, "mild"),
        (3, "mild"),
        (4, "moderate"),
        (6, "moderate"),
        (7, "severe"),
        (10, "severe"),
    ],
)
async def test_severity_band_boundaries(
    owner: str, severity: int, expected_band: str
) -> None:
    async with _client_for(owner) as client:
        resp = await client.post(
            "/symptoms", json={"label": "Fatigue", "severity": severity}
        )
    assert resp.status_code == 201
    assert resp.json()["severity_band"] == expected_band


async def test_severity_band_null_when_severity_null(owner: str) -> None:
    async with _client_for(owner) as client:
        resp = await client.post("/symptoms", json={"label": "Fatigue"})
    assert resp.json()["severity"] is None
    assert resp.json()["severity_band"] is None


async def test_patch_absent_field_leaves_severity_untouched(owner: str) -> None:
    async with _client_for(owner) as client:
        created = (
            await client.post("/symptoms", json={"label": "Migraine", "severity": 5})
        ).json()
        resp = await client.patch(
            f"/symptoms/{created['symptom_id']}", json={"note": "woke me up"}
        )
    assert resp.status_code == 200
    body = resp.json()
    assert body["severity"] == 5
    assert body["severity_band"] == "moderate"
    assert body["note"] == "woke me up"


async def test_patch_explicit_null_clears_severity(owner: str) -> None:
    async with _client_for(owner) as client:
        created = (
            await client.post("/symptoms", json={"label": "Migraine", "severity": 5})
        ).json()
        resp = await client.patch(
            f"/symptoms/{created['symptom_id']}", json={"severity": None}
        )
    assert resp.status_code == 200
    body = resp.json()
    assert body["severity"] is None
    assert body["severity_band"] is None


async def test_patch_sets_severity_on_null_severity_row(owner: str) -> None:
    async with _client_for(owner) as client:
        created = (await client.post("/symptoms", json={"label": "Bloating"})).json()
        assert created["severity"] is None
        resp = await client.patch(
            f"/symptoms/{created['symptom_id']}", json={"severity": 8}
        )
    assert resp.status_code == 200
    body = resp.json()
    assert body["severity"] == 8
    assert body["severity_band"] == "severe"


async def test_patch_clearing_body_sites_yields_empty_list_not_null(owner: str) -> None:
    async with _client_for(owner) as client:
        created = (
            await client.post(
                "/symptoms",
                json={
                    "label": "Joint pain",
                    "body_sites": [{"region": "knee", "side": "left"}],
                },
            )
        ).json()
        resp = await client.patch(
            f"/symptoms/{created['symptom_id']}", json={"body_sites": None}
        )
    assert resp.status_code == 200
    assert resp.json()["body_sites"] == []


async def test_patch_other_users_row_is_404(owner: str) -> None:
    other_user_id = str(uuid.uuid4())
    session_factory = get_session()
    async with session_factory() as db:
        db.add(UserGoal(user_id=other_user_id))
        await db.commit()
    try:
        async with _client_for(owner) as owner_client:
            created = (
                await owner_client.post("/symptoms", json={"label": "Rash"})
            ).json()

        async with _client_for(other_user_id) as attacker_client:
            resp = await attacker_client.patch(
                f"/symptoms/{created['symptom_id']}", json={"severity": 1}
            )
            assert resp.status_code == 404
            resp = await attacker_client.delete(f"/symptoms/{created['symptom_id']}")
            assert resp.status_code == 404
    finally:
        async with session_factory() as db:
            await db.execute(delete(UserGoal).where(UserGoal.user_id == other_user_id))
            await db.commit()


async def test_delete_is_soft(owner: str) -> None:
    async with _client_for(owner) as client:
        created = (await client.post("/symptoms", json={"label": "Dizziness"})).json()

        resp = await client.delete(f"/symptoms/{created['symptom_id']}")
        assert resp.status_code == 204

        # Gone from the list.
        listed = (await client.get("/symptoms")).json()
        assert created["symptom_id"] not in {row["symptom_id"] for row in listed}

        # A second delete is a 404, not a second soft-delete.
        resp = await client.delete(f"/symptoms/{created['symptom_id']}")
        assert resp.status_code == 404

    # Still in the table, with deleted_at set.
    session_factory = get_session()
    async with session_factory() as db:
        row = await db.get(SymptomLog, created["symptom_id"])
        assert row is not None
        assert row.deleted_at is not None


async def test_list_orders_newest_first_and_defaults_range(owner: str) -> None:
    today = nutrition_today()
    session_factory = get_session()
    async with session_factory() as db:
        db.add_all(
            [
                SymptomLog(
                    user_id=owner,
                    symptom_slug="old",
                    label="Old",
                    logged_on=today - timedelta(days=5),
                    body_sites=[],
                    source="app",
                ),
                SymptomLog(
                    user_id=owner,
                    symptom_slug="new",
                    label="New",
                    logged_on=today,
                    body_sites=[],
                    source="app",
                ),
                SymptomLog(
                    user_id=owner,
                    symptom_slug="too_old",
                    label="TooOld",
                    logged_on=today - timedelta(days=40),
                    body_sites=[],
                    source="app",
                ),
            ]
        )
        await db.commit()

    async with _client_for(owner) as client:
        resp = await client.get("/symptoms")
        assert resp.status_code == 200
        body = resp.json()
        slugs = [row["symptom_slug"] for row in body]
        assert slugs.index("new") < slugs.index("old")
        # Default 30-day range excludes the 40-day-old row.
        assert "too_old" not in slugs

        # An explicit range reaches it.
        resp = await client.get(
            "/symptoms",
            params={"start": (today - timedelta(days=45)).isoformat()},
        )
        assert "too_old" in [row["symptom_slug"] for row in resp.json()]


async def test_suggestions_recent_first_not_repeated_in_catalog(owner: str) -> None:
    now = datetime.now(UTC)
    session_factory = get_session()
    async with session_factory() as db:
        db.add_all(
            [
                SymptomLog(
                    user_id=owner,
                    symptom_slug="headache",
                    label="Headache",
                    logged_on=nutrition_today(),
                    body_sites=[],
                    source="app",
                    created_at=now - timedelta(hours=2),
                ),
                SymptomLog(
                    user_id=owner,
                    symptom_slug="bloating",
                    label="Bloating",
                    logged_on=nutrition_today(),
                    body_sites=[],
                    source="app",
                    created_at=now - timedelta(hours=1),
                ),
            ]
        )
        await db.commit()

    async with _client_for(owner) as client:
        resp = await client.get("/symptoms/suggestions")
    assert resp.status_code == 200
    body = resp.json()
    recent_slugs = [item["slug"] for item in body["recent"]]
    # Most-recently-used first.
    assert recent_slugs.index("bloating") < recent_slugs.index("headache")

    # Both recent slugs are catalog entries too, but must not repeat there.
    catalog_slugs = {
        item["slug"] for entries in body["catalog"].values() for item in entries
    }
    assert "headache" not in catalog_slugs
    assert "bloating" not in catalog_slugs
    # Something else from the catalog is still present.
    assert any(
        item["slug"] == "migraine"
        for entries in body["catalog"].values()
        for item in entries
    )


async def test_suggestions_includes_severity_bands_for_the_slider(owner: str) -> None:
    """The sheet's slider maps severity to a band word via this field.

    One round trip serves both the picker and the thresholds — the client
    must never hardcode or guess them (see android LogSymptomSheet).
    """
    async with _client_for(owner) as client:
        resp = await client.get("/symptoms/suggestions")
    assert resp.status_code == 200
    body = resp.json()
    assert body["severity_bands"] == [
        {"band": "mild", "min": 1, "max": 3},
        {"band": "moderate", "min": 4, "max": 6},
        {"band": "severe", "min": 7, "max": 10},
    ]


async def test_body_sites_must_be_typed_regions_not_free_text(owner: str) -> None:
    """A body site is a named region plus a side, never arbitrary text.

    The body map is only an input method over a closed region set, so a
    client cannot invent one and break trend grouping later.
    """
    async with _client_for(owner) as client:
        free_text = await client.post(
            "/symptoms", json={"label": "Rash", "body_sites": ["somewhere"]}
        )
        unknown_region = await client.post(
            "/symptoms",
            json={
                "label": "Rash",
                "body_sites": [{"region": "spleen", "side": "front"}],
            },
        )
        valid = await client.post(
            "/symptoms",
            json={
                "label": "Migraine",
                "body_sites": [{"region": "head", "side": "left"}],
            },
        )
    assert free_text.status_code == 422
    assert unknown_region.status_code == 422
    assert valid.status_code == 201
    assert valid.json()["body_sites"] == [{"region": "head", "side": "left"}]


async def test_a_zero_minute_duration_is_rejected_at_the_boundary(owner: str) -> None:
    """422, not a 500 from the ck_symptom_log_duration_min CHECK or int32 overflow.

    The database refuses `duration_min <= 0` and values above int32 max, so the
    request model has to refuse them first or the client gets an opaque 500.
    """
    async with _client_for(owner) as client:
        zero = await client.post(
            "/symptoms", json={"label": "Headache", "duration_min": 0}
        )
        too_long = await client.post(
            "/symptoms", json={"label": "Headache", "duration_min": 10081}
        )
        positive = await client.post(
            "/symptoms", json={"label": "Headache", "duration_min": 30}
        )
        max_valid = await client.post(
            "/symptoms", json={"label": "Headache", "duration_min": 10080}
        )
    assert zero.status_code == 422
    assert too_long.status_code == 422
    assert positive.status_code == 201
    assert max_valid.status_code == 201


async def test_malformed_symptom_id_returns_422(owner: str) -> None:
    async with _client_for(owner) as client:
        patch_resp = await client.patch("/symptoms/not-a-uuid", json={"severity": 3})
        delete_resp = await client.delete("/symptoms/not-a-uuid")
    assert patch_resp.status_code == 422
    assert delete_resp.status_code == 422
