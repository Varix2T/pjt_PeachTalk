"""장기기억 테이블 생성: memory_events, memory_versions

Revision ID: 0002
Revises: 0001
Create Date: 2026-10-19

"""

from collections.abc import Sequence

import sqlalchemy as sa
from alembic import op

revision: str = "0002"
down_revision: str | None = "0001"
branch_labels: str | Sequence[str] | None = None
depends_on: str | Sequence[str] | None = None

SCHEMA = "ai"


def upgrade() -> None:
    op.create_table(
        "memory_events",
        sa.Column("id", sa.BigInteger(), primary_key=True, autoincrement=True),
        sa.Column("user_id", sa.BigInteger(), nullable=False),
        sa.Column("character_id", sa.BigInteger(), nullable=False),
        sa.Column("kind", sa.Text(), nullable=False),
        sa.Column("event_key", sa.Text(), nullable=False),
        sa.Column("is_deleted", sa.Boolean(), nullable=False, server_default="false"),
        sa.Column("last_source_message_id", sa.BigInteger(), nullable=True),
        sa.Column(
            "created_at", sa.DateTime(timezone=True), nullable=False, server_default=sa.func.now()
        ),
        sa.CheckConstraint(
            "kind IN ('schedule', 'preference', 'fact')", name="ck_memory_events_kind"
        ),
        schema=SCHEMA,
    )
    op.create_index(
        "ix_memory_events_key",
        "memory_events",
        ["user_id", "character_id", "event_key"],
        schema=SCHEMA,
    )
    op.create_index(
        "ix_memory_events_owner", "memory_events", ["user_id", "character_id"], schema=SCHEMA
    )

    op.create_table(
        "memory_versions",
        sa.Column("id", sa.BigInteger(), primary_key=True, autoincrement=True),
        sa.Column(
            "event_id",
            sa.BigInteger(),
            sa.ForeignKey(f"{SCHEMA}.memory_events.id", ondelete="CASCADE"),
            nullable=False,
        ),
        sa.Column("version", sa.Integer(), nullable=False),
        sa.Column("content", sa.Text(), nullable=False),
        sa.Column("event_at", sa.DateTime(timezone=True), nullable=True),
        sa.Column("status", sa.Text(), nullable=False),
        sa.Column("source_message_id", sa.BigInteger(), nullable=False),
        sa.Column(
            "created_at", sa.DateTime(timezone=True), nullable=False, server_default=sa.func.now()
        ),
        sa.CheckConstraint(
            "status IN ('active', 'superseded', 'cancelled')", name="ck_memory_versions_status"
        ),
        sa.UniqueConstraint("event_id", "version", name="uq_memory_versions_event_version"),
        sa.UniqueConstraint(
            "event_id", "source_message_id", name="uq_memory_versions_event_source"
        ),
        schema=SCHEMA,
    )
    op.create_index(
        "ux_memory_versions_active",
        "memory_versions",
        ["event_id"],
        unique=True,
        schema=SCHEMA,
        postgresql_where=sa.text("status = 'active'"),
    )
    op.create_index(
        "ix_memory_versions_event_at", "memory_versions", ["event_at"], schema=SCHEMA
    )


def downgrade() -> None:
    op.drop_table("memory_versions", schema=SCHEMA)
    op.drop_table("memory_events", schema=SCHEMA)
