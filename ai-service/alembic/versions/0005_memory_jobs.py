"""memory_jobs 작업 테이블 (S15P31C109-229)

Revision ID: 0005
Revises: 0004
Create Date: 2026-10-30

설계 기준: docs/memory-strategy.md §2·§5.1·§5.4, 열 정의는 docs/memory-schema.md 2절 "ai.memory_jobs".

- 응답 뒤 비동기 추출의 "아직 처리 안 한 입력"을 행으로 남겨 서버가 죽어도 잃지 않는다.
- payload: 현재 메시지 원문·직전 1~2턴·시각의 임시 사본(FastAPI는 public을 읽지 못한다). done이 되면 NULL.
- result: 게이트 판정·적용 결과·거부·보류·호출 기록. 보류 내용은 다음 조회·추출이 읽는다.
- status: registered / queued / running / retry / done / failed (전략 §2 상태 전이).
- (user_id, character_id, source_message_id)당 작업 하나. Spring이 같은 메시지를 다시 보내도(-119 타임아웃 재시도) 작업은 하나.
- 사건과의 외래키는 없다. 작업 하나가 사건 여럿을 만들거나 하나도 안 만들 수 있다.
- ix_memory_jobs_claim: 워커가 집을 작업(status, created_at) 조회용. ix_memory_jobs_scope: 같은 범위의 앞선 미완료 작업 확인용.
"""

from collections.abc import Sequence

import sqlalchemy as sa
from alembic import op
from sqlalchemy.dialects import postgresql

revision: str = "0005"
down_revision: str | None = "0004"
branch_labels: str | Sequence[str] | None = None
depends_on: str | Sequence[str] | None = None

SCHEMA = "ai"
JOB_STATUSES = ("registered", "queued", "running", "retry", "done", "failed")


def upgrade() -> None:
    op.create_table(
        "memory_jobs",
        sa.Column("id", sa.BigInteger(), primary_key=True, autoincrement=True),
        sa.Column("request_id", sa.Text(), nullable=True),
        sa.Column("user_id", sa.BigInteger(), nullable=False),
        sa.Column("character_id", sa.BigInteger(), nullable=False),
        sa.Column("source_message_id", sa.BigInteger(), nullable=False),
        sa.Column("payload", postgresql.JSONB(), nullable=True),
        sa.Column("result", postgresql.JSONB(), nullable=True),
        sa.Column("status", sa.Text(), nullable=False, server_default="registered"),
        sa.Column("attempts", sa.Integer(), nullable=False, server_default="0"),
        sa.Column("lease_until", sa.DateTime(timezone=True), nullable=True),
        sa.Column("next_retry_at", sa.DateTime(timezone=True), nullable=True),
        sa.Column("created_at", sa.DateTime(timezone=True), nullable=False, server_default=sa.func.now()),
        sa.Column("updated_at", sa.DateTime(timezone=True), nullable=False, server_default=sa.func.now()),
        sa.CheckConstraint(f"status IN {JOB_STATUSES}", name="ck_memory_jobs_status"),
        sa.UniqueConstraint("user_id", "character_id", "source_message_id", name="uq_memory_jobs_scope_message"),
        schema=SCHEMA,
    )
    op.create_index("ix_memory_jobs_claim", "memory_jobs", ["status", "created_at"], schema=SCHEMA)
    op.create_index("ix_memory_jobs_scope", "memory_jobs", ["user_id", "character_id", "source_message_id"], schema=SCHEMA)


def downgrade() -> None:
    op.drop_index("ix_memory_jobs_scope", table_name="memory_jobs", schema=SCHEMA)
    op.drop_index("ix_memory_jobs_claim", table_name="memory_jobs", schema=SCHEMA)
    op.drop_table("memory_jobs", schema=SCHEMA)
