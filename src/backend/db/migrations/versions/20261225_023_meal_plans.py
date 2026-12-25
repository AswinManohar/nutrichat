"""Add meal_plan, planned_meal, and calendar_connection tables.

Implements the data layer for calendar-connected meal planning (spec 014).
meal_plan holds the plan envelope (draft → accepted lifecycle); planned_meal
stores each scheduled meal slot with structured foods and grounded nutrient
estimates; calendar_connection tracks the user's external sync destination.

Owner-only RLS policies match migrations 017/022.

Revision ID: 023_meal_plans
Revises: 022_habits_routines
Create Date: 2026-12-25
"""

from __future__ import annotations

import sqlalchemy as sa
from alembic import op
from sqlalchemy.dialects import postgresql

revision = "023_meal_plans"
down_revision = "022_habits_routines"
branch_labels = None
depends_on = None

_OWNER_TABLES = ("meal_plan", "planned_meal", "calendar_connection")


def upgrade() -> None:
    # -- meal_plan ----------------------------------------------------------
    op.create_table(
        "meal_plan",
        sa.Column(
            "id",
            postgresql.UUID(as_uuid=False),
            primary_key=True,
            server_default=sa.text("gen_random_uuid()"),
        ),
        sa.Column(
            "user_id",
            postgresql.UUID(as_uuid=False),
            sa.ForeignKey("user_goal.user_id", ondelete="CASCADE"),
            nullable=False,
        ),
        sa.Column(
            "status", sa.Text(), nullable=False, server_default="draft"
        ),
        sa.Column("start_date", sa.Date(), nullable=False),
        sa.Column("end_date", sa.Date(), nullable=False),
        sa.Column("request_text", sa.Text(), nullable=True),
        sa.Column("why_summary", sa.Text(), nullable=True),
        sa.Column(
            "has_condition_note",
            sa.Boolean(),
            nullable=False,
            server_default="false",
        ),
        sa.Column("idempotency_key", sa.String(128), nullable=True),
        sa.Column(
            "expires_at", sa.DateTime(timezone=True), nullable=True
        ),
        sa.Column(
            "created_at",
            sa.DateTime(timezone=True),
            nullable=False,
            server_default=sa.func.now(),
        ),
        sa.Column(
            "updated_at",
            sa.DateTime(timezone=True),
            nullable=False,
            server_default=sa.func.now(),
        ),
        sa.Column(
            "deleted_at", sa.DateTime(timezone=True), nullable=True
        ),
        sa.CheckConstraint(
            "status IN ('draft', 'prior_draft', 'accepted', 'deleted')",
            name="ck_meal_plan_status",
        ),
        sa.CheckConstraint(
            "start_date <= end_date",
            name="ck_meal_plan_date_order",
        ),
        sa.CheckConstraint(
            "end_date - start_date <= 6",
            name="ck_meal_plan_max_7_days",
        ),
        sa.UniqueConstraint(
            "user_id",
            "idempotency_key",
            name="uq_meal_plan_user_idempotency",
        ),
    )
    op.execute(
        "CREATE INDEX ix_meal_plan_user_status ON meal_plan (user_id, status) "
        "WHERE deleted_at IS NULL"
    )
    op.execute(
        "CREATE INDEX ix_meal_plan_user_accepted_dates "
        "ON meal_plan (user_id, start_date, end_date) "
        "WHERE status = 'accepted' AND deleted_at IS NULL"
    )

    # -- planned_meal -------------------------------------------------------
    op.create_table(
        "planned_meal",
        sa.Column(
            "id",
            postgresql.UUID(as_uuid=False),
            primary_key=True,
            server_default=sa.text("gen_random_uuid()"),
        ),
        sa.Column(
            "plan_id",
            postgresql.UUID(as_uuid=False),
            sa.ForeignKey("meal_plan.id", ondelete="CASCADE"),
            nullable=False,
        ),
        sa.Column(
            "user_id",
            postgresql.UUID(as_uuid=False),
            sa.ForeignKey("user_goal.user_id", ondelete="CASCADE"),
            nullable=False,
        ),
        sa.Column("date", sa.Date(), nullable=False),
        sa.Column("meal_slot", sa.Text(), nullable=False),
        sa.Column("start_time", sa.Time(), nullable=False),
        sa.Column("end_time", sa.Time(), nullable=True),
        sa.Column("timezone", sa.Text(), nullable=False),
        sa.Column("meal_name", sa.Text(), nullable=False),
        sa.Column("description", sa.Text(), nullable=True),
        sa.Column(
            "foods",
            postgresql.JSONB(),
            nullable=False,
            server_default=sa.text("'[]'::jsonb"),
        ),
        sa.Column("kcal", sa.Float(), nullable=True),
        sa.Column("protein_g", sa.Float(), nullable=True),
        sa.Column("carbs_g", sa.Float(), nullable=True),
        sa.Column("fat_g", sa.Float(), nullable=True),
        sa.Column("fiber_g", sa.Float(), nullable=True),
        sa.Column(
            "prep_effort",
            sa.Text(),
            nullable=False,
            server_default="standard",
        ),
        sa.Column(
            "display_status",
            sa.Text(),
            nullable=False,
            server_default="upcoming",
        ),
        sa.Column(
            "conflict_flag",
            sa.Boolean(),
            nullable=False,
            server_default="false",
        ),
        sa.Column(
            "logged_meal_id",
            postgresql.UUID(as_uuid=False),
            sa.ForeignKey("meal_log.meal_id", ondelete="SET NULL"),
            nullable=True,
        ),
        sa.Column(
            "external_sync_status",
            sa.Text(),
            nullable=False,
            server_default="none",
        ),
        sa.Column("external_event_id", sa.Text(), nullable=True),
        sa.Column(
            "sort_order",
            sa.SmallInteger(),
            nullable=False,
            server_default="0",
        ),
        sa.Column(
            "created_at",
            sa.DateTime(timezone=True),
            nullable=False,
            server_default=sa.func.now(),
        ),
        sa.Column(
            "updated_at",
            sa.DateTime(timezone=True),
            nullable=False,
            server_default=sa.func.now(),
        ),
        sa.Column(
            "deleted_at", sa.DateTime(timezone=True), nullable=True
        ),
        sa.CheckConstraint(
            "meal_slot IN ('breakfast', 'lunch', 'snack', 'dinner')",
            name="ck_planned_meal_slot",
        ),
        sa.CheckConstraint(
            "length(btrim(meal_name)) > 0",
            name="ck_planned_meal_name_nonblank",
        ),
        sa.CheckConstraint(
            "prep_effort IN ('quick', 'standard', 'batch')",
            name="ck_planned_meal_prep_effort",
        ),
        sa.CheckConstraint(
            "display_status IN ('upcoming', 'logged', 'swapped', 'removed')",
            name="ck_planned_meal_display_status",
        ),
        sa.CheckConstraint(
            "external_sync_status IN ('none', 'linked', 'unlinked', 'pending')",
            name="ck_planned_meal_sync_status",
        ),
    )
    op.execute(
        "CREATE INDEX ix_planned_meal_plan_id ON planned_meal (plan_id)"
    )
    op.execute(
        "CREATE INDEX ix_planned_meal_user_date "
        "ON planned_meal (user_id, date) "
        "WHERE deleted_at IS NULL"
    )
    op.execute(
        "CREATE INDEX ix_planned_meal_user_sync "
        "ON planned_meal (user_id, external_sync_status) "
        "WHERE external_sync_status IN ('linked', 'pending')"
    )

    # -- calendar_connection ------------------------------------------------
    op.create_table(
        "calendar_connection",
        sa.Column(
            "id",
            postgresql.UUID(as_uuid=False),
            primary_key=True,
            server_default=sa.text("gen_random_uuid()"),
        ),
        sa.Column(
            "user_id",
            postgresql.UUID(as_uuid=False),
            sa.ForeignKey("user_goal.user_id", ondelete="CASCADE"),
            nullable=False,
        ),
        sa.Column(
            "mode", sa.Text(), nullable=False, server_default="in_app"
        ),
        sa.Column("mealsy_calendar_id", sa.Text(), nullable=True),
        sa.Column(
            "schedule_reading",
            sa.Boolean(),
            nullable=False,
            server_default="false",
        ),
        sa.Column(
            "status", sa.Text(), nullable=False, server_default="active"
        ),
        sa.Column("access_token_encrypted", sa.Text(), nullable=True),
        sa.Column("refresh_token_encrypted", sa.Text(), nullable=True),
        sa.Column(
            "token_expires_at", sa.DateTime(timezone=True), nullable=True
        ),
        sa.Column(
            "last_sync_at", sa.DateTime(timezone=True), nullable=True
        ),
        sa.Column(
            "created_at",
            sa.DateTime(timezone=True),
            nullable=False,
            server_default=sa.func.now(),
        ),
        sa.Column(
            "updated_at",
            sa.DateTime(timezone=True),
            nullable=False,
            server_default=sa.func.now(),
        ),
        sa.CheckConstraint(
            "mode IN ('in_app', 'google', 'phone')",
            name="ck_calendar_connection_mode",
        ),
        sa.CheckConstraint(
            "status IN ('active', 'paused', 'disconnected')",
            name="ck_calendar_connection_status",
        ),
        sa.CheckConstraint(
            "(mode = 'in_app' AND mealsy_calendar_id IS NULL) "
            "OR (mode <> 'in_app')",
            name="ck_calendar_connection_in_app_no_ext_id",
        ),
    )
    op.execute(
        "CREATE UNIQUE INDEX ix_calendar_connection_user_active "
        "ON calendar_connection (user_id) "
        "WHERE status = 'active'"
    )

    # -- RLS ----------------------------------------------------------------
    for table in _OWNER_TABLES:
        op.execute(f"ALTER TABLE {table} ENABLE ROW LEVEL SECURITY")
        op.execute(
            f"CREATE POLICY {table}_owner ON {table} "
            "USING (auth.uid() = user_id) "
            "WITH CHECK (auth.uid() = user_id)"
        )


def downgrade() -> None:
    for table in reversed(_OWNER_TABLES):
        op.execute(f"DROP POLICY IF EXISTS {table}_owner ON {table}")
        op.execute(f"ALTER TABLE {table} DISABLE ROW LEVEL SECURITY")

    op.execute("DROP INDEX IF EXISTS ix_calendar_connection_user_active")
    op.drop_table("calendar_connection")

    op.execute("DROP INDEX IF EXISTS ix_planned_meal_user_sync")
    op.execute("DROP INDEX IF EXISTS ix_planned_meal_user_date")
    op.execute("DROP INDEX IF EXISTS ix_planned_meal_plan_id")
    op.drop_table("planned_meal")

    op.execute("DROP INDEX IF EXISTS ix_meal_plan_user_accepted_dates")
    op.execute("DROP INDEX IF EXISTS ix_meal_plan_user_status")
    op.drop_table("meal_plan")
