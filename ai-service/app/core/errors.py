"""공통 오류 응답 형식.

모든 오류는 다음 모양으로 응답한다. Spring 쪽 API 명세(오양호 Notion 가이드)와 같은 모양이다.
(2026-10-20 변경, S15P31C109-105. 이전에는 {"error": {...}}로 한 번 감쌌다.)

    {"code": "MEMORY_NOT_FOUND", "message": "기억을 찾을 수 없습니다."}

각 모듈은 AppError를 던지기만 하면 되고, 응답 변환은 register_error_handlers가 맡는다.
"""

from fastapi import FastAPI, Request
from fastapi.exceptions import RequestValidationError
from fastapi.responses import JSONResponse
from starlette.exceptions import HTTPException as StarletteHTTPException
from app.core.diagnostics import DiagnosticMiddleware, log_api_failure


class AppError(Exception):
    """모듈에서 발생시키는 업무 오류.

    code: 대문자 스네이크 케이스. 모듈 접두사를 붙인다. 예: MEMORY_NOT_FOUND
    message: 사용자·호출자에게 보여 줄 설명
    status_code: HTTP 상태 코드. 기본 400
    """

    def __init__(self, code: str, message: str, status_code: int = 400) -> None:
        super().__init__(message)
        self.code = code
        self.message = message
        self.status_code = status_code


def error_response(status_code: int, code: str, message: str) -> JSONResponse:
    return JSONResponse(
        status_code=status_code,
        content={"code": code, "message": message},
    )


def register_error_handlers(app: FastAPI) -> None:
    """앱에 오류 변환 규칙을 등록한다. main.py에서 한 번 호출한다."""

    app.add_middleware(DiagnosticMiddleware)

    @app.exception_handler(AppError)
    async def handle_app_error(request: Request, exc: AppError) -> JSONResponse:
        error_id = log_api_failure(request, exc, exc.code, exc.status_code)
        response = error_response(exc.status_code, exc.code, exc.message)
        response.headers["X-AI-Error-ID"] = error_id
        return response

    @app.exception_handler(RequestValidationError)
    async def handle_validation_error(request: Request, exc: RequestValidationError) -> JSONResponse:
        # 요청 본문·쿼리 형식이 틀린 경우. 어느 필드가 문제인지 첫 항목만 간단히 알린다.
        first = exc.errors()[0] if exc.errors() else {}
        location = ".".join(str(part) for part in first.get("loc", []))
        detail = first.get("msg", "요청 형식이 올바르지 않습니다.")
        message = f"{location}: {detail}" if location else detail
        error_id = log_api_failure(request, exc, "VALIDATION_ERROR", 422)
        response = error_response(422, "VALIDATION_ERROR", message)
        response.headers["X-AI-Error-ID"] = error_id
        return response

    @app.exception_handler(StarletteHTTPException)
    async def handle_http_error(_: Request, exc: StarletteHTTPException) -> JSONResponse:
        # 없는 주소(404), 허용되지 않은 방식(405) 등 프레임워크가 내는 오류
        return error_response(exc.status_code, f"HTTP_{exc.status_code}", str(exc.detail))
