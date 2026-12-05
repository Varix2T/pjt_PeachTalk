import json

import httpx
import pytest
from fastapi import FastAPI
from fastapi.testclient import TestClient
from pydantic import BaseModel

from app.core.errors import AppError, register_error_handlers
from app.core.diagnostics import exception_chain, log_internal_failure
from app.tts.pipeline import TtsError


@pytest.mark.parametrize("code", ["GUARDRAIL_UPSTREAM_ERROR", "PERSONA_UPSTREAM_ERROR", "TTS_UNAVAILABLE", "MEMORY_JOB_UNAVAILABLE"])
def test_suppressed_cause_is_logged_without_secrets(code, caplog):
    app = FastAPI()
    register_error_handlers(app)
    secret = "PRIVATE_DIALOGUE_TOKEN"

    @app.get("/failure")
    def fail():
        request = httpx.Request("POST", "https://example.test/" + secret)
        try:
            raise httpx.HTTPStatusError(secret, request=request,
                response=httpx.Response(429, request=request, text=secret))
        except httpx.HTTPError:
            raise AppError(code, "safe message", 502) from None

    with TestClient(app) as client:
        response = client.get("/failure?token=" + secret)
    assert response.status_code == 502
    record = json.loads(next(r.message for r in caplog.records if r.name == "app.core.diagnostics"))
    assert record["route"] == "/failure"
    assert record["error_id"] == response.headers["X-AI-Error-ID"]
    assert record["causes"][1]["upstream_status"] == 429
    assert record["causes"][1]["type"] == "HTTPStatusError"
    assert secret not in caplog.text + response.text


def test_unexpected_failure_has_safe_response_and_log(caplog):
    app = FastAPI()
    register_error_handlers(app)

    @app.get("/unexpected")
    def fail():
        raise RuntimeError("PRIVATE_DATABASE_VALUE")

    with TestClient(app) as client:
        response = client.get("/unexpected")
    assert response.status_code == 500
    assert response.json()["code"] == "INTERNAL_ERROR"
    assert "RuntimeError" in caplog.text
    assert "PRIVATE_DATABASE_VALUE" not in caplog.text + response.text


def test_validation_does_not_log_request_body(caplog):
    app = FastAPI()
    register_error_handlers(app)

    class Body(BaseModel):
        count: int

    @app.post("/validation")
    def endpoint(body: Body):
        return body

    with TestClient(app) as client:
        response = client.post("/validation", json={"count": "PRIVATE_INPUT"})
    assert response.status_code == 422
    assert "X-AI-Error-ID" in response.headers
    assert "PRIVATE_INPUT" not in caplog.text


def test_tts_and_background_failure_metadata(caplog):
    error = TtsError("runpod", "upstream_failure", upstream_status=503)
    log_internal_failure("memory_job", error, job_id=42)
    record = json.loads(caplog.records[-1].message)
    assert record["job_id"] == 42
    assert record["causes"][0]["stage"] == "runpod"
    assert record["causes"][0]["upstream_status"] == 503
    assert record["causes"][0]["reason"] == "upstream_failure"


def test_exception_chain_is_bounded_and_unknown_reason_not_logged():
    error = ValueError("PRIVATE_INPUT")
    error.__context__ = error
    result = exception_chain(error)
    assert len(result) == 1
    assert "PRIVATE_INPUT" not in json.dumps(result)
