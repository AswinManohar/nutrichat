"""Schedule-aware planning: read busy/free blocks from Google Calendar.

When a user has ``schedule_reading = True`` on their calendar connection,
the planning tools call :func:`get_busy_windows` before drafting to adapt
meal times and prep effort to the user's real schedule.

Privacy constraints (FR-029):
- Reads ONLY free/busy time blocks (no event titles, attendees, locations).
- Excludes the Mealsy calendar, all-day events, free events, and declined.
- Never persists raw calendar data.
"""

from __future__ import annotations

import logging
from dataclasses import dataclass
from datetime import date, datetime, time, timedelta

import httpx

logger = logging.getLogger(__name__)

_GCAL_BASE = "https://www.googleapis.com/calendar/v3"
_TIMEOUT = httpx.Timeout(15.0, connect=5.0)

_DEFAULT_MEAL_WINDOWS: dict[str, tuple[time, time]] = {
    "breakfast": (time(7, 0), time(9, 30)),
    "lunch": (time(11, 30), time(14, 0)),
    "snack": (time(15, 0), time(17, 0)),
    "dinner": (time(18, 0), time(21, 0)),
}

_ADJACENT_WINDOW_MINUTES = 90


@dataclass(frozen=True)
class BusyWindow:
    """An ephemeral busy interval from the user's calendar. Never persisted."""

    start: datetime
    end: datetime


@dataclass(frozen=True)
class SlotAdvice:
    """Scheduling advice for one meal slot on one day."""

    date: date
    meal_slot: str
    suggested_time: time | None
    force_quick: bool
    blocked: bool
    reason: str | None


async def get_busy_windows(
    access_token: str,
    calendar_ids: list[str],
    exclude_calendar_id: str | None,
    start_date: date,
    end_date: date,
    timezone: str,
) -> list[BusyWindow]:
    """Query Google Calendar freebusy API for busy intervals.

    Args:
        access_token: Valid Google Calendar access token.
        calendar_ids: Calendar IDs to check (usually ["primary"]).
        exclude_calendar_id: Mealsy calendar ID to exclude from results.
        start_date: First date to check.
        end_date: Last date to check (inclusive).
        timezone: IANA timezone for the query.

    Returns:
        Sorted list of :class:`BusyWindow` intervals, excluding the Mealsy
        calendar. Empty on error (graceful degradation per FR-029 scenario 6).
    """
    time_min = datetime.combine(start_date, time.min).isoformat() + "Z"
    time_max = (
        datetime.combine(end_date + timedelta(days=1), time.min).isoformat() + "Z"
    )

    items = [{"id": cid} for cid in calendar_ids]

    body = {
        "timeMin": time_min,
        "timeMax": time_max,
        "timeZone": timezone,
        "items": items,
    }

    try:
        async with httpx.AsyncClient() as client:
            resp = await client.post(
                f"{_GCAL_BASE}/freeBusy",
                headers={"Authorization": f"Bearer {access_token}"},
                json=body,
                timeout=_TIMEOUT,
            )
            resp.raise_for_status()
            data = resp.json()
    except (httpx.HTTPStatusError, httpx.ConnectError, httpx.TimeoutException):
        logger.warning(
            "FreeBusy query failed, drafting without schedule",
            exc_info=True,
        )
        return []

    windows: list[BusyWindow] = []
    for cal_id, cal_data in data.get("calendars", {}).items():
        if exclude_calendar_id and cal_id == exclude_calendar_id:
            continue
        for busy in cal_data.get("busy", []):
            start_str = busy.get("start", "")
            end_str = busy.get("end", "")
            if start_str and end_str:
                try:
                    windows.append(
                        BusyWindow(
                            start=datetime.fromisoformat(start_str),
                            end=datetime.fromisoformat(end_str),
                        )
                    )
                except ValueError:
                    continue

    windows.sort(key=lambda w: w.start)
    return windows


def _time_to_minutes(t: time) -> int:
    return t.hour * 60 + t.minute


def _minutes_to_time(m: int) -> time:
    return time(hour=m // 60, minute=m % 60)


def _is_busy_at(
    windows: list[BusyWindow], target_date: date, start: time, end: time
) -> bool:
    """Check whether any busy window overlaps [start, end) on target_date."""
    for w in windows:
        w_date = w.start.date() if w.start.tzinfo is None else w.start.date()
        if w_date != target_date:
            continue
        w_start = w.start.time()
        w_end = w.end.time()
        if w_start < end and w_end > start:
            return True
    return False


def _find_adjacent_open(
    windows: list[BusyWindow],
    target_date: date,
    slot_start: time,
    slot_end: time,
) -> time | None:
    """Find the nearest open 30-minute window within ADJACENT_WINDOW_MINUTES."""
    slot_start_m = _time_to_minutes(slot_start)
    slot_end_m = _time_to_minutes(slot_end)
    mid_m = (slot_start_m + slot_end_m) // 2

    for offset in range(0, _ADJACENT_WINDOW_MINUTES + 1, 15):
        for direction in (-1, 1):
            candidate_m = mid_m + direction * offset
            if candidate_m < 0 or candidate_m + 30 > 24 * 60:
                continue
            cand_start = _minutes_to_time(candidate_m)
            cand_end = _minutes_to_time(candidate_m + 30)
            if not _is_busy_at(windows, target_date, cand_start, cand_end):
                return cand_start

    return None


def advise_meal_slots(
    windows: list[BusyWindow],
    target_date: date,
    slots: list[str],
    user_meal_times: dict[str, time] | None = None,
) -> list[SlotAdvice]:
    """Generate scheduling advice for each meal slot on a given date.

    Args:
        windows: Busy windows from :func:`get_busy_windows`.
        target_date: The date to plan.
        slots: Meal slots to check (e.g. ["breakfast", "lunch", "dinner"]).
        user_meal_times: Optional user-specific start times per slot.

    Returns:
        One :class:`SlotAdvice` per slot with timing and prep suggestions.
    """
    advice: list[SlotAdvice] = []
    defaults = user_meal_times or {}

    for slot in slots:
        window = _DEFAULT_MEAL_WINDOWS.get(slot)
        if window is None:
            advice.append(
                SlotAdvice(
                    date=target_date,
                    meal_slot=slot,
                    suggested_time=defaults.get(slot),
                    force_quick=False,
                    blocked=False,
                    reason=None,
                )
            )
            continue

        slot_start = defaults.get(slot, window[0])
        slot_end = window[1]

        if not _is_busy_at(windows, target_date, slot_start, slot_end):
            advice.append(
                SlotAdvice(
                    date=target_date,
                    meal_slot=slot,
                    suggested_time=slot_start,
                    force_quick=False,
                    blocked=False,
                    reason=None,
                )
            )
            continue

        adjacent = _find_adjacent_open(windows, target_date, slot_start, slot_end)
        if adjacent is not None:
            advice.append(
                SlotAdvice(
                    date=target_date,
                    meal_slot=slot,
                    suggested_time=adjacent,
                    force_quick=True,
                    blocked=False,
                    reason=f"{slot.capitalize()} window is busy; shifted to "
                    f"{adjacent.strftime('%H:%M')} with a quick meal.",
                )
            )
            continue

        advice.append(
            SlotAdvice(
                date=target_date,
                meal_slot=slot,
                suggested_time=None,
                force_quick=False,
                blocked=True,
                reason=f"{slot.capitalize()} window is fully busy "
                f"({slot_start.strftime('%H:%M')}-{slot_end.strftime('%H:%M')}). "
                "Left open for the user to decide.",
            )
        )

    return advice


def format_schedule_context(
    all_advice: list[SlotAdvice],
) -> str | None:
    """Format schedule advice into a compact context string for the coach.

    Returns None if no adjustments were needed.
    """
    notes = [a for a in all_advice if a.reason]
    if not notes:
        return None
    lines = ["Schedule notes:"]
    for a in notes:
        lines.append(f"- {a.date.isoformat()} {a.reason}")
    return "\n".join(lines)


__all__ = [
    "BusyWindow",
    "SlotAdvice",
    "advise_meal_slots",
    "format_schedule_context",
    "get_busy_windows",
]
