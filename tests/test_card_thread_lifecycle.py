"""What a meal card leaves in the checkpointer, and when it is removed.

A card's LangGraph thread is saved once per turn (durability="exit"), never
holds the photo, and is deleted when the card ends. Threads nobody finishes
are removed by the idle sweep (db/checkpointer.py delete_idle_threads).

The graph tests use the real compiled graph on an InMemorySaver, with the
model calls, USDA lookup and meal insert mocked.
"""

from __future__ import annotations

import os
import pickle
import uuid
from collections.abc import Iterator
from datetime import UTC, datetime, timedelta
from typing import Any
from unittest.mock import AsyncMock, MagicMock, patch

import psycopg
import pytest
from langgraph.checkpoint.base import empty_checkpoint
from langgraph.checkpoint.memory import InMemorySaver

from backend import tracing
from backend.agent.food.usda import USDAResult
from backend.agent.meal_logging import graph as graph_module
from backend.agent.meal_logging import handler
from backend.agent.meal_logging.meals import (
    ExtractionResult,
    FoodEntity,
    ImageClassification,
    MealLogResult,
)

pytestmark = pytest.mark.usefixtures("no_meal_warnings")

_USER = "user-1"
_THREAD = f"{_USER}:convo-1"
_CONFIG = {"configurable": {"thread_id": _THREAD, "user_id": _USER}}
# Long enough to find unambiguously in the serialised checkpoint bytes.
_PHOTO = "PHOTO-BYTES-" * 300


def _usda(entities: list[FoodEntity]) -> list[USDAResult]:
    return [
        USDAResult(
            fdc_id=1,
            food_name=e.food_name,
            qty_g=e.qty_g,
            match_confidence=1.0,
            candidates=[],
            kcal=100.0,
            protein_g=5.0,
            carbs_g=10.0,
            fat_g=3.0,
            fiber_g=1.0,
            nutrients={},
        )
        for e in entities
    ]


@pytest.fixture
def mocked_tools() -> Iterator[MagicMock]:
    """Mock every model call, the USDA lookup and the meal insert."""
    logged = AsyncMock(
        return_value=MealLogResult(
            meal_id="meal-1",
            meal_type="breakfast",
            n_items=1,
            kcal=100.0,
            protein_g=5.0,
            carbs_g=10.0,
            fat_g=3.0,
            fiber_g=1.0,
            message="Logged.",
        )
    )
    extraction = ExtractionResult(
        entities=[FoodEntity(food_name="toast", qty_g=30, unit="g")]
    )
    with (
        patch.object(
            graph_module,
            "classify_food_image",
            return_value=ImageClassification(
                is_food=True, food_items=["toast"], ingredients=[]
            ),
        ),
        patch.object(graph_module, "extract_entities", return_value=extraction),
        patch.object(graph_module, "apply_correction", return_value=extraction),
        patch.object(graph_module, "find_saved_meal", AsyncMock(return_value=None)),
        patch.object(graph_module, "usda_lookup_batch", AsyncMock(side_effect=_usda)),
        patch.object(graph_module, "_auto_decompose_enabled", return_value=False),
        patch.object(graph_module, "log_meal", logged),
        patch.object(handler, "consume_llm_credit", AsyncMock(return_value=True)),
    ):
        yield logged


def _checkpoint_count(saver: InMemorySaver) -> int:
    return sum(len(ns) for thread in saver.storage.values() for ns in thread.values())


def _stored_bytes(saver: InMemorySaver) -> bytes:
    return pickle.dumps((dict(saver.storage), dict(saver.writes), dict(saver.blobs)))


async def _turn(
    graph: Any, text: str, *, paused: bool, image: str | None = None
) -> dict[str, Any]:
    return await handler.handle_meal_logging(
        graph, _CONFIG, text, _USER, image, paused, meal_type="breakfast"
    )


async def test_a_photo_card_is_saved_once_and_without_the_photo(mocked_tools):
    saver = InMemorySaver()
    graph = graph_module.build_graph(saver)

    response = await _turn(graph, "", paused=False, image=_PHOTO)

    assert response["paused"] is True
    assert _checkpoint_count(saver) == 1
    assert b"PHOTO-BYTES-" not in _stored_bytes(saver)


async def test_a_text_card_is_saved_once_per_turn(mocked_tools):
    saver = InMemorySaver()
    graph = graph_module.build_graph(saver)

    await _turn(graph, "toast", paused=False)
    assert _checkpoint_count(saver) == 1

    # A correction re-presents the card: one update plus one save at the pause.
    await _turn(graph, "make it 60 g of toast", paused=True)
    assert (await graph.aget_state(_CONFIG)).next
    assert _checkpoint_count(saver) == 3


@pytest.mark.parametrize("reply", ["yes", "cancel"])
async def test_confirming_or_cancelling_deletes_the_thread(mocked_tools, reply):
    saver = InMemorySaver()
    graph = graph_module.build_graph(saver)
    await _turn(graph, "toast", paused=False)
    assert _THREAD in saver.storage

    response = await _turn(graph, reply, paused=True)

    assert response["paused"] is False
    assert _THREAD not in saver.storage
    assert not any(key[0] == _THREAD for key in saver.writes)
    assert not any(key[0] == _THREAD for key in saver.blobs)
    assert mocked_tools.await_count == (1 if reply == "yes" else 0)


async def test_a_photo_without_food_deletes_the_thread(mocked_tools):
    saver = InMemorySaver()
    graph = graph_module.build_graph(saver)
    not_food = ImageClassification(
        is_food=False, food_items=[], ingredients=[], reason="A cat."
    )

    with patch.object(graph_module, "classify_food_image", return_value=not_food):
        response = await _turn(graph, "", paused=False, image=_PHOTO)

    assert response["paused"] is False
    assert "couldn't identify food" in response["message"]
    assert _THREAD not in saver.storage


async def test_a_new_card_on_a_finished_thread_starts_clean(mocked_tools):
    saver = InMemorySaver()
    graph = graph_module.build_graph(saver)
    await _turn(graph, "toast", paused=False)
    await _turn(graph, "yes", paused=True)

    response = await _turn(graph, "toast", paused=False)

    assert response["paused"] is True
    state = await graph.aget_state(_CONFIG)
    assert state.values.get("meal_id") is None
    assert _checkpoint_count(saver) == 1


async def test_a_failed_delete_does_not_fail_the_turn(capfire):
    saver = InMemorySaver()
    failure = psycopg.OperationalError("connection is closed")

    with (
        patch.object(saver, "adelete_thread", AsyncMock(side_effect=failure)),
        tracing.stage_span(tracing.TURN),
    ):
        await handler.end_thread(saver, _THREAD)

    span = next(
        s
        for s in capfire.exporter.exported_spans
        if s.name == tracing.TURN
        and not (s.attributes or {}).get("logfire.span_type") == "pending_span"
    )
    assert span.attributes["handled_error"] == "end_thread"


@pytest.mark.parametrize("checkpointer", [None, True])
async def test_a_graph_without_its_own_saver_has_nothing_to_delete(checkpointer):
    await handler.end_thread(checkpointer, _THREAD)


# ---------------------------------------------------------------------------
# The idle sweep, against the local throwaway Postgres
# ---------------------------------------------------------------------------


@pytest.fixture
async def postgres_saver() -> Any:
    """An AsyncPostgresSaver on the local test database, tables set up."""
    from langgraph.checkpoint.postgres.aio import AsyncPostgresSaver
    from sqlalchemy.engine import make_url

    url = os.environ.get("DATABASE_URL", "")
    if not url:
        pytest.skip("DATABASE_URL not set")
    if make_url(url).host not in {"127.0.0.1", "localhost"}:
        pytest.skip("DATABASE_URL is not a local throwaway database")
    psycopg_url = url.replace("postgresql+asyncpg://", "postgresql://")
    async with AsyncPostgresSaver.from_conn_string(psycopg_url) as saver:
        await saver.setup()
        yield saver


async def _put_thread(saver: Any, thread_id: str, age: timedelta) -> None:
    """Write one checkpoint with a pending write, timestamped `age` ago."""
    checkpoint = empty_checkpoint()
    checkpoint["ts"] = (datetime.now(UTC) - age).isoformat()
    checkpoint["channel_values"] = {"entities": [{"food_name": "toast"}]}
    config = {"configurable": {"thread_id": thread_id, "checkpoint_ns": ""}}
    saved = await saver.aput(config, checkpoint, {}, {"entities": "1"})
    await saver.aput_writes(saved, [("messages", "hello")], task_id="task-1")


async def _rows(session: Any, thread_id: str) -> dict[str, int]:
    from sqlalchemy import text

    counts = {}
    for table in ("checkpoints", "checkpoint_blobs", "checkpoint_writes"):
        result = await session.execute(
            text(f"SELECT count(*) FROM {table} WHERE thread_id = :t"),  # noqa: S608
            {"t": thread_id},
        )
        counts[table] = result.scalar_one()
    return counts


async def test_the_sweep_deletes_idle_threads_and_keeps_recent_ones(postgres_saver):
    from backend.db.checkpointer import delete_idle_threads
    from backend.db.session import dispose_engine, get_session

    idle = f"sweep-test-idle-{uuid.uuid4()}"
    recent = f"sweep-test-recent-{uuid.uuid4()}"
    await _put_thread(postgres_saver, idle, timedelta(hours=200))
    await _put_thread(postgres_saver, recent, timedelta(hours=1))
    try:
        async with get_session()() as session:
            assert all((await _rows(session, idle)).values())
            deleted = await delete_idle_threads(session, idle_hours=168)
            await session.commit()

            assert deleted >= 1
            assert await _rows(session, idle) == dict.fromkeys(
                ("checkpoints", "checkpoint_blobs", "checkpoint_writes"), 0
            )
            assert all((await _rows(session, recent)).values())
    finally:
        await postgres_saver.adelete_thread(idle)
        await postgres_saver.adelete_thread(recent)
        await dispose_engine()
