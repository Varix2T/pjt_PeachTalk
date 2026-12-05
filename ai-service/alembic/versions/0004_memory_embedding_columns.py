"""memory_versions에 임베딩 열 추가 (S15P31C109-82)

Revision ID: 0004
Revises: 0003
Create Date: 2026-10-30

설계 기준: docs/memory-strategy.md §6.1·§11, 열 정의는 docs/memory-schema.md 2절.

- embedding: vector(1536). content의 의미 검색용. GMS `text-embedding-3-small`(1,536차원) 기준.
  2026-10-30 확인: GMS OpenAI 호환 /embeddings가 이 모델을 제공하고 1,536차원·단위 길이(norm≈1) 벡터를 돌려준다.
- embedding_model: 임베딩을 만든 모델 이름. 모델을 바꾸면 옛 벡터와 새 벡터는 비교할 수 없으므로 구분이 필요하다.
- 둘은 함께 있거나 함께 비어 있다(CHECK). 삭제(-147)되면 content·evidence와 같이 둘 다 비운다.
- 인덱스는 만들지 않는다. 사용자×캐릭터당 기억은 수십~수백 건이라 정확 계산(순차 비교)으로 충분하고,
  근사 인덱스(HNSW·IVFFlat)는 -82 범위 밖이다. 열 크기를 바꾸려면(모델 교체) 새 마이그레이션이 필요하다.
- 기존 행의 embedding은 NULL로 남는다. 의미 검색은 NULL인 행을 건너뛴다. 채워 넣는 작업(백필)은 후속.
"""

from collections.abc import Sequence

import sqlalchemy as sa
from alembic import op
from pgvector.sqlalchemy import Vector

revision: str = "0004"
down_revision: str | None = "0003"
branch_labels: str | Sequence[str] | None = None
depends_on: str | Sequence[str] | None = None

SCHEMA = "ai"
# app/memory/models.py의 EMBEDDING_DIMENSIONS와 같아야 한다. 마이그레이션은 앱 코드를 읽지 않으므로 여기 고정한다.
EMBEDDING_DIMENSIONS = 1536


def upgrade() -> None:
    op.add_column(
        "memory_versions",
        sa.Column("embedding", Vector(EMBEDDING_DIMENSIONS), nullable=True),
        schema=SCHEMA,
    )
    op.add_column(
        "memory_versions",
        sa.Column("embedding_model", sa.Text(), nullable=True),
        schema=SCHEMA,
    )
    # 벡터만 있고 모델 이름이 없거나, 그 반대인 행을 막는다.
    op.create_check_constraint(
        "ck_memory_versions_embedding_pair",
        "memory_versions",
        "(embedding IS NULL) = (embedding_model IS NULL)",
        schema=SCHEMA,
    )


def downgrade() -> None:
    op.drop_constraint(
        "ck_memory_versions_embedding_pair", "memory_versions", schema=SCHEMA, type_="check"
    )
    op.drop_column("memory_versions", "embedding_model", schema=SCHEMA)
    op.drop_column("memory_versions", "embedding", schema=SCHEMA)
