"""Alembic 실행 환경.

- DB 주소는 .env의 DATABASE_URL을 쓴다. (alembic.ini의 sqlalchemy.url은 쓰지 않는다)
- 버전 기록 테이블(alembic_version)은 ai 스키마에 둔다.
- autogenerate는 ai 스키마만 비교한다. public 스키마는 Spring 쪽이 관리한다.
"""

from logging.config import fileConfig

from alembic import context
from sqlalchemy import create_engine, inspect, pool, text

from app.core.config import get_settings
from app.core.models import AI_SCHEMA, Base

# 모델 모듈을 import해야 Base.metadata에 테이블이 등록되어 autogenerate·check가 동작한다.
import app.memory.models  # noqa: F401

config = context.config

if config.config_file_name is not None:
    fileConfig(config.config_file_name)

target_metadata = Base.metadata


def get_url() -> str:
    url = get_settings().database_url
    if not url:
        raise RuntimeError("DATABASE_URL이 설정되지 않았습니다. .env.example을 참고해 .env를 만드세요.")
    return url


def include_object(obj, name, type_, reflected, compare_to) -> bool:
    """autogenerate 비교 대상을 ai 스키마의 테이블로 제한한다."""
    if type_ == "table":
        return obj.schema == AI_SCHEMA
    return True


def run_migrations_offline() -> None:
    """DB에 접속하지 않고 SQL만 출력하는 모드. `alembic upgrade head --sql`"""
    context.configure(
        url=get_url(),
        target_metadata=target_metadata,
        literal_binds=True,
        dialect_opts={"paramstyle": "named"},
        version_table_schema=AI_SCHEMA,
        include_schemas=True,
        include_object=include_object,
    )

    with context.begin_transaction():
        context.run_migrations()


def run_migrations_online() -> None:
    """DB에 접속해 실제로 적용하는 모드. 보통 이쪽이 실행된다."""
    engine = create_engine(get_url(), poolclass=pool.NullPool)

    with engine.connect() as connection:
        # 버전 기록 테이블을 ai 스키마에 만들려면 스키마가 먼저 있어야 한다.
        # PostgreSQL checks database CREATE privilege even with IF NOT EXISTS.
        # Existing production schema owners need no database-wide CREATE grant.
        if not inspect(connection).has_schema(AI_SCHEMA):
            connection.execute(text(f"CREATE SCHEMA IF NOT EXISTS {AI_SCHEMA}"))
        connection.commit()

        context.configure(
            connection=connection,
            target_metadata=target_metadata,
            version_table_schema=AI_SCHEMA,
            include_schemas=True,
            include_object=include_object,
        )

        with context.begin_transaction():
            context.run_migrations()


if context.is_offline_mode():
    run_migrations_offline()
else:
    run_migrations_online()
