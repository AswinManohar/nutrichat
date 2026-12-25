"""Symptom logging API: manual create/list/edit/delete + suggestion picker.

Writes go through `backend.agent.tools.symptoms.create_symptom_log`, the
single write path shared with the coach tool (unit 3), so slugging and
defaulting rules live in one place. Every read and write here is scoped to
the authenticated caller's own rows.
"""

from __future__ import annotations

import uuid
from datetime import UTC, date, datetime, time, timedelta

from fastapi import APIRouter, Depends, HTTPException, Query
from pydantic import BaseModel, ConfigDict, Field
from sqlalchemy import select
from sqlalchemy import text as sa_text
from sqlalchemy.ext.asyncio import AsyncSession

from backend.agent.tools.symptoms import (
    BlankSymptomLabelError,
    BodySite,
    create_symptom_log,
    iter_catalog_entries,
    severity_band,
    severity_band_ranges,
    slugify,
)
from backend.auth.supabase import get_current_user_id
from backend.core.nutrition_day import nutrition_today
from backend.db.models import SymptomLog
from backend.db.session import get_session
from backend.ratelimit import user_rate_limiter

router = APIRouter(prefix="/symptoms", tags=["symptoms"])

# Per-user per-minute buckets matching api/habits.py.
READ_RATE_LIMIT = 120
WRITE_RATE_LIMIT = 60
# Server-side caps so requests stay bounded and durations fit int32 cleanly.
_MAX_RANGE_DAYS = 366
_DEFAULT_RANGE_DAYS = 30
_MAX_LIST_ROWS = 500
_MAX_DURATION_MIN = 10080  # 7 days
# How far back GET /symptoms/suggestions looks for a user's own recent
# symptoms, and how many it returns.
_SUGGESTIONS_LOOKBACK_DAYS = 90
_SUGGESTIONS_RECENT_CAP = 10


class SymptomLogOut(BaseModel):
    """A symptom_log row as returned to the client."""

    symptom_id: str
    symptom_slug: str
    label: str
    severity: int | None
    severity_band: str | None
    logged_on: date
    logged_at_time: time | None
    duration_min: int | None
    body_sites: list[BodySite]
    note: str | None
    source: str

    model_config = ConfigDict(extra="forbid")

    @classmethod
    def from_row(cls, row: SymptomLog) -> SymptomLogOut:
        return cls(
            symptom_id=row.symptom_id,
            symptom_slug=row.symptom_slug,
            label=row.label,
            severity=row.severity,
            severity_band=severity_band(row.severity),
            logged_on=row.logged_on,
            logged_at_time=row.logged_at_time,
            duration_min=row.duration_min,
            body_sites=[BodySite.model_validate(s) for s in row.body_sites],
            note=row.note,
            source=row.source,
        )


class CreateSymptomRequest(BaseModel):
    """Body for POST /symptoms. `source` is never client-settable."""

    label: str = Field(min_length=1, max_length=300)
    severity: int | None = Field(default=None, ge=1, le=10)
    logged_on: date | None = None
    logged_at_time: time | None = None
    duration_min: int | None = Field(default=None, ge=1, le=_MAX_DURATION_MIN)
    body_sites: list[BodySite] | None = None
    note: str | None = Field(default=None, max_length=2000)

    model_config = ConfigDict(extra="forbid")


class UpdateSymptomRequest(BaseModel):
    """Partial update body for PATCH /symptoms/{symptom_id}.

    A field absent from the request body is left untouched. A field
    present and explicitly `null` clears it. `label`/`logged_on` are
    updatable but not clearable (there's no sensible "no label" state);
    the rest are clearable. Use `model_fields_set` to tell "absent" from
    "sent as null" apart — this model does NOT default anything to a
    sentinel, so every field keeps its natural `None`-means-clear meaning
    once we check `model_fields_set` in the handler.
    """

    label: str | None = Field(default=None, min_length=1, max_length=300)
    severity: int | None = Field(default=None, ge=1, le=10)
    logged_on: date | None = None
    logged_at_time: time | None = None
    duration_min: int | None = Field(default=None, ge=1, le=_MAX_DURATION_MIN)
    body_sites: list[BodySite] | None = None
    note: str | None = Field(default=None, max_length=2000)

    model_config = ConfigDict(extra="forbid")


class SuggestionItem(BaseModel):
    slug: str
    label: str

    model_config = ConfigDict(extra="forbid")


class SeverityBandOut(BaseModel):
    """One severity-band range, expanded from tunables for the client.

    The client maps a 1-10 slider value through these ranges to show the
    band word (e.g. "Moderate") — it must never hardcode or guess the
    thresholds itself; this is the single place they're served.
    """

    band: str
    min: int
    max: int

    model_config = ConfigDict(extra="forbid")


class SymptomSuggestions(BaseModel):
    """The two-section symptom picker: the user's own recent list, then the
    curated catalog (grouped), with anything already in `recent` omitted."""

    recent: list[SuggestionItem]
    catalog: dict[str, list[SuggestionItem]]
    severity_bands: list[SeverityBandOut]

    model_config = ConfigDict(extra="forbid")


def _clamp_range(start: date | None, end: date | None) -> tuple[date, date]:
    """Resolve and cap a GET /symptoms date range.

    Defaults to the last `_DEFAULT_RANGE_DAYS` days ending at
    `nutrition_today()`; caps the span at `_MAX_RANGE_DAYS` by pulling
    `start` forward rather than erroring, so a client can't request an
    unbounded history scan.
    """
    resolved_end = end if end is not None else nutrition_today()
    resolved_start = (
        start
        if start is not None
        else resolved_end - timedelta(days=_DEFAULT_RANGE_DAYS)
    )
    earliest_allowed = resolved_end - timedelta(days=_MAX_RANGE_DAYS)
    if resolved_start < earliest_allowed:
        resolved_start = earliest_allowed
    return resolved_start, resolved_end


@router.post(
    "",
    status_code=201,
    dependencies=[
        Depends(
            user_rate_limiter("symptoms_write", limit=WRITE_RATE_LIMIT, window_s=60)
        )
    ],
)
async def create_symptom(
    req: CreateSymptomRequest,
    user_id: str = Depends(get_current_user_id),
) -> SymptomLogOut:
    """Log a symptom from the manual UI. `source` is hardcoded to "app"."""
    try:
        row = await create_symptom_log(
            user_id,
            label=req.label,
            source="app",
            severity=req.severity,
            logged_on=req.logged_on,
            logged_at_time=req.logged_at_time,
            duration_min=req.duration_min,
            body_sites=req.body_sites,
            note=req.note,
        )
    except BlankSymptomLabelError as exc:
        raise HTTPException(status_code=422, detail=str(exc)) from exc
    return SymptomLogOut.from_row(row)


@router.get(
    "",
    dependencies=[
        Depends(user_rate_limiter("symptoms_read", limit=READ_RATE_LIMIT, window_s=60))
    ],
)
async def list_symptoms(
    start: date | None = Query(default=None),
    end: date | None = Query(default=None),
    user_id: str = Depends(get_current_user_id),
) -> list[SymptomLogOut]:
    """List the caller's symptom logs, newest first.

    Excludes soft-deleted rows. Both `start`/`end` are optional; see
    `_clamp_range` for defaulting and the server-side range cap.
    """
    range_start, range_end = _clamp_range(start, end)
    session_factory = get_session()
    async with session_factory() as db:
        result = await db.execute(
            select(SymptomLog)
            .where(
                SymptomLog.user_id == user_id,
                SymptomLog.deleted_at.is_(None),
                SymptomLog.logged_on >= range_start,
                SymptomLog.logged_on <= range_end,
            )
            .order_by(
                SymptomLog.logged_on.desc(),
                SymptomLog.logged_at_time.desc().nullslast(),
                SymptomLog.created_at.desc(),
            )
            .limit(_MAX_LIST_ROWS)
        )
        rows = result.scalars().all()
    return [SymptomLogOut.from_row(row) for row in rows]


@router.get(
    "/suggestions",
    dependencies=[
        Depends(user_rate_limiter("symptoms_read", limit=READ_RATE_LIMIT, window_s=60))
    ],
)
async def suggestions(
    user_id: str = Depends(get_current_user_id),
) -> SymptomSuggestions:
    """The two-section symptom picker: recent own symptoms, then catalog.

    `recent` holds the caller's distinct `symptom_slug`/`label` from their
    last `_SUGGESTIONS_LOOKBACK_DAYS` days, most-recently-used first,
    capped at `_SUGGESTIONS_RECENT_CAP`. `catalog` is the curated,
    tunables-driven groups with any slug already in `recent` omitted, so
    nothing appears twice.
    """
    since = nutrition_today() - timedelta(days=_SUGGESTIONS_LOOKBACK_DAYS)
    session_factory = get_session()
    async with session_factory() as db:
        result = await db.execute(
            sa_text(
                """
                SELECT DISTINCT ON (symptom_slug) symptom_slug, label, created_at
                FROM symptom_log
                WHERE user_id = :user_id
                  AND deleted_at IS NULL
                  AND logged_on >= :since
                ORDER BY symptom_slug, created_at DESC
                """
            ),
            {"user_id": user_id, "since": since},
        )
        per_slug = list(result.all())

    per_slug.sort(key=lambda row: row.created_at, reverse=True)
    recent = [
        SuggestionItem(slug=row.symptom_slug, label=row.label)
        for row in per_slug[:_SUGGESTIONS_RECENT_CAP]
    ]
    recent_slugs = {item.slug for item in recent}

    catalog: dict[str, list[SuggestionItem]] = {}
    for group, entry in iter_catalog_entries():
        if entry.slug in recent_slugs:
            continue
        catalog.setdefault(group, []).append(
            SuggestionItem(slug=entry.slug, label=entry.label)
        )

    severity_bands = [
        SeverityBandOut(band=band, min=low, max=high)
        for low, high, band in severity_band_ranges()
    ]

    return SymptomSuggestions(
        recent=recent, catalog=catalog, severity_bands=severity_bands
    )


async def _owned_symptom_log(
    db: AsyncSession, user_id: str, symptom_id: str
) -> SymptomLog | None:
    """Return the caller's own, non-deleted symptom_log row, or None.

    None covers "doesn't exist", "belongs to someone else" and "already
    soft-deleted" alike — callers must turn that into a 404, never a 403,
    so the API never leaks whether an id exists. Takes an open session so
    the caller can update/delete the same ORM instance in one transaction.
    """
    result = await db.execute(
        select(SymptomLog).where(
            SymptomLog.symptom_id == symptom_id,
            SymptomLog.user_id == user_id,
            SymptomLog.deleted_at.is_(None),
        )
    )
    return result.scalar_one_or_none()


@router.patch(
    "/{symptom_id}",
    dependencies=[
        Depends(
            user_rate_limiter("symptoms_write", limit=WRITE_RATE_LIMIT, window_s=60)
        )
    ],
)
async def update_symptom(
    symptom_id: uuid.UUID,
    req: UpdateSymptomRequest,
    user_id: str = Depends(get_current_user_id),
) -> SymptomLogOut:
    """Partially update a symptom log — e.g. fill in severity later.

    A field absent from the request body is left untouched; a field
    present and explicitly `null` clears it (to `[]` for `body_sites`,
    since that column is NOT NULL). `label` re-slugifies `symptom_slug`
    when changed but cannot itself be cleared, nor can `logged_on`.
    `source`/`user_id`/`symptom_id` are never updatable.

    Raises:
        HTTPException 404: The row doesn't exist, isn't the caller's, or
            was already soft-deleted.
        HTTPException 422: `label` is present and slugifies to empty.
    """
    session_factory = get_session()
    async with session_factory() as db:
        row = await _owned_symptom_log(db, user_id, str(symptom_id))
        if row is None:
            raise HTTPException(status_code=404, detail="Symptom log not found")

        fields = req.model_fields_set
        if "label" in fields:
            if req.label is None:
                raise HTTPException(status_code=422, detail="label cannot be cleared")
            slug = slugify(req.label)
            if not slug:
                raise HTTPException(
                    status_code=422,
                    detail=f"Label {req.label!r} has no identifiable symptom text.",
                )
            row.label = req.label
            row.symptom_slug = slug
        if "logged_on" in fields:
            if req.logged_on is None:
                raise HTTPException(
                    status_code=422, detail="logged_on cannot be cleared"
                )
            row.logged_on = req.logged_on
        if "severity" in fields:
            row.severity = req.severity
        if "logged_at_time" in fields:
            row.logged_at_time = req.logged_at_time
        if "duration_min" in fields:
            row.duration_min = req.duration_min
        if "note" in fields:
            row.note = req.note
        if "body_sites" in fields:
            row.body_sites = [
                site.model_dump(mode="json") for site in req.body_sites or []
            ]

        await db.commit()
        await db.refresh(row)
    return SymptomLogOut.from_row(row)


@router.delete(
    "/{symptom_id}",
    status_code=204,
    dependencies=[
        Depends(
            user_rate_limiter("symptoms_write", limit=WRITE_RATE_LIMIT, window_s=60)
        )
    ],
)
async def delete_symptom(
    symptom_id: uuid.UUID,
    user_id: str = Depends(get_current_user_id),
) -> None:
    """Soft-delete a symptom log (sets `deleted_at`; never hard-deletes).

    Raises:
        HTTPException 404: The row doesn't exist, isn't the caller's, or
            was already soft-deleted.
    """
    session_factory = get_session()
    async with session_factory() as db:
        row = await _owned_symptom_log(db, user_id, str(symptom_id))
        if row is None:
            raise HTTPException(status_code=404, detail="Symptom log not found")
        row.deleted_at = datetime.now(UTC)
        await db.commit()
