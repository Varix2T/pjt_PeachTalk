"""서버 뼈대 확인 테스트. 실행: ai-service/ 에서 `pytest`"""

from fastapi.testclient import TestClient

from main import app

client = TestClient(app)


def test_health_returns_ok() -> None:
    response = client.get("/health")

    assert response.status_code == 200
    assert response.json()["status"] == "ok"


def test_each_module_router_is_connected() -> None:
    for module in ["memory", "persona", "guardrail"]:
        response = client.get(f"/{module}/ping")

        assert response.status_code == 200
        assert response.json() == {"module": module}


def test_unknown_route_uses_common_error_format() -> None:
    response = client.get("/does-not-exist")

    assert response.status_code == 404
    assert response.json() == {"code": "HTTP_404", "message": "Not Found"}
