"""FastAPI endpoints for recurring habits, daily plans, heatmaps, and routines."""

from __future__ import annotations

import uuid
from datetime import date, time
from typing import Literal

from fastapi import APIRouter, Depends, HTTPException, Query, Response
from pydantic import BaseModel, ConfigDict, ValidationError, model_validator
from sqlalchemy import select

from backend.auth.supabase import get_current_user_id
from backend.db.models import Habit, Routine
from backend.db.session import get_session
from backend.habits.service import (
    DailyPlanView,
    EntryKind,
    HabitCategory,
    HabitCreate,
    HabitHeatmapView,
    HabitLogView,
    HabitUpdate,
    HabitView,
    LogStatus,
    RoutineCreate,
    RoutineUpdate,
    RoutineView,
    ScheduleKind,
    archive_habit,
    create_habit,
    create_routine,
    delete_habit_log,
    format_schedule_label,
    get_daily_plan,
    get_habit,
    get_habits_heatmap,
    list_routines,
    update_habit,
    update_routine,
    upsert_habit_log,
)
from backend.ratelimit import user_rate_limiter

# Per-user per-minute buckets matching other domain routers while leaving
# headroom for bursty UI loads and check-off taps.
READ_RATE_LIMIT = 120
WRITE_RATE_LIMIT = 60

habits_router = APIRouter(prefix="/habits", tags=["habits"])
routines_router = APIRouter(prefix="/routines", tags=["routines"])
router = APIRouter()


class HabitCreateRequest(BaseModel):
    """Input payload for POST /habits (always persisted with source='user')."""

    title: str
    schedule_kind: ScheduleKind = "daily"
    entry_kind: EntryKind = "habit"
    category: HabitCategory = "custom"
    routine_id: uuid.UUID | None = None
    interval_days: int | None = None
    days_of_week: list[int] | None = None
    day_of_month: int | None = None
    target_per_period: int | None = None
    scheduled_date: date | None = None
    scheduled_time: time | None = None
    notes: str | None = None
    source: Literal["user"] = "user"
    active_from: date | None = None
    sort_order: int = 0

    model_config = ConfigDict(extra="forbid")

    def to_habit_create(self) -> HabitCreate:
        """Convert into a validated service-layer :class:`HabitCreate`."""
        data = self.model_dump()
        if data["routine_id"] is not None:
            data["routine_id"] = str(data["routine_id"])
        data["source"] = "user"
        return HabitCreate(**data)

    @model_validator(mode="after")
    def _validate_domain_rules(self) -> HabitCreateRequest:
        """Reuse the domain model validator so bad schedules return HTTP 422."""
        try:
            self.to_habit_create()
        except ValidationError as exc:
            first_msg = exc.errors()[0]["msg"] if exc.errors() else str(exc)
            raise ValueError(first_msg) from None
        return self


class HabitUpdateRequest(BaseModel):
    """Partial update payload for PATCH /habits/{habit_id}."""

    title: str | None = None
    routine_id: uuid.UUID | None = None
    entry_kind: EntryKind | None = None
    category: HabitCategory | None = None
    schedule_kind: ScheduleKind | None = None
    interval_days: int | None = None
    days_of_week: list[int] | None = None
    day_of_month: int | None = None
    target_per_period: int | None = None
    scheduled_date: date | None = None
    scheduled_time: time | None = None
    notes: str | None = None
    active_from: date | None = None
    sort_order: int | None = None

    model_config = ConfigDict(extra="forbid")

    def to_habit_update(self) -> HabitUpdate:
        """Convert into a service-layer :class:`HabitUpdate`, keeping fields_set."""
        data = self.model_dump(exclude_unset=True)
        if "routine_id" in data and data["routine_id"] is not None:
            data["routine_id"] = str(data["routine_id"])
        return HabitUpdate(**data)

    @model_validator(mode="after")
    def _validate_domain_rules(self) -> HabitUpdateRequest:
        """Validate individual field rules (e.g. blank or overlong title)."""
        try:
            self.to_habit_update()
        except ValidationError as exc:
            first_msg = exc.errors()[0]["msg"] if exc.errors() else str(exc)
            raise ValueError(first_msg) from None
        return self


class HabitLogUpsertRequest(BaseModel):
    """Request payload for PUT /habits/{habit_id}/logs/{log_date}."""

    status: LogStatus = "done"

    model_config = ConfigDict(extra="forbid")


class HabitHeatmapResponse(BaseModel):
    """Response envelope for GET /habits/heatmap."""

    habits: list[HabitHeatmapView]

    model_config = ConfigDict(extra="forbid")


def _raise_domain_value_error(exc: ValueError) -> None:
    """Translate domain ``ValueError`` into HTTP 404 or 422 without leaking IDs."""
    message = str(exc)
    if message.startswith("Routine not found"):
        raise HTTPException(status_code=404, detail="Routine not found") from None
    raise HTTPException(status_code=422, detail=message) from None


def _row_to_habit_view(row: Habit, routine_name: str | None) -> HabitView:
    """Serialize a ``Habit`` ORM row and optional routine name into ``HabitView``."""
    return HabitView(
        id=row.id,
        routine_id=row.routine_id,
        routine_name=routine_name,
        entry_kind=row.entry_kind,  # type: ignore[arg-type]
        title=row.title,
        category=row.category,  # type: ignore[arg-type]
        schedule_kind=row.schedule_kind,  # type: ignore[arg-type]
        schedule_label=format_schedule_label(row),
        interval_days=row.interval_days,
        days_of_week=list(row.days_of_week) if row.days_of_week is not None else None,
        day_of_month=row.day_of_month,
        target_per_period=row.target_per_period,
        scheduled_date=row.scheduled_date,
        scheduled_time=row.scheduled_time,
        notes=row.notes,
        source=row.source,  # type: ignore[arg-type]
        active_from=row.active_from,
        archived_at=row.archived_at,
        sort_order=row.sort_order,
    )


# ---------------------------------------------------------------------------
# /habits endpoints (static routes first so /plan and /heatmap precede /{id})
# ---------------------------------------------------------------------------


@habits_router.get(
    "/plan",
    dependencies=[
        Depends(user_rate_limiter("habits_read", limit=READ_RATE_LIMIT, window_s=60))
    ],
)
async def get_daily_plan_route(
    plan_date: date | None = Query(None, alias="date"),
    user_id: str = Depends(get_current_user_id),
) -> DailyPlanView:
    """Return scheduled habits and daily plan items for the target local date.

    Args:
        plan_date: Optional calendar date (``?date=YYYY-MM-DD``). Defaults to
            the authenticated user's local nutrition day.
        user_id: Supabase Auth UUID resolved from the bearer token.

    Returns:
        :class:`DailyPlanView` with scheduled items and completion counts.
    """
    return await get_daily_plan(user_id, target_date=plan_date)


@habits_router.get(
    "/heatmap",
    dependencies=[
        Depends(user_rate_limiter("habits_read", limit=READ_RATE_LIMIT, window_s=60))
    ],
)
async def get_habits_heatmap_route(
    days: int = Query(42, ge=7, le=112),
    weeks: int | None = Query(None, ge=1, le=16),
    include_once: bool = Query(False),
    user_id: str = Depends(get_current_user_id),
) -> HabitHeatmapResponse:
    """Return active habits with rhythm labels, HabitPulse, and heatmap cells.

    Args:
        days: Number of recent days to include (7..112, default 42).
        weeks: Optional window in weeks (1..16); overrides ``days`` as
            ``weeks * 7`` when supplied.
        include_once: Whether to include one-off daily-plan entries.
        user_id: Supabase Auth UUID resolved from the bearer token.

    Returns:
        :class:`HabitHeatmapResponse` wrapping ``habits``.
    """
    window_days = weeks * 7 if weeks is not None else days
    items = await get_habits_heatmap(
        user_id, days=window_days, include_once=include_once
    )
    return HabitHeatmapResponse(habits=items)


@habits_router.get(
    "",
    dependencies=[
        Depends(user_rate_limiter("habits_read", limit=READ_RATE_LIMIT, window_s=60))
    ],
)
async def list_habits_route(
    include_archived: bool = Query(False),
    user_id: str = Depends(get_current_user_id),
) -> list[HabitView]:
    """List habits owned by the caller ordered by ``(sort_order, created_at)``.

    Args:
        include_archived: When False (default), excludes archived habits.
        user_id: Supabase Auth UUID resolved from the bearer token.

    Returns:
        Ordered list of :class:`HabitView`.
    """
    session_factory = get_session()
    async with session_factory() as session:
        stmt = (
            select(Habit, Routine.name)
            .outerjoin(Routine, Habit.routine_id == Routine.id)
            .where(Habit.user_id == user_id)
        )
        if not include_archived:
            stmt = stmt.where(Habit.archived_at.is_(None))
        stmt = stmt.order_by(Habit.sort_order.asc(), Habit.created_at.asc())
        rows = (await session.execute(stmt)).all()
    return [_row_to_habit_view(habit, routine_name) for habit, routine_name in rows]


@habits_router.post(
    "",
    status_code=201,
    dependencies=[
        Depends(user_rate_limiter("habits_write", limit=WRITE_RATE_LIMIT, window_s=60))
    ],
)
async def create_habit_route(
    req: HabitCreateRequest,
    user_id: str = Depends(get_current_user_id),
) -> HabitView:
    """Create a recurring habit or one-off daily plan item for the caller.

    Args:
        req: Validated habit creation payload.
        user_id: Supabase Auth UUID resolved from the bearer token.

    Returns:
        The newly created :class:`HabitView`.

    Raises:
        HTTPException: 404 if ``routine_id`` is not owned by the caller, or
            422 if schedule validation fails.
    """
    try:
        return await create_habit(user_id, req.to_habit_create())
    except ValueError as exc:
        _raise_domain_value_error(exc)
        raise  # pragma: no cover


@habits_router.patch(
    "/{habit_id}",
    dependencies=[
        Depends(user_rate_limiter("habits_write", limit=WRITE_RATE_LIMIT, window_s=60))
    ],
)
async def update_habit_route(
    habit_id: uuid.UUID,
    req: HabitUpdateRequest,
    user_id: str = Depends(get_current_user_id),
) -> HabitView:
    """Partially update a habit owned by the caller.

    Args:
        habit_id: Habit UUID.
        req: Partial habit update payload.
        user_id: Supabase Auth UUID resolved from the bearer token.

    Returns:
        The updated :class:`HabitView`.

    Raises:
        HTTPException: 404 if the habit or target routine is not found/owned,
            or 422 if the resulting schedule parameters are invalid.
    """
    try:
        updated = await update_habit(user_id, str(habit_id), req.to_habit_update())
    except ValueError as exc:
        _raise_domain_value_error(exc)
        raise  # pragma: no cover

    if updated is None:
        raise HTTPException(status_code=404, detail="Habit not found")
    return updated


@habits_router.delete(
    "/{habit_id}",
    status_code=204,
    dependencies=[
        Depends(user_rate_limiter("habits_write", limit=WRITE_RATE_LIMIT, window_s=60))
    ],
)
async def archive_habit_route(
    habit_id: uuid.UUID,
    user_id: str = Depends(get_current_user_id),
) -> Response:
    """Soft-archive (pause) a habit without erasing its historical logs.

    Args:
        habit_id: Habit UUID.
        user_id: Supabase Auth UUID resolved from the bearer token.

    Returns:
        An empty 204 response.

    Raises:
        HTTPException: 404 if the habit does not exist or belongs to another
            user.
    """
    archived = await archive_habit(user_id, str(habit_id))
    if archived is None:
        raise HTTPException(status_code=404, detail="Habit not found")
    return Response(status_code=204)


@habits_router.put(
    "/{habit_id}/logs/{log_date}",
    dependencies=[
        Depends(user_rate_limiter("habits_write", limit=WRITE_RATE_LIMIT, window_s=60))
    ],
)
async def upsert_habit_log_route(
    habit_id: uuid.UUID,
    log_date: date,
    req: HabitLogUpsertRequest | None = None,
    user_id: str = Depends(get_current_user_id),
) -> HabitLogView:
    """Idempotently check off or skip a habit for ``log_date``.

    Args:
        habit_id: Habit UUID.
        log_date: Calendar date (``YYYY-MM-DD``) in the user's local timezone.
        req: Optional body specifying ``status`` (defaults to ``"done"``).
        user_id: Supabase Auth UUID resolved from the bearer token.

    Returns:
        The upserted :class:`HabitLogView`.

    Raises:
        HTTPException: 404 if the habit does not exist or belongs to another
            user.
    """
    status: LogStatus = req.status if req is not None else "done"
    log = await upsert_habit_log(
        user_id,
        str(habit_id),
        log_date,
        status=status,
        source="user",
    )
    if log is None:
        raise HTTPException(status_code=404, detail="Habit not found")
    return log


@habits_router.delete(
    "/{habit_id}/logs/{log_date}",
    status_code=204,
    dependencies=[
        Depends(user_rate_limiter("habits_write", limit=WRITE_RATE_LIMIT, window_s=60))
    ],
)
async def delete_habit_log_route(
    habit_id: uuid.UUID,
    log_date: date,
    user_id: str = Depends(get_current_user_id),
) -> Response:
    """Uncheck (delete) a habit completion log for ``log_date``.

    Args:
        habit_id: Habit UUID.
        log_date: Calendar date (``YYYY-MM-DD``) in the user's local timezone.
        user_id: Supabase Auth UUID resolved from the bearer token.

    Returns:
        An empty 204 response.

    Raises:
        HTTPException: 404 if the habit does not exist or belongs to another
            user.
    """
    owned = await get_habit(user_id, str(habit_id))
    if owned is None:
        raise HTTPException(status_code=404, detail="Habit not found")
    await delete_habit_log(user_id, str(habit_id), log_date)
    return Response(status_code=204)


# ---------------------------------------------------------------------------
# /routines endpoints
# ---------------------------------------------------------------------------


@routines_router.get(
    "",
    dependencies=[
        Depends(user_rate_limiter("habits_read", limit=READ_RATE_LIMIT, window_s=60))
    ],
)
async def list_routines_route(
    include_archived: bool = Query(False),
    user_id: str = Depends(get_current_user_id),
) -> list[RoutineView]:
    """List optional named routine groups for the caller.

    Args:
        include_archived: When False (default), excludes archived routines.
        user_id: Supabase Auth UUID resolved from the bearer token.

    Returns:
        Ordered list of :class:`RoutineView`.
    """
    return await list_routines(user_id, include_archived=include_archived)


@routines_router.post(
    "",
    status_code=201,
    dependencies=[
        Depends(user_rate_limiter("habits_write", limit=WRITE_RATE_LIMIT, window_s=60))
    ],
)
async def create_routine_route(
    req: RoutineCreate,
    user_id: str = Depends(get_current_user_id),
) -> RoutineView:
    """Create a named routine group for the caller.

    Args:
        req: Validated routine creation payload.
        user_id: Supabase Auth UUID resolved from the bearer token.

    Returns:
        The newly created :class:`RoutineView`.
    """
    return await create_routine(user_id, req)


@routines_router.patch(
    "/{routine_id}",
    dependencies=[
        Depends(user_rate_limiter("habits_write", limit=WRITE_RATE_LIMIT, window_s=60))
    ],
)
async def update_routine_route(
    routine_id: uuid.UUID,
    req: RoutineUpdate,
    user_id: str = Depends(get_current_user_id),
) -> RoutineView:
    """Update a named routine group owned by the caller.

    Args:
        routine_id: Routine UUID.
        req: Partial routine update payload.
        user_id: Supabase Auth UUID resolved from the bearer token.

    Returns:
        The updated :class:`RoutineView`.

    Raises:
        HTTPException: 404 if the routine does not exist or belongs to another
            user.
    """
    updated = await update_routine(user_id, str(routine_id), req)
    if updated is None:
        raise HTTPException(status_code=404, detail="Routine not found")
    return updated


router.include_router(habits_router)
router.include_router(routines_router)
