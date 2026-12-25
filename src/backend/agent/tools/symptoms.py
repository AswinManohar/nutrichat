"""Symptom identity helpers shared by the manual UI and coach tools.

`slugify` is the identity function for the whole symptom-logging feature:
it turns whatever a user or the coach types ("Brain Fog", "brain-fog !!")
into the same `symptom_slug` so a trend can be computed across spellings.
`iter_catalog_entries` exposes the curated suggestion list from
config/tunables.yaml for UI quick-picks and coach matching; it is not a
database table (see the project's "one source of truth" database rule) and
not a clinical catalog — users can always type their own symptom.
"""

from __future__ import annotations

import re
from collections.abc import Iterator
from datetime import date, time
from enum import StrEnum

from pydantic import BaseModel, ConfigDict

from backend.config import SymptomEntry, get_tunables
from backend.core.nutrition_day import nutrition_today
from backend.db.models import SymptomLog
from backend.db.session import get_session

_MAX_SLUG_LENGTH = 64
_NON_WORD_RUN = re.compile(r"[^\w]+", re.UNICODE)


class BlankSymptomLabelError(ValueError):
    """Raised when a label slugifies to an empty, unusable identity.

    Callers (the API router, and later the coach tool) must catch this and
    fail visibly to the caller — e.g. a 422 — rather than let the insert
    hit `symptom_log.ck_symptom_log_identity_not_blank` and surface a 500.
    """


class BodyRegion(StrEnum):
    """Where on the body a symptom was felt.

    A closed set, not free text or tap coordinates: the body map is only an
    input method over these regions, so trends can group by region and the
    picker can render whatever shape it likes without the data changing.
    """

    HEAD = "head"
    FACE = "face"
    NECK = "neck"
    SHOULDER = "shoulder"
    ARM = "arm"
    HAND = "hand"
    CHEST = "chest"
    ABDOMEN = "abdomen"
    PELVIS = "pelvis"
    UPPER_BACK = "upper_back"
    LOWER_BACK = "lower_back"
    HIP = "hip"
    LEG = "leg"
    KNEE = "knee"
    FOOT = "foot"
    WHOLE_BODY = "whole_body"


class BodySide(StrEnum):
    """Which aspect of a [BodyRegion] the symptom was felt on."""

    FRONT = "front"
    BACK = "back"
    LEFT = "left"
    RIGHT = "right"
    CENTER = "center"


class BodySite(BaseModel):
    """One body location: a named region plus the side it was felt on.

    Stored in `symptom_log.body_sites` as a JSONB list of these. Parsing
    them back through this model on read means a row written by an older
    client cannot smuggle an unknown region into the API response.
    """

    region: BodyRegion
    side: BodySide = BodySide.CENTER

    model_config = ConfigDict(extra="forbid")


def slugify(text: str) -> str:
    """Normalize free text into a `symptom_slug`.

    Lowercases, collapses runs of whitespace/punctuation into a single
    underscore, strips leading/trailing underscores, and caps the result
    at `_MAX_SLUG_LENGTH` characters. Two spellings of the same symptom
    ("Brain Fog", "brain-fog") normalize to the same slug.

    Args:
        text: Raw symptom text as the user or coach wrote it.

    Returns:
        A normalized slug, possibly empty if `text` had no word characters.
    """
    cleaned = _NON_WORD_RUN.sub("_", text.strip().lower()).strip("_")
    return cleaned[:_MAX_SLUG_LENGTH].strip("_")


def severity_band(severity: int | None) -> str | None:
    """Map a severity (1-10) to its band label via tunables, or None.

    The single place that computes a band, so the API response and (via the
    same import) the coach tool always agree. `severity_bands` thresholds
    are `max`-inclusive and checked in ascending order.

    Args:
        severity: 1-10, or None.

    Returns:
        The band label, or None when `severity` is None.
    """
    if severity is None:
        return None
    for entry in get_tunables().symptoms.severity_bands:
        if severity <= entry.max:
            return entry.band
    return None


def severity_band_ranges() -> list[tuple[int, int, str]]:
    """Expand `symptoms.severity_bands` into contiguous (min, max, band) ranges.

    `tunables.yaml` only stores each band's inclusive `max`; a band's `min`
    is implied by the previous band's `max + 1` (the first band starts at
    1). Computed here, once, so a client-facing `min` is never a second
    copy of a threshold that could drift from [severity_band]'s own reading
    of the same config.

    Returns:
        Ascending (min, max, band) tuples covering 1-10.
    """
    ranges: list[tuple[int, int, str]] = []
    low = 1
    for entry in get_tunables().symptoms.severity_bands:
        ranges.append((low, entry.max, entry.band))
        low = entry.max + 1
    return ranges


def iter_catalog_entries() -> Iterator[tuple[str, SymptomEntry]]:
    """Yield every (group, entry) pair from the curated symptom catalog.

    Returns:
        An iterator of (group name, SymptomEntry) pairs in catalog order.
    """
    catalog = get_tunables().symptoms.catalog
    for group, entries in catalog.items():
        for entry in entries:
            yield group, entry


async def create_symptom_log(
    user_id: str,
    *,
    label: str,
    source: str,
    severity: int | None = None,
    logged_on: date | None = None,
    logged_at_time: time | None = None,
    duration_min: int | None = None,
    body_sites: list[BodySite] | None = None,
    note: str | None = None,
) -> SymptomLog:
    """Create one symptom_log row. The single write path for both callers.

    Shared by the manual-logging API router (`source="app"`) and the coach
    tool (`source="coach"`, unit 3) so slugging, defaulting and the insert
    happen in exactly one place rather than being duplicated and drifting.

    Args:
        user_id: Supabase Auth UUID of the owner.
        label: Free-text symptom label as typed by the user or the coach.
        source: Provenance, "app" or "coach". Never client-settable on the
            "app" path — the router hardcodes it.
        severity: 1-10, or None when the source text carries no severity
            signal (the coach may log silently and let the user fill this
            in later via PATCH).
        logged_on: Nutrition date of the occurrence. Defaults to
            `nutrition_today()`.
        logged_at_time: Optional time of day.
        duration_min: Optional duration in minutes.
        body_sites: Optional typed body locations. Defaults to `[]` (the column
            is NOT NULL).
        note: Optional free-text note.

    Returns:
        The inserted `SymptomLog` row.

    Raises:
        BlankSymptomLabelError: `label` slugifies to an empty string.
    """
    slug = slugify(label)
    if not slug:
        raise BlankSymptomLabelError(
            f"Label {label!r} has no identifiable symptom text."
        )

    row = SymptomLog(
        user_id=user_id,
        symptom_slug=slug,
        label=label,
        severity=severity,
        logged_on=logged_on if logged_on is not None else nutrition_today(),
        logged_at_time=logged_at_time,
        duration_min=duration_min,
        body_sites=[site.model_dump(mode="json") for site in body_sites or []],
        note=note,
        source=source,
    )
    session_factory = get_session()
    async with session_factory() as db:
        db.add(row)
        await db.commit()
        await db.refresh(row)
    return row
