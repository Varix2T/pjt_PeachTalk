"""GMS의 OpenAI 호환 Chat Completions 연결부. HTTPX 연결 풀을 공유한다.

공통 설정·의존성 변경 없이 기존 GMS 키/기본 주소를 재사용한다.
모델명·Chat Completions URL·타임아웃은 가드레일 전용 설정으로 받는다.
"""

import json
import ssl
from contextlib import closing
from threading import Lock
from time import perf_counter
from typing import Callable, Protocol
from urllib.parse import urlsplit

import httpx

from pydantic import Field, ValidationError
from pydantic_settings import BaseSettings, SettingsConfigDict

from app.core.config import Settings, get_settings
from app.core.errors import AppError
from app.guardrail.schemas import ModelVerdict
from app.guardrail.timing import RequestTiming, TimingCallback

_MAX_RESPONSE_BYTES = 65536


def _usage_metrics(raw: object) -> dict[str, int]:
    """모델이 제공한 토큰 수만 추린다. 누락된 값이나 GMS 잔여량을 추정하지 않는다."""
    if not isinstance(raw, dict):
        return {}
    metrics = {}
    for field in ("prompt_tokens", "completion_tokens", "total_tokens"):
        value = raw.get(field)
        if type(value) is int and value >= 0:
            metrics[field] = value
    for details, field in (
        ("completion_tokens_details", "reasoning_tokens"),
        ("prompt_tokens_details", "cached_tokens"),
    ):
        nested = raw.get(details)
        value = nested.get(field) if isinstance(nested, dict) else None
        if type(value) is int and value >= 0:
            metrics[field] = value
    return metrics


class GuardrailSettings(BaseSettings):
    model_config = SettingsConfigDict(
        env_prefix="GUARDRAIL_", env_file=".env", env_file_encoding="utf-8", extra="ignore"
    )

    model: str = Field(default="", repr=False)
    chat_completions_url: str = Field(default="", repr=False)
    timeout_sec: float = Field(default=15, gt=0, le=120, allow_inf_nan=False)


class ModelClient(Protocol):
    def inspect(
        self, system_prompt: str, text: str, *, on_timing: TimingCallback | None = None,
        on_usage: Callable[[dict[str, int]], None] | None = None,
    ) -> ModelVerdict: ...


def invalid_result() -> AppError:
    return AppError("GUARDRAIL_INVALID_RESULT", "검사 모델의 결과 형식이 올바르지 않습니다.", 502)


class GmsModelClient:
    def __init__(self, common: Settings, settings: GuardrailSettings, *, transport: httpx.BaseTransport | None = None) -> None:
        self._common = common
        self._settings = settings
        self._transport = transport
        self._http_client: httpx.Client | None = None
        self._client_lock = Lock()
        self.is_closed = False

    @property
    def model_name(self) -> str:
        return self._settings.model

    def _connection_pool(self) -> httpx.Client:
        with self._client_lock:
            if self.is_closed:
                raise AppError("GUARDRAIL_UPSTREAM_ERROR", "검사 모델 연결이 종료되었습니다.", 502)
            if self._http_client is None:
                self._http_client = httpx.Client(
                    transport=self._transport,
                    verify=ssl.create_default_context(),
                    timeout=self._settings.timeout_sec,
                    follow_redirects=False,
                    limits=httpx.Limits(max_connections=20, max_keepalive_connections=10, keepalive_expiry=120),
                )
            return self._http_client

    def close(self) -> None:
        with self._client_lock:
            if not self.is_closed:
                self.is_closed = True
                if self._http_client is not None:
                    self._http_client.close()

    def _request_url(self) -> str:
        settings = self._settings
        key = self._common.gms_api_key
        url = settings.chat_completions_url.strip()
        if not url and self._common.gms_base_url:
            # GMS_BASE_URL은 /chat/completions 직전까지의 API 기본 주소를 뜻한다.
            url = self._common.gms_base_url.rstrip("/") + "/chat/completions"
        try:
            parsed_url = urlsplit(url)
            valid_url = (
                parsed_url.scheme == "https" and parsed_url.hostname
                and not parsed_url.username and not parsed_url.password
                and not parsed_url.query and not parsed_url.fragment
            )
        except ValueError:
            valid_url = False
        if not key or not key.get_secret_value().strip() or not settings.model.strip() or not valid_url:
            raise AppError(
                "GUARDRAIL_NOT_CONFIGURED", "검사 모델의 키·HTTPS 주소·모델명을 설정해야 합니다.", 503
            )
        return url

    def validate_configuration(self) -> None:
        """모델 호출 없이 설정을 검사한다. CLI의 답변 생성 전에 사용한다."""
        self._request_url()

    def inspect(
        self, system_prompt: str, text: str, *,
        on_usage: Callable[[dict[str, int]], None] | None = None,
        on_timing: TimingCallback | None = None,
    ) -> ModelVerdict:
        """API와 CLI 모두 차단 여부·사유 JSON을 요청하고 같은 계약으로 검증한다."""
        url = self._request_url()
        settings = self._settings
        key = self._common.gms_api_key

        body = {
            "model": settings.model,
            "messages": [
                {"role": "system", "content": system_prompt},
                {"role": "user", "content": text},
            ],
            "response_format": {"type": "text"},
            "reasoning_effort": "none",
            "max_completion_tokens": 256,
            "stream": False,
        }
        # 요청별 인증·본문을 명시한다. 클라이언트의 쿠키나 대화 상태를 요청에 합치지 않는다.
        request = httpx.Request(
            "POST", url,
            content=json.dumps(body, ensure_ascii=False).encode("utf-8"),
            headers={
                "Authorization": f"Bearer {key.get_secret_value()}",
                "Content-Type": "application/json",
            },
            extensions={"timeout": httpx.Timeout(settings.timeout_sec).as_dict()},
        )
        timing = RequestTiming() if on_timing is not None else None
        if timing is not None:
            request.extensions["trace"] = timing.trace
        started = perf_counter()
        try:
            response = self._connection_pool().send(request, stream=True)
            with closing(response):
                response.raise_for_status()
                read_started = perf_counter()
                try:
                    data = bytearray()
                    for chunk in response.iter_bytes(chunk_size=8192):
                        data.extend(chunk)
                        if len(data) > _MAX_RESPONSE_BYTES:
                            raise invalid_result()
                finally:
                    if timing is not None:
                        timing.values["body_read_s"] = perf_counter() - read_started
        except httpx.HTTPStatusError as exc:
            raise AppError(
                "GUARDRAIL_UPSTREAM_ERROR",
                f"검사 모델 호출에 실패했습니다. (HTTP {exc.response.status_code})",
                502,
            ) from None
        except (httpx.TimeoutException, TimeoutError):
            raise AppError("GUARDRAIL_TIMEOUT", "검사 모델 응답 시간이 초과되었습니다.", 504) from None
        except (httpx.RequestError, httpx.InvalidURL, OSError, ValueError):
            raise AppError("GUARDRAIL_UPSTREAM_ERROR", "검사 모델 호출에 실패했습니다.", 502) from None
        finally:
            if timing is not None:
                timing.finish(perf_counter() - started)
                on_timing(timing.values)

        if len(data) > _MAX_RESPONSE_BYTES:
            raise invalid_result()
        try:
            envelope = json.loads(data)
            if not isinstance(envelope, dict):
                raise ValueError("invalid envelope")
            if on_usage is not None:
                on_usage(_usage_metrics(envelope.get("usage")))
            choices = envelope["choices"]
            if not isinstance(choices, list) or len(choices) != 1:
                raise ValueError("unexpected choice count")
            choice = choices[0]
            message = choice["message"]
            if not isinstance(message, dict):
                raise ValueError("invalid message")
            if choice["finish_reason"] != "stop" or message.get("refusal") or message.get("tool_calls"):
                raise ValueError("incomplete or refused")
            content = message["content"]
            if not isinstance(content, str):
                raise ValueError("missing verdict text")
            return ModelVerdict.model_validate_json(content)
        except (ValueError, TypeError, KeyError, IndexError):
            raise invalid_result() from None


_shared_client: GmsModelClient | None = None
_shared_client_lock = Lock()


def get_model_client() -> GmsModelClient:
    global _shared_client
    with _shared_client_lock:
        if _shared_client is None or _shared_client.is_closed:
            try:
                _shared_client = GmsModelClient(get_settings(), GuardrailSettings())
            except ValidationError:
                raise AppError("GUARDRAIL_NOT_CONFIGURED", "검사 모델 설정을 확인해야 합니다.", 503) from None
        return _shared_client


def close_model_client() -> None:
    global _shared_client
    with _shared_client_lock:
        if _shared_client is not None:
            _shared_client.close()
            _shared_client = None
