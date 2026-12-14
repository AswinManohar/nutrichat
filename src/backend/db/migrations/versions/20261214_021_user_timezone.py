"""Add nullable per-user IANA timezone to user_goal.

Replaces the assumption that every user lives in the single server-wide
``day.timezone`` tunable. Existing rows keep NULL and fall back to the
configured default timezone until the client syncs the user's device timezone.

Revision ID: 021_user_timezone
Revises: 018_user_memory_profile
Create Date: 2026-12-14
"""

from __future__ import annotations

import sqlalchemy as sa
from alembic import op

revision = "021_user_timezone"
down_revision = "018_user_memory_profile"
branch_labels = None
depends_on = None


def upgrade() -> None:
    op.add_column("user_goal", sa.Column("timezone", sa.Text(), nullable=True))


def downgrade() -> None:
    op.drop_column("user_goal", "timezone")
