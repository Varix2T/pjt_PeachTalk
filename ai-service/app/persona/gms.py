"""GMS Chat Completions/Responses 호출. 원문 진단은 명시적으로 켠 경우에만 보관한다."""
import asyncio
import json
import httpx
from contextlib import asynccontextmanager
from pydantic import BaseModel, ConfigDict, Field, StrictInt, StrictStr
from app.persona.runtime import PersonaRuntime
from app.persona.gms_errors import ModelNotConfiguredError, GmsResponseError, incomplete_error

class ModelResult(BaseModel):
    text: str
    model: str | None = None
    prompt_tokens: int | None = None
    completion_tokens: int | None = None

class _Message(BaseModel):
    content: StrictStr

class _Choice(BaseModel):
    message: _Message
    finish_reason: str | None = None

class _Usage(BaseModel):
    prompt_tokens: StrictInt | None = Field(default=None, ge=0)
    completion_tokens: StrictInt | None = Field(default=None, ge=0)

class _Completion(BaseModel):
    model_config = ConfigDict(extra="ignore")
    choices: list[_Choice] = Field(min_length=1)
    model: str | None = None
    usage: _Usage | None = None


from typing import Literal

class _ResponsePart(BaseModel):
    type: str
    text: StrictStr | None = None

class _ResponseItem(BaseModel):
    type: str
    role: str | None = None
    status: str | None = None
    content: list[_ResponsePart] = Field(default_factory=list)

class _ResponseUsage(BaseModel):
    input_tokens: StrictInt | None = Field(default=None, ge=0)
    output_tokens: StrictInt | None = Field(default=None, ge=0)

class _Response(BaseModel):
    status: Literal["completed"]
    model: str | None = None
    output: list[_ResponseItem]
    usage: _ResponseUsage | None = None

    def result(self) -> ModelResult:
        parts = []
        for item in self.output:
            if item.type == "reasoning":
                continue
            if item.type != "message" or item.role != "assistant" or item.status not in (None, "completed"):
                raise GmsResponseError("invalid_response")
            for part in item.content:
                if part.type == "refusal":
                    raise GmsResponseError("model_refusal")
                if part.type != "output_text" or not part.text:
                    raise GmsResponseError("invalid_response")
                parts.append(part.text)
        text = "\n".join(parts).strip()
        if not text:
            raise GmsResponseError("empty_reply")
        return ModelResult(text=text, model=self.model,
            prompt_tokens=self.usage.input_tokens if self.usage else None,
            completion_tokens=self.usage.output_tokens if self.usage else None)

class GmsReplyGenerator:
    def __init__(self, settings: PersonaRuntime, *, transport=None, client=None, response_schema: dict | None = None):
        self.settings = settings
        self.response_schema = response_schema
        self.transport = transport
        self._http_client = client
        # Temporary CLI diagnostics: no response bodies are retained for API calls.
        self.capture_diagnostics = False

    @asynccontextmanager
    async def connection(self):
        """Reuse a caller-owned pool or own a scoped connection pool."""
        if self._http_client is not None:
            yield self
            return
        async with httpx.AsyncClient(
                timeout=self.settings.gms_timeout_seconds,
                transport=self.transport, follow_redirects=False) as client:
            self._http_client = client
            try:
                yield self
            finally:
                self._http_client = None

    def _payload(self, messages):
        config = self.settings
        payload = {"model": config.gms_model, "stream": False}
        if config.gms_protocol == "responses":
            payload.update(input=messages, store=False)
            # 사용자 요청: 페르소나 토큰 절약 실험 옵션은 실행하지 않는다.
            # if config.gms_reasoning_effort is not None:
            #     payload["reasoning"] = {"effort": config.gms_reasoning_effort}
            # if config.gms_text_verbosity is not None:
            #     payload["text"] = {"verbosity": config.gms_text_verbosity}
            # if config.gms_max_output_tokens is not None:
            #     payload["max_output_tokens"] = config.gms_max_output_tokens
        else:
            payload["messages"] = messages
        if self.response_schema is not None:
            schema_format = {"name": "reply", "strict": True, "schema": self.response_schema}
            if config.gms_protocol == "responses":
                payload["text"] = {"format": {"type": "json_schema", **schema_format}}
            else:
                payload["response_format"] = {"type": "json_schema", "json_schema": schema_format}
        return payload

    async def generate_result(self, messages: list[dict[str, str]]) -> ModelResult:
        config = self.settings
        if not (config.gms_api_key and config.gms_api_key.get_secret_value().strip()
                and config.gms_chat_url and config.gms_model and config.gms_protocol in ("openai", "responses")):
            raise ModelNotConfiguredError
        diagnostic_raw = None
        diagnostic_stage = "send_or_wait_response"
        try:
            async with self.connection():
                response = await self._http_client.post(
                    config.gms_chat_url,
                    headers={"Authorization": "Bearer " + config.gms_api_key.get_secret_value()},
                    json=self._payload(messages),
                    timeout=config.gms_timeout_seconds,
                )
                diagnostic_raw = response.text if self.capture_diagnostics else None
                response.raise_for_status()
                diagnostic_stage = "parse_response"
                raw = response.json()
                if config.gms_protocol == "responses":
                    if isinstance(raw, dict) and raw.get("status") != "completed":
                        raise incomplete_error(raw)
                    return _Response.model_validate(raw).result()
                data = _Completion.model_validate(raw)
        except Exception as error:
            if self.capture_diagnostics:
                error.diagnostic_raw = diagnostic_raw
                error.diagnostic_stage = diagnostic_stage
            elif isinstance(error, httpx.TimeoutException):
                # Preserve the existing API timeout contract; CLI keeps the original exception.
                raise TimeoutError from None
            raise
        try:
            choice = data.choices[0]
            if choice.finish_reason not in (None, "stop", "end_turn"):
                raise GmsResponseError("output_limit" if choice.finish_reason == "length" else "incomplete_response")
            if not choice.message.content.strip():
                raise GmsResponseError("empty_reply")
            return ModelResult(
                text=choice.message.content.strip(), model=data.model,
                prompt_tokens=data.usage.prompt_tokens if data.usage else None,
                completion_tokens=data.usage.completion_tokens if data.usage else None,
            )
        except Exception as error:
            if self.capture_diagnostics:
                error.diagnostic_raw = diagnostic_raw
                error.diagnostic_stage = diagnostic_stage
            elif isinstance(error, httpx.TimeoutException):
                # Preserve the existing API timeout contract; CLI keeps the original exception.
                raise TimeoutError from None
            raise

    async def generate(self, messages: list[dict[str, str]]) -> str:
        return (await self.generate_result(messages)).text

    async def stream_result(self, messages: list[dict[str, str]], on_text) -> ModelResult:
        """Local CLI preview. Only a completed response may enter history."""
        config = self.settings
        if config.gms_protocol != "responses":
            raise ModelNotConfiguredError
        if not (config.gms_api_key and config.gms_chat_url and config.gms_model):
            raise ModelNotConfiguredError
        payload = self._payload(messages)
        payload["stream"] = True
        completed = None
        diagnostic_raw = None
        diagnostic_stage = "send_or_wait_response"
        try:
            async with asyncio.timeout(config.gms_timeout_seconds):
                async with self.connection():
                    async with self._http_client.stream(
                            "POST", config.gms_chat_url,
                            headers={"Authorization": "Bearer " + config.gms_api_key.get_secret_value()},
                            json=payload, timeout=config.gms_timeout_seconds) as response:
                        if response.is_error and self.capture_diagnostics:
                            await response.aread()
                            diagnostic_raw = response.text
                        response.raise_for_status()
                        diagnostic_stage = "receive_stream"
                        data_lines = []
                        async for line in response.aiter_lines():
                            if line.startswith("data:"):
                                data_lines.append(line[5:].lstrip())
                            elif not line and data_lines:
                                raw = "\n".join(data_lines)
                                data_lines = []
                                if raw == "[DONE]":
                                    continue
                                if self.capture_diagnostics:
                                    diagnostic_raw = raw
                                diagnostic_stage = "parse_stream_event"
                                event = json.loads(raw)
                                kind = event.get("type")
                                if kind == "response.output_text.delta":
                                    delta = event.get("delta")
                                    if not isinstance(delta, str):
                                        raise GmsResponseError("invalid_response")
                                    on_text(delta)
                                    diagnostic_stage = "receive_stream"
                                elif kind == "response.completed":
                                    completed = _Response.model_validate(event.get("response"))
                                elif kind == "response.incomplete":
                                    raise incomplete_error(event.get("response", {}))
                                elif kind in ("error", "response.failed"):
                                    raise GmsResponseError("stream_failed")
                        if data_lines:
                            raise GmsResponseError("stream_interrupted")
                if completed is None:
                    raise GmsResponseError("stream_interrupted")
                diagnostic_stage = "parse_completed_response"
                return completed.result()
        except Exception as error:
            if self.capture_diagnostics:
                error.diagnostic_raw = diagnostic_raw
                error.diagnostic_stage = diagnostic_stage
            elif isinstance(error, httpx.TimeoutException):
                # Preserve the existing API timeout contract; CLI keeps the original exception.
                raise TimeoutError from None
            raise
