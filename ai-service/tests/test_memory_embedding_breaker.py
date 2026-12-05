"""임베딩 시간 상한·차단기 테스트 (S15P31C109-306). GMS·DB 없이 가짜 HTTP와 가짜 시계로 돈다."""

from __future__ import annotations

import httpx
import pytest

from app.core.config import Settings
from app.memory import context
from app.memory.embedding import CircuitBreaker, EmbeddingError, GmsEmbedder, embed_or_none
from app.memory.models import EMBEDDING_DIMENSIONS
from app.memory.schemas import ContextRequest


class _Clock:
    def __init__(self) -> None:
        self.now = 1000.0

    def __call__(self) -> float:
        return self.now


# --- 차단기 순수 동작 -----------------------------------------------------------------------


def test_breaker_opens_after_consecutive_failures_and_half_opens_later() -> None:
    clock = _Clock()
    breaker = CircuitBreaker(failures=3, open_seconds=60, clock=clock)

    breaker.record_failure()
    breaker.record_failure()
    assert breaker.allow() and not breaker.is_open  # 2회까지는 닫힘
    breaker.record_failure()
    assert breaker.is_open and not breaker.allow() and breaker.remaining_seconds() == 60

    clock.now += 59
    assert not breaker.allow()
    clock.now += 1
    assert breaker.allow() and breaker.remaining_seconds() == 0  # 반열림: 한 번 시도 허용

    breaker.record_failure()  # 반열림 시도 실패 → 다시 60초
    assert not breaker.allow() and breaker.remaining_seconds() == 60

    clock.now += 60
    assert breaker.allow()
    breaker.record_success()  # 반열림 시도 성공 → 닫힘, 연속 실패 0부터
    assert breaker.allow() and not breaker.is_open
    breaker.record_failure()
    breaker.record_failure()
    assert breaker.allow()


def test_breaker_success_resets_consecutive_count() -> None:
    breaker = CircuitBreaker(failures=3, open_seconds=60, clock=_Clock())
    breaker.record_failure()
    breaker.record_failure()
    breaker.record_success()
    breaker.record_failure()
    breaker.record_failure()
    assert breaker.allow()  # 성공 사이에 끼면 연속이 아니다


def test_breaker_rejects_bad_settings() -> None:
    with pytest.raises(ValueError):
        CircuitBreaker(failures=0, open_seconds=60)
    with pytest.raises(ValueError):
        CircuitBreaker(failures=3, open_seconds=0)


# --- GmsEmbedder와 결합 -----------------------------------------------------------------------


def _ok_response(request: httpx.Request) -> httpx.Response:
    import json

    n = len(json.loads(request.read())["input"])
    return httpx.Response(200, json={"data": [{"index": i, "embedding": [0.0] * EMBEDDING_DIMENSIONS} for i in range(n)]})


def _embedder(handler, breaker: CircuitBreaker | None) -> tuple[GmsEmbedder, dict]:
    calls = {"n": 0}

    def counting(request: httpx.Request) -> httpx.Response:
        calls["n"] += 1
        return handler(request)

    client = httpx.Client(transport=httpx.MockTransport(counting))
    return GmsEmbedder(api_key="k", url="https://gms.test/v1/embeddings", model="m", client=client, breaker=breaker), calls


def test_embedder_skips_http_while_open_and_probes_after_open_seconds() -> None:
    clock = _Clock()
    breaker = CircuitBreaker(failures=3, open_seconds=60, clock=clock)
    state = {"down": True}

    def handler(request: httpx.Request) -> httpx.Response:
        if state["down"]:
            raise httpx.ConnectTimeout("timed out")
        return _ok_response(request)

    embedder, calls = _embedder(handler, breaker)

    for _ in range(3):
        with pytest.raises(EmbeddingError):
            embedder.embed(["문장"])
    assert calls["n"] == 3 and breaker.is_open

    with pytest.raises(EmbeddingError) as exc:
        embedder.embed(["문장"])
    assert calls["n"] == 3  # 열린 동안은 HTTP를 부르지 않는다
    assert "차단기 열림" in exc.value.message and "60초" in exc.value.message

    clock.now += 60
    state["down"] = False
    assert len(embedder.embed(["문장"])[0]) == EMBEDDING_DIMENSIONS  # 반열림 시도 성공 → 닫힘
    assert calls["n"] == 4 and not breaker.is_open
    embedder.embed(["문장"])
    assert calls["n"] == 5


def test_embedder_counts_bad_status_and_bad_shape_as_failures() -> None:
    breaker = CircuitBreaker(failures=2, open_seconds=60, clock=_Clock())
    responses = iter([
        httpx.Response(500, text="boom"),
        httpx.Response(200, json={"data": [{"index": 0, "embedding": [0.0, 0.0]}]}),  # 차원 틀림
    ])
    embedder, calls = _embedder(lambda request: next(responses), breaker)
    for _ in range(2):
        with pytest.raises(EmbeddingError):
            embedder.embed(["문장"])
    assert breaker.is_open and calls["n"] == 2


def test_blank_text_is_not_a_breaker_failure() -> None:
    breaker = CircuitBreaker(failures=1, open_seconds=60, clock=_Clock())
    embedder, calls = _embedder(_ok_response, breaker)
    with pytest.raises(ValueError):
        embedder.embed(["   "])
    assert not breaker.is_open and calls["n"] == 0


def test_embedder_without_breaker_keeps_old_behavior() -> None:
    embedder, calls = _embedder(lambda request: (_ for _ in ()).throw(httpx.ConnectError("x")), None)
    for _ in range(5):
        with pytest.raises(EmbeddingError):
            embedder.embed(["문장"])
    assert calls["n"] == 5


def test_embed_or_none_returns_none_fast_while_open() -> None:
    breaker = CircuitBreaker(failures=1, open_seconds=60, clock=_Clock())
    embedder, calls = _embedder(lambda request: (_ for _ in ()).throw(httpx.ConnectError("x")), breaker)
    assert embed_or_none(embedder, "문장") is None
    assert embed_or_none(embedder, "문장") is None
    assert calls["n"] == 1  # 두 번째는 차단기가 막아 HTTP 없이 None


# --- 조회 쪽 fallback 사유 기록 ------------------------------------------------------------


class _RaisingEmbedder:
    model = "m"

    def embed(self, texts):
        raise EmbeddingError("임베딩 차단기 열림: 연속 3회 실패해 42초 뒤에 다시 시도합니다.")


def test_context_fallback_records_reason_in_trace() -> None:
    trace: dict = {}
    request = ContextRequest(user_id=1, character_id=1, query="면접 언제였지?")
    result = context.collect_beyond_shortcut(None, _RaisingEmbedder(), request, [], trace)  # 임베딩이 먼저 실패해 DB를 안 건드린다
    assert result == [] and trace["path"] == "fallback"
    assert trace["fallback_reason"].startswith("임베딩 차단기 열림")


# --- 설정 기본값 ----------------------------------------------------------------------------


def test_default_settings_are_five_seconds_and_breaker_on(monkeypatch: pytest.MonkeyPatch) -> None:
    for key in ("EMBEDDING_TIMEOUT_SECONDS", "EMBEDDING_BREAKER_FAILURES", "EMBEDDING_BREAKER_OPEN_SECONDS"):
        monkeypatch.delenv(key, raising=False)
    settings = Settings(_env_file=None)
    assert settings.embedding_timeout_seconds == 5.0
    assert settings.embedding_breaker_failures == 3 and settings.embedding_breaker_open_seconds == 60.0
