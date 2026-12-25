"""Unit tests for symptom slug normalization and the curated catalog."""

from __future__ import annotations

from unittest.mock import AsyncMock, patch

import pytest
from fastapi import FastAPI
from httpx import ASGITransport, AsyncClient

from backend.agent.tools.symptoms import (
    iter_catalog_entries,
    severity_band,
    severity_band_ranges,
    slugify,
)
from backend.api import symptoms as symptoms_api
from backend.ratelimit import RateLimitResult


def test_lowercases_and_strips_whitespace() -> None:
    assert slugify("  Brain Fog  ") == "brain_fog"


def test_collapses_punctuation_to_single_underscore() -> None:
    assert slugify("brain--fog!!") == "brain_fog"


def test_two_spellings_collapse_to_one_slug() -> None:
    assert slugify("Brain Fog") == slugify("brain-fog")
    assert slugify("Acid Reflux") == slugify("  acid_reflux  ")


def test_handles_unicode_text() -> None:
    assert slugify("Étourdissement") == "étourdissement"


def test_empty_and_punctuation_only_input_yields_empty_string() -> None:
    assert slugify("") == ""
    assert slugify("   ") == ""
    assert slugify("!!!") == ""


def test_caps_length() -> None:
    long_text = "a" * 200
    slug = slugify(long_text)
    assert len(slug) <= 64


def test_cap_does_not_leave_a_trailing_underscore() -> None:
    # 64 'a's then a word boundary just past the cap: the raw 64-char slice
    # would end on an underscore, which must be stripped.
    text = "a" * 64 + " b"
    slug = slugify(text)
    assert not slug.endswith("_")


def test_catalog_loads_and_every_entry_has_a_unique_slug() -> None:
    entries = list(iter_catalog_entries())
    assert len(entries) > 0

    slugs = [entry.slug for _group, entry in entries]
    assert len(slugs) == len(set(slugs)), "duplicate slug in symptom catalog"

    for _group, entry in entries:
        assert entry.slug == slugify(entry.label)
        assert entry.label.strip() == entry.label


def test_blank_input_is_not_a_usable_identity() -> None:
    """slugify() signals "no identity" with an empty string.

    Callers must treat that as invalid input rather than storing it: the
    symptom_log.ck_symptom_log_identity_not_blank constraint refuses it,
    because an empty slug would group every unidentifiable symptom into a
    single trend bucket.
    """
    assert slugify("???") == ""
    assert not slugify("???"), "an empty slug must be falsy so callers can guard on it"


def test_severity_band_ranges_are_contiguous_and_cover_one_to_ten() -> None:
    """Expanded ranges must tile 1-10 with no gap or overlap.

    `tunables.yaml` only stores each band's `max`; this proves the derived
    `min` values (each one more than the previous band's `max`) actually
    reconstruct a full, non-overlapping 1-10 cover against the real
    configured bands, not a fixture.
    """
    ranges = severity_band_ranges()
    assert ranges[0][0] == 1
    assert ranges[-1][1] == 10
    for (_low, high, _band), (next_low, _next_high, _next_band) in zip(
        ranges, ranges[1:], strict=False
    ):
        assert next_low == high + 1


def test_severity_band_ranges_matches_tunables_bands() -> None:
    """Matches the current tunables.yaml `symptoms.severity_bands` exactly."""
    ranges = severity_band_ranges()
    assert ranges == [(1, 3, "mild"), (4, 6, "moderate"), (7, 10, "severe")]


@pytest.mark.parametrize(
    "value,expected",
    [
        (None, None),
        (0, "mild"),
        (1, "mild"),
        (3, "mild"),
        (4, "moderate"),
        (6, "moderate"),
        (7, "severe"),
        (10, "severe"),
        (11, None),
    ],
)
def test_severity_band_boundaries_none_and_out_of_range(
    value: int | None, expected: str | None
) -> None:
    assert severity_band(value) == expected


async def test_api_rejects_malformed_uuid_and_excessive_duration_with_422() -> None:
    app = FastAPI()
    app.include_router(symptoms_api.router)
    app.dependency_overrides[symptoms_api.get_current_user_id] = lambda: "user-1"

    allow = AsyncMock(return_value=RateLimitResult(allowed=True, remaining=59))
    with patch("backend.ratelimit.check_rate_limit", allow):
        async with AsyncClient(
            transport=ASGITransport(app=app), base_url="http://test"
        ) as client:
            patch_bad_id = await client.patch(
                "/symptoms/not-a-uuid", json={"severity": 5}
            )
            delete_bad_id = await client.delete("/symptoms/not-a-uuid")
            post_too_long = await client.post(
                "/symptoms", json={"label": "Headache", "duration_min": 10081}
            )
            patch_too_long = await client.patch(
                "/symptoms/11111111-1111-4111-8111-111111111111",
                json={"duration_min": 10081},
            )

    assert patch_bad_id.status_code == 422
    assert delete_bad_id.status_code == 422
    assert post_too_long.status_code == 422
    assert patch_too_long.status_code == 422
