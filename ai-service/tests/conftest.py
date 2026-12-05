"""여러 테스트 파일이 함께 쓰는 준비물(fixture).

db_session: 실제 개발 DB(.env의 DATABASE_URL)에 연결한 세션.
- 테스트 시작 시 트랜잭션을 열고, 끝나면 전부 되돌린다(rollback). 개발 DB에 흔적이 남지 않는다.
- 코드가 session.commit()을 불러도 저장점(savepoint)까지만 확정되고, 마지막 rollback으로 함께 사라진다.
- DB가 없거나 꺼져 있으면 실패가 아니라 건너뜀(skip)으로 표시한다.
- 테이블이 없으면(마이그레이션 미적용) 오류로 드러나게 둔다. `alembic upgrade head`가 필요하다는 뜻이다.
"""

from collections.abc import Iterator

import pytest
from sqlalchemy import create_engine
from sqlalchemy.exc import OperationalError
from sqlalchemy.orm import Session

from app.core.config import get_settings


@pytest.fixture
def allow_cli_guardrail(monkeypatch):
    """기존 페르소나 검사에는 모의 판정을 사용한다. 연결 경로는 별도 검사한다."""
    from app.guardrail.schemas import ModelVerdict

    class Client:
        def validate_configuration(self):
            pass

        def inspect(self, system_prompt, text, *, on_usage=None, on_timing=None):
            return ModelVerdict(blocked=False, reason=None)

        def close(self):
            pass

    monkeypatch.setattr("app.persona.gms_cli.get_guardrail_model_client", Client)


@pytest.fixture(autouse=True)
def no_real_embedder() -> Iterator[None]:
    """API 테스트가 .env의 GMS 키로 실제 임베딩(유료)을 부르지 않게 막는다. 임베딩은 test_memory_embedding.py에서 가짜로 검사한다."""
    from app.memory.embedding import get_embedder
    from main import app

    app.dependency_overrides[get_embedder] = lambda: None
    try:
        yield
    finally:
        app.dependency_overrides.pop(get_embedder, None)


@pytest.fixture
def db_session() -> Iterator[Session]:
    url = get_settings().database_url
    if not url:
        pytest.skip("DATABASE_URL이 없어 DB 테스트를 건너뜁니다.")

    engine = create_engine(url, connect_args={"connect_timeout": 3})
    try:
        connection = engine.connect()
    except OperationalError:
        engine.dispose()
        pytest.skip("DB에 연결할 수 없어 DB 테스트를 건너뜁니다. 개발 DB(compose.local.yaml)를 켜세요.")

    transaction = connection.begin()
    session = Session(bind=connection, join_transaction_mode="create_savepoint")
    try:
        yield session
    finally:
        session.close()
        transaction.rollback()
        connection.close()
        engine.dispose()
