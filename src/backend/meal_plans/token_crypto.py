"""Fernet encryption for OAuth tokens stored in CalendarConnection.

Tokens are encrypted at rest using a symmetric key from the
``CALENDAR_TOKEN_KEY`` environment variable. The key is a 32-byte
URL-safe base64 string generated once with::

    python -c "from cryptography.fernet import Fernet; \
        print(Fernet.generate_key().decode())"

When the key is not set (local dev without calendar features), encrypt
and decrypt are identity functions so the rest of the code path works
unchanged.
"""

from __future__ import annotations

import logging
import os
from datetime import UTC, datetime, timedelta
from functools import lru_cache

import httpx
from cryptography.fernet import Fernet, InvalidToken
from sqlalchemy.ext.asyncio import AsyncSession

logger = logging.getLogger(__name__)

_TOKEN_REFRESH_URL = "https://oauth2.googleapis.com/token"
_REFRESH_MARGIN = timedelta(minutes=5)


@lru_cache(maxsize=1)
def _get_fernet() -> Fernet | None:
    key = os.environ.get("CALENDAR_TOKEN_KEY")
    if not key:
        logger.warning("CALENDAR_TOKEN_KEY not set; tokens stored unencrypted")
        return None
    return Fernet(key.encode())


def encrypt_token(plaintext: str) -> str:
    """Encrypt a token string. Returns ciphertext or plaintext if no key."""
    f = _get_fernet()
    if f is None:
        return plaintext
    return f.encrypt(plaintext.encode()).decode()


def decrypt_token(ciphertext: str) -> str:
    """Decrypt a token string. Returns plaintext if no key or on error."""
    f = _get_fernet()
    if f is None:
        return ciphertext
    try:
        return f.decrypt(ciphertext.encode()).decode()
    except InvalidToken:
        return ciphertext


async def ensure_fresh_token(
    session: AsyncSession,
    conn: object,
) -> str:
    """Return a valid access token, refreshing if expired.

    Checks ``conn.token_expires_at`` against now + 5 minutes. If expired
    and a refresh token exists, exchanges it for a new access token via
    Google's token endpoint and updates the connection row.

    If the refresh fails (revoked token, network error), sets
    ``conn.status`` to ``"disconnected"`` and raises ``CalendarTokenError``.

    Args:
        session: Active async session (for updating the connection row).
        conn: A ``CalendarConnection`` ORM instance.

    Returns:
        A valid decrypted access token.

    Raises:
        CalendarTokenError: When no token exists or refresh fails.
    """
    if not conn.access_token_encrypted:
        raise CalendarTokenError("No access token on this connection.")

    access_token = decrypt_token(conn.access_token_encrypted)

    if conn.token_expires_at is not None:
        expires = conn.token_expires_at
        if expires.tzinfo is None:
            expires = expires.replace(tzinfo=UTC)
        if expires > datetime.now(UTC) + _REFRESH_MARGIN:
            return access_token

    if not conn.refresh_token_encrypted:
        raise CalendarTokenError("Access token expired and no refresh token available.")

    refresh_token = decrypt_token(conn.refresh_token_encrypted)
    client_id = os.environ.get("GOOGLE_OAUTH_CLIENT_ID", "")
    client_secret = os.environ.get("GOOGLE_OAUTH_CLIENT_SECRET", "")
    if not client_id or not client_secret:
        raise CalendarTokenError("Google OAuth credentials not configured.")

    try:
        async with httpx.AsyncClient() as client:
            resp = await client.post(
                _TOKEN_REFRESH_URL,
                data={
                    "client_id": client_id,
                    "client_secret": client_secret,
                    "refresh_token": refresh_token,
                    "grant_type": "refresh_token",
                },
                timeout=15.0,
            )
        if resp.status_code != 200:
            logger.warning("Token refresh failed: %s", resp.text)
            conn.status = "disconnected"
            await session.commit()
            raise CalendarTokenError(
                "Token refresh rejected by Google. User must reconnect."
            )

        data = resp.json()
        new_access = data["access_token"]
        expires_in = data.get("expires_in", 3600)

        conn.access_token_encrypted = encrypt_token(new_access)
        conn.token_expires_at = datetime.now(UTC) + timedelta(
            seconds=expires_in,
        )
        if data.get("refresh_token"):
            conn.refresh_token_encrypted = encrypt_token(
                data["refresh_token"],
            )
        await session.commit()

        return new_access
    except httpx.HTTPError as exc:
        logger.warning("Token refresh network error: %s", exc)
        raise CalendarTokenError("Network error during token refresh.") from exc


class CalendarTokenError(Exception):
    """Raised when a calendar token cannot be obtained or refreshed."""


__all__ = [
    "CalendarTokenError",
    "decrypt_token",
    "encrypt_token",
    "ensure_fresh_token",
]
