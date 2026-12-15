"""Read path for the bundled SQLite copy of USDA FoodData Central.

Replaces live FDC API calls with lookups against a 15 MB, read-only SQLite
database shipped alongside the backend (13,694 foods). This module owns
retrieval and ranking only -- it returns a plain, dependency-free
``LocalMatch`` and leaves gram scaling and conversion into the API-facing
``USDAResult`` model to ``usda.py``, which imports this module (never the
other way around, to avoid a circular import).

The ranking strategy here was chosen empirically against the eval set and
must not be changed without re-running ``eval/gate.py``'s food_identity
category. Beware how coarse that signal is: the category is 22 cases, so
one case is 4.5pp, and the strategy originally shipped on a 14-case set
where it beat its runner-up by a single case (78.6% vs 71.4%). For finer
resolution score ``eval/cases/food_identity_expanded.jsonl`` (176 cases,
0.57pp each), where this ranker measures 88.1% recall@1 -- ahead of BM25,
Gemini embeddings, and RRF fusions of either (see EXPANDED_NOTES.md), and
chosen over an LLM reranker on 2026-09-24.
"""

from __future__ import annotations

import json
import os
import re
import sqlite3
import threading
import zlib
from dataclasses import dataclass, field
from functools import lru_cache
from pathlib import Path

import backend
from backend.agent.tools.usda_match import (
    _MATCH_STOPWORDS,
    _confidence,
    _description_coverage,
    _generic_rank,
    _head_purity,
    _normalize_preparation,
    _tokenize,
)

_DB_PATH_ENV_VAR = "USDA_DB_PATH"

_local = threading.local()

# Raw sqlite `data_type` values -> the API-facing enum (data-model.md).
_DATA_TYPE_MAP = {
    "foundation_food": "foundation",
    "sr_legacy_food": "sr_legacy",
    "survey_fndds_food": "survey_fndds",
}


class FoodDbUnavailable(Exception):
    """Raised when the local USDA reference database cannot be read."""


@dataclass(frozen=True)
class LocalMatch:
    """One resolved USDA food match from the local SQLite database.

    Attributes:
        fdc_id: FDC food id of the chosen match.
        description: FDC description of the chosen match.
        match_confidence: Query-word coverage of the chosen description,
            per ``_confidence`` -- the real coverage score, never boosted.
        candidates: Descriptions of the top-ranked candidates (best first),
            capped at ``max_candidates``.
        candidate_details: Per-candidate nutrition summaries, same order and
            names as ``candidates`` (spec 003, US2). Each dict has fdc_id,
            name, data_type, kcal_per_100g, protein_g_per_100g. Empty when
            ``lookup`` is not the source (data-model.md CandidateDetail).
        macros_per_100g: Headline macros (kcal, protein_g, carbs_g, fat_g,
            fiber_g, sugar_g, sat_fat_g), per 100 g, unscaled. Every entry
            except kcal is ``None`` when FDC reports no value (unknown, not
            zero).
        nutrients_per_100g: Full nutrient map, name -> {"amount", "unit"},
            per 100 g, unscaled.
    """

    fdc_id: int
    description: str
    match_confidence: float
    candidates: list[str] = field(default_factory=list)
    candidate_details: list[dict] = field(default_factory=list)
    macros_per_100g: dict[str, float | None] = field(default_factory=dict)
    nutrients_per_100g: dict[str, dict] = field(default_factory=dict)


def database_path() -> Path:
    """Resolve the path to the bundled USDA SQLite database.

    Honors the ``USDA_DB_PATH`` environment variable when set (used by
    tests to point at a fixture database), otherwise resolves to
    ``backend/data/usda_fdc.sqlite3`` relative to the installed package --
    never relative to the current working directory, since the process may
    be launched from anywhere.

    Returns:
        Path to the SQLite database file (may not exist).
    """
    override = os.environ.get(_DB_PATH_ENV_VAR)
    if override:
        return Path(override)
    return Path(backend.__file__).parent / "data" / "usda_fdc.sqlite3"


@lru_cache(maxsize=16)
def _probe_available(path: Path) -> bool:
    """Open ``path`` read-only and verify the ``food`` table is readable."""
    if not path.exists():
        return False
    try:
        conn = sqlite3.connect(f"file:{path}?mode=ro", uri=True)
        try:
            conn.execute("SELECT 1 FROM food LIMIT 1")
        finally:
            conn.close()
        return True
    except sqlite3.Error:
        return False


def clear_availability_cache() -> None:
    """Clear the cached ``is_available()`` results (for tests)."""
    _probe_available.cache_clear()


def is_available() -> bool:
    """Check whether the local USDA database exists and can be opened.

    Result is cached per resolved ``database_path()`` so repeated callers do
    not synchronously open/close SQLite on the event loop per entity.

    Returns:
        True if the database file exists and a read-only connection can be
        opened against it. Never raises -- any failure is treated as
        unavailable.
    """
    return _probe_available(database_path())


def _get_connection() -> sqlite3.Connection:
    """Return this thread's read-only connection, opening one if needed.

    ``usda_lookup_batch`` fans out lookups across worker threads via
    ``asyncio.to_thread``, so several threads hit SQLite concurrently. Each
    thread gets its own connection (rather than sharing one with
    ``check_same_thread=False``) so reads never contend on a single
    connection object. The database file is immutable at runtime, so
    concurrent read-only connections need no additional locking.

    Returns:
        An open, read-only sqlite3 connection scoped to the current thread.
    """
    conn = getattr(_local, "conn", None)
    path = getattr(_local, "path", None)
    current_path = database_path()
    if conn is None or path != current_path:
        if conn is not None:
            try:
                conn.close()
            except sqlite3.Error:
                pass
        conn = sqlite3.connect(f"file:{current_path}?mode=ro", uri=True)
        _local.conn = conn
        _local.path = current_path
    return conn


def _fts_query(tokens: set[str]) -> str:
    """Build a quoted, prefix-matching FTS5 MATCH expression from tokens.

    Every token is quoted so punctuation in a food name can never produce a
    malformed FTS5 query, and tokens are sorted first so the resulting
    query string -- and therefore bm25 ranking -- is deterministic.

    Callers pass both the singularized and the raw word forms: the index
    stores raw description terms, so a singularized token is not always a
    prefix of the term it should match (see ``_search_terms``).

    Args:
        tokens: Query words to search for, already in index vocabulary.

    Returns:
        An FTS5 MATCH expression, e.g. ``'"chicken"* OR "rice"*'``.
    """
    return " OR ".join(f'"{token}"*' for token in sorted(tokens))


def _fts_candidates(
    conn: sqlite3.Connection, tokens: set[str], pool_size: int
) -> dict[int, tuple[str, float]]:
    """Fetch FTS5 candidates ranked by bm25.

    Args:
        conn: Open read-only connection.
        tokens: Tokenized query words.
        pool_size: Max rows to fetch.

    Returns:
        Dict of fdc_id -> (description, bm25_rank). Empty if the query
        tokenizes to a malformed FTS5 expression or no rows match.
    """
    query = _fts_query(tokens)
    try:
        rows = conn.execute(
            """
            SELECT f.fdc_id, f.description, bm25(food_fts)
            FROM food_fts
            JOIN food f ON f.fdc_id = food_fts.rowid
            WHERE food_fts MATCH ?
            ORDER BY bm25(food_fts)
            LIMIT ?
            """,
            (query, pool_size),
        ).fetchall()
    except sqlite3.OperationalError:
        return {}
    return {fdc_id: (description, bm25) for fdc_id, description, bm25 in rows}


def _raw_words(text_value: str) -> set[str]:
    """Lowercase, strip punctuation, drop stopwords -- no singularizing.

    Used only for the substring rescue's LIKE patterns. ``_tokenize``
    singularizes ("berries" -> "berry"), which is correct for set-overlap
    scoring but wrong for a literal substring search against raw
    description text: "berry" is not a substring of "blueberries" ("berry"
    needs a trailing y where "blueberries" has "berrie...s"), while the
    unsingularized "berries" is. Substring rescue exists precisely to catch
    this kind of mid-word match, so it must search with the query's actual
    word forms.

    Args:
        text_value: Free text to tokenize.

    Returns:
        Set of lowercased, punctuation-stripped words, stopwords removed.
    """
    raw = re.sub(r"[^\w\s]", " ", text_value.lower()).split()
    return {t for t in raw if t not in _MATCH_STOPWORDS}


def _search_terms(food_name: str) -> set[str]:
    """Query words in the FTS index's own vocabulary: singular *and* raw.

    ``_tokenize`` singularizes so that set-overlap scoring works on both
    sides, but the FTS5 index stores the description's raw terms. Most
    singularizing rules leave the result a valid prefix of the plural
    ("eggs" -> "egg", "peaches" -> "peach"), so prefix search still reaches
    the row. The ``-ies`` -> ``-y`` rule does not: "blueberries" becomes
    "blueberry", which cannot prefix-match the indexed "blueberries", and
    the food the user actually named is unreachable. Substring rescue only
    backfills a *thin* pool, so a full pool of singular-form distractors
    ("Blueberry juice", "Blueberry syrup") hid the real row entirely and
    the lookup returned juice at confidence 1.0 -- above the floor, so not
    even the LLM fallback caught it.

    Searching for both forms restores reachability. This widens the
    candidate pool only; ranking still scores against the raw ``food_name``
    and is untouched.

    Args:
        food_name: User-facing free-text food name.

    Returns:
        Union of the singularized tokens and the raw (unsingularized) words.
    """
    return _tokenize(food_name) | _raw_words(food_name)


def _substring_rescue(
    conn: sqlite3.Connection,
    food_name: str,
    candidates: dict[int, tuple[str, float]],
    pool_size: int,
) -> None:
    """Supplement a thin FTS candidate pool with LIKE substring matches.

    FTS5 prefix matching cannot find a token that appears mid-word (e.g.
    "berries" inside "Blueberries"), so when the FTS pool is under
    ``pool_size`` this backfills with plain substring search. Mutates
    ``candidates`` in place, using ``setdefault`` so rows already ranked by
    bm25 keep their real rank and only new rows get the placeholder rank
    of 0.0.

    Args:
        conn: Open read-only connection.
        food_name: The user's original free-text food name.
        candidates: Candidate map to supplement in place.
        pool_size: Target pool size; supplement stops once reached.
    """
    if len(candidates) >= pool_size:
        return
    for token in sorted(_raw_words(food_name)):
        remaining = pool_size - len(candidates)
        if remaining <= 0:
            break
        rows = conn.execute(
            "SELECT fdc_id, description FROM food WHERE description LIKE ? LIMIT ?",
            (f"%{token}%", remaining),
        ).fetchall()
        for fdc_id, description in rows:
            candidates.setdefault(fdc_id, (description, 0.0))


def _head_match_supplement(
    conn: sqlite3.Connection,
    food_name: str,
    candidates: dict[int, tuple[str, float]],
    limit: int,
) -> None:
    """Guarantee entries whose *head noun is the query* are in the pool.

    Ranking prefers a candidate whose head segment the query names outright
    (see ``_head_purity``), but it can only choose among what bm25 retrieved,
    and for a one-word query bm25 is the wrong instrument: it favours short
    descriptions where the term is a large fraction of the text, so "rice"
    returned "Rice crackers", "Rice cake" and "Rice paper" while "Rice,
    white, long-grain, regular, enriched, cooked" -- the entry the ranking
    would have picked -- never entered the pool at all. No scoring change can
    fix a candidate that was never a candidate.

    Rows are taken shortest-description-first so that, when the head has more
    matching entries than ``limit``, the ones that survive are the least
    qualified (most generic) rather than an arbitrary slice: the database
    holds far more rows beginning "Cheese," than the limit allows, and
    without the ordering "Cheese, NFS" lost its place to named varieties.

    Mutates ``candidates`` in place, using ``setdefault`` so rows already
    ranked by bm25 keep their real rank and only new rows get the
    placeholder rank of 0.0.

    Args:
        conn: Open read-only connection.
        food_name: The user's original free-text food name.
        candidates: Candidate map to supplement in place.
        limit: Max head-matching rows to add.
    """
    head = food_name.strip().lower()
    if not head:
        return

    # Use FTS5's initial-token phrase operator (^) to narrow candidates via the
    # inverted index instead of a full-table SCAN on `food`, then apply the
    # exact head-segment check and shortest-first ordering in Python.
    escaped = head.replace('"', '""')
    fts_expr = f'^"{escaped}"'
    try:
        fts_rows = conn.execute(
            """
            SELECT f.fdc_id, f.description
            FROM food_fts
            JOIN food f ON f.fdc_id = food_fts.rowid
            WHERE food_fts MATCH ?
            """,
            (fts_expr,),
        ).fetchall()
    except sqlite3.OperationalError:
        rows = conn.execute(
            """
            SELECT fdc_id, description FROM food
            WHERE lower(description) = ? OR lower(description) LIKE ?
            ORDER BY length(description)
            LIMIT ?
            """,
            (head, f"{head},%", limit),
        ).fetchall()
    else:
        prefix = f"{head},"
        matched = [
            (fdc_id, description)
            for fdc_id, description in fts_rows
            if (low := description.lower()) == head or low.startswith(prefix)
        ]
        matched.sort(key=lambda row: (len(row[1]), row[0]))
        rows = matched[:limit]

    for fdc_id, description in rows:
        candidates.setdefault(fdc_id, (description, 0.0))


def _rank_key(
    query: str, description: str, bm25_rank: float, fdc_id: int
) -> tuple[float, float, float, float, float, int]:
    """Build the descending sort key used to pick the best candidate.

    Args:
        query: The user's free-text food name.
        description: Candidate FDC description.
        bm25_rank: bm25 rank for this candidate (lower is better in SQLite,
            so it is negated for a descending sort).
        fdc_id: Candidate's FDC id, the final deterministic tie-break.

    Returns:
        Tuple sorted descending: (confidence, head_purity,
        description_coverage, generic_rank, -bm25_rank, -fdc_id).
    """
    return (
        _confidence(query, description),
        _head_purity(query, description),
        _description_coverage(query, description),
        _generic_rank(description),
        -bm25_rank,
        -fdc_id,
    )


def _load_row(
    conn: sqlite3.Connection, fdc_id: int
) -> tuple[dict[str, float | None], dict]:
    """Load macros and decompressed nutrients for one food, per 100 g.

    NULL columns come back as ``None`` (FDC has no value), never 0.0.

    Args:
        conn: Open read-only connection.
        fdc_id: FDC id to load.

    Returns:
        Tuple of (macros_per_100g, nutrients_per_100g). Neither is scaled
        by quantity -- that is the caller's (``usda.py``'s) job.
    """
    row = conn.execute(
        """
        SELECT kcal, protein_g, carbs_g, fat_g, fiber_g, sugar_g, sat_fat_g,
               nutrients_z
        FROM food WHERE fdc_id = ?
        """,
        (fdc_id,),
    ).fetchone()
    (
        kcal,
        protein_g,
        carbs_g,
        fat_g,
        fiber_g,
        sugar_g,
        sat_fat_g,
        nutrients_z,
    ) = row
    macros = {
        "kcal": kcal,
        "protein_g": protein_g,
        "carbs_g": carbs_g,
        "fat_g": fat_g,
        "fiber_g": fiber_g,
        "sugar_g": sugar_g,
        "sat_fat_g": sat_fat_g,
    }
    nutrients = json.loads(zlib.decompress(nutrients_z))
    return macros, nutrients


def _load_candidate_summaries(
    conn: sqlite3.Connection, fdc_ids: list[int]
) -> dict[int, dict]:
    """Batch-load data_type, kcal and protein per 100 g for candidate ids.

    Cheaper than ``_load_row``: skips decompressing ``nutrients_z`` and runs a
    single ``IN (...)`` query instead of one query per candidate.

    Args:
        conn: Open read-only connection.
        fdc_ids: FDC ids to load.

    Returns:
        Dict mapping fdc_id -> {fdc_id, data_type, kcal_per_100g,
        protein_g_per_100g}.
    """
    if not fdc_ids:
        return {}
    placeholders = ",".join("?" for _ in fdc_ids)
    rows = conn.execute(
        f"SELECT fdc_id, data_type, kcal, protein_g FROM food "
        f"WHERE fdc_id IN ({placeholders})",
        fdc_ids,
    ).fetchall()
    return {
        fdc_id: {
            "fdc_id": fdc_id,
            "data_type": _DATA_TYPE_MAP.get(raw_data_type, raw_data_type),
            "kcal_per_100g": kcal,
            # Picker hint only, and clients require a number here; FDC reports
            # protein for essentially every food, so an unknown reads as 0.
            "protein_g_per_100g": protein_g or 0.0,
        }
        for fdc_id, raw_data_type, kcal, protein_g in rows
    }


def lookup(
    food_name: str, *, pool_size: int = 25, max_candidates: int = 3
) -> LocalMatch | None:
    """Resolve a free-text food name against the bundled USDA database.

    Retrieves a candidate pool via FTS5 prefix search (backfilled with
    substring search when the pool is thin, and always supplemented with
    rows whose head noun is the query), ranks candidates by confidence,
    then head purity, then description coverage, then generic rank, then
    bm25, then fdc_id, and returns the top match with its macros and
    nutrients per 100 g.

    Args:
        food_name: User-facing free-text food name.
        pool_size: Max candidates to retrieve before ranking.
        max_candidates: Max number of runner-up descriptions to return.

    Returns:
        The best ``LocalMatch``, or None if the query tokenizes to nothing
        or no candidates are found.
    """
    food_name = _normalize_preparation(food_name)
    tokens = _tokenize(food_name)
    if not tokens:
        return None

    conn = _get_connection()
    candidates = _fts_candidates(conn, _search_terms(food_name), pool_size)
    _substring_rescue(conn, food_name, candidates, pool_size)
    _head_match_supplement(conn, food_name, candidates, pool_size)
    if not candidates:
        return None

    ranked = sorted(
        candidates.items(),
        key=lambda item: _rank_key(food_name, item[1][0], item[1][1], item[0]),
        reverse=True,
    )

    best_fdc_id, (best_description, _) = ranked[0]
    macros, nutrients = _load_row(conn, best_fdc_id)

    top = ranked[:max_candidates]
    summaries = _load_candidate_summaries(conn, [fdc_id for fdc_id, _ in top])
    candidate_details = [
        {**summaries[cand_fdc_id], "name": cand_description}
        for cand_fdc_id, (cand_description, _) in top
        if cand_fdc_id in summaries
    ]

    return LocalMatch(
        fdc_id=best_fdc_id,
        description=best_description,
        match_confidence=_confidence(food_name, best_description),
        candidates=[desc for _, (desc, _) in top],
        candidate_details=candidate_details,
        macros_per_100g=macros,
        nutrients_per_100g=nutrients,
    )


@dataclass(frozen=True)
class LocalFoodHit:
    """One search result row, per-100 g only (spec 003, FoodSearchResult).

    Attributes:
        fdc_id: USDA FoodData Central id.
        name: FDC description.
        data_type: One of "foundation", "sr_legacy", "survey_fndds".
        kcal_per_100g: Energy per 100 g, unscaled.
        protein_g_per_100g: Protein per 100 g, unscaled.
    """

    fdc_id: int
    name: str
    data_type: str
    kcal_per_100g: float
    protein_g_per_100g: float


@dataclass(frozen=True)
class LocalFood:
    """A single food's full per-100 g macro/nutrient data.

    Attributes:
        fdc_id: USDA FoodData Central id.
        name: FDC description.
        data_type: One of "foundation", "sr_legacy", "survey_fndds".
        macros_per_100g: Headline macros, per 100 g, unscaled.
        nutrients_per_100g: Full nutrient map, per 100 g, unscaled.
    """

    fdc_id: int
    name: str
    data_type: str
    macros_per_100g: dict[str, float | None]
    nutrients_per_100g: dict[str, dict]

    @property
    def kcal_per_100g(self) -> float:
        """Energy per 100 g, from ``macros_per_100g``."""
        return self.macros_per_100g["kcal"]

    @property
    def protein_g_per_100g(self) -> float | None:
        """Protein per 100 g, from ``macros_per_100g`` (None if unknown)."""
        return self.macros_per_100g["protein_g"]


def _require_available() -> None:
    """Raise ``FoodDbUnavailable`` unless the local DB can be read.

    Raises:
        FoodDbUnavailable: If ``is_available()`` is False.
    """
    if not is_available():
        raise FoodDbUnavailable(
            f"USDA reference database unavailable at {database_path()}"
        )


def search_foods(query: str, limit: int = 10) -> list[LocalFoodHit]:
    """Free-text search of the bundled USDA database (GET /foods/search).

    Applies the same preparation normalisation and ranking as automatic
    matching (``lookup``), via the FTS5 candidate pool and ``_rank_key``, so
    search and automatic matching never disagree (research R2). Sync
    (SQLite); callers on the event loop must wrap this in
    ``asyncio.to_thread`` (research R8).

    Args:
        query: User-facing free-text food name.
        limit: Max results to return.

    Returns:
        Best-first list of ``LocalFoodHit``, capped at ``limit``. Empty if
        the query tokenizes to nothing or no candidates are found.

    Raises:
        FoodDbUnavailable: If the local database cannot be read.
    """
    _require_available()
    normalized = _normalize_preparation(query)
    tokens = _tokenize(normalized)
    if not tokens:
        return []

    conn = _get_connection()
    pool_size = max(limit, 25)
    candidates = _fts_candidates(conn, _search_terms(normalized), pool_size)
    _substring_rescue(conn, normalized, candidates, pool_size)
    _head_match_supplement(conn, normalized, candidates, pool_size)
    if not candidates:
        return []

    ranked = sorted(
        candidates.items(),
        key=lambda item: _rank_key(normalized, item[1][0], item[1][1], item[0]),
        reverse=True,
    )

    top = ranked[:limit]
    summaries = _load_candidate_summaries(conn, [fdc_id for fdc_id, _ in top])
    hits: list[LocalFoodHit] = []
    for fdc_id, (description, _bm25) in top:
        summary = summaries.get(fdc_id)
        if summary is None:
            continue
        hits.append(
            LocalFoodHit(
                fdc_id=fdc_id,
                name=description,
                data_type=summary["data_type"],
                kcal_per_100g=summary["kcal_per_100g"],
                protein_g_per_100g=summary["protein_g_per_100g"],
            )
        )
    return hits


def get_food(fdc_id: int) -> LocalFood | None:
    """Load one food's full per-100 g data by id (GET /foods/{fdc_id}).

    Sync (SQLite); callers on the event loop must wrap this in
    ``asyncio.to_thread`` (research R8).

    Args:
        fdc_id: USDA FoodData Central id to load.

    Returns:
        The matching ``LocalFood``, or None if ``fdc_id`` is unknown.

    Raises:
        FoodDbUnavailable: If the local database cannot be read.
    """
    _require_available()
    conn = _get_connection()
    row = conn.execute(
        "SELECT description, data_type FROM food WHERE fdc_id = ?", (fdc_id,)
    ).fetchone()
    if row is None:
        return None
    description, raw_data_type = row
    macros, nutrients = _load_row(conn, fdc_id)
    return LocalFood(
        fdc_id=fdc_id,
        name=description,
        data_type=_DATA_TYPE_MAP.get(raw_data_type, raw_data_type),
        macros_per_100g=macros,
        nutrients_per_100g=nutrients,
    )


@dataclass(frozen=True)
class Portion:
    """One household serving size for a food (FDC ``food_portion``).

    Attributes:
        label: Human-readable measure, e.g. "1 cup, chopped" or "1 slice".
        amount: How many of the measure ``gram_weight`` covers (usually 1).
        unit: FDC measure unit ("cup", "tablespoon", ...) or "" if undetermined.
        gram_weight: Grams for ``amount`` of the measure.
    """

    label: str
    amount: float
    unit: str
    gram_weight: float

    @property
    def grams_per_unit(self) -> float:
        """Grams for exactly one of the measure."""
        return self.gram_weight / self.amount


def _portion_label(amount: float, unit: str, description: str, modifier: str) -> str:
    """Build a display label from the pieces FDC splits a portion into."""
    if description:
        base = description
    else:
        base = " ".join(part for part in (unit, modifier) if part)
    if description and description[0].isdigit():
        return description  # FDC already wrote the quantity ("1 large roll")
    qty = f"{amount:g}"
    return f"{qty} {base}".strip() if base else qty


def portions_for(fdc_id: int) -> list[Portion]:
    """Household portion weights (cup, slice, piece, ...) for one food.

    Sync (SQLite); wrap in ``asyncio.to_thread`` on the event loop. A database
    built before schema v2 has no ``food_portion`` table; that yields an empty
    list rather than an error.

    Args:
        fdc_id: USDA FoodData Central id.

    Returns:
        Portions in FDC sequence order; empty if the food has none.

    Raises:
        FoodDbUnavailable: If the local database cannot be read.
    """
    _require_available()
    conn = _get_connection()
    try:
        rows = conn.execute(
            "SELECT amount, unit, description, modifier, gram_weight "
            "FROM food_portion WHERE fdc_id = ? "
            "ORDER BY COALESCE(seq_num, 999), rowid",
            (fdc_id,),
        ).fetchall()
    except sqlite3.OperationalError:
        return []
    return [
        Portion(
            label=_portion_label(amount, unit, description, modifier),
            amount=amount,
            unit=unit,
            gram_weight=grams,
        )
        for amount, unit, description, modifier, grams in rows
    ]
