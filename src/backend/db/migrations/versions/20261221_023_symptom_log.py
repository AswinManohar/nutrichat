"""symptom_log — user-reported symptoms, logged manually or by the coach.

One row per symptom occurrence. `severity` is nullable: the coach may log a
symptom proactively and silently from natural language (e.g. "bad headache")
when the text carries no clear severity signal, writing NULL rather than a
fabricated number. NULL means "not set yet" and must be excluded from trend
averages, never coerced to 0; the user fills it in later via an edit path.
`source` ('app' or 'coach') carries provenance, so there is no separate
"is severity inferred" column. There is no symptom catalog table here either
— built-in suggestions live in config/tunables.yaml, and a user's own list is
derived as distinct recent `symptom_slug` values.

Chains directly off `022_habits_routines` to keep a single Alembic head.

RLS: symptom notes and body sites are health data, and the Supabase anon key
ships in the Android app, so this table gets an owner-only policy in the
same idiom as `017_rls_new_tables` and `022_habits_routines` from the moment
it is created.

Revision ID: 023_symptom_log
Revises: 022_habits_routines
Create Date: 2026-12-21
"""

from __future__ import annotations

import sqlalchemy as sa
from alembic import op
from sqlalchemy.dialects import postgresql

revision = "023_symptom_log"
down_revision = "022_habits_routines"
branch_labels = None
depends_on = None


def upgrade() -> None:
    op.create_table(
        "symptom_log",
        sa.Column(
            "symptom_id",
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
        sa.Column("symptom_slug", sa.Text(), nullable=False),
        sa.Column("label", sa.Text(), nullable=False),
        sa.Column("severity", sa.SmallInteger(), nullable=True),
        sa.Column("logged_on", sa.Date(), nullable=False),
        sa.Column("logged_at_time", sa.Time(), nullable=True),
        sa.Column("duration_min", sa.Integer(), nullable=True),
        sa.Column(
            "body_sites",
            postgresql.JSONB(),
            nullable=False,
            server_default=sa.text("'[]'"),
        ),
        sa.Column("note", sa.Text(), nullable=True),
        sa.Column("source", sa.Text(), nullable=False),
        sa.Column(
            "created_at",
            sa.DateTime(timezone=True),
            server_default=sa.func.now(),
            nullable=False,
        ),
        sa.Column(
            "updated_at",
            sa.DateTime(timezone=True),
            server_default=sa.func.now(),
            onupdate=sa.func.now(),
            nullable=False,
        ),
        sa.Column("deleted_at", sa.DateTime(timezone=True), nullable=True),
        sa.CheckConstraint(
            "symptom_slug <> '' AND label <> ''",
            name="ck_symptom_log_identity_not_blank",
        ),
        sa.CheckConstraint(
            "severity IS NULL OR severity BETWEEN 1 AND 10",
            name="ck_symptom_log_severity",
        ),
        sa.CheckConstraint(
            "duration_min IS NULL OR duration_min > 0",
            name="ck_symptom_log_duration_min",
        ),
        sa.CheckConstraint(
            "source IN ('app', 'coach')",
            name="ck_symptom_log_source",
        ),
    )
    op.create_index(
        "ix_symptom_log_user_logged_on",
        "symptom_log",
        ["user_id", sa.text("logged_on DESC")],
    )
    op.create_index(
        "ix_symptom_log_user_slug_date",
        "symptom_log",
        ["user_id", "symptom_slug", "logged_on"],
    )
    op.execute("ALTER TABLE symptom_log ENABLE ROW LEVEL SECURITY")
    op.execute(
        "CREATE POLICY symptom_log_owner ON symptom_log "
        "USING (auth.uid() = user_id) WITH CHECK (auth.uid() = user_id)"
    )


def downgrade() -> None:
    op.execute("DROP POLICY IF EXISTS symptom_log_owner ON symptom_log")
    op.execute("ALTER TABLE symptom_log DISABLE ROW LEVEL SECURITY")
    op.drop_index("ix_symptom_log_user_slug_date", table_name="symptom_log")
    op.drop_index("ix_symptom_log_user_logged_on", table_name="symptom_log")
    op.drop_table("symptom_log")
