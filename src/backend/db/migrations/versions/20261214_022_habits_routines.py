"""Add routine, habit, and habit_log tables with strict recurrence checks and RLS.

Separates habit intent (routine + habit) from daily completion history
(habit_log) with one source of truth: no stored streak counts, no
completed_today flags, and no duration tracking columns. PostgreSQL check
constraints ensure illegal schedule_kind / parameter combinations are
unrepresentable, and owner-only RLS policies match migrations 007/017/018.

Revision ID: 022_habits_routines
Revises: 021_user_timezone
Create Date: 2026-12-14
"""

from __future__ import annotations

import sqlalchemy as sa
from alembic import op
from sqlalchemy.dialects import postgresql

revision = "022_habits_routines"
down_revision = "021_user_timezone"
branch_labels = None
depends_on = None

_OWNER_TABLES = ("routine", "habit", "habit_log")


def upgrade() -> None:
    op.create_table(
        "routine",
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
        sa.Column("name", sa.Text(), nullable=False),
        sa.Column("icon", sa.Text(), nullable=True),
        sa.Column("sort_order", sa.Integer(), nullable=False, server_default="0"),
        sa.Column("archived_at", sa.DateTime(timezone=True), nullable=True),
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
            "length(btrim(name)) > 0",
            name="ck_routine_name_nonblank",
        ),
    )
    op.execute(
        "CREATE INDEX ix_routine_user_active ON routine (user_id) "
        "WHERE archived_at IS NULL"
    )

    op.create_table(
        "habit",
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
            "routine_id",
            postgresql.UUID(as_uuid=False),
            sa.ForeignKey("routine.id", ondelete="SET NULL"),
            nullable=True,
        ),
        sa.Column(
            "entry_kind",
            sa.Text(),
            nullable=False,
            server_default="habit",
        ),
        sa.Column("title", sa.Text(), nullable=False),
        sa.Column(
            "category",
            sa.Text(),
            nullable=False,
            server_default="custom",
        ),
        sa.Column("schedule_kind", sa.Text(), nullable=False),
        sa.Column("interval_days", sa.SmallInteger(), nullable=True),
        sa.Column(
            "days_of_week",
            postgresql.ARRAY(sa.SmallInteger()),
            nullable=True,
        ),
        sa.Column("day_of_month", sa.SmallInteger(), nullable=True),
        sa.Column("target_per_period", sa.SmallInteger(), nullable=True),
        sa.Column("scheduled_date", sa.Date(), nullable=True),
        sa.Column("scheduled_time", sa.Time(), nullable=True),
        sa.Column("notes", sa.Text(), nullable=True),
        sa.Column(
            "source",
            sa.Text(),
            nullable=False,
            server_default="user",
        ),
        sa.Column("active_from", sa.Date(), nullable=False),
        sa.Column("archived_at", sa.DateTime(timezone=True), nullable=True),
        sa.Column("sort_order", sa.Integer(), nullable=False, server_default="0"),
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
            "entry_kind IN ('habit', 'daily_plan')",
            name="ck_habit_entry_kind",
        ),
        sa.CheckConstraint(
            "length(btrim(title)) > 0 AND char_length(title) <= 120",
            name="ck_habit_title",
        ),
        sa.CheckConstraint(
            "category IN ('hydration', 'movement', 'nutrition', 'mindfulness', "
            "'sleep', 'hygiene', 'custom')",
            name="ck_habit_category",
        ),
        sa.CheckConstraint(
            "schedule_kind IN ('daily', 'weekdays', 'every_n_days', "
            "'custom_days', 'weekly_target', 'monthly', 'once')",
            name="ck_habit_schedule_kind",
        ),
        sa.CheckConstraint(
            "source IN ('user', 'coach')",
            name="ck_habit_source",
        ),
        sa.CheckConstraint(
            "(schedule_kind = 'once' AND scheduled_date IS NOT NULL) "
            "OR (schedule_kind <> 'once' AND scheduled_date IS NULL)",
            name="ck_habit_schedule_once",
        ),
        sa.CheckConstraint(
            "(schedule_kind = 'every_n_days' AND interval_days IS NOT NULL "
            "AND interval_days >= 2) "
            "OR (schedule_kind <> 'every_n_days' AND interval_days IS NULL)",
            name="ck_habit_schedule_every_n_days",
        ),
        sa.CheckConstraint(
            "(schedule_kind = 'custom_days' AND days_of_week IS NOT NULL "
            "AND cardinality(days_of_week) >= 1 "
            "AND array_position(days_of_week, NULL) IS NULL "
            "AND days_of_week <@ ARRAY[1, 2, 3, 4, 5, 6, 7]::smallint[]) "
            "OR (schedule_kind <> 'custom_days' AND days_of_week IS NULL)",
            name="ck_habit_schedule_custom_days",
        ),
        sa.CheckConstraint(
            "(schedule_kind = 'weekly_target' AND target_per_period IS NOT NULL "
            "AND target_per_period BETWEEN 1 AND 7) "
            "OR (schedule_kind <> 'weekly_target')",
            name="ck_habit_schedule_weekly_target",
        ),
        sa.CheckConstraint(
            "(schedule_kind = 'monthly' AND ("
            "(day_of_month IS NOT NULL AND day_of_month BETWEEN 1 AND 31 "
            "AND target_per_period IS NULL) OR "
            "(target_per_period IS NOT NULL AND target_per_period BETWEEN 1 AND 31 "
            "AND day_of_month IS NULL))) "
            "OR (schedule_kind <> 'monthly' AND day_of_month IS NULL)",
            name="ck_habit_schedule_monthly",
        ),
        sa.CheckConstraint(
            "schedule_kind IN ('weekly_target', 'monthly') "
            "OR target_per_period IS NULL",
            name="ck_habit_schedule_target",
        ),
    )
    op.execute(
        "CREATE INDEX ix_habit_user_active ON habit (user_id, sort_order) "
        "WHERE archived_at IS NULL"
    )
    op.execute(
        "CREATE INDEX ix_habit_routine_id ON habit (routine_id) "
        "WHERE routine_id IS NOT NULL"
    )

    op.create_table(
        "habit_log",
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
            "habit_id",
            postgresql.UUID(as_uuid=False),
            sa.ForeignKey("habit.id", ondelete="CASCADE"),
            nullable=False,
        ),
        sa.Column("log_date", sa.Date(), nullable=False),
        sa.Column("status", sa.Text(), nullable=False, server_default="done"),
        sa.Column("source", sa.Text(), nullable=False, server_default="user"),
        sa.Column(
            "completed_at",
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
            "status IN ('done', 'skipped')",
            name="ck_habit_log_status",
        ),
        sa.CheckConstraint(
            "source IN ('user', 'coach')",
            name="ck_habit_log_source",
        ),
        sa.UniqueConstraint("habit_id", "log_date", name="uq_habit_log_habit_date"),
    )
    op.execute(
        "CREATE INDEX ix_habit_log_user_date ON habit_log (user_id, log_date DESC)"
    )
    op.execute(
        "CREATE INDEX ix_habit_log_habit_date ON habit_log (habit_id, log_date DESC)"
    )

    for table in _OWNER_TABLES:
        op.execute(f"ALTER TABLE {table} ENABLE ROW LEVEL SECURITY")
        op.execute(
            f"CREATE POLICY {table}_owner ON {table} "
            "USING (auth.uid() = user_id) WITH CHECK (auth.uid() = user_id)"
        )


def downgrade() -> None:
    for table in reversed(_OWNER_TABLES):
        op.execute(f"DROP POLICY IF EXISTS {table}_owner ON {table}")
        op.execute(f"ALTER TABLE {table} DISABLE ROW LEVEL SECURITY")

    op.execute("DROP INDEX IF EXISTS ix_habit_log_habit_date")
    op.execute("DROP INDEX IF EXISTS ix_habit_log_user_date")
    op.drop_table("habit_log")

    op.execute("DROP INDEX IF EXISTS ix_habit_routine_id")
    op.execute("DROP INDEX IF EXISTS ix_habit_user_active")
    op.drop_table("habit")

    op.execute("DROP INDEX IF EXISTS ix_routine_user_active")
    op.drop_table("routine")
