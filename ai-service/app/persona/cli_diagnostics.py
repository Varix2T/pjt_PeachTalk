"""Local CLI diagnostics only; never part of the Spring/FastAPI error contract."""
import json
import re
import traceback
import httpx
from pydantic import ValidationError
from app.core.errors import AppError
from app.persona.gms_errors import ModelNotConfiguredError
from app.persona.cli_errors import GmsResponseError, error_payload

_REASON_CODES = {
    "model_refusal": "CLI_MODEL_REFUSAL",
    "content_filter": "CLI_PROVIDER_CONTENT_FILTER",
    "output_limit": "CLI_OUTPUT_LIMIT",
    "incomplete_response": "CLI_RESPONSE_INCOMPLETE",
    "stream_failed": "CLI_STREAM_FAILED",
    "stream_interrupted": "CLI_STREAM_INTERRUPTED",
    "invalid_response": "CLI_RESPONSE_INVALID",
    "empty_reply": "CLI_EMPTY_REPLY",
}

def diagnostic_code(error, stage):
    if isinstance(error, GmsResponseError):
        return _REASON_CODES.get(error.reason, "CLI_RESPONSE_INVALID")
    if isinstance(error, ModelNotConfiguredError):
        return "CLI_CONFIG_ERROR"
    if isinstance(error, httpx.HTTPStatusError):
        status = error.response.status_code
        return {400: "CLI_REQUEST_REJECTED", 401: "CLI_AUTH_FAILED",
                403: "CLI_PERMISSION_DENIED", 404: "CLI_ENDPOINT_OR_MODEL_NOT_FOUND",
                429: "CLI_RATE_LIMITED"}.get(status,
                    "CLI_PROVIDER_SERVER_ERROR" if status >= 500 else "CLI_HTTP_ERROR")
    if isinstance(error, (TimeoutError, httpx.TimeoutException)):
        return "CLI_RESPONSE_TIMEOUT"
    if isinstance(error, (httpx.InvalidURL, httpx.UnsupportedProtocol)):
        return "CLI_CONFIG_ERROR"
    if isinstance(error, httpx.ConnectError):
        return "CLI_CONNECTION_FAILED"
    if isinstance(error, httpx.TransportError):
        return "CLI_TRANSPORT_ERROR"
    if isinstance(error, (json.JSONDecodeError, ValidationError)):
        return {"input": "CLI_INPUT_INVALID", "settings": "CLI_CONFIG_ERROR"}.get(stage, "CLI_RESPONSE_INVALID")
    if isinstance(error, AppError):
        return "CLI_APPLICATION_ERROR"
    if isinstance(error, KeyError) and stage == "input":
        return "CLI_CHARACTER_NOT_FOUND"
    return "CLI_UNEXPECTED_ERROR"

def redact(text, secrets=()):
    for secret in secrets:
        if secret:
            text = text.replace(secret, "[REDACTED]")
    text = re.sub(r"(?i)Bearer\s+[^\s\"'<>]+", "Bearer [REDACTED]", text)
    text = re.sub(r"""(?ix)(["']?(?:api[_-]?key|authorization|access[_-]?token|refresh[_-]?token|password|secret|gms_api_key|persona_internal_token)["']?\s*[:=]\s*)(["'])(.*?)\2""",
                  lambda m: m[1] + m[2] + "[REDACTED]" + m[2], text)
    text = re.sub(r"(?i)([?&](?:api_key|key|token|access_token)=)[^&\s\"']+", r"\1[REDACTED]", text)
    return text

def describe_diagnostic(error, *, stage, elapsed_ms, secrets=(), first_text_ms=None):
    payload = error_payload(error, stage=stage)
    code = diagnostic_code(error, stage)
    response = getattr(error, "response", None)
    raw = getattr(error, "diagnostic_raw", None)
    if raw is None and isinstance(response, httpx.Response) and response.is_stream_consumed:
        raw = response.text
    if raw is not None and not isinstance(raw, str):
        raw = json.dumps(raw, ensure_ascii=False, default=str)
    note = "공격 여부·로컬 방어 프롬프트 충돌 여부는 미판정입니다. 별도 판정 신호가 없습니다."
    if code == "CLI_MODEL_REFUSAL":
        note = "모델의 구조화된 거절 응답을 확인했습니다. 공격 탐지나 로컬 가드레일 차단으로 확정하지 않습니다."
    data = {
        "scope": "CLI_DEBUG_ONLY", "code": code, "message": payload["message"],
        "stage": getattr(error, "diagnostic_stage", stage), "elapsedMs": round(elapsed_ms),
        "firstTextMs": first_text_ms,
        "exceptionType": type(error).__name__, "originalError": str(error),
        "httpStatus": response.status_code if isinstance(response, httpx.Response) else None,
        "originalCode": payload["code"] if isinstance(error, AppError) else None,
        "rawResponse": raw,
        "traceback": "".join(traceback.format_exception(type(error), error, error.__traceback__)),
        "diagnosis": note,
    }
    if raw is None:
        data["rawResponseNote"] = "응답 본문을 받지 못했거나 진단용 원문이 없습니다."
    return json.dumps({key: redact(value, secrets) if isinstance(value, str) else value
                       for key, value in data.items()}, ensure_ascii=False, indent=2)
