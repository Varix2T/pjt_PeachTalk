"""기억 문장 임베딩 (S15P31C109-82). 담당: 윤성용

문장을 숫자 벡터로 바꿔 "뜻이 가까운가"를 거리로 잴 수 있게 한다. 의미 검색(service.search_similar)의 입력이다.

결정과 근거 (전략 문서 §6.1·§11)
- 모델: GMS의 OpenAI 호환 /embeddings, `text-embedding-3-small`(1,536차원). 2026-10-30 호출 확인.
  비교 대안: 로컬 한국어 임베딩 모델(서버 자원·운영 부담), 대형 임베딩 모델(비용 대비 이득 불명).
  LLM(답변 생성 모델)을 바꿔도 임베딩은 그대로 둔다. 바꾸면 저장된 벡터를 전부 다시 만들어야 하기 때문이다.
- 거리: 코사인 거리(pgvector `<=>`). 이 모델은 단위 길이 벡터를 돌려주므로 L2 거리와 순서가 같다.
- 호출 위치: 잠금 밖. 저장·변경 트랜잭션에 들어가기 전에 벡터를 만들어 둔다(service가 지킨다).
- 실패 처리: 임베딩이 안 되면 기억 자체는 저장하고 벡터만 비운다(embed_or_none). 기억을 잃는 것보다
  의미 검색에서 잠시 빠지는 쪽이 낫다. 비운 벡터를 채우는 백필은 후속.
  검색 쪽(질문 임베딩)은 비울 수 없으므로 503(MEMORY_EMBEDDING_UNAVAILABLE)으로 알린다.

- 장애 때 비용(-306, 2026-11-09): -265 실측에서 질문 임베딩은 중앙값 0.5초·최대 1.4초였다. GMS가 응답하지 않는 장애면
  채팅마다 시간 상한만큼 기다린 뒤에야 최근 언급순으로 내려가므로, 상한을 15초 → 5초로 낮추고 차단기(CircuitBreaker)를 둔다.
  연속 N회(기본 3) 실패하면 T초(기본 60) 동안 호출하지 않고 바로 EmbeddingError를 내서, 장애 중 채팅이 임베딩에 쓰는 시간을
  "처음 몇 번은 최대 5초, 그 뒤 60초마다 한 번 5초"로 묶는다. 대안으로 본 것: 재시도(장애 중 지연만 늘림), 비동기화(지연은
  같고 루프만 안 막힘. 전략 §12 후속). 차단기가 열린 동안 저장되는 기억은 벡터가 비므로 백필(후속)이 메운다.

설정(app/core/config.py): EMBEDDING_MODEL, EMBEDDING_URL(비우면 GMS_BASE_URL + /embeddings), EMBEDDING_TIMEOUT_SECONDS,
EMBEDDING_BREAKER_FAILURES, EMBEDDING_BREAKER_OPEN_SECONDS. 키는 GMS_API_KEY를 같이 쓴다. 키가 없으면 get_embedder()가 None을
돌려주고 서버는 임베딩 없이 뜬다.
"""

from __future__ import annotations

import logging
import threading
import time
from functools import lru_cache
from typing import Callable, Protocol

import httpx

from app.core.config import get_settings
from app.core.errors import AppError
from app.memory.models import EMBEDDING_DIMENSIONS

log = logging.getLogger(__name__)

DEFAULT_GMS_BASE_URL = "https://gms.ssafy.io/gmsapi/api.openai.com/v1"


class EmbeddingError(AppError):
    """임베딩을 만들지 못했다. 호출자가 비우고 넘어갈지(저장) 오류로 알릴지(검색) 정한다."""

    def __init__(self, message: str) -> None:
        super().__init__("MEMORY_EMBEDDING_UNAVAILABLE", message, status_code=503)


class Embedder(Protocol):
    """임베딩 제공자가 갖춰야 할 모양. 테스트는 GMS 대신 가짜 구현을 끼운다."""

    model: str

    def embed(self, texts: list[str]) -> list[list[float]]:
        """문장 목록 → 같은 순서의 벡터 목록. 각 벡터는 EMBEDDING_DIMENSIONS 길이."""
        ...


class CircuitBreaker:
    """연속 실패가 쌓이면 잠시 호출을 건너뛰는 차단기 (-306).

    상태 셋. 닫힘(정상 호출) → 연속 failures회 실패 → 열림(open_seconds 동안 allow()가 False) → 시간이 지나면 반열림
    (한 번 시도 허용) → 성공이면 닫힘, 실패면 다시 열림. 프로세스 하나에 인스턴스 하나를 공유한다(get_embedder가 캐시).
    clock은 테스트가 시간을 돌릴 수 있게 인자로 받는다(단조 시계).
    """

    def __init__(self, failures: int, open_seconds: float, clock: Callable[[], float] = time.monotonic) -> None:
        if failures < 1 or open_seconds <= 0:
            raise ValueError("failures는 1 이상, open_seconds는 0보다 커야 한다")
        self.failures = failures
        self.open_seconds = open_seconds
        self._clock = clock
        self._lock = threading.Lock()
        self._consecutive = 0
        self._opened_until: float | None = None  # None이면 닫힘

    @property
    def is_open(self) -> bool:
        with self._lock:
            return self._opened_until is not None and self._clock() < self._opened_until

    def allow(self) -> bool:
        """지금 호출해도 되는가. 열림 시간이 지났으면 한 번 허용한다(반열림). 결과는 record_success/record_failure로 알린다."""
        with self._lock:
            if self._opened_until is None:
                return True
            return self._clock() >= self._opened_until

    def remaining_seconds(self) -> float:
        with self._lock:
            if self._opened_until is None:
                return 0.0
            return max(0.0, self._opened_until - self._clock())

    def record_success(self) -> None:
        with self._lock:
            self._consecutive = 0
            self._opened_until = None

    def record_failure(self) -> None:
        with self._lock:
            self._consecutive += 1
            if self._opened_until is not None or self._consecutive >= self.failures:
                # 이미 열렸다가 반열림 시도가 실패했거나, 연속 실패가 문턱에 닿음 → (다시) 연다
                self._opened_until = self._clock() + self.open_seconds


class GmsEmbedder:
    """GMS(OpenAI 호환 /embeddings) 호출. 키는 로그·오류 메시지에 찍지 않는다. breaker를 주면 연속 실패 시 호출을 건너뛴다."""

    def __init__(
        self,
        api_key: str,
        url: str,
        model: str,
        timeout: float = 5.0,
        client: httpx.Client | None = None,
        breaker: CircuitBreaker | None = None,
    ) -> None:
        self.model = model
        self._api_key = api_key
        self._url = url
        self._timeout = timeout
        self._client = client or httpx.Client()
        self.breaker = breaker

    def embed(self, texts: list[str]) -> list[list[float]]:
        if not texts:
            return []
        cleaned = [text.strip() for text in texts]
        if any(not text for text in cleaned):
            raise ValueError("빈 문장은 임베딩할 수 없습니다.")
        if self.breaker is not None and not self.breaker.allow():
            raise EmbeddingError(
                f"임베딩 차단기 열림: 연속 {self.breaker.failures}회 실패해 {self.breaker.remaining_seconds():.0f}초 뒤에 다시 시도합니다."
            )
        try:
            vectors = self._call(cleaned)
        except EmbeddingError:
            if self.breaker is not None:
                self.breaker.record_failure()
            raise
        if self.breaker is not None:
            self.breaker.record_success()
        return vectors

    def _call(self, cleaned: list[str]) -> list[list[float]]:
        """HTTP 호출과 응답 검증. 실패는 전부 EmbeddingError(제공자 쪽 문제)로, 차단기가 세는 단위다."""
        try:
            response = self._client.post(
                self._url,
                headers={"Authorization": f"Bearer {self._api_key}"},
                json={"model": self.model, "input": cleaned},
                timeout=self._timeout,
            )
        except httpx.HTTPError as exc:
            raise EmbeddingError(f"임베딩 API에 연결하지 못했습니다: {type(exc).__name__}") from exc
        if response.status_code != 200:
            raise EmbeddingError(f"임베딩 API가 {response.status_code}로 답했습니다.")

        try:
            items = response.json()["data"]
            vectors = [item["embedding"] for item in sorted(items, key=lambda item: item["index"])]
        except (ValueError, KeyError, TypeError) as exc:
            raise EmbeddingError("임베딩 API 응답 형식이 예상과 다릅니다.") from exc
        if len(vectors) != len(cleaned) or any(len(vector) != EMBEDDING_DIMENSIONS for vector in vectors):
            raise EmbeddingError(
                f"임베딩 개수·차원이 맞지 않습니다. 기대: {len(cleaned)}개 × {EMBEDDING_DIMENSIONS}차원."
            )
        return [[float(x) for x in vector] for vector in vectors]


def embed_or_none(embedder: Embedder | None, text: str) -> list[float] | None:
    """저장 경로용. 임베딩이 없거나 실패하면 None. 기억은 벡터 없이도 저장한다."""
    if embedder is None:
        return None
    try:
        return embedder.embed([text])[0]
    except EmbeddingError as exc:
        log.warning("임베딩 실패. 기억은 벡터 없이 저장합니다: %s", exc.message)
        return None


@lru_cache
def get_embedder() -> GmsEmbedder | None:
    """설정으로 만든 임베딩 제공자. FastAPI 의존성으로 쓴다. 키가 없으면 None."""
    settings = get_settings()
    if settings.gms_api_key is None or not settings.gms_api_key.get_secret_value():
        log.warning("GMS_API_KEY가 없어 임베딩 없이 동작합니다. 의미 검색 결과는 비어 있게 됩니다.")
        return None
    base_url = (settings.gms_base_url or DEFAULT_GMS_BASE_URL).rstrip("/")
    breaker = None
    if settings.embedding_breaker_failures > 0:
        breaker = CircuitBreaker(settings.embedding_breaker_failures, settings.embedding_breaker_open_seconds)
    return GmsEmbedder(
        api_key=settings.gms_api_key.get_secret_value(),
        url=settings.embedding_url or f"{base_url}/embeddings",
        model=settings.embedding_model,
        timeout=settings.embedding_timeout_seconds,
        breaker=breaker,
    )
