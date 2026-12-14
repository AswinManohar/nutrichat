"""Single source of truth for the nutrition day.

A nutrition day runs from ``day.reset_hour`` to ``day.reset_hour`` in the
user's timezone (or the configured ``day.timezone`` fallback when unset).
Anything logged before the reset hour belongs to the previous calendar date.
Python code should use ``nutrition_today`` / ``day_bounds``; SQL that buckets
rows by day should use ``nutrition_date_sql`` plus ``sql_day_params`` instead
of ``logged_at::date``.
"""

from __future__ import annotations

import logging
from datetime import date, datetime, time, timedelta
from zoneinfo import ZoneInfo, ZoneInfoNotFoundError

from backend.config import get_tunables

logger = logging.getLogger(__name__)

_TUNABLES = get_tunables()
_DAY_TZ = ZoneInfo(_TUNABLES.day.timezone)
_DAY_RESET_HOUR = _TUNABLES.day.reset_hour
_UTC = ZoneInfo("UTC")


def resolve_timezone(tz: str | ZoneInfo | None = None) -> ZoneInfo:
    """Resolve an optional IANA timezone name or ZoneInfo to a ZoneInfo.

    Falls back to the configured default ``day.timezone`` when ``tz`` is
    None, blank, or not a valid IANA timezone identifier (logging a warning
    on invalid input).

    Args:
        tz: Optional IANA timezone string (e.g. ``"America/New_York"``),
            a :class:`ZoneInfo` instance, or ``None``.

    Returns:
        A valid :class:`ZoneInfo` instance.
    """
    if tz is None:
        return _DAY_TZ
    if isinstance(tz, ZoneInfo):
        return tz
    name = tz.strip()
    if not name:
        return _DAY_TZ
    try:
        return ZoneInfo(name)
    except (ZoneInfoNotFoundError, ValueError):
        logger.warning(
            "Invalid timezone %r; falling back to default %s",
            tz,
            _TUNABLES.day.timezone,
        )
        return _DAY_TZ


def nutrition_today(
    now: datetime | None = None,
    tz: str | ZoneInfo | None = None,
) -> date:
    """Return the nutrition date that owns ``now``.

    Args:
        now: Instant to evaluate. Defaults to the current time. A naive
            datetime is assumed to be UTC.
        tz: Optional IANA timezone string or :class:`ZoneInfo`. Defaults to
            the configured ``day.timezone``.

    Returns:
        The calendar date (in the resolved timezone) of the active nutrition
        day.
    """
    zone = resolve_timezone(tz)
    if now is None:
        now = datetime.now(zone)
    elif now.tzinfo is None:
        now = now.replace(tzinfo=_UTC)
    now_local = now.astimezone(zone)
    return (now_local - timedelta(hours=_DAY_RESET_HOUR)).date()


def day_bounds(
    day: date,
    tz: str | ZoneInfo | None = None,
) -> tuple[datetime, datetime]:
    """Return the nutrition-day ``[start, end)`` UTC window for ``day``."""
    zone = resolve_timezone(tz)
    start_local = datetime.combine(day, time(hour=_DAY_RESET_HOUR), tzinfo=zone)
    end_local = datetime.combine(
        day + timedelta(days=1), time(hour=_DAY_RESET_HOUR), tzinfo=zone
    )
    return start_local.astimezone(_UTC), end_local.astimezone(_UTC)


def current_day_bounds(
    now: datetime | None = None,
    tz: str | ZoneInfo | None = None,
) -> tuple[datetime, datetime]:
    """Return the ``[start, end)`` UTC bounds of the nutrition day owning ``now``."""
    zone = resolve_timezone(tz)
    return day_bounds(nutrition_today(now, tz=zone), tz=zone)


def nutrition_date_sql(column: str = "logged_at") -> str:
    """Return a SQL expression bucketing a timestamptz column by nutrition date.

    ``AT TIME ZONE`` on a timestamptz yields the local wall-clock timestamp;
    subtracting the reset hours before casting to date puts pre-reset rows on
    the previous day. Requires the binds from ``sql_day_params``.
    """
    return (
        f"(({column} AT TIME ZONE CAST(:day_tz AS text)) "
        "- make_interval(hours => CAST(:day_reset_h AS int)))::date"
    )


NUTRITION_DATE_SQL = nutrition_date_sql()


def sql_day_params(tz: str | ZoneInfo | None = None) -> dict[str, str | int]:
    """Bind params required by ``NUTRITION_DATE_SQL``."""
    zone = resolve_timezone(tz)
    return {
        "day_tz": zone.key or _TUNABLES.day.timezone,
        "day_reset_h": _DAY_RESET_HOUR,
    }
