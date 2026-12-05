"""ai 스키마 준비와 pgvector 확장 활성화

Revision ID: 0001
Revises:
Create Date: 2026-10-19

"""

from collections.abc import Sequence

from alembic import op

revision: str = "0001"
down_revision: str | None = None
branch_labels: str | Sequence[str] | None = None
depends_on: str | Sequence[str] | None = None


def upgrade() -> None:
    # 스키마는 env.py가 먼저 만들지만, 이 파일만 봐도 의도가 보이도록 한 번 더 적는다.
    op.execute("CREATE SCHEMA IF NOT EXISTS ai")
    # 벡터 타입과 유사도 검색 연산자를 제공하는 확장. DB 단위로 한 번만 켜면 된다.
    op.execute("CREATE EXTENSION IF NOT EXISTS vector")


def downgrade() -> None:
    # 확장과 스키마는 다른 쪽에서도 쓸 수 있으므로 내리지 않는다.
    pass
