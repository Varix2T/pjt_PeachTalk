"""DB 연결 확인 API 테스트. 실제 DB 없이도 실행된다."""

import pytest
from fastapi.testclient import TestClient

from app.core import db
from main import app

client = TestClient(app)


@pytest.fixture(autouse=True)
def reset_engine_cache():
    """테스트마다 엔진을 새로 만들도록 캐시를 비운다."""
    db.get_engine.cache_clear()
    yield
    db.get_engine.cache_clear()


def test_health_db_without_database_url(monkeypatch: pytest.MonkeyPatch) -> None:
    monkeypatch.setattr(db.settings, "database_url", None)

    response = client.get("/health/db")

    assert response.status_code == 503
    assert response.json()["code"] == "DB_NOT_CONFIGURED"


def test_health_db_when_database_is_down(monkeypatch: pytest.MonkeyPatch) -> None:
    # 포트 1은 아무도 듣지 않으므로 연결이 바로 거부된다.
    monkeypatch.setattr(db.settings, "database_url", "postgresql+psycopg://x:x@127.0.0.1:1/x")

    response = client.get("/health/db")

    assert response.status_code == 503
    assert response.json()["code"] == "DB_UNAVAILABLE"
