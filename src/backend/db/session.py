from __future__ import annotations

import os
from functools import lru_cache
from typing import Any

from sqlalchemy.engine.url import make_url
from sqlalchemy.ext.asyncio import (
    AsyncEngine,
    AsyncSession,
    async_sessionmaker,
    create_async_engine,
)

from backend.config import get_tunables

# Supabase Supavisor transaction-mode pooler port; server connections rotate
# per transaction, so asyncpg's per-connection prepared statement cache breaks
# unless explicitly disabled.
_SUPAVISOR_TRANSACTION_PORT = 6543
_TRUTHY_ENV_VALUES = frozenset({"1", "true", "yes"})


def build_engine_kwargs(database_url: str) -> dict[str, Any]:
    """Build ``create_async_engine`` kwargs from tunables and URL inspection.

    Configures explicit pool sizing and disables asyncpg's prepared statement
    cache (``statement_cache_size=0``) when connecting through Supabase
    Supavisor transaction pooling (port 6543) or when
    ``DB_DISABLE_STATEMENT_CACHE`` is set to a truthy value.

    Args:
        database_url: SQLAlchemy async database URL.

    Returns:
        Keyword arguments dict suitable for ``create_async_engine``.
    """
    db_cfg = get_tunables().database
    kwargs: dict[str, Any] = {
        "pool_pre_ping": True,
        "pool_size": db_cfg.pool_size,
        "max_overflow": db_cfg.max_overflow,
        "pool_recycle": db_cfg.pool_recycle,
        "pool_timeout": db_cfg.pool_timeout,
    }
    parsed = make_url(database_url)
    disable_cache = os.environ.get("DB_DISABLE_STATEMENT_CACHE", "").strip().lower()
    if (
        parsed.port == _SUPAVISOR_TRANSACTION_PORT
        or disable_cache in _TRUTHY_ENV_VALUES
    ):
        kwargs["connect_args"] = {"statement_cache_size": 0}
    return kwargs


@lru_cache(maxsize=1)
def _engine() -> AsyncEngine:
    url = os.environ["DATABASE_URL"]
    return create_async_engine(url, **build_engine_kwargs(url))


@lru_cache(maxsize=1)
def get_session() -> async_sessionmaker[AsyncSession]:
    """Return a cached async session factory. Call inside async functions."""
    return async_sessionmaker(_engine(), class_=AsyncSession, expire_on_commit=False)


async def dispose_engine() -> None:
    """Dispose the cached engine's connection pool and clear the cache.

    The engine's asyncpg connections are bound to the event loop active
    when they're created. Callers that run a fresh event loop per
    invocation (e.g. Celery tasks via asyncio.run) must call this at the
    end of each invocation, or the next invocation's loop will fail with
    "Future attached to a different loop".
    """
    try:
        if _engine.cache_info().currsize:
            await _engine().dispose()
    finally:
        get_session.cache_clear()
        _engine.cache_clear()
