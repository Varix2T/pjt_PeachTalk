"""Safe diagnostics in the existing {code, message} shape."""
import json
import httpx
from pydantic import ValidationError
from app.core.errors import AppError
from app.persona.gms_errors import ModelNotConfiguredError, GmsResponseError, incomplete_error

_MESSAGES = {
    "model_refusal": "모델이 답변을 거절했습니다. 로컬 가드레일 차단 판정과는 다릅니다.",
    "output_limit": "출력 토큰 한도에 도달해 답변이 잘렸습니다.",
    "content_filter": "공급자의 콘텐츠 필터로 답변을 완료하지 못했습니다.",
    "incomplete_response": "모델 답변이 완료되지 않았습니다.",
    "stream_failed": "GMS 스트리밍 중 오류가 발생했습니다.",
    "stream_interrupted": "완료 이벤트 전에 연결이 끝났습니다.",
    "invalid_response": "GMS 응답 형식이 예상과 다릅니다.",
    "empty_reply": "모델이 빈 답변을 반환했습니다.",
}

def error_payload(error: Exception, *, stage: str) -> dict[str, str]:
    if isinstance(error, AppError):
        return {"code": error.code, "message": error.message}
    if isinstance(error, GmsResponseError):
        return {"code": "HTTP_502", "message": _MESSAGES.get(error.reason, _MESSAGES["invalid_response"])}
    if isinstance(error, ModelNotConfiguredError):
        return {"code": "HTTP_503", "message": "키·전체 호출 URL·모델·프로토콜 설정을 확인하세요."}
    if isinstance(error, (TimeoutError, httpx.TimeoutException)):
        return {"code": "HTTP_504", "message": "GMS 응답 대기 시간이 초과되었습니다. 잠시 후 다시 보내세요."}
    if isinstance(error, httpx.HTTPStatusError):
        status = error.response.status_code
        detail = {
            400: "요청 옵션·모델 ID·호출 형식이 지원되는지 확인하세요.",
            401: "GMS API 키가 유효하지 않거나 인증되지 않았습니다.",
            403: "이 키로 해당 모델을 사용할 권한이 없습니다.",
            404: "호출 주소 또는 모델 ID를 확인하세요.",
            429: "호출 횟수·토큰 한도 또는 사용량 제한에 걸렸습니다.",
        }.get(status, "GMS 서버 오류입니다." if status >= 500 else "GMS가 요청을 거부했습니다.")
        return {"code": f"HTTP_{status}", "message": "GMS 요청 오류: " + detail}
    if isinstance(error, (httpx.InvalidURL, httpx.UnsupportedProtocol)):
        return {"code": "HTTP_503", "message": "호출 URL에는 curl 명령이 아닌 https 주소만 입력하세요."}
    if isinstance(error, httpx.ConnectError):
        return {"code": "HTTP_502", "message": "GMS에 연결하지 못했습니다. 네트워크·주소를 확인하세요."}
    if isinstance(error, httpx.TransportError):
        return {"code": "HTTP_502", "message": "GMS 응답을 받는 중 연결이 중단되었습니다."}
    if isinstance(error, json.JSONDecodeError):
        return {"code": "HTTP_502", "message": "GMS 응답이 올바른 JSON이 아닙니다."}
    if isinstance(error, ValidationError):
        if stage == "input":
            return {"code": "VALIDATION_ERROR", "message": "입력 형식 또는 길이를 확인하세요."}
        if stage == "settings":
            return {"code": "HTTP_503", "message": ".env의 숫자·프로토콜·옵션 값을 확인하세요."}
        return {"code": "HTTP_502", "message": "모델 응답이 계약 형식과 다릅니다."}
    if isinstance(error, KeyError) and stage == "input":
        return {"code": "HTTP_404", "message": "선택한 캐릭터 설정을 찾을 수 없습니다."}
    return {"code": "HTTP_500", "message": "CLI 처리 중 예상하지 못한 오류가 발생했습니다."}

def describe_error(error: Exception, *, stage: str) -> str:
    return json.dumps(error_payload(error, stage=stage), ensure_ascii=False)
