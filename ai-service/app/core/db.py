"""PostgreSQL 연결.

- 엔진(Engine): DB와의 연결 통로. 서버당 하나를 만들어 재사용한다.
- 세션(Session): 요청 하나가 DB 작업을 묶어서 하는 단위. 요청이 끝나면 닫는다.

DATABASE_URL이 없으면 서버는 뜨되 DB 기능만 오류를 낸다.
"""

from collections.abc import Iterator
from functools import lru_cache

from sqlalchemy import Engine, create_engine, text
from sqlalchemy.exc import OperationalError
from sqlalchemy.orm import Session

from app.core.config import get_settings
from app.core.errors import AppError

settings = get_settings()


@lru_cache
def get_engine() -> Engine:
    if not settings.database_url:
        raise AppError(
            "DB_NOT_CONFIGURED",
            "DATABASE_URL이 설정되지 않았습니다. .env.example을 참고해 .env를 만드세요.",
            status_code=503,
        )
    # pool_pre_ping: 끊어진 연결을 쓰기 전에 확인해 자동으로 다시 연결한다.
    # connect_timeout: DB가 응답하지 않을 때 몇 초 만에 포기할지. 없으면 Windows에서 2분 넘게 멈춘다.
    return create_engine(
        settings.database_url,
        pool_pre_ping=True,
        connect_args={"connect_timeout": 3},
    )


def get_session() -> Iterator[Session]:
    """FastAPI 의존성. 라우터에서 `session: Session = Depends(get_session)`으로 받는다."""
    with Session(get_engine()) as session:
        yield session


def check_connection() -> dict[str, object]:
    """DB 연결·pgvector·ai 스키마 상태를 확인한다. /health/db에서 사용."""
    try:
        with get_engine().connect() as conn:
            version = conn.execute(text("SELECT version()")).scalar_one()
            pgvector = conn.execute(
                text("SELECT installed_version FROM pg_available_extensions WHERE name = 'vector'")
            ).scalar()
            ai_schema = conn.execute(
                text("SELECT 1 FROM information_schema.schemata WHERE schema_name = 'ai'")
            ).scalar()
    except OperationalError as exc:
        raise AppError(
            "DB_UNAVAILABLE",
            "DB에 연결할 수 없습니다. DB 실행 상태와 DATABASE_URL의 주소·포트를 확인하세요.",
            status_code=503,
        ) from exc

    return {
        "status": "ok",
        "postgres": str(version).split(",")[0],
        "pgvector": pgvector,  # 확장을 아직 활성화하지 않았으면 None
        "ai_schema": ai_schema is not None,
    }
