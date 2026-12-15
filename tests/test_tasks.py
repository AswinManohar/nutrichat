from __future__ import annotations

from datetime import date
from unittest.mock import AsyncMock, MagicMock, patch


def _mock_session_factory(session: MagicMock) -> MagicMock:
    session.__aenter__ = AsyncMock(return_value=session)
    session.__aexit__ = AsyncMock(return_value=False)
    return MagicMock(return_value=session)


async def test_build_nutrient_checkup_persists_summary_fields():
    from backend.workers.tasks import _build_nutrient_checkup

    user_row = MagicMock(user_id="user-1")
    users_result = MagicMock()
    users_result.all.return_value = [user_row]

    session = MagicMock()
    session.execute = AsyncMock(return_value=users_result)
    session.commit = AsyncMock()
    factory = _mock_session_factory(session)

    nutrients = {
        "Protein": {
            "avg": 20.0,
            "prev_avg": 20.0,
            "unit": "g",
            "trend_pct": 0.0,
            "direction": "flat",
            "rda_pct": 40.0,
        },
    }
    notable = [{"name": "Protein", "rda_pct": 40.0, "status": "under"}]
    summary_text = (
        "This week, your Protein intake is at 40% of the daily target — "
        "consider eating more lean meat, eggs, beans, or dairy."
    )

    with (
        patch("backend.workers.tasks.get_session", return_value=factory),
        patch(
            "backend.workers.tasks.get_nutrient_checkup_aggregates",
            new_callable=AsyncMock,
            return_value=nutrients,
        ),
        patch(
            "backend.workers.tasks.summarize_nutrient_checkup",
            return_value=(notable, summary_text),
        ),
    ):
        await _build_nutrient_checkup(date(2026, 6, 14))

    # Second execute call is the upsert; inspect its compiled parameters.
    upsert_call = session.execute.call_args_list[1]
    stmt = upsert_call[0][0]
    compiled = stmt.compile()
    params = compiled.params
    assert params["notable_nutrients"] == notable
    assert params["summary_text"] == summary_text


async def test_send_daily_summary_telegram_sends_and_marks_sent():
    from backend.workers.tasks import _send_daily_summary_telegram

    row = MagicMock(chat_id=123456, user_id="user-1", summary_text="Eat more fiber!")
    select_result = MagicMock()
    select_result.all.return_value = [row]

    session = MagicMock()
    session.execute = AsyncMock(return_value=select_result)
    session.commit = AsyncMock()
    factory = _mock_session_factory(session)

    bot = MagicMock()
    bot.send_message = AsyncMock()
    bot.__aenter__ = AsyncMock(return_value=bot)
    bot.__aexit__ = AsyncMock(return_value=False)

    with (
        patch("backend.workers.tasks.get_session", return_value=factory),
        patch("backend.telegram.bot.build_bot", return_value=bot),
    ):
        await _send_daily_summary_telegram(date(2026, 6, 14))

    bot.send_message.assert_awaited_once_with(123456, "Eat more fiber!")
    # Second execute call is the UPDATE marking telegram_sent_at.
    update_call = session.execute.call_args_list[1]
    stmt = str(update_call[0][0])
    assert "telegram_sent_at" in stmt
    session.commit.assert_awaited()


async def test_extract_and_store_facts_embeds_before_opening_db_session():
    from backend.workers.tasks import _extract_and_store_facts, _ExtractedFacts

    events: list[str] = []

    async def fake_embed(text: str) -> list[float]:
        events.append(f"embed:{text}")
        return [0.1] * 768

    session = MagicMock()
    no_match = MagicMock()
    no_match.first.return_value = None
    session.execute = AsyncMock(return_value=no_match)
    session.commit = AsyncMock()
    session.add = MagicMock()

    async def _enter():
        events.append("db_open")
        return session

    session.__aenter__ = AsyncMock(side_effect=_enter)
    session.__aexit__ = AsyncMock(return_value=False)
    factory = MagicMock(return_value=session)

    parser_mock = MagicMock()
    parser_mock.ainvoke = AsyncMock(
        return_value=_ExtractedFacts(facts=["prefers oat milk", "avoids peanuts"])
    )

    with (
        patch("backend.workers.tasks.profile_active", return_value=False),
        patch("backend.workers.tasks._fact_extraction_llm", parser_mock),
        patch("backend.workers.tasks.embed_text", side_effect=fake_embed),
        patch("backend.workers.tasks.get_session", return_value=factory),
    ):
        await _extract_and_store_facts("user-1", "no peanuts, oat milk only", "Noted.")

    assert events.index("db_open") == 2
    assert set(events[:2]) == {"embed:prefers oat milk", "embed:avoids peanuts"}
    assert session.add.call_count == 2
    session.commit.assert_awaited_once()
