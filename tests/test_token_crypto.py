"""Tests for token encryption, decryption, and refresh logic."""

from __future__ import annotations

from datetime import UTC, datetime, timedelta
from types import SimpleNamespace
from unittest.mock import AsyncMock, MagicMock, patch

import pytest
from cryptography.fernet import Fernet

from backend.meal_plans.token_crypto import (
    CalendarTokenError,
    _get_fernet,
    decrypt_token,
    encrypt_token,
    ensure_fresh_token,
)

_TEST_KEY = Fernet.generate_key().decode()


@pytest.fixture(autouse=True)
def _clear_fernet_cache() -> None:
    """Clear the LRU cache between tests so env changes take effect."""
    _get_fernet.cache_clear()


# ---------------------------------------------------------------------------
# encrypt / decrypt
# ---------------------------------------------------------------------------


class TestEncryptDecrypt:
    def test_roundtrip_with_key(self, monkeypatch: pytest.MonkeyPatch) -> None:
        monkeypatch.setenv("CALENDAR_TOKEN_KEY", _TEST_KEY)
        ct = encrypt_token("my-secret-token")
        assert ct != "my-secret-token"
        assert decrypt_token(ct) == "my-secret-token"

    def test_identity_without_key(self, monkeypatch: pytest.MonkeyPatch) -> None:
        monkeypatch.delenv("CALENDAR_TOKEN_KEY", raising=False)
        assert encrypt_token("plain") == "plain"
        assert decrypt_token("plain") == "plain"

    def test_decrypt_bad_ciphertext_returns_input(
        self, monkeypatch: pytest.MonkeyPatch
    ) -> None:
        monkeypatch.setenv("CALENDAR_TOKEN_KEY", _TEST_KEY)
        assert decrypt_token("not-valid-fernet") == "not-valid-fernet"

    def test_different_keys_cannot_decrypt(
        self, monkeypatch: pytest.MonkeyPatch
    ) -> None:
        monkeypatch.setenv("CALENDAR_TOKEN_KEY", _TEST_KEY)
        ct = encrypt_token("secret")
        _get_fernet.cache_clear()
        other_key = Fernet.generate_key().decode()
        monkeypatch.setenv("CALENDAR_TOKEN_KEY", other_key)
        assert decrypt_token(ct) == ct


# ---------------------------------------------------------------------------
# ensure_fresh_token
# ---------------------------------------------------------------------------


def _make_conn(
    *,
    access: str | None = "enc-access",
    refresh: str | None = "enc-refresh",
    expires_at: datetime | None = None,
    status: str = "active",
) -> SimpleNamespace:
    return SimpleNamespace(
        access_token_encrypted=access,
        refresh_token_encrypted=refresh,
        token_expires_at=expires_at,
        status=status,
    )


class TestEnsureFreshToken:
    @pytest.mark.asyncio
    async def test_no_access_token_raises(self) -> None:
        conn = _make_conn(access=None)
        session = AsyncMock()
        with pytest.raises(CalendarTokenError, match="No access token"):
            await ensure_fresh_token(session, conn)

    @pytest.mark.asyncio
    async def test_still_valid_returns_decrypted(
        self, monkeypatch: pytest.MonkeyPatch
    ) -> None:
        monkeypatch.delenv("CALENDAR_TOKEN_KEY", raising=False)
        future = datetime.now(UTC) + timedelta(hours=1)
        conn = _make_conn(access="my-token", expires_at=future)
        session = AsyncMock()
        result = await ensure_fresh_token(session, conn)
        assert result == "my-token"

    @pytest.mark.asyncio
    async def test_expired_no_refresh_raises(
        self, monkeypatch: pytest.MonkeyPatch
    ) -> None:
        monkeypatch.delenv("CALENDAR_TOKEN_KEY", raising=False)
        past = datetime.now(UTC) - timedelta(hours=1)
        conn = _make_conn(access="old", refresh=None, expires_at=past)
        session = AsyncMock()
        with pytest.raises(CalendarTokenError, match="no refresh token"):
            await ensure_fresh_token(session, conn)

    @pytest.mark.asyncio
    async def test_expired_no_oauth_creds_raises(
        self, monkeypatch: pytest.MonkeyPatch
    ) -> None:
        monkeypatch.delenv("CALENDAR_TOKEN_KEY", raising=False)
        monkeypatch.delenv("GOOGLE_OAUTH_CLIENT_ID", raising=False)
        monkeypatch.delenv("GOOGLE_OAUTH_CLIENT_SECRET", raising=False)
        past = datetime.now(UTC) - timedelta(hours=1)
        conn = _make_conn(access="old", refresh="ref", expires_at=past)
        session = AsyncMock()
        with pytest.raises(CalendarTokenError, match="not configured"):
            await ensure_fresh_token(session, conn)

    @pytest.mark.asyncio
    async def test_successful_refresh(self, monkeypatch: pytest.MonkeyPatch) -> None:
        monkeypatch.delenv("CALENDAR_TOKEN_KEY", raising=False)
        monkeypatch.setenv("GOOGLE_OAUTH_CLIENT_ID", "cid")
        monkeypatch.setenv("GOOGLE_OAUTH_CLIENT_SECRET", "csec")
        past = datetime.now(UTC) - timedelta(hours=1)
        conn = _make_conn(access="old-access", refresh="old-refresh", expires_at=past)
        session = AsyncMock()

        mock_resp = MagicMock()
        mock_resp.status_code = 200
        mock_resp.json.return_value = {
            "access_token": "new-access",
            "expires_in": 3600,
        }

        with patch("backend.meal_plans.token_crypto.httpx.AsyncClient") as mock_cls:
            mock_client = AsyncMock()
            mock_client.post.return_value = mock_resp
            mock_cls.return_value.__aenter__ = AsyncMock(return_value=mock_client)
            mock_cls.return_value.__aexit__ = AsyncMock(return_value=False)

            result = await ensure_fresh_token(session, conn)

        assert result == "new-access"
        assert conn.access_token_encrypted == "new-access"
        assert conn.token_expires_at is not None
        session.commit.assert_awaited_once()

    @pytest.mark.asyncio
    async def test_refresh_rejected_disconnects(
        self, monkeypatch: pytest.MonkeyPatch
    ) -> None:
        monkeypatch.delenv("CALENDAR_TOKEN_KEY", raising=False)
        monkeypatch.setenv("GOOGLE_OAUTH_CLIENT_ID", "cid")
        monkeypatch.setenv("GOOGLE_OAUTH_CLIENT_SECRET", "csec")
        past = datetime.now(UTC) - timedelta(hours=1)
        conn = _make_conn(access="old", refresh="ref", expires_at=past)
        session = AsyncMock()

        mock_resp = MagicMock()
        mock_resp.status_code = 400
        mock_resp.text = "invalid_grant"

        with patch("backend.meal_plans.token_crypto.httpx.AsyncClient") as mock_cls:
            mock_client = AsyncMock()
            mock_client.post.return_value = mock_resp
            mock_cls.return_value.__aenter__ = AsyncMock(return_value=mock_client)
            mock_cls.return_value.__aexit__ = AsyncMock(return_value=False)

            with pytest.raises(CalendarTokenError, match="rejected"):
                await ensure_fresh_token(session, conn)

        assert conn.status == "disconnected"
        session.commit.assert_awaited_once()

    @pytest.mark.asyncio
    async def test_naive_expires_at_treated_as_utc(
        self, monkeypatch: pytest.MonkeyPatch
    ) -> None:
        monkeypatch.delenv("CALENDAR_TOKEN_KEY", raising=False)
        future = datetime.now(UTC).replace(tzinfo=None) + timedelta(hours=1)
        conn = _make_conn(access="tok", expires_at=future)
        session = AsyncMock()
        result = await ensure_fresh_token(session, conn)
        assert result == "tok"

    @pytest.mark.asyncio
    async def test_none_expires_at_triggers_refresh(
        self, monkeypatch: pytest.MonkeyPatch
    ) -> None:
        monkeypatch.delenv("CALENDAR_TOKEN_KEY", raising=False)
        monkeypatch.setenv("GOOGLE_OAUTH_CLIENT_ID", "cid")
        monkeypatch.setenv("GOOGLE_OAUTH_CLIENT_SECRET", "csec")
        conn = _make_conn(access="old", refresh="ref", expires_at=None)
        session = AsyncMock()

        mock_resp = MagicMock()
        mock_resp.status_code = 200
        mock_resp.json.return_value = {
            "access_token": "fresh",
            "expires_in": 3600,
        }

        with patch("backend.meal_plans.token_crypto.httpx.AsyncClient") as mock_cls:
            mock_client = AsyncMock()
            mock_client.post.return_value = mock_resp
            mock_cls.return_value.__aenter__ = AsyncMock(return_value=mock_client)
            mock_cls.return_value.__aexit__ = AsyncMock(return_value=False)

            result = await ensure_fresh_token(session, conn)

        assert result == "fresh"
