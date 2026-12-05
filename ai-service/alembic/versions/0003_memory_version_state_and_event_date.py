"""장기기억 스키마 v3: 버전 상태 두 축, event_date+event_time, deleted_at, evidence, episode

Revision ID: 0003
Revises: 0002
Create Date: 2026-10-28

설계 기준: docs/memory-strategy.md v1.1 §1.2·§5.1, 열 정의는 docs/memory-schema.md v3 2·4절.
0002는 팀원 로컬에 이미 적용됐을 수 있어 고치지 않고 이 파일로 바꾼다.

바꾸는 것
- memory_events: is_deleted(BOOLEAN) → deleted_at(TIMESTAMPTZ, NULL 가능). pending_review 추가. kind에 'episode' 허용.
- memory_versions: status 하나 → version_status(current/superseded) + event_state(scheduled/cancelled/done, schedule만).
  event_at(TIMESTAMPTZ) → event_date(DATE) + event_time(TIME, NULL 가능). evidence(JSONB) 추가.
- 제약·인덱스: ux_memory_versions_active → ux_memory_versions_current, event_time이 있으면 event_date 필수.

범위 밖 (다른 티켓): embedding·embedding_model 열(-82), memory_jobs 테이블(작업·워커 티켓).

기존 행이 있으면 이렇게 옮긴다 (비어 있으면 아무 일도 없다)
- version_status: superseded는 그대로, active·cancelled는 current.
- event_state: schedule 사건만. cancelled는 cancelled, 나머지는 scheduled. 비일정은 NULL.
- event_date·event_time: event_at을 서비스 시간대(Asia/Seoul)의 벽시계 값으로 바꿔 날짜·시각으로 나눈다.
  v2에는 "날짜만 아는 일정" 표현이 없었으므로 시각은 그대로 옮긴다.
- deleted_at: is_deleted가 true면 마이그레이션 시각.

downgrade의 한계
- event_state가 done인 버전은 v2에 대응 값이 없어 active로 돌아간다.
- event_time이 NULL인 일정은 00:00으로 돌아간다. evidence·pending_review는 사라진다.
"""

from collections.abc import Sequence

import sqlalchemy as sa
from alembic import op
from sqlalchemy.dialects import postgresql

revision: str = "0003"
down_revision: str | None = "0002"
branch_labels: str | Sequence[str] | None = None
depends_on: str | Sequence[str] | None = None

SCHEMA = "ai"
# event_at(TIMESTAMPTZ)을 날짜·시각으로 나눌 때 쓰는 서비스 시간대. 설정 APP_TIMEZONE의 기본값과 같다.
# 마이그레이션은 앱 설정을 읽지 않으므로 여기 고정한다. 기본값을 바꿨다면 이 값도 맞춘다.
SERVICE_TIMEZONE = "Asia/Seoul"


def upgrade() -> None:
    # ---- memory_events -------------------------------------------------
    op.add_column(
        "memory_events",
        sa.Column("deleted_at", sa.DateTime(timezone=True), nullable=True),
        schema=SCHEMA,
    )
    op.add_column(
        "memory_events",
        sa.Column("pending_review", sa.Boolean(), nullable=False, server_default="false"),
        schema=SCHEMA,
    )
    op.execute(
        f"UPDATE {SCHEMA}.memory_events SET deleted_at = now() WHERE is_deleted"
    )
    op.drop_column("memory_events", "is_deleted", schema=SCHEMA)

    op.drop_constraint("ck_memory_events_kind", "memory_events", schema=SCHEMA, type_="check")
    op.create_check_constraint(
        "ck_memory_events_kind",
        "memory_events",
        "kind IN ('schedule', 'preference', 'fact', 'episode')",
        schema=SCHEMA,
    )

    # ---- memory_versions: 새 열 추가 -------------------------------------
    op.add_column(
        "memory_versions", sa.Column("event_date", sa.Date(), nullable=True), schema=SCHEMA
    )
    op.add_column(
        "memory_versions", sa.Column("event_time", sa.Time(), nullable=True), schema=SCHEMA
    )
    # 기존 행을 채운 뒤 NOT NULL로 바꾸기 위해 일단 NULL 허용으로 만든다.
    op.add_column(
        "memory_versions", sa.Column("version_status", sa.Text(), nullable=True), schema=SCHEMA
    )
    op.add_column(
        "memory_versions", sa.Column("event_state", sa.Text(), nullable=True), schema=SCHEMA
    )
    op.add_column(
        "memory_versions",
        sa.Column("evidence", postgresql.JSONB(astext_type=sa.Text()), nullable=True),
        schema=SCHEMA,
    )

    # ---- memory_versions: 기존 행 옮기기 -----------------------------------
    op.execute(
        f"""
        UPDATE {SCHEMA}.memory_versions v
        SET version_status = CASE WHEN v.status = 'superseded' THEN 'superseded' ELSE 'current' END,
            event_state = CASE
                WHEN e.kind <> 'schedule' THEN NULL
                WHEN v.status = 'cancelled' THEN 'cancelled'
                ELSE 'scheduled'
            END,
            event_date = (v.event_at AT TIME ZONE '{SERVICE_TIMEZONE}')::date,
            event_time = (v.event_at AT TIME ZONE '{SERVICE_TIMEZONE}')::time
        FROM {SCHEMA}.memory_events e
        WHERE e.id = v.event_id
        """
    )
    op.alter_column("memory_versions", "version_status", nullable=False, schema=SCHEMA)

    # ---- memory_versions: 옛 열·제약·인덱스 제거 ---------------------------
    op.drop_index("ux_memory_versions_active", table_name="memory_versions", schema=SCHEMA)
    op.drop_index("ix_memory_versions_event_at", table_name="memory_versions", schema=SCHEMA)
    op.drop_constraint(
        "ck_memory_versions_status", "memory_versions", schema=SCHEMA, type_="check"
    )
    op.drop_column("memory_versions", "status", schema=SCHEMA)
    op.drop_column("memory_versions", "event_at", schema=SCHEMA)

    # ---- memory_versions: 새 제약·인덱스 -----------------------------------
    op.create_check_constraint(
        "ck_memory_versions_version_status",
        "memory_versions",
        "version_status IN ('current', 'superseded')",
        schema=SCHEMA,
    )
    op.create_check_constraint(
        "ck_memory_versions_event_state",
        "memory_versions",
        "event_state IS NULL OR event_state IN ('scheduled', 'cancelled', 'done')",
        schema=SCHEMA,
    )
    # 시각만 있고 날짜가 없는 일정은 없다.
    op.create_check_constraint(
        "ck_memory_versions_event_time_needs_date",
        "memory_versions",
        "event_time IS NULL OR event_date IS NOT NULL",
        schema=SCHEMA,
    )
    # 한 사건에 current 버전은 최대 하나. "반드시 하나"는 코드가 지킨다.
    op.create_index(
        "ux_memory_versions_current",
        "memory_versions",
        ["event_id"],
        unique=True,
        schema=SCHEMA,
        postgresql_where=sa.text("version_status = 'current'"),
    )
    # 시간 창 조회(예정 일정, 지난 1일~앞으로 7일)용.
    op.create_index(
        "ix_memory_versions_event_date", "memory_versions", ["event_date"], schema=SCHEMA
    )


def downgrade() -> None:
    # ---- memory_versions: 옛 열 복구 ---------------------------------------
    op.drop_index("ix_memory_versions_event_date", table_name="memory_versions", schema=SCHEMA)
    op.drop_index("ux_memory_versions_current", table_name="memory_versions", schema=SCHEMA)
    op.drop_constraint(
        "ck_memory_versions_event_time_needs_date",
        "memory_versions",
        schema=SCHEMA,
        type_="check",
    )
    op.drop_constraint(
        "ck_memory_versions_event_state", "memory_versions", schema=SCHEMA, type_="check"
    )
    op.drop_constraint(
        "ck_memory_versions_version_status", "memory_versions", schema=SCHEMA, type_="check"
    )

    op.add_column(
        "memory_versions", sa.Column("status", sa.Text(), nullable=True), schema=SCHEMA
    )
    op.add_column(
        "memory_versions",
        sa.Column("event_at", sa.DateTime(timezone=True), nullable=True),
        schema=SCHEMA,
    )
    op.execute(
        f"""
        UPDATE {SCHEMA}.memory_versions
        SET status = CASE
                WHEN version_status = 'superseded' THEN 'superseded'
                WHEN event_state = 'cancelled' THEN 'cancelled'
                ELSE 'active'
            END,
            event_at = CASE
                WHEN event_date IS NULL THEN NULL
                ELSE (event_date + COALESCE(event_time, TIME '00:00')) AT TIME ZONE '{SERVICE_TIMEZONE}'
            END
        """
    )
    op.alter_column("memory_versions", "status", nullable=False, schema=SCHEMA)

    op.drop_column("memory_versions", "evidence", schema=SCHEMA)
    op.drop_column("memory_versions", "event_state", schema=SCHEMA)
    op.drop_column("memory_versions", "version_status", schema=SCHEMA)
    op.drop_column("memory_versions", "event_time", schema=SCHEMA)
    op.drop_column("memory_versions", "event_date", schema=SCHEMA)

    op.create_check_constraint(
        "ck_memory_versions_status",
        "memory_versions",
        "status IN ('active', 'superseded', 'cancelled')",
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

    # ---- memory_events: 옛 열 복구 -----------------------------------------
    op.drop_constraint("ck_memory_events_kind", "memory_events", schema=SCHEMA, type_="check")
    op.create_check_constraint(
        "ck_memory_events_kind",
        "memory_events",
        "kind IN ('schedule', 'preference', 'fact')",
        schema=SCHEMA,
    )
    op.add_column(
        "memory_events",
        sa.Column("is_deleted", sa.Boolean(), nullable=False, server_default="false"),
        schema=SCHEMA,
    )
    op.execute(
        f"UPDATE {SCHEMA}.memory_events SET is_deleted = true WHERE deleted_at IS NOT NULL"
    )
    op.drop_column("memory_events", "pending_review", schema=SCHEMA)
    op.drop_column("memory_events", "deleted_at", schema=SCHEMA)
