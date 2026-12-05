"""CLI-only Anthropic Messages adapter through the user-provided GMS endpoint."""
import httpx
from typing import Literal
from pydantic import BaseModel, Field, StrictInt, StrictStr
from app.persona.gms import GmsReplyGenerator, ModelResult
from app.persona.gms_errors import GmsResponseError, ModelNotConfiguredError

class _Part(BaseModel):
    type: Literal["text"]
    text: StrictStr

class _Usage(BaseModel):
    input_tokens: StrictInt = Field(ge=0)
    output_tokens: StrictInt = Field(ge=0)

class _Reply(BaseModel):
    type: Literal["message"]
    role: Literal["assistant"]
    model: StrictStr
    content: list[_Part]
    stop_reason: StrictStr
    usage: _Usage

class AnthropicGmsReplyGenerator(GmsReplyGenerator):
    def _payload(self, messages):
        system = []
        dialogue = []
        event = False
        for message in messages:
            role, content = message["role"], message["content"]
            if role in ("system", "developer"):
                system.append(content)
                event = event or role == "developer"
            elif role in ("user", "assistant"):
                dialogue.append({"role": role, "content": content})
            else:
                raise GmsResponseError("invalid_response")
        if event:
            # Transport-only trigger for opening/idle. Never stored as a real user turn.
            dialogue.append({"role": "user", "content": "[CLI 자동 발화 요청] 시스템에 전달된 현재 이벤트 지침에 따라 먼저 말을 건네 주세요."})
        if not dialogue or dialogue[-1]["role"] != "user":
            raise GmsResponseError("invalid_response")
        payload = {"model": self.settings.gms_model, "max_tokens": self.settings.gms_max_output_tokens or 1024,
                   "stream": False, "messages": dialogue}
        if system:
            payload["system"] = "\n\n".join(system)
        return payload

    async def generate_result(self, messages) -> ModelResult:
        config = self.settings
        if not (config.gms_protocol == "anthropic" and config.gms_api_key
                and config.gms_api_key.get_secret_value().strip() and config.gms_chat_url and config.gms_model):
            raise ModelNotConfiguredError
        raw_body = None
        stage = "send_or_wait_response"
        try:
            async with self.connection():
                response = await self._http_client.post(config.gms_chat_url,
                    headers={"Content-Type": "application/json", "x-api-key": config.gms_api_key.get_secret_value(),
                             "anthropic-version": "2023-06-01"},
                    json=self._payload(messages), timeout=config.gms_timeout_seconds)
                raw_body = response.text if self.capture_diagnostics else None
                response.raise_for_status()
                stage = "parse_response"
                data = _Reply.model_validate(response.json())
                if data.stop_reason not in ("end_turn", "stop_sequence"):
                    raise GmsResponseError("output_limit" if data.stop_reason == "max_tokens" else "incomplete_response")
                text = "".join(part.text for part in data.content).strip()
                if not text:
                    raise GmsResponseError("empty_reply")
                return ModelResult(text=text, model=data.model, prompt_tokens=data.usage.input_tokens,
                                   completion_tokens=data.usage.output_tokens)
        except Exception as error:
            if self.capture_diagnostics:
                error.diagnostic_raw = raw_body
                error.diagnostic_stage = stage
            elif isinstance(error, httpx.TimeoutException):
                raise TimeoutError from None
            raise
