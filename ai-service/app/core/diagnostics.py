"""원문 없이 예외 연결과 코드 위치를 기록하는 서버 진단."""
import json
import logging
from uuid import uuid4

import httpx
from starlette.requests import Request
from starlette.responses import JSONResponse

logger = logging.getLogger(__name__)
SAFE_REASONS = frozenset({
    "invalid_response", "model_refusal", "empty_reply", "output_limit",
    "incomplete_response", "content_filter", "incomplete_chat_envelope",
    "invalid_chat_envelope", "ambiguous_chat_envelope", "nested_chat_envelope",
    "timeout", "unavailable", "not_configured", "authentication_failed",
    "voice_not_configured", "upstream_failure", "invalid_audio", "invalid_request",
    "invalid envelope", "unexpected choice count", "invalid message",
    "incomplete or refused", "missing verdict text", "proactive message required",
})


def exception_chain(error):
    result, seen = [], set()
    while error is not None and id(error) not in seen and len(result) < 8:
        seen.add(id(error))
        reason = getattr(error, "reason", None)
        if reason is None:
            reason = getattr(error, "code", None)
        if reason is None and type(error) is ValueError and error.args:
            reason = error.args[0]
        item = {"type": type(error).__name__, "frames": []}
        if isinstance(reason, str) and reason in SAFE_REASONS:
            item["reason"] = reason
        if isinstance(error, httpx.HTTPStatusError):
            item["upstream_status"] = error.response.status_code
        if type(getattr(error, "upstream_status", None)) is int:
            item["upstream_status"] = error.upstream_status
        if type(error).__name__ == "TtsError" and getattr(error, "stage", None) in {"gms", "runpod", "input", "config"}:
            item["stage"] = error.stage
        tb = error.__traceback__
        while tb:
            module = tb.tb_frame.f_globals.get("__name__", "")
            if module.startswith("app."):
                item["frames"].append({"module": module, "function": tb.tb_frame.f_code.co_name, "line": tb.tb_lineno})
            tb = tb.tb_next
        item["frames"] = item["frames"][-8:]
        result.append(item)
        # `raise ... from None`も元の例外はcontextに残る。値・本文・localsは記録しない。
        error = error.__cause__ if error.__cause__ is not None else error.__context__
    return result


def log_api_failure(request, error, code, status):
    error_id = uuid4().hex
    route = request.scope.get("route")
    logger.warning(json.dumps({
        "event": "ai_api_failure", "error_id": error_id,
        "route": getattr(route, "path", None), "status": status,
        "error_code": code, "causes": exception_chain(error),
    }, ensure_ascii=False))
    return error_id


def log_internal_failure(stage, error, *, job_id=None):
    logger.warning(json.dumps({"event": "ai_internal_failure", "stage": stage,
                               "job_id": job_id, "causes": exception_chain(error)}, ensure_ascii=False))


class DiagnosticMiddleware:
    """미처리 예외를 원문 없는 500으로 변환한다. 정상 응답과 취소는 그대로 둔다."""
    def __init__(self, app):
        self.app = app

    async def __call__(self, scope, receive, send):
        if scope["type"] != "http":
            return await self.app(scope, receive, send)
        started = False

        async def tracked_send(message):
            nonlocal started
            if message["type"] == "http.response.start":
                started = True
            await send(message)

        try:
            await self.app(scope, receive, tracked_send)
        except Exception as error:
            error_id = log_api_failure(Request(scope), error, "INTERNAL_ERROR", 500)
            if started:
                raise
            response = JSONResponse(status_code=500,
                content={"code": "INTERNAL_ERROR", "message": "요청 처리 중 오류가 발생했습니다."},
                headers={"X-AI-Error-ID": error_id})
            await response(scope, receive, send)
