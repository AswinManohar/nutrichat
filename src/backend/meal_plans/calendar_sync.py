"""Google Calendar sync for accepted meal plans.

Writes planned meals into a dedicated **Mealsy** secondary calendar as
silent, free events. Never touches the user's primary calendar. Event
content is privacy-safe: no allergies, restrictions, or health conditions.

All sync operations are idempotent: retrying after a failure converges to
exactly one event per planned meal with zero duplicates, using the
``external_event_id`` column on ``PlannedMeal`` as the dedup key.
"""

from __future__ import annotations

import logging
from datetime import UTC, date, datetime, time, timedelta

import httpx
from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from backend.db.models import CalendarConnection, PlannedMeal
from backend.meal_plans.token_crypto import decrypt_token

logger = logging.getLogger(__name__)

_GCAL_BASE = "https://www.googleapis.com/calendar/v3"
_TIMEOUT = httpx.Timeout(15.0, connect=5.0)
_MEALSY_CALENDAR_SUMMARY = "Mealsy"
_MEALSY_CALENDAR_DESCRIPTION = "Meal plans from Mealsy"


class CalendarSyncError(Exception):
    """Raised when an external calendar operation fails non-transiently."""


def _wall_datetime(d: date, t: time, tz_name: str) -> str:
    """Build an RFC 3339 dateTime string from a date, time, and IANA tz name."""
    dt = datetime.combine(d, t)
    return dt.isoformat()


def _event_body(
    meal: PlannedMeal,
    *,
    goals_mode: bool,
    app_base_url: str,
) -> dict:
    """Build a Google Calendar event body for one planned meal.

    Privacy-safe: contains meal name, foods, prep effort, and optionally
    macros (goals mode only). Never includes allergies, restrictions, or
    health conditions.
    """
    foods_text = ", ".join(f.get("name", "?") for f in (meal.foods or []))
    description_parts = [foods_text]
    if meal.prep_effort:
        effort_label = {
            "quick": "Quick (15 min or less)",
            "standard": "Standard (30 min or less)",
            "batch": "Batch prep",
        }.get(meal.prep_effort, meal.prep_effort)
        description_parts.append(f"Prep: {effort_label}")
    if goals_mode and meal.kcal is not None:
        description_parts.append(
            f"~{meal.kcal:.0f} kcal, ~{meal.protein_g:.0f}g protein (est.)"
        )
    deep_link = f"{app_base_url}/plans/meals/{meal.id}"
    description_parts.append(f"Open in Mealsy: {deep_link}")

    end_time = (
        meal.end_time
        or (datetime.combine(meal.date, meal.start_time) + timedelta(minutes=30)).time()
    )

    return {
        "summary": f"{meal.meal_slot.capitalize()}: {meal.meal_name}",
        "description": "\n".join(description_parts),
        "start": {
            "dateTime": _wall_datetime(meal.date, meal.start_time, meal.timezone),
            "timeZone": meal.timezone,
        },
        "end": {
            "dateTime": _wall_datetime(meal.date, end_time, meal.timezone),
            "timeZone": meal.timezone,
        },
        "transparency": "transparent",
        "reminders": {"useDefault": False, "overrides": []},
    }


async def _gcal_request(
    client: httpx.AsyncClient,
    method: str,
    path: str,
    access_token: str,
    *,
    json_body: dict | None = None,
) -> dict | None:
    """Make an authenticated Google Calendar API request."""
    headers = {"Authorization": f"Bearer {access_token}"}
    url = f"{_GCAL_BASE}{path}"
    resp = await client.request(
        method,
        url,
        headers=headers,
        json=json_body,
        timeout=_TIMEOUT,
    )
    if resp.status_code == 404:
        return None
    if resp.status_code == 410:
        return None
    resp.raise_for_status()
    if resp.status_code == 204:
        return {}
    return resp.json()


async def ensure_mealsy_calendar(
    client: httpx.AsyncClient,
    access_token: str,
    existing_calendar_id: str | None = None,
) -> str:
    """Find or create the dedicated Mealsy secondary calendar.

    Returns the calendar ID. If ``existing_calendar_id`` is provided and
    still exists, reuses it.
    """
    if existing_calendar_id:
        result = await _gcal_request(
            client,
            "GET",
            f"/calendars/{existing_calendar_id}",
            access_token,
        )
        if result is not None:
            return existing_calendar_id

    calendars_result = await _gcal_request(
        client,
        "GET",
        "/users/me/calendarList",
        access_token,
    )
    if calendars_result:
        for cal in calendars_result.get("items", []):
            is_match = cal.get("summary") == _MEALSY_CALENDAR_SUMMARY
            if is_match and not cal.get("primary"):
                return cal["id"]

    new_cal = await _gcal_request(
        client,
        "POST",
        "/calendars",
        access_token,
        json_body={
            "summary": _MEALSY_CALENDAR_SUMMARY,
            "description": _MEALSY_CALENDAR_DESCRIPTION,
        },
    )
    if new_cal is None:
        raise CalendarSyncError("Failed to create Mealsy calendar.")
    return new_cal["id"]


async def sync_meal_to_gcal(
    client: httpx.AsyncClient,
    access_token: str,
    calendar_id: str,
    meal: PlannedMeal,
    *,
    goals_mode: bool,
    app_base_url: str = "https://app.mealsy.com",
) -> str | None:
    """Create or update one event in the Mealsy calendar. Returns event ID.

    Idempotent: if ``meal.external_event_id`` is set and the event exists,
    updates it. Otherwise creates a new event.
    """
    body = _event_body(meal, goals_mode=goals_mode, app_base_url=app_base_url)

    if meal.external_event_id:
        existing = await _gcal_request(
            client,
            "GET",
            f"/calendars/{calendar_id}/events/{meal.external_event_id}",
            access_token,
        )
        if existing is not None:
            result = await _gcal_request(
                client,
                "PUT",
                f"/calendars/{calendar_id}/events/{meal.external_event_id}",
                access_token,
                json_body=body,
            )
            return meal.external_event_id if result is not None else None

    result = await _gcal_request(
        client,
        "POST",
        f"/calendars/{calendar_id}/events",
        access_token,
        json_body=body,
    )
    return result["id"] if result else None


async def delete_meal_from_gcal(
    client: httpx.AsyncClient,
    access_token: str,
    calendar_id: str,
    event_id: str,
) -> bool:
    """Delete one event from the Mealsy calendar. Returns True if deleted."""
    result = await _gcal_request(
        client,
        "DELETE",
        f"/calendars/{calendar_id}/events/{event_id}",
        access_token,
    )
    return result is not None


async def sync_plan_meals(
    session: AsyncSession,
    user_id: str,
    plan_id: str,
    access_token: str,
    calendar_id: str,
    *,
    goals_mode: bool,
    app_base_url: str = "https://app.mealsy.com",
) -> int:
    """Sync all non-deleted meals of an accepted plan to Google Calendar.

    Updates ``external_sync_status`` and ``external_event_id`` on each meal.
    Returns count of meals synced.

    Args:
        session: Active async session.
        user_id: Supabase Auth UUID.
        plan_id: MealPlan UUID.
        access_token: Valid Google Calendar access token.
        calendar_id: Google Calendar ID of the Mealsy calendar.
        goals_mode: Whether to include calorie/protein estimates.
        app_base_url: Base URL for deep links.
    """
    stmt = select(PlannedMeal).where(
        PlannedMeal.plan_id == plan_id,
        PlannedMeal.user_id == user_id,
        PlannedMeal.deleted_at.is_(None),
    )
    meals = list((await session.scalars(stmt)).all())

    synced = 0
    async with httpx.AsyncClient() as client:
        for meal in meals:
            try:
                event_id = await sync_meal_to_gcal(
                    client,
                    access_token,
                    calendar_id,
                    meal,
                    goals_mode=goals_mode,
                    app_base_url=app_base_url,
                )
                if event_id:
                    meal.external_event_id = event_id
                    meal.external_sync_status = "linked"
                    synced += 1
                else:
                    meal.external_sync_status = "pending"
            except httpx.HTTPStatusError:
                logger.warning(
                    "Calendar sync failed for meal %s",
                    meal.id,
                    exc_info=True,
                )
                meal.external_sync_status = "pending"

    await session.commit()
    return synced


async def unsync_plan_meals(
    session: AsyncSession,
    user_id: str,
    plan_id: str,
    access_token: str,
    calendar_id: str,
    *,
    delete_events: bool = True,
) -> int:
    """Remove synced events for a plan from Google Calendar.

    Args:
        session: Active async session.
        user_id: Supabase Auth UUID.
        plan_id: MealPlan UUID.
        access_token: Valid Google Calendar access token.
        calendar_id: Google Calendar ID of the Mealsy calendar.
        delete_events: If True, actually delete events. If False, just unlink.

    Returns:
        Count of meals unlinked.
    """
    stmt = select(PlannedMeal).where(
        PlannedMeal.plan_id == plan_id,
        PlannedMeal.user_id == user_id,
        PlannedMeal.external_sync_status == "linked",
    )
    meals = list((await session.scalars(stmt)).all())

    unlinked = 0
    async with httpx.AsyncClient() as client:
        for meal in meals:
            if delete_events and meal.external_event_id:
                try:
                    await delete_meal_from_gcal(
                        client,
                        access_token,
                        calendar_id,
                        meal.external_event_id,
                    )
                except httpx.HTTPStatusError:
                    logger.warning(
                        "Failed to delete event %s",
                        meal.external_event_id,
                        exc_info=True,
                    )
            meal.external_sync_status = "unlinked"
            meal.external_event_id = None
            unlinked += 1

    await session.commit()
    return unlinked


async def disconnect_calendar(
    session: AsyncSession,
    user_id: str,
    *,
    delete_future_events: bool = False,
) -> None:
    """Disconnect the user's external calendar, optionally cleaning up events.

    Args:
        session: Active async session.
        user_id: Supabase Auth UUID.
        delete_future_events: If True, delete future Mealsy events.
    """
    conn_stmt = select(CalendarConnection).where(
        CalendarConnection.user_id == user_id,
        CalendarConnection.status == "active",
    )
    conn = (await session.scalars(conn_stmt)).one_or_none()
    if conn is None:
        return

    if delete_future_events and conn.access_token_encrypted and conn.mealsy_calendar_id:
        access_token = decrypt_token(conn.access_token_encrypted)
        today = datetime.now(UTC).date()
        future_stmt = select(PlannedMeal).where(
            PlannedMeal.user_id == user_id,
            PlannedMeal.date >= today,
            PlannedMeal.external_sync_status == "linked",
            PlannedMeal.deleted_at.is_(None),
        )
        meals = list((await session.scalars(future_stmt)).all())
        async with httpx.AsyncClient() as client:
            for meal in meals:
                if meal.external_event_id:
                    try:
                        await delete_meal_from_gcal(
                            client,
                            access_token,
                            conn.mealsy_calendar_id,
                            meal.external_event_id,
                        )
                    except httpx.HTTPStatusError:
                        pass
                meal.external_sync_status = "unlinked"
                meal.external_event_id = None

    conn.status = "disconnected"
    conn.access_token_encrypted = None
    conn.refresh_token_encrypted = None
    conn.token_expires_at = None
    await session.commit()


__all__ = [
    "CalendarSyncError",
    "delete_meal_from_gcal",
    "disconnect_calendar",
    "ensure_mealsy_calendar",
    "sync_meal_to_gcal",
    "sync_plan_meals",
    "unsync_plan_meals",
]
