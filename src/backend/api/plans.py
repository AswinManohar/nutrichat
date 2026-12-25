"""FastAPI endpoints for meal plan drafts, calendar views, and sync settings."""

from __future__ import annotations

import logging
import uuid
from datetime import date, datetime, time
from typing import Any, Literal

import httpx
from fastapi import APIRouter, Depends, HTTPException, Query, Response
from pydantic import BaseModel, ConfigDict, Field
from sqlalchemy import select

from backend.auth.supabase import get_current_user_id
from backend.db.models import CalendarConnection, MealPlan
from backend.db.session import get_session
from backend.meal_plans.calendar_sync import (
    disconnect_calendar,
    ensure_mealsy_calendar,
    sync_plan_meals,
)
from backend.meal_plans.models import (
    DayView,
    FoodItem,
    MealPlanCreate,
    MealPlanView,
    PlannedMealCreate,
    PlannedMealView,
)
from backend.meal_plans.queries import (
    get_calendar_connection,
    get_planned_meal_by_id,
)
from backend.meal_plans.service import (
    accept_plan,
    create_draft,
    get_calendar_day,
    get_calendar_range,
    remove_meal,
    swap_meal,
    undo_draft,
)
from backend.meal_plans.token_crypto import (
    CalendarTokenError,
    encrypt_token,
    ensure_fresh_token,
)
from backend.ratelimit import user_rate_limiter

READ_RATE_LIMIT = 120
WRITE_RATE_LIMIT = 60
_MAX_CALENDAR_RANGE_DAYS = 6

router = APIRouter(prefix="/plans", tags=["plans"])

MealSlot = Literal["breakfast", "lunch", "snack", "dinner"]
PrepEffort = Literal["quick", "standard", "batch"]
PlanStatus = Literal["draft", "prior_draft", "accepted", "deleted"]
DisplayStatus = Literal["upcoming", "logged", "swapped", "removed"]
CalendarMode = Literal["in_app", "google", "phone"]
ConnectionStatus = Literal["active", "paused", "disconnected"]


# ---------------------------------------------------------------------------
# Request models
# ---------------------------------------------------------------------------


class PlannedMealRequest(BaseModel):
    """Wire schema for one planned meal, used both to draft and to swap."""

    date: date
    meal_slot: MealSlot
    start_time: time
    timezone: str
    meal_name: str
    description: str | None = None
    foods: list[dict[str, Any]] = Field(default_factory=list)
    prep_effort: PrepEffort = "standard"

    model_config = ConfigDict(extra="forbid")

    def to_planned_meal_create(self) -> PlannedMealCreate:
        """Convert into the service-layer :class:`PlannedMealCreate`."""
        return PlannedMealCreate(
            date=self.date,
            meal_slot=self.meal_slot,
            start_time=self.start_time,
            timezone=self.timezone,
            meal_name=self.meal_name,
            description=self.description,
            foods=[FoodItem.model_validate(f) for f in self.foods],
            prep_effort=self.prep_effort,
            sort_order=0,
        )


class PlanDraftRequest(BaseModel):
    """Request payload for POST /plans/draft."""

    start_date: date
    end_date: date
    request_text: str | None = None
    meals: list[PlannedMealRequest] = Field(default_factory=list)
    why_summary: str | None = None
    has_condition_note: bool = False

    model_config = ConfigDict(extra="forbid")


class PlanAcceptRequest(BaseModel):
    """Request payload for POST /plans/{plan_id}/accept."""

    idempotency_key: str = Field(min_length=1, max_length=128)

    model_config = ConfigDict(extra="forbid")


class CalendarSettingsRequest(BaseModel):
    """Request payload for PUT /plans/calendar-settings."""

    mode: CalendarMode
    schedule_reading: bool

    model_config = ConfigDict(extra="forbid")


# ---------------------------------------------------------------------------
# Response models
# ---------------------------------------------------------------------------


class MealResponse(BaseModel):
    """A single planned meal as rendered to the client."""

    id: str
    date: date
    meal_slot: MealSlot
    start_time: time
    meal_name: str
    description: str | None
    foods: list[dict[str, Any]]
    prep_effort: PrepEffort
    display_status: DisplayStatus
    conflict_flag: bool
    kcal: float
    protein_g: float

    model_config = ConfigDict(extra="forbid")


class PlanResponse(BaseModel):
    """A meal plan (draft or accepted) with its planned meals."""

    id: str
    status: PlanStatus
    start_date: date
    end_date: date
    request_text: str | None
    why_summary: str | None
    has_condition_note: bool
    meals: list[MealResponse]
    created_at: datetime

    model_config = ConfigDict(extra="forbid")


class DayViewResponse(BaseModel):
    """One calendar day's planned meals and derived macro totals."""

    date: date
    meals: list[MealResponse]
    day_kcal: float | None
    day_protein_g: float | None

    model_config = ConfigDict(extra="forbid")


class CalendarResponse(BaseModel):
    """Response envelope for GET /plans/calendar."""

    days: list[DayViewResponse]

    model_config = ConfigDict(extra="forbid")


class CalendarSettingsResponse(BaseModel):
    """The caller's calendar connection settings."""

    mode: CalendarMode
    schedule_reading: bool
    status: ConnectionStatus
    last_sync_at: datetime | None

    model_config = ConfigDict(extra="forbid")


class LogThisFoodItem(BaseModel):
    """One pre-filled food item for the standard meal confirmation card."""

    food_name: str
    qty_g: float | None = None

    model_config = ConfigDict(extra="allow")


class LogThisResponse(BaseModel):
    """Pre-filled meal data for the standard confirmation card."""

    meal_name: str
    foods: list[LogThisFoodItem]
    meal_slot: MealSlot
    date: date

    model_config = ConfigDict(extra="forbid")


# ---------------------------------------------------------------------------
# Helpers
# ---------------------------------------------------------------------------


def _meal_response(view: PlannedMealView) -> MealResponse:
    return MealResponse(
        id=view.id,
        date=view.date,
        meal_slot=view.meal_slot,
        start_time=view.start_time,
        meal_name=view.meal_name,
        description=view.description,
        foods=[f.model_dump(mode="json") for f in view.foods],
        prep_effort=view.prep_effort,
        display_status=view.display_status,
        conflict_flag=view.conflict_flag,
        kcal=view.kcal,
        protein_g=view.protein_g,
    )


def _plan_response(view: MealPlanView) -> PlanResponse:
    return PlanResponse(
        id=view.id,
        status=view.status,
        start_date=view.start_date,
        end_date=view.end_date,
        request_text=view.request_text,
        why_summary=view.why_summary,
        has_condition_note=view.has_condition_note,
        meals=[_meal_response(m) for m in view.meals],
        created_at=view.created_at,
    )


def _day_view_response(view: DayView) -> DayViewResponse:
    return DayViewResponse(
        date=view.date,
        meals=[_meal_response(m) for m in view.meals],
        day_kcal=view.day_kcal,
        day_protein_g=view.day_protein_g,
    )


def _calendar_settings_response(
    conn: CalendarConnection | None,
) -> CalendarSettingsResponse:
    if conn is None:
        return CalendarSettingsResponse(
            mode="in_app", schedule_reading=False, status="active", last_sync_at=None
        )
    return CalendarSettingsResponse(
        mode=conn.mode,
        schedule_reading=conn.schedule_reading,
        status=conn.status,
        last_sync_at=conn.last_sync_at,
    )


def _raise_domain_value_error(exc: ValueError) -> None:
    """Translate a domain ``ValueError`` into HTTP 404/409/422."""
    message = str(exc)
    if "not found" in message.lower():
        raise HTTPException(status_code=404, detail=message) from None
    if "idempotency" in message.lower():
        raise HTTPException(status_code=409, detail=message) from None
    raise HTTPException(status_code=422, detail=message) from None


# ---------------------------------------------------------------------------
# Plan lifecycle
# ---------------------------------------------------------------------------


@router.post(
    "/draft",
    status_code=201,
    dependencies=[
        Depends(user_rate_limiter("plans_write", limit=WRITE_RATE_LIMIT, window_s=60))
    ],
)
async def create_draft_route(
    req: PlanDraftRequest,
    user_id: str = Depends(get_current_user_id),
) -> PlanResponse:
    """Create a new meal plan draft for the caller."""
    plan_create = MealPlanCreate(
        start_date=req.start_date,
        end_date=req.end_date,
        request_text=req.request_text,
        meals=[
            PlannedMealCreate(
                date=m.date,
                meal_slot=m.meal_slot,
                start_time=m.start_time,
                timezone=m.timezone,
                meal_name=m.meal_name,
                description=m.description,
                foods=[FoodItem.model_validate(f) for f in m.foods],
                prep_effort=m.prep_effort,
                sort_order=idx,
            )
            for idx, m in enumerate(req.meals)
        ],
    )
    try:
        session_factory = get_session()
        async with session_factory() as session:
            plan_view = await create_draft(
                session,
                user_id,
                plan_create,
                why_summary=req.why_summary,
                has_condition_note=req.has_condition_note,
            )
    except ValueError as exc:
        _raise_domain_value_error(exc)
        raise  # pragma: no cover
    return _plan_response(plan_view)


@router.post(
    "/{plan_id}/undo",
    dependencies=[
        Depends(user_rate_limiter("plans_write", limit=WRITE_RATE_LIMIT, window_s=60))
    ],
)
async def undo_plan_route(
    plan_id: uuid.UUID,
    user_id: str = Depends(get_current_user_id),
) -> PlanResponse:
    """Revert a draft to its prior draft."""
    session_factory = get_session()
    async with session_factory() as session:
        restored = await undo_draft(session, user_id)
    if restored is None:
        raise HTTPException(status_code=404, detail="No prior draft to undo")
    return _plan_response(restored)


@router.post(
    "/{plan_id}/accept",
    dependencies=[
        Depends(user_rate_limiter("plans_write", limit=WRITE_RATE_LIMIT, window_s=60))
    ],
)
async def accept_plan_route(
    plan_id: uuid.UUID,
    req: PlanAcceptRequest,
    user_id: str = Depends(get_current_user_id),
) -> PlanResponse:
    """Accept a draft, turning it into the caller's active plan."""
    try:
        session_factory = get_session()
        async with session_factory() as session:
            accepted = await accept_plan(
                session, user_id, str(plan_id), req.idempotency_key
            )
    except ValueError as exc:
        _raise_domain_value_error(exc)
        raise  # pragma: no cover

    await _auto_sync_to_calendar(user_id, str(plan_id))
    return _plan_response(accepted)


async def _auto_sync_to_calendar(user_id: str, plan_id: str) -> None:
    """Best-effort sync of an accepted plan to Google Calendar.

    Runs inline after accept. Failures are logged but never block the
    accept response.
    """
    try:
        session_factory = get_session()
        async with session_factory() as session:
            conn = await get_calendar_connection(session, user_id)
            if (
                conn is None
                or conn.mode != "google"
                or conn.status != "active"
                or not conn.access_token_encrypted
                or not conn.mealsy_calendar_id
            ):
                return

            access_token = await ensure_fresh_token(session, conn)
            await sync_plan_meals(
                session,
                user_id,
                plan_id,
                access_token,
                conn.mealsy_calendar_id,
                goals_mode=True,
            )
            conn.last_sync_at = datetime.utcnow()
            await session.commit()
    except Exception:
        logger.warning(
            "Auto-sync after accept failed for user %s", user_id, exc_info=True
        )


# ---------------------------------------------------------------------------
# Calendar views
# ---------------------------------------------------------------------------


@router.get(
    "/calendar",
    dependencies=[
        Depends(user_rate_limiter("plans_read", limit=READ_RATE_LIMIT, window_s=60))
    ],
)
async def get_calendar_route(
    target_date: date | None = Query(None, alias="date"),
    start: date | None = Query(None),
    end: date | None = Query(None),
    user_id: str = Depends(get_current_user_id),
) -> CalendarResponse:
    """Return accepted planned meals for a day or a short date range."""
    if target_date is not None and (start is not None or end is not None):
        raise HTTPException(
            status_code=422, detail="Use either `date` or `start`/`end`, not both"
        )
    if (start is None) != (end is None):
        raise HTTPException(
            status_code=422, detail="`start` and `end` must be given together"
        )

    session_factory = get_session()
    async with session_factory() as session:
        if start is not None and end is not None:
            if start > end:
                raise HTTPException(
                    status_code=422, detail="`start` must not be after `end`"
                )
            if (end - start).days > _MAX_CALENDAR_RANGE_DAYS:
                raise HTTPException(
                    status_code=422, detail="Range must be 7 days or less"
                )
            days = await get_calendar_range(
                session, user_id, start, end, tracking_mode="goals"
            )
        else:
            day = await get_calendar_day(
                session, user_id, target_date or date.today(), tracking_mode="goals"
            )
            days = [day]

    return CalendarResponse(days=[_day_view_response(d) for d in days])


@router.get(
    "/calendar/{for_date}",
    dependencies=[
        Depends(user_rate_limiter("plans_read", limit=READ_RATE_LIMIT, window_s=60))
    ],
)
async def get_calendar_day_route(
    for_date: date,
    user_id: str = Depends(get_current_user_id),
) -> DayViewResponse:
    """Return accepted planned meals for a single calendar date."""
    session_factory = get_session()
    async with session_factory() as session:
        day = await get_calendar_day(session, user_id, for_date, tracking_mode="goals")
    return _day_view_response(day)


# ---------------------------------------------------------------------------
# Meal editing
# ---------------------------------------------------------------------------


@router.patch(
    "/meals/{meal_id}",
    dependencies=[
        Depends(user_rate_limiter("plans_write", limit=WRITE_RATE_LIMIT, window_s=60))
    ],
)
async def swap_planned_meal_route(
    meal_id: uuid.UUID,
    req: PlannedMealRequest,
    user_id: str = Depends(get_current_user_id),
) -> MealResponse:
    """Swap a planned meal on an accepted plan for a different one."""
    try:
        session_factory = get_session()
        async with session_factory() as session:
            updated = await swap_meal(
                session, user_id, str(meal_id), req.to_planned_meal_create()
            )
    except ValueError as exc:
        _raise_domain_value_error(exc)
        raise  # pragma: no cover
    return _meal_response(updated)


@router.delete(
    "/meals/{meal_id}",
    status_code=204,
    dependencies=[
        Depends(user_rate_limiter("plans_write", limit=WRITE_RATE_LIMIT, window_s=60))
    ],
)
async def delete_planned_meal_route(
    meal_id: uuid.UUID,
    user_id: str = Depends(get_current_user_id),
) -> Response:
    """Remove (soft-delete) a planned meal from an accepted plan."""
    try:
        session_factory = get_session()
        async with session_factory() as session:
            await remove_meal(session, user_id, str(meal_id))
    except ValueError as exc:
        _raise_domain_value_error(exc)
        raise  # pragma: no cover
    return Response(status_code=204)


@router.post(
    "/meals/{meal_id}/log",
    dependencies=[
        Depends(user_rate_limiter("plans_write", limit=WRITE_RATE_LIMIT, window_s=60))
    ],
)
async def log_planned_meal_route(
    meal_id: uuid.UUID,
    user_id: str = Depends(get_current_user_id),
) -> LogThisResponse:
    """Return pre-filled data for one-tap logging of a planned meal."""
    session_factory = get_session()
    async with session_factory() as session:
        row = await get_planned_meal_by_id(session, user_id, str(meal_id))
    if row is None:
        raise HTTPException(status_code=404, detail="Planned meal not found")
    return LogThisResponse(
        meal_name=row.meal_name,
        foods=[
            LogThisFoodItem(food_name=f["name"], qty_g=f.get("amount_g"))
            for f in (row.foods or [])
        ],
        meal_slot=row.meal_slot,
        date=row.date,
    )


# ---------------------------------------------------------------------------
# Calendar connection settings
# ---------------------------------------------------------------------------


@router.get(
    "/calendar-settings",
    dependencies=[
        Depends(user_rate_limiter("plans_read", limit=READ_RATE_LIMIT, window_s=60))
    ],
)
async def get_calendar_settings_route(
    user_id: str = Depends(get_current_user_id),
) -> CalendarSettingsResponse:
    """Return the caller's calendar connection settings."""
    session_factory = get_session()
    async with session_factory() as session:
        conn = await get_calendar_connection(session, user_id)
    return _calendar_settings_response(conn)


@router.put(
    "/calendar-settings",
    dependencies=[
        Depends(user_rate_limiter("plans_write", limit=WRITE_RATE_LIMIT, window_s=60))
    ],
)
async def update_calendar_settings_route(
    req: CalendarSettingsRequest,
    user_id: str = Depends(get_current_user_id),
) -> CalendarSettingsResponse:
    """Set the caller's calendar connection mode and schedule-reading flag."""
    session_factory = get_session()
    async with session_factory() as session:
        conn = await get_calendar_connection(session, user_id)
        if conn is None:
            conn = CalendarConnection(
                user_id=user_id,
                mode=req.mode,
                schedule_reading=req.schedule_reading,
            )
            session.add(conn)
        else:
            conn.mode = req.mode
            conn.schedule_reading = req.schedule_reading
        await session.commit()
        await session.refresh(conn)
    return _calendar_settings_response(conn)


# ---------------------------------------------------------------------------
# Calendar sync
# ---------------------------------------------------------------------------

logger = logging.getLogger(__name__)


class CalendarConnectRequest(BaseModel):
    """OAuth callback payload: exchange an auth code for tokens."""

    auth_code: str = Field(min_length=1)
    redirect_uri: str = Field(min_length=1)

    model_config = ConfigDict(extra="forbid")


class CalendarConnectResponse(BaseModel):
    """Returned after a successful Google Calendar connect."""

    mealsy_calendar_id: str
    settings: CalendarSettingsResponse

    model_config = ConfigDict(extra="forbid")


class CalendarSyncResponse(BaseModel):
    """Returned after a manual sync trigger."""

    synced_count: int

    model_config = ConfigDict(extra="forbid")


@router.post(
    "/calendar/connect",
    status_code=201,
    dependencies=[
        Depends(user_rate_limiter("plans_write", limit=WRITE_RATE_LIMIT, window_s=60))
    ],
)
async def connect_google_calendar_route(
    req: CalendarConnectRequest,
    user_id: str = Depends(get_current_user_id),
) -> CalendarConnectResponse:
    """Exchange an OAuth auth code for tokens and set up the Mealsy calendar."""
    import os

    client_id = os.environ.get("GOOGLE_OAUTH_CLIENT_ID", "")
    client_secret = os.environ.get("GOOGLE_OAUTH_CLIENT_SECRET", "")
    if not client_id or not client_secret:
        raise HTTPException(
            status_code=503, detail="Google Calendar OAuth is not configured."
        )

    async with httpx.AsyncClient() as client:
        token_resp = await client.post(
            "https://oauth2.googleapis.com/token",
            data={
                "code": req.auth_code,
                "client_id": client_id,
                "client_secret": client_secret,
                "redirect_uri": req.redirect_uri,
                "grant_type": "authorization_code",
            },
            timeout=15.0,
        )
    if token_resp.status_code != 200:
        logger.warning("OAuth token exchange failed: %s", token_resp.text)
        raise HTTPException(status_code=400, detail="Failed to exchange OAuth code.")

    tokens = token_resp.json()
    access_token = tokens.get("access_token", "")
    refresh_token = tokens.get("refresh_token")
    expires_in = tokens.get("expires_in", 3600)

    async with httpx.AsyncClient() as client:
        cal_id = await ensure_mealsy_calendar(client, access_token)

    encrypted_access = encrypt_token(access_token)
    encrypted_refresh = encrypt_token(refresh_token) if refresh_token else None
    token_expiry = datetime.fromtimestamp(
        datetime.utcnow().timestamp() + expires_in, tz=None
    )

    session_factory = get_session()
    async with session_factory() as session:
        conn = await get_calendar_connection(session, user_id)
        if conn is None:
            conn = CalendarConnection(
                user_id=user_id,
                mode="google",
                status="active",
                schedule_reading=True,
                access_token_encrypted=encrypted_access,
                refresh_token_encrypted=encrypted_refresh,
                token_expires_at=token_expiry,
                mealsy_calendar_id=cal_id,
            )
            session.add(conn)
        else:
            conn.mode = "google"
            conn.status = "active"
            conn.access_token_encrypted = encrypted_access
            conn.refresh_token_encrypted = encrypted_refresh
            conn.token_expires_at = token_expiry
            conn.mealsy_calendar_id = cal_id
        await session.commit()
        await session.refresh(conn)

    return CalendarConnectResponse(
        mealsy_calendar_id=cal_id,
        settings=_calendar_settings_response(conn),
    )


@router.post(
    "/calendar/disconnect",
    status_code=200,
    dependencies=[
        Depends(user_rate_limiter("plans_write", limit=WRITE_RATE_LIMIT, window_s=60))
    ],
)
async def disconnect_google_calendar_route(
    user_id: str = Depends(get_current_user_id),
) -> CalendarSettingsResponse:
    """Disconnect Google Calendar and optionally remove future events."""
    session_factory = get_session()
    async with session_factory() as session:
        await disconnect_calendar(session, user_id, delete_future_events=True)
        conn = await get_calendar_connection(session, user_id)
    return _calendar_settings_response(conn)


@router.post(
    "/calendar/sync",
    dependencies=[
        Depends(user_rate_limiter("plans_write", limit=WRITE_RATE_LIMIT, window_s=60))
    ],
)
async def sync_calendar_route(
    user_id: str = Depends(get_current_user_id),
) -> CalendarSyncResponse:
    """Trigger a manual sync of the user's accepted plan to Google Calendar."""
    session_factory = get_session()
    async with session_factory() as session:
        conn = await get_calendar_connection(session, user_id)
        if conn is None or conn.mode != "google" or conn.status != "active":
            raise HTTPException(
                status_code=409, detail="No active Google Calendar connection."
            )
        if not conn.access_token_encrypted or not conn.mealsy_calendar_id:
            raise HTTPException(
                status_code=409,
                detail="Calendar connection is missing credentials.",
            )

        try:
            access_token = await ensure_fresh_token(session, conn)
        except CalendarTokenError as exc:
            raise HTTPException(status_code=401, detail=str(exc)) from None

        accepted_plan = (
            await session.scalars(
                select(MealPlan)
                .where(
                    MealPlan.user_id == user_id,
                    MealPlan.status == "accepted",
                    MealPlan.deleted_at.is_(None),
                )
                .order_by(MealPlan.created_at.desc())
                .limit(1)
            )
        ).first()
        if accepted_plan is None:
            raise HTTPException(
                status_code=404, detail="No accepted meal plan to sync."
            )

        synced = await sync_plan_meals(
            session,
            user_id,
            accepted_plan.id,
            access_token,
            conn.mealsy_calendar_id,
            goals_mode=True,
        )
        conn.last_sync_at = datetime.utcnow()
        await session.commit()

    return CalendarSyncResponse(synced_count=synced)
