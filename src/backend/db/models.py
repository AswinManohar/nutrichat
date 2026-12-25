from __future__ import annotations

from datetime import date, datetime, time

from pgvector.sqlalchemy import Vector
from sqlalchemy import (
    BigInteger,
    Boolean,
    CheckConstraint,
    Date,
    DateTime,
    Float,
    ForeignKey,
    Index,
    Integer,
    SmallInteger,
    String,
    Text,
    Time,
    UniqueConstraint,
    desc,
    func,
    text,
)
from sqlalchemy.dialects.postgresql import ARRAY, JSONB, UUID
from sqlalchemy.orm import DeclarativeBase, Mapped, mapped_column


class Base(DeclarativeBase):
    pass


class UserGoal(Base):
    """Nutrition goals and dietary preferences per user.

    Written by the onboarding API. Read by build_context() on every turn.
    One row per user — user_id is the PK (sourced from Supabase Auth UUID).
    """

    __tablename__ = "user_goal"

    user_id: Mapped[str] = mapped_column(UUID(as_uuid=False), primary_key=True)
    tracking_mode: Mapped[str] = mapped_column(
        Text, nullable=False, default="goals", server_default="goals"
    )
    kcal_goal: Mapped[float | None] = mapped_column(Float, nullable=True)
    protein_goal: Mapped[float | None] = mapped_column(Float, nullable=True)
    fiber_goal: Mapped[float | None] = mapped_column(Float, nullable=True)
    dietary_prefs: Mapped[dict] = mapped_column(JSONB, nullable=False, default=dict)
    # Declared health conditions (API-validated: diabetes, prediabetes,
    # hypertension, ckd). Drives which guideline passages the coach may cite.
    conditions: Mapped[list[str]] = mapped_column(
        ARRAY(Text), nullable=False, default=list, server_default=text("'{}'")
    )
    # Typical first-meal time ("HH:MM", 24h) captured during onboarding as a
    # behavioral implementation intention. Drives future reminder scheduling.
    first_meal_time: Mapped[str | None] = mapped_column(Text, nullable=True)
    # Optional IANA timezone identifier (e.g. "America/New_York"); NULL falls
    # back to tunables.day.timezone via core/nutrition_day.resolve_timezone().
    timezone: Mapped[str | None] = mapped_column(Text, nullable=True)
    streak_days: Mapped[int] = mapped_column(Integer, nullable=False, default=0)
    llm_requests_used: Mapped[int] = mapped_column(
        Integer, nullable=False, default=0, server_default="0"
    )
    llm_quota: Mapped[int] = mapped_column(
        Integer, nullable=False, default=50, server_default="50"
    )
    created_at: Mapped[datetime] = mapped_column(
        DateTime(timezone=True), server_default=func.now(), nullable=False
    )
    updated_at: Mapped[datetime] = mapped_column(
        DateTime(timezone=True),
        server_default=func.now(),
        onupdate=func.now(),
        nullable=False,
    )


class PushSubscription(Base):
    """A browser Web Push subscription for a user.

    Written by POST /push/subscribe during onboarding (or later). The recurring
    sender that delivers reminders to these endpoints is out of scope here.
    One user may have multiple subscriptions (one per browser/device); endpoint
    is unique so re-subscribing the same browser upserts rather than duplicates.
    """

    # TODO: no sender exists yet (deferred per the onboarding rewrite); rows are
    # retained so a future sender can deliver to them.
    __tablename__ = "push_subscription"

    id: Mapped[str] = mapped_column(
        UUID(as_uuid=False),
        primary_key=True,
        server_default=text("gen_random_uuid()"),
    )
    user_id: Mapped[str] = mapped_column(
        UUID(as_uuid=False), nullable=False, index=True
    )
    endpoint: Mapped[str] = mapped_column(Text, nullable=False, unique=True)
    p256dh: Mapped[str] = mapped_column(Text, nullable=False)
    auth: Mapped[str] = mapped_column(Text, nullable=False)
    created_at: Mapped[datetime] = mapped_column(
        DateTime(timezone=True), server_default=func.now(), nullable=False
    )


class DeviceToken(Base):
    """An FCM registration token for a user's Android device.

    Written by POST /devices/register. A token can move between users (a
    device re-registers under a different logged-in account) so registration
    upserts on the unique token instead of inserting a duplicate row. The
    push sender (backend.push.fcm) prunes rows here when FCM reports a
    token as unregistered.
    """

    __tablename__ = "device_token"

    id: Mapped[str] = mapped_column(
        UUID(as_uuid=False),
        primary_key=True,
        server_default=text("gen_random_uuid()"),
    )
    user_id: Mapped[str] = mapped_column(
        UUID(as_uuid=False),
        ForeignKey("user_goal.user_id", ondelete="CASCADE"),
        nullable=False,
        index=True,
    )
    platform: Mapped[str] = mapped_column(
        String(16), nullable=False, default="fcm", server_default="fcm"
    )
    token: Mapped[str] = mapped_column(Text, nullable=False, unique=True)
    created_at: Mapped[datetime] = mapped_column(
        DateTime(timezone=True), server_default=func.now(), nullable=False
    )
    last_seen_at: Mapped[datetime] = mapped_column(
        DateTime(timezone=True), server_default=func.now(), nullable=False
    )


class MealLog(Base):
    """Every logged meal with full nutrient breakdown and pgvector embedding.

    Written by the log_meal tool. Embedding column populated async by Celery.
    Source of truth for today's totals: get_today_totals sums the rows in the
    current nutrition-day window (Redis holds a write-through cache copy).
    """

    __tablename__ = "meal_log"

    meal_id: Mapped[str] = mapped_column(
        UUID(as_uuid=False),
        primary_key=True,
        server_default=text("gen_random_uuid()"),
    )
    user_id: Mapped[str] = mapped_column(
        UUID(as_uuid=False),
        ForeignKey("user_goal.user_id", ondelete="CASCADE"),
        nullable=False,
    )
    logged_at: Mapped[datetime] = mapped_column(
        DateTime(timezone=True), server_default=func.now(), nullable=False
    )
    meal_type: Mapped[str] = mapped_column(String(20), nullable=False)
    kcal: Mapped[float] = mapped_column(Float, nullable=False)
    protein_g: Mapped[float] = mapped_column(Float, nullable=False)
    carbs_g: Mapped[float] = mapped_column(Float, nullable=False)
    fat_g: Mapped[float] = mapped_column(Float, nullable=False)
    fiber_g: Mapped[float] = mapped_column(Float, nullable=False)
    entities: Mapped[list] = mapped_column(JSONB, nullable=False, default=list)
    label: Mapped[str | None] = mapped_column(Text, nullable=True)
    client_request_id: Mapped[str | None] = mapped_column(String(64), nullable=True)
    embedding: Mapped[list | None] = mapped_column(Vector(768), nullable=True)
    flags: Mapped[dict] = mapped_column(JSONB, nullable=False, default=dict)
    updated_at: Mapped[datetime] = mapped_column(
        DateTime(timezone=True),
        server_default=func.now(),
        onupdate=func.now(),
        nullable=False,
    )
    deleted_at: Mapped[datetime | None] = mapped_column(
        DateTime(timezone=True), nullable=True
    )

    __table_args__ = (
        # PRD-specified B-tree indexes
        Index("ix_meal_log_user_logged_at", "user_id", "logged_at"),
        Index("ix_meal_log_user_protein", "user_id", "protein_g"),
        Index("ix_meal_log_hybrid", "user_id", "meal_type", "protein_g", "logged_at"),
        # Keyset pagination cursor for the integration API
        Index("ix_meal_log_cursor", "user_id", "updated_at", "meal_id"),
        Index("ix_meal_log_user_label", "user_id", "label"),
        # IVFFlat index created via raw DDL in the Alembic migration
        # because SQLAlchemy Index() does not support operator classes.
    )


class SymptomLog(Base):
    """A single symptom occurrence, logged manually or proactively by the coach.

    `severity` is nullable: the coach may log a symptom silently from natural
    language ("bad headache") when the text carries no clear severity signal,
    writing NULL rather than a fabricated number. NULL means "not set yet"
    and must be excluded from trend averages, never coerced to 0 — the user
    fills it in later via an edit path. `source` ('app' or 'coach') is the
    only provenance column; there is no separate "is severity inferred" flag
    and no symptom catalog table (built-in suggestions live in
    config/tunables.yaml; a user's own list is derived from distinct recent
    `symptom_slug` values).
    """

    __tablename__ = "symptom_log"

    symptom_id: Mapped[str] = mapped_column(
        UUID(as_uuid=False),
        primary_key=True,
        server_default=text("gen_random_uuid()"),
    )
    user_id: Mapped[str] = mapped_column(
        UUID(as_uuid=False),
        ForeignKey("user_goal.user_id", ondelete="CASCADE"),
        nullable=False,
    )
    symptom_slug: Mapped[str] = mapped_column(Text, nullable=False)
    label: Mapped[str] = mapped_column(Text, nullable=False)
    severity: Mapped[int | None] = mapped_column(SmallInteger, nullable=True)
    logged_on: Mapped[date] = mapped_column(Date, nullable=False)
    logged_at_time: Mapped[time | None] = mapped_column(Time, nullable=True)
    duration_min: Mapped[int | None] = mapped_column(Integer, nullable=True)
    body_sites: Mapped[list[dict[str, str]]] = mapped_column(
        JSONB, nullable=False, default=list, server_default=text("'[]'")
    )
    note: Mapped[str | None] = mapped_column(Text, nullable=True)
    source: Mapped[str] = mapped_column(Text, nullable=False)
    created_at: Mapped[datetime] = mapped_column(
        DateTime(timezone=True), server_default=func.now(), nullable=False
    )
    updated_at: Mapped[datetime] = mapped_column(
        DateTime(timezone=True),
        server_default=func.now(),
        onupdate=func.now(),
        nullable=False,
    )
    deleted_at: Mapped[datetime | None] = mapped_column(
        DateTime(timezone=True), nullable=True
    )

    __table_args__ = (
        # slugify() returns "" for input with no word characters ("???").
        # An empty slug is not an identity: it would collapse every
        # unidentifiable symptom into one trend bucket, so the row is
        # refused here rather than stored and silently mis-grouped.
        CheckConstraint(
            "symptom_slug <> '' AND label <> ''",
            name="ck_symptom_log_identity_not_blank",
        ),
        CheckConstraint(
            "severity IS NULL OR severity BETWEEN 1 AND 10",
            name="ck_symptom_log_severity",
        ),
        CheckConstraint(
            "duration_min IS NULL OR duration_min > 0",
            name="ck_symptom_log_duration_min",
        ),
        CheckConstraint(
            "source IN ('app', 'coach')",
            name="ck_symptom_log_source",
        ),
        Index("ix_symptom_log_user_logged_on", "user_id", text("logged_on DESC")),
        Index("ix_symptom_log_user_slug_date", "user_id", "symptom_slug", "logged_on"),
    )


class UserMemory(Base):
    """One fact in a user's curated preference profile.

    All writes go through agent/memory.py apply_ops (background curator,
    weekly log-habits job, the coach's remember/forget tools, the /memory
    API). build_context() reads every live row for the user and renders the
    whole profile into the coaching prompt.

    ``category`` is the fact kind (restriction, dislike, like, habit,
    context; 'preference' only on rows that predate migration 018).
    ``deleted_at`` marks a fact the user removed: it stays as a tombstone so
    it is not inferred again. ``embedding`` is used only by the legacy top-k
    read path.
    """

    __tablename__ = "user_memory"

    id: Mapped[str] = mapped_column(
        UUID(as_uuid=False),
        primary_key=True,
        server_default=text("gen_random_uuid()"),
    )
    user_id: Mapped[str] = mapped_column(
        UUID(as_uuid=False),
        ForeignKey("user_goal.user_id", ondelete="CASCADE"),
        nullable=False,
    )
    fact: Mapped[str] = mapped_column(Text, nullable=False)
    embedding: Mapped[list | None] = mapped_column(Vector(768), nullable=True)
    category: Mapped[str] = mapped_column(String(50), nullable=False)
    confidence: Mapped[float] = mapped_column(Float, nullable=False)
    source: Mapped[str] = mapped_column(
        String(20), nullable=False, server_default="inferred_from_chat"
    )
    deleted_at: Mapped[datetime | None] = mapped_column(
        DateTime(timezone=True), nullable=True
    )
    updated_at: Mapped[datetime] = mapped_column(
        DateTime(timezone=True),
        server_default=func.now(),
        onupdate=func.now(),
        nullable=False,
    )

    __table_args__ = (
        Index("ix_user_memory_user_id", "user_id"),
        Index(
            "ix_user_memory_live",
            "user_id",
            postgresql_where=text("deleted_at IS NULL"),
        ),
        CheckConstraint(
            "category IN ('restriction', 'dislike', 'like', 'habit', 'context', "
            "'preference')",
            name="ck_user_memory_category",
        ),
        CheckConstraint(
            "source IN ('stated', 'inferred_from_chat', 'inferred_from_logs')",
            name="ck_user_memory_source",
        ),
    )


class UserMeal(Base):
    """A user's saved composite meal ("My Meals").

    Written by POST /my-meals from a confirmed, decomposed meal. `ingredients`
    uses the same JSONB shape as `meal_log.entities`, so logging from a saved
    meal reuses the whole downstream path. Macro totals are denormalized for
    quick listing; `embedding` powers later semantic match (V2).
    """

    __tablename__ = "user_meal"

    id: Mapped[str] = mapped_column(
        UUID(as_uuid=False),
        primary_key=True,
        server_default=text("gen_random_uuid()"),
    )
    user_id: Mapped[str] = mapped_column(
        UUID(as_uuid=False),
        ForeignKey("user_goal.user_id", ondelete="CASCADE"),
        nullable=False,
    )
    name: Mapped[str] = mapped_column(Text, nullable=False)
    name_normalized: Mapped[str] = mapped_column(Text, nullable=False)
    ingredients: Mapped[list] = mapped_column(JSONB, nullable=False, default=list)
    kcal: Mapped[float] = mapped_column(Float, nullable=False)
    protein_g: Mapped[float] = mapped_column(Float, nullable=False)
    carbs_g: Mapped[float] = mapped_column(Float, nullable=False)
    fat_g: Mapped[float] = mapped_column(Float, nullable=False)
    fiber_g: Mapped[float] = mapped_column(Float, nullable=False)
    embedding: Mapped[list | None] = mapped_column(Vector(768), nullable=True)
    created_at: Mapped[datetime] = mapped_column(
        DateTime(timezone=True), server_default=func.now(), nullable=False
    )
    updated_at: Mapped[datetime] = mapped_column(
        DateTime(timezone=True),
        server_default=func.now(),
        onupdate=func.now(),
        nullable=False,
    )
    deleted_at: Mapped[datetime | None] = mapped_column(
        DateTime(timezone=True), nullable=True
    )

    __table_args__ = (
        Index(
            "ix_user_meal_user_normalized",
            "user_id",
            "name_normalized",
            unique=True,
            postgresql_where=text("deleted_at IS NULL"),
        ),
    )


class FoodSource(Base):
    """USDA FoodData Central cache.

    Cache-first: usda_lookup_batch checks here before hitting the FDC API.
    Written on cache miss. fdc_id is the USDA FoodData Central identifier.
    """

    __tablename__ = "food_source"

    fdc_id: Mapped[int] = mapped_column(Integer, primary_key=True)
    food_name: Mapped[str] = mapped_column(String(255), nullable=False)
    nutrients: Mapped[dict] = mapped_column(JSONB, nullable=False, default=dict)
    nutrients_count: Mapped[int] = mapped_column(Integer, nullable=False, default=0)
    data_quality: Mapped[str | None] = mapped_column(String(50), nullable=True)
    source_db: Mapped[str] = mapped_column(
        String(50), nullable=False, server_default="FDC"
    )
    cached_at: Mapped[datetime] = mapped_column(
        DateTime(timezone=True), server_default=func.now(), nullable=False
    )

    __table_args__ = (
        # B-tree: serves the exact-match LLM-estimate lookup (food_name = :name).
        Index("ix_food_source_food_name", "food_name"),
        # pg_trgm GIN index ix_food_source_food_name_trgm is created via raw DDL
        # in the Alembic migration (SQLAlchemy Index() has no operator-class
        # support); it serves the ILIKE '%name%' cache probe in usda.py.
    )


class DailySummary(Base):
    """Pre-aggregated daily nutrition totals.

    Written by the Celery aggregate_daily_summary task at 00:05 daily.
    Used as a Redis fallback and as input to weekly_summary aggregation.
    Never computed from meal_log at request time.
    """

    __tablename__ = "daily_summary"

    id: Mapped[str] = mapped_column(
        UUID(as_uuid=False),
        primary_key=True,
        server_default=text("gen_random_uuid()"),
    )
    user_id: Mapped[str] = mapped_column(
        UUID(as_uuid=False),
        ForeignKey("user_goal.user_id", ondelete="CASCADE"),
        nullable=False,
    )
    date: Mapped[date] = mapped_column(Date, nullable=False)
    kcal: Mapped[float] = mapped_column(Float, nullable=False, default=0.0)
    protein_g: Mapped[float] = mapped_column(Float, nullable=False, default=0.0)
    fiber_g: Mapped[float] = mapped_column(Float, nullable=False, default=0.0)
    protein_goal_hit: Mapped[bool] = mapped_column(
        Boolean, nullable=False, default=False
    )
    has_veg_day: Mapped[bool] = mapped_column(Boolean, nullable=False, default=False)
    updated_at: Mapped[datetime] = mapped_column(
        DateTime(timezone=True),
        server_default=func.now(),
        onupdate=func.now(),
        nullable=False,
    )

    __table_args__ = (
        UniqueConstraint("user_id", "date", name="uq_daily_summary_user_date"),
        Index("ix_daily_summary_user_date", "user_id", "date"),
        Index("ix_daily_summary_cursor", "user_id", "updated_at", "id"),
    )


class WeeklySummary(Base):
    """Pre-aggregated weekly patterns and adherence stats.

    Written by Celery build_weekly_summary on Sunday 23:00.
    Read by build_context() to populate the weekly pattern block (~120 tokens).
    """

    __tablename__ = "weekly_summary"

    id: Mapped[str] = mapped_column(
        UUID(as_uuid=False),
        primary_key=True,
        server_default=text("gen_random_uuid()"),
    )
    user_id: Mapped[str] = mapped_column(
        UUID(as_uuid=False),
        ForeignKey("user_goal.user_id", ondelete="CASCADE"),
        nullable=False,
    )
    week_start: Mapped[date] = mapped_column(Date, nullable=False)
    avg_protein_g: Mapped[float] = mapped_column(Float, nullable=False, default=0.0)
    days_hit_protein: Mapped[int] = mapped_column(Integer, nullable=False, default=0)
    weak_spots: Mapped[list] = mapped_column(
        ARRAY(String), nullable=False, default=list
    )
    missed_meals: Mapped[list] = mapped_column(
        ARRAY(String), nullable=False, default=list
    )
    updated_at: Mapped[datetime] = mapped_column(
        DateTime(timezone=True),
        server_default=func.now(),
        onupdate=func.now(),
        nullable=False,
    )

    __table_args__ = (
        UniqueConstraint("user_id", "week_start", name="uq_weekly_summary_user_week"),
        Index("ix_weekly_summary_user_week", "user_id", "week_start"),
        Index("ix_weekly_summary_cursor", "user_id", "updated_at", "id"),
    )


class NutrientCheckup(Base):
    """Pre-aggregated rolling 7-day nutrient averages + trend vs prior week.

    Written nightly by the Celery build_nutrient_checkup task. Read by
    GET /nutrient-checkup for the dashboard card. Never computed from
    meal_log at request time.
    """

    __tablename__ = "nutrient_checkup"

    id: Mapped[str] = mapped_column(
        UUID(as_uuid=False),
        primary_key=True,
        server_default=text("gen_random_uuid()"),
    )
    user_id: Mapped[str] = mapped_column(
        UUID(as_uuid=False),
        ForeignKey("user_goal.user_id", ondelete="CASCADE"),
        nullable=False,
    )
    date: Mapped[date] = mapped_column(Date, nullable=False)
    nutrients: Mapped[dict] = mapped_column(JSONB, nullable=False, default=dict)
    notable_nutrients: Mapped[list] = mapped_column(JSONB, nullable=False, default=list)
    summary_text: Mapped[str | None] = mapped_column(Text, nullable=True)
    telegram_sent_at: Mapped[datetime | None] = mapped_column(
        DateTime(timezone=True), nullable=True
    )
    chat_nudge_seen_at: Mapped[datetime | None] = mapped_column(
        DateTime(timezone=True), nullable=True
    )
    generated_at: Mapped[datetime] = mapped_column(
        DateTime(timezone=True), server_default=func.now(), nullable=False
    )

    __table_args__ = (
        UniqueConstraint("user_id", "date", name="uq_nutrient_checkup_user_date"),
        Index("ix_nutrient_checkup_user_date", "user_id", "date"),
    )


class TelegramLink(Base):
    """Binds a Telegram chat to a Mealsy user.

    Written by the bot process after a `/link <code>` command validates a
    short-lived Redis code. RLS is enabled with no policies — service-role
    only (matches the integration_token posture).
    """

    __tablename__ = "telegram_link"

    chat_id: Mapped[int] = mapped_column(BigInteger, primary_key=True)
    user_id: Mapped[str] = mapped_column(
        UUID(as_uuid=False),
        ForeignKey("user_goal.user_id", ondelete="CASCADE"),
        nullable=False,
        unique=True,
    )
    linked_at: Mapped[datetime] = mapped_column(
        DateTime(timezone=True), server_default=func.now(), nullable=False
    )


class IntegrationToken(Base):
    """Service token for read-only third-party access to nutrition data.

    Minted via `python -m backend.scripts.mint_token`. Tokens are stored as
    a SHA-256 hash; the plaintext `nck_<token>` value is shown only once at
    mint time. RLS is enabled with no policies — service-role only.
    """

    __tablename__ = "integration_token"

    id: Mapped[str] = mapped_column(
        UUID(as_uuid=False),
        primary_key=True,
        server_default=text("gen_random_uuid()"),
    )
    user_id: Mapped[str] = mapped_column(
        UUID(as_uuid=False),
        ForeignKey("user_goal.user_id", ondelete="CASCADE"),
        nullable=False,
    )
    token_hash: Mapped[str] = mapped_column(String(64), nullable=False, unique=True)
    name: Mapped[str] = mapped_column(String(100), nullable=False)
    scopes: Mapped[list] = mapped_column(
        ARRAY(String), nullable=False, default=lambda: ["nutrition:read"]
    )
    created_at: Mapped[datetime] = mapped_column(
        DateTime(timezone=True), server_default=func.now(), nullable=False
    )
    last_used_at: Mapped[datetime | None] = mapped_column(
        DateTime(timezone=True), nullable=True
    )
    revoked_at: Mapped[datetime | None] = mapped_column(
        DateTime(timezone=True), nullable=True
    )

    __table_args__ = (Index("ix_integration_token_token_hash", "token_hash"),)


class FoodCorrection(Base):
    """A user's correction of a logged item's USDA food match.

    Written only inside a successful POST /meals/log-items, in the same
    transaction as the meal rows (spec 003, FR-012). Write-only for this
    feature: nothing here reads it to influence matching.
    """

    __tablename__ = "food_correction"

    id: Mapped[str] = mapped_column(
        UUID(as_uuid=False),
        primary_key=True,
        server_default=text("gen_random_uuid()"),
    )
    user_id: Mapped[str] = mapped_column(
        UUID(as_uuid=False),
        ForeignKey("user_goal.user_id", ondelete="CASCADE"),
        nullable=False,
    )
    meal_log_id: Mapped[str] = mapped_column(
        UUID(as_uuid=False),
        ForeignKey("meal_log.meal_id", ondelete="CASCADE"),
        nullable=False,
    )
    original_phrase: Mapped[str] = mapped_column(Text, nullable=False)
    from_fdc_id: Mapped[int | None] = mapped_column(Integer, nullable=True)
    from_name: Mapped[str] = mapped_column(Text, nullable=False)
    to_fdc_id: Mapped[int] = mapped_column(Integer, nullable=False)
    to_name: Mapped[str] = mapped_column(Text, nullable=False)
    method: Mapped[str] = mapped_column(Text, nullable=False)
    query: Mapped[str | None] = mapped_column(Text, nullable=True)
    created_at: Mapped[datetime] = mapped_column(
        DateTime(timezone=True), server_default=func.now(), nullable=False
    )

    __table_args__ = (
        Index("ix_food_correction_user_id", "user_id"),
        CheckConstraint(
            "method IN ('suggestion', 'search')",
            name="ck_food_correction_method",
        ),
    )


class GuidelineChunk(Base):
    """One embedded passage from a curated public dietary guideline.

    Written by ``python -m backend.guidelines.ingest``. Read by
    backend.guidelines.retrieval.retrieve() via an exact pgvector cosine scan
    (no ANN index — see migration 014) when a coaching question needs a
    recommendation rather than a data readback.
    """

    __tablename__ = "guideline_chunk"

    id: Mapped[str] = mapped_column(
        UUID(as_uuid=False),
        primary_key=True,
        server_default=text("gen_random_uuid()"),
    )
    source_id: Mapped[str] = mapped_column(Text, nullable=False)
    source_title: Mapped[str] = mapped_column(Text, nullable=False)
    source_url: Mapped[str] = mapped_column(Text, nullable=False)
    section: Mapped[str] = mapped_column(Text, nullable=False)
    condition: Mapped[str] = mapped_column(Text, nullable=False)
    ordinal: Mapped[int] = mapped_column(Integer, nullable=False)
    text: Mapped[str] = mapped_column(Text, nullable=False)
    content_hash: Mapped[str] = mapped_column(Text, nullable=False, unique=True)
    embedding: Mapped[list | None] = mapped_column(Vector(768), nullable=True)
    created_at: Mapped[datetime] = mapped_column(
        DateTime(timezone=True), server_default=func.now(), nullable=False
    )

    __table_args__ = (Index("ix_guideline_chunk_condition", "condition"),)


class CoachingResponse(Base):
    """One persisted coaching reply with the inputs that produced it.

    Written by the orchestrator after every coaching turn. Rated via
    POST /coaching/{id}/feedback. Exported to JSONL by
    backend.guidelines.export_feedback as the seed for a coaching eval set.
    """

    __tablename__ = "coaching_response"

    id: Mapped[str] = mapped_column(UUID(as_uuid=False), primary_key=True)
    user_id: Mapped[str] = mapped_column(
        UUID(as_uuid=False),
        ForeignKey("user_goal.user_id", ondelete="CASCADE"),
        nullable=False,
    )
    conversation_id: Mapped[str | None] = mapped_column(Text, nullable=True)
    query: Mapped[str] = mapped_column(Text, nullable=False)
    parsed_query: Mapped[dict] = mapped_column(JSONB, nullable=False, default=dict)
    retrieved_chunk_ids: Mapped[list[str]] = mapped_column(
        ARRAY(UUID(as_uuid=False)),
        nullable=False,
        default=list,
        server_default=text("'{}'"),
    )
    # Snapshot of the passages shown to the model, taken at write time so an
    # export still reflects what the coach actually saw after the corpus is
    # re-ingested (chunk rows are replaced whenever a source file changes).
    retrieved: Mapped[list] = mapped_column(
        JSONB, nullable=False, default=list, server_default="[]"
    )
    citations: Mapped[list] = mapped_column(JSONB, nullable=False, default=list)
    response_text: Mapped[str] = mapped_column(Text, nullable=False)
    model: Mapped[str] = mapped_column(Text, nullable=False)
    trace_id: Mapped[str | None] = mapped_column(Text, nullable=True)
    rating: Mapped[str | None] = mapped_column(Text, nullable=True)
    rating_comment: Mapped[str | None] = mapped_column(String(500), nullable=True)
    rated_at: Mapped[datetime | None] = mapped_column(
        DateTime(timezone=True), nullable=True
    )
    created_at: Mapped[datetime] = mapped_column(
        DateTime(timezone=True), server_default=func.now(), nullable=False
    )

    __table_args__ = (
        Index("ix_coaching_response_user_id", "user_id"),
        Index("ix_coaching_response_created_at", "created_at"),
    )


class Routine(Base):
    """Optional named grouping for a user's habits (e.g. Morning, Evening).

    A standalone habit leaves ``routine_id`` null. Deleting a routine sets
    ``habit.routine_id = NULL`` rather than removing its habits.
    """

    __tablename__ = "routine"

    id: Mapped[str] = mapped_column(
        UUID(as_uuid=False),
        primary_key=True,
        server_default=text("gen_random_uuid()"),
    )
    user_id: Mapped[str] = mapped_column(
        UUID(as_uuid=False),
        ForeignKey("user_goal.user_id", ondelete="CASCADE"),
        nullable=False,
    )
    name: Mapped[str] = mapped_column(Text, nullable=False)
    icon: Mapped[str | None] = mapped_column(Text, nullable=True)
    sort_order: Mapped[int] = mapped_column(
        Integer, nullable=False, default=0, server_default="0"
    )
    archived_at: Mapped[datetime | None] = mapped_column(
        DateTime(timezone=True), nullable=True
    )
    created_at: Mapped[datetime] = mapped_column(
        DateTime(timezone=True), server_default=func.now(), nullable=False
    )
    updated_at: Mapped[datetime] = mapped_column(
        DateTime(timezone=True),
        server_default=func.now(),
        onupdate=func.now(),
        nullable=False,
    )

    __table_args__ = (
        CheckConstraint("length(btrim(name)) > 0", name="ck_routine_name_nonblank"),
        Index(
            "ix_routine_user_active",
            "user_id",
            postgresql_where=text("archived_at IS NULL"),
        ),
    )


class Habit(Base):
    """Recurring habit rule or one-off daily plan item.

    Stores schedule intent only — completion history lives in ``habit_log``
    and adherence/pulse metrics are derived on read so there is one source
    of truth. No duration columns by design (binary completion + frequency).
    """

    __tablename__ = "habit"

    id: Mapped[str] = mapped_column(
        UUID(as_uuid=False),
        primary_key=True,
        server_default=text("gen_random_uuid()"),
    )
    user_id: Mapped[str] = mapped_column(
        UUID(as_uuid=False),
        ForeignKey("user_goal.user_id", ondelete="CASCADE"),
        nullable=False,
    )
    routine_id: Mapped[str | None] = mapped_column(
        UUID(as_uuid=False),
        ForeignKey("routine.id", ondelete="SET NULL"),
        nullable=True,
    )
    entry_kind: Mapped[str] = mapped_column(
        Text, nullable=False, default="habit", server_default="habit"
    )
    title: Mapped[str] = mapped_column(Text, nullable=False)
    category: Mapped[str] = mapped_column(
        Text, nullable=False, default="custom", server_default="custom"
    )
    schedule_kind: Mapped[str] = mapped_column(Text, nullable=False)
    interval_days: Mapped[int | None] = mapped_column(SmallInteger, nullable=True)
    days_of_week: Mapped[list[int] | None] = mapped_column(
        ARRAY(SmallInteger), nullable=True
    )
    day_of_month: Mapped[int | None] = mapped_column(SmallInteger, nullable=True)
    target_per_period: Mapped[int | None] = mapped_column(SmallInteger, nullable=True)
    scheduled_date: Mapped[date | None] = mapped_column(Date, nullable=True)
    scheduled_time: Mapped[time | None] = mapped_column(Time, nullable=True)
    notes: Mapped[str | None] = mapped_column(Text, nullable=True)
    source: Mapped[str] = mapped_column(
        Text, nullable=False, default="user", server_default="user"
    )
    active_from: Mapped[date] = mapped_column(Date, nullable=False)
    archived_at: Mapped[datetime | None] = mapped_column(
        DateTime(timezone=True), nullable=True
    )
    sort_order: Mapped[int] = mapped_column(
        Integer, nullable=False, default=0, server_default="0"
    )
    created_at: Mapped[datetime] = mapped_column(
        DateTime(timezone=True), server_default=func.now(), nullable=False
    )
    updated_at: Mapped[datetime] = mapped_column(
        DateTime(timezone=True),
        server_default=func.now(),
        onupdate=func.now(),
        nullable=False,
    )

    __table_args__ = (
        CheckConstraint(
            "entry_kind IN ('habit', 'daily_plan')",
            name="ck_habit_entry_kind",
        ),
        CheckConstraint(
            "length(btrim(title)) > 0 AND char_length(title) <= 120",
            name="ck_habit_title",
        ),
        CheckConstraint(
            "category IN ('hydration', 'movement', 'nutrition', 'mindfulness', "
            "'sleep', 'hygiene', 'custom')",
            name="ck_habit_category",
        ),
        CheckConstraint(
            "schedule_kind IN ('daily', 'weekdays', 'every_n_days', "
            "'custom_days', 'weekly_target', 'monthly', 'once')",
            name="ck_habit_schedule_kind",
        ),
        CheckConstraint(
            "source IN ('user', 'coach')",
            name="ck_habit_source",
        ),
        CheckConstraint(
            "(schedule_kind = 'once' AND scheduled_date IS NOT NULL) "
            "OR (schedule_kind <> 'once' AND scheduled_date IS NULL)",
            name="ck_habit_schedule_once",
        ),
        CheckConstraint(
            "(schedule_kind = 'every_n_days' AND interval_days IS NOT NULL "
            "AND interval_days >= 2) "
            "OR (schedule_kind <> 'every_n_days' AND interval_days IS NULL)",
            name="ck_habit_schedule_every_n_days",
        ),
        CheckConstraint(
            "(schedule_kind = 'custom_days' AND days_of_week IS NOT NULL "
            "AND cardinality(days_of_week) >= 1 "
            "AND array_position(days_of_week, NULL) IS NULL "
            "AND days_of_week <@ ARRAY[1, 2, 3, 4, 5, 6, 7]::smallint[]) "
            "OR (schedule_kind <> 'custom_days' AND days_of_week IS NULL)",
            name="ck_habit_schedule_custom_days",
        ),
        CheckConstraint(
            "(schedule_kind = 'weekly_target' AND target_per_period IS NOT NULL "
            "AND target_per_period BETWEEN 1 AND 7) "
            "OR (schedule_kind <> 'weekly_target')",
            name="ck_habit_schedule_weekly_target",
        ),
        CheckConstraint(
            "(schedule_kind = 'monthly' AND ("
            "(day_of_month IS NOT NULL AND day_of_month BETWEEN 1 AND 31 "
            "AND target_per_period IS NULL) OR "
            "(target_per_period IS NOT NULL AND target_per_period BETWEEN 1 AND 31 "
            "AND day_of_month IS NULL))) "
            "OR (schedule_kind <> 'monthly' AND day_of_month IS NULL)",
            name="ck_habit_schedule_monthly",
        ),
        CheckConstraint(
            "schedule_kind IN ('weekly_target', 'monthly') "
            "OR target_per_period IS NULL",
            name="ck_habit_schedule_target",
        ),
        Index(
            "ix_habit_user_active",
            "user_id",
            "sort_order",
            postgresql_where=text("archived_at IS NULL"),
        ),
        Index(
            "ix_habit_routine_id",
            "routine_id",
            postgresql_where=text("routine_id IS NOT NULL"),
        ),
    )


class HabitLog(Base):
    """Per-day binary completion or skip record for a habit.

    ``uq_habit_log_habit_date`` on ``(habit_id, log_date)`` makes UI check-off
    taps, offline retries, and coach tool writes strictly idempotent via
    ``INSERT ... ON CONFLICT DO UPDATE``.
    """

    __tablename__ = "habit_log"

    id: Mapped[str] = mapped_column(
        UUID(as_uuid=False),
        primary_key=True,
        server_default=text("gen_random_uuid()"),
    )
    user_id: Mapped[str] = mapped_column(
        UUID(as_uuid=False),
        ForeignKey("user_goal.user_id", ondelete="CASCADE"),
        nullable=False,
    )
    habit_id: Mapped[str] = mapped_column(
        UUID(as_uuid=False),
        ForeignKey("habit.id", ondelete="CASCADE"),
        nullable=False,
    )
    log_date: Mapped[date] = mapped_column(Date, nullable=False)
    status: Mapped[str] = mapped_column(
        Text, nullable=False, default="done", server_default="done"
    )
    source: Mapped[str] = mapped_column(
        Text, nullable=False, default="user", server_default="user"
    )
    completed_at: Mapped[datetime] = mapped_column(
        DateTime(timezone=True), server_default=func.now(), nullable=False
    )
    updated_at: Mapped[datetime] = mapped_column(
        DateTime(timezone=True),
        server_default=func.now(),
        onupdate=func.now(),
        nullable=False,
    )

    __table_args__ = (
        CheckConstraint("status IN ('done', 'skipped')", name="ck_habit_log_status"),
        CheckConstraint("source IN ('user', 'coach')", name="ck_habit_log_source"),
        UniqueConstraint("habit_id", "log_date", name="uq_habit_log_habit_date"),
        Index("ix_habit_log_user_date", "user_id", desc("log_date")),
        Index("ix_habit_log_habit_date", "habit_id", desc("log_date")),
    )


# ---------------------------------------------------------------------------
#  Meal planning (spec 014-calendar-meal-plans)
# ---------------------------------------------------------------------------


class MealPlan(Base):
    """A user's meal plan covering 1-7 consecutive days.

    Status lifecycle: draft → accepted (on user confirmation with an
    idempotency key) or deleted (soft). A prior_draft is the undo target
    for the active draft. At most 1 draft + 1 prior_draft per user.
    Daily macro totals are derived from planned_meal rows on read (FR-017).
    """

    __tablename__ = "meal_plan"

    id: Mapped[str] = mapped_column(
        UUID(as_uuid=False),
        primary_key=True,
        server_default=text("gen_random_uuid()"),
    )
    user_id: Mapped[str] = mapped_column(
        UUID(as_uuid=False),
        ForeignKey("user_goal.user_id", ondelete="CASCADE"),
        nullable=False,
    )
    status: Mapped[str] = mapped_column(
        Text, nullable=False, default="draft", server_default="draft"
    )
    start_date: Mapped[date] = mapped_column(Date, nullable=False)
    end_date: Mapped[date] = mapped_column(Date, nullable=False)
    request_text: Mapped[str | None] = mapped_column(Text, nullable=True)
    why_summary: Mapped[str | None] = mapped_column(Text, nullable=True)
    has_condition_note: Mapped[bool] = mapped_column(
        Boolean, nullable=False, default=False, server_default="false"
    )
    idempotency_key: Mapped[str | None] = mapped_column(String(128), nullable=True)
    expires_at: Mapped[datetime | None] = mapped_column(
        DateTime(timezone=True), nullable=True
    )
    created_at: Mapped[datetime] = mapped_column(
        DateTime(timezone=True), server_default=func.now(), nullable=False
    )
    updated_at: Mapped[datetime] = mapped_column(
        DateTime(timezone=True),
        server_default=func.now(),
        onupdate=func.now(),
        nullable=False,
    )
    deleted_at: Mapped[datetime | None] = mapped_column(
        DateTime(timezone=True), nullable=True
    )

    __table_args__ = (
        CheckConstraint(
            "status IN ('draft', 'prior_draft', 'accepted', 'deleted')",
            name="ck_meal_plan_status",
        ),
        CheckConstraint(
            "start_date <= end_date",
            name="ck_meal_plan_date_order",
        ),
        CheckConstraint(
            "end_date - start_date <= 6",
            name="ck_meal_plan_max_7_days",
        ),
        UniqueConstraint(
            "user_id",
            "idempotency_key",
            name="uq_meal_plan_user_idempotency",
        ),
        Index(
            "ix_meal_plan_user_status",
            "user_id",
            "status",
            postgresql_where=text("deleted_at IS NULL"),
        ),
        Index(
            "ix_meal_plan_user_accepted_dates",
            "user_id",
            "start_date",
            "end_date",
            postgresql_where=text(
                "status = 'accepted' AND deleted_at IS NULL"
            ),
        ),
    )


class PlannedMeal(Base):
    """A single scheduled meal slot within a meal plan.

    Stores structured food items with grounded nutrient estimates for both
    allergen checking and one-tap logging. Nutrient columns are always
    populated (even for mindful-mode users); display filtering is the
    API layer's concern. ``user_id`` is denormalized from ``meal_plan``
    for RLS policies and direct per-user queries.
    """

    __tablename__ = "planned_meal"

    id: Mapped[str] = mapped_column(
        UUID(as_uuid=False),
        primary_key=True,
        server_default=text("gen_random_uuid()"),
    )
    plan_id: Mapped[str] = mapped_column(
        UUID(as_uuid=False),
        ForeignKey("meal_plan.id", ondelete="CASCADE"),
        nullable=False,
    )
    user_id: Mapped[str] = mapped_column(
        UUID(as_uuid=False),
        ForeignKey("user_goal.user_id", ondelete="CASCADE"),
        nullable=False,
    )
    date: Mapped[date] = mapped_column(Date, nullable=False)
    meal_slot: Mapped[str] = mapped_column(Text, nullable=False)
    start_time: Mapped[time] = mapped_column(Time, nullable=False)
    end_time: Mapped[time | None] = mapped_column(Time, nullable=True)
    timezone: Mapped[str] = mapped_column(Text, nullable=False)
    meal_name: Mapped[str] = mapped_column(Text, nullable=False)
    description: Mapped[str | None] = mapped_column(Text, nullable=True)
    foods: Mapped[list] = mapped_column(JSONB, nullable=False, default=list)
    kcal: Mapped[float | None] = mapped_column(Float, nullable=True)
    protein_g: Mapped[float | None] = mapped_column(Float, nullable=True)
    carbs_g: Mapped[float | None] = mapped_column(Float, nullable=True)
    fat_g: Mapped[float | None] = mapped_column(Float, nullable=True)
    fiber_g: Mapped[float | None] = mapped_column(Float, nullable=True)
    prep_effort: Mapped[str] = mapped_column(
        Text, nullable=False, default="standard", server_default="standard"
    )
    display_status: Mapped[str] = mapped_column(
        Text, nullable=False, default="upcoming", server_default="upcoming"
    )
    conflict_flag: Mapped[bool] = mapped_column(
        Boolean, nullable=False, default=False, server_default="false"
    )
    logged_meal_id: Mapped[str | None] = mapped_column(
        UUID(as_uuid=False),
        ForeignKey("meal_log.meal_id", ondelete="SET NULL"),
        nullable=True,
    )
    external_sync_status: Mapped[str] = mapped_column(
        Text, nullable=False, default="none", server_default="none"
    )
    external_event_id: Mapped[str | None] = mapped_column(Text, nullable=True)
    sort_order: Mapped[int] = mapped_column(
        SmallInteger, nullable=False, default=0, server_default="0"
    )
    created_at: Mapped[datetime] = mapped_column(
        DateTime(timezone=True), server_default=func.now(), nullable=False
    )
    updated_at: Mapped[datetime] = mapped_column(
        DateTime(timezone=True),
        server_default=func.now(),
        onupdate=func.now(),
        nullable=False,
    )
    deleted_at: Mapped[datetime | None] = mapped_column(
        DateTime(timezone=True), nullable=True
    )

    __table_args__ = (
        CheckConstraint(
            "meal_slot IN ('breakfast', 'lunch', 'snack', 'dinner')",
            name="ck_planned_meal_slot",
        ),
        CheckConstraint(
            "length(btrim(meal_name)) > 0",
            name="ck_planned_meal_name_nonblank",
        ),
        CheckConstraint(
            "prep_effort IN ('quick', 'standard', 'batch')",
            name="ck_planned_meal_prep_effort",
        ),
        CheckConstraint(
            "display_status IN ('upcoming', 'logged', 'swapped', 'removed')",
            name="ck_planned_meal_display_status",
        ),
        CheckConstraint(
            "external_sync_status IN ('none', 'linked', 'unlinked', 'pending')",
            name="ck_planned_meal_sync_status",
        ),
        Index("ix_planned_meal_plan_id", "plan_id"),
        Index(
            "ix_planned_meal_user_date",
            "user_id",
            "date",
            postgresql_where=text("deleted_at IS NULL"),
        ),
        Index(
            "ix_planned_meal_user_sync",
            "user_id",
            "external_sync_status",
            postgresql_where=text(
                "external_sync_status IN ('linked', 'pending')"
            ),
        ),
    )


class CalendarConnection(Base):
    """A user's external calendar sync state (at most one active).

    Defaults to in-app only. When set to google or phone, writes
    accepted meals into one dedicated **Mealsy** calendar on the chosen
    service. ``schedule_reading`` is an independent toggle: when off,
    the connection is write-only and never requests calendar read
    permission.
    """

    __tablename__ = "calendar_connection"

    id: Mapped[str] = mapped_column(
        UUID(as_uuid=False),
        primary_key=True,
        server_default=text("gen_random_uuid()"),
    )
    user_id: Mapped[str] = mapped_column(
        UUID(as_uuid=False),
        ForeignKey("user_goal.user_id", ondelete="CASCADE"),
        nullable=False,
    )
    mode: Mapped[str] = mapped_column(
        Text, nullable=False, default="in_app", server_default="in_app"
    )
    mealsy_calendar_id: Mapped[str | None] = mapped_column(Text, nullable=True)
    schedule_reading: Mapped[bool] = mapped_column(
        Boolean, nullable=False, default=False, server_default="false"
    )
    status: Mapped[str] = mapped_column(
        Text, nullable=False, default="active", server_default="active"
    )
    access_token_encrypted: Mapped[str | None] = mapped_column(Text, nullable=True)
    refresh_token_encrypted: Mapped[str | None] = mapped_column(Text, nullable=True)
    token_expires_at: Mapped[datetime | None] = mapped_column(
        DateTime(timezone=True), nullable=True
    )
    last_sync_at: Mapped[datetime | None] = mapped_column(
        DateTime(timezone=True), nullable=True
    )
    created_at: Mapped[datetime] = mapped_column(
        DateTime(timezone=True), server_default=func.now(), nullable=False
    )
    updated_at: Mapped[datetime] = mapped_column(
        DateTime(timezone=True),
        server_default=func.now(),
        onupdate=func.now(),
        nullable=False,
    )

    __table_args__ = (
        CheckConstraint(
            "mode IN ('in_app', 'google', 'phone')",
            name="ck_calendar_connection_mode",
        ),
        CheckConstraint(
            "status IN ('active', 'paused', 'disconnected')",
            name="ck_calendar_connection_status",
        ),
        CheckConstraint(
            "(mode = 'in_app' AND mealsy_calendar_id IS NULL) "
            "OR (mode <> 'in_app')",
            name="ck_calendar_connection_in_app_no_ext_id",
        ),
        Index(
            "ix_calendar_connection_user_active",
            "user_id",
            unique=True,
            postgresql_where=text("status = 'active'"),
        ),
    )
