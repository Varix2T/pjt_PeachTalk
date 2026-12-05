"""기억 추출용 LLM 연결 (S15P31C109-79). 담당: 윤성용

게이트(예/아니오)와 본 추출(JSON)에 쓰는 모델 호출이다. 통신은 새로 만들지 않고 페르소나의 공통 GMS 클라이언트
(app/persona/gms.py GmsReplyGenerator, anthropic_gms.py)를 그대로 쓴다. 이유: 모델·주소·프로토콜을 바꾸는 지점을
페르소나 설정 한 곳으로 유지하기 위해서다. 페르소나 모듈의 코드는 수정하지 않고 가져다 쓰기만 한다.

설정 (.env, 페르소나 GMS_* 설정 위에 얹는다. 비운 항목은 페르소나 값을 쓴다)
- MEMORY_GATE_MODEL / MEMORY_GATE_CHAT_URL / MEMORY_GATE_PROTOCOL        게이트용. 작은 모델 권장(짧은 입력 1회, 예/아니오)
- MEMORY_EXTRACT_MODEL / MEMORY_EXTRACT_CHAT_URL / MEMORY_EXTRACT_PROTOCOL  본 추출용
- MEMORY_LLM_TIMEOUT_SECONDS  비우면 GMS_TIMEOUT_SECONDS
GMS는 모델마다 문(주소)과 봉투(프로토콜)가 정해져 있다. Claude는 api.anthropic.com/v1/messages + anthropic,
gpt-5.6-luna는 api.openai.com/v1/chat/completions + openai. 모델만 바꾸고 주소·프로토콜을 안 바꾸면 호출이 실패한다.
키는 GMS_API_KEY 하나를 같이 쓴다.

실패 처리: 호출이 실패하면 MemoryLlmError로 분류(timeout / not_configured / http_<코드> / network / response:<이유>)만 남기고
키·원문은 담지 않는다. 재시도는 호출자(워커)의 몫이다.
"""

from __future__ import annotations

import time
from functools import lru_cache
from typing import Protocol

import httpx
from pydantic import BaseModel, ConfigDict, Field

from app.persona.anthropic_gms import AnthropicGmsReplyGenerator
from app.persona.gms import GmsReplyGenerator
from app.persona.gms_errors import GmsResponseError, ModelNotConfiguredError
from app.persona.runtime import PersonaRuntime


class LlmReply(BaseModel):
    """호출 한 번의 결과. 토큰 수는 공급자가 안 주면 None."""

    model_config = ConfigDict(extra="forbid")

    text: str
    model: str | None = None
    prompt_tokens: int | None = Field(default=None, ge=0)
    completion_tokens: int | None = Field(default=None, ge=0)
    elapsed_ms: int = Field(ge=0)


class MemoryLlmError(Exception):
    """모델 호출 실패. kind는 짧은 분류 문자열이고 보고(LlmCallUsage.error)에 그대로 적는다."""

    def __init__(self, kind: str, elapsed_ms: int, model: str | None) -> None:
        super().__init__(kind)
        self.kind = kind
        self.elapsed_ms = elapsed_ms
        self.model = model


class MemoryLlm(Protocol):
    """게이트·추출이 기대하는 모양. 테스트는 GMS 대신 가짜 구현을 끼운다."""

    model: str | None

    async def complete(self, messages: list[dict[str, str]]) -> LlmReply:
        """system/user/assistant 메시지 목록 → 완료된 답 문장. 실패하면 MemoryLlmError."""
        ...


class MemoryRuntime(PersonaRuntime):
    """페르소나 GMS 설정 + 기억 추출용 덮어쓰기. 비운 항목은 페르소나 값을 쓴다."""

    memory_gate_model: str | None = None
    memory_gate_chat_url: str | None = None
    memory_gate_protocol: str | None = None
    memory_extract_model: str | None = None
    memory_extract_chat_url: str | None = None
    memory_extract_protocol: str | None = None
    memory_llm_timeout_seconds: float | None = Field(default=None, gt=0, le=120)

    def _stage_runtime(self, model: str | None, chat_url: str | None, protocol: str | None) -> PersonaRuntime:
        update: dict[str, object] = {
            "gms_model": model or self.gms_model,
            "gms_chat_url": chat_url or self.gms_chat_url,
            "gms_protocol": protocol or self.gms_protocol,
        }
        if self.memory_llm_timeout_seconds is not None:
            update["gms_timeout_seconds"] = self.memory_llm_timeout_seconds
        return self.model_copy(update=update)

    def gate_runtime(self) -> PersonaRuntime:
        return self._stage_runtime(self.memory_gate_model, self.memory_gate_chat_url, self.memory_gate_protocol)

    def extract_runtime(self) -> PersonaRuntime:
        return self._stage_runtime(self.memory_extract_model, self.memory_extract_chat_url, self.memory_extract_protocol)


class GmsMemoryLlm:
    """공통 GMS 클라이언트를 감싸 결과(LlmReply)와 실패 분류를 돌려준다."""

    def __init__(self, runtime: PersonaRuntime, *, transport: httpx.AsyncBaseTransport | None = None) -> None:
        self.model = runtime.gms_model
        generator_type = AnthropicGmsReplyGenerator if runtime.gms_protocol == "anthropic" else GmsReplyGenerator
        self._generator = generator_type(runtime, transport=transport)

    async def complete(self, messages: list[dict[str, str]]) -> LlmReply:
        started = time.perf_counter()
        try:
            async with self._generator.connection():
                result = await self._generator.generate_result(messages)
        except Exception as exc:  # 분류만 남기고 원문·키는 버린다
            raise MemoryLlmError(_classify(exc), _elapsed_ms(started), self.model) from exc
        return LlmReply(
            text=result.text,
            model=result.model or self.model,
            prompt_tokens=result.prompt_tokens,
            completion_tokens=result.completion_tokens,
            elapsed_ms=_elapsed_ms(started),
        )


def _elapsed_ms(started: float) -> int:
    return max(0, int((time.perf_counter() - started) * 1000))


def _classify(exc: Exception) -> str:
    if isinstance(exc, ModelNotConfiguredError):
        return "not_configured"
    if isinstance(exc, (TimeoutError, httpx.TimeoutException)):
        return "timeout"
    if isinstance(exc, httpx.HTTPStatusError):
        return f"http_{exc.response.status_code}"
    if isinstance(exc, httpx.HTTPError):
        return "network"
    if isinstance(exc, GmsResponseError):
        return f"response:{exc.reason}"
    return f"unexpected:{type(exc).__name__}"


@lru_cache
def get_memory_runtime() -> MemoryRuntime:
    return MemoryRuntime()


def get_gate_llm() -> GmsMemoryLlm:
    return GmsMemoryLlm(get_memory_runtime().gate_runtime())


def get_extract_llm() -> GmsMemoryLlm:
    return GmsMemoryLlm(get_memory_runtime().extract_runtime())
