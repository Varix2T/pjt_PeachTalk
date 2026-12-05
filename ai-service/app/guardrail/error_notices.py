"""검사 실패는 콘텐츠 감지 공지와 구분해 표시한다."""

from app.core.errors import AppError

_ERROR_NOTICES = {
    "GUARDRAIL_UPSTREAM_ERROR": "검사 서버와 통신하지 못했습니다. 잠시 후 다시 시도해주세요.",
    "GUARDRAIL_TIMEOUT": "검사 응답 시간이 초과되었습니다. 잠시 후 다시 시도해주세요.",
    "GUARDRAIL_INVALID_RESULT": "검사 결과를 확인하지 못했습니다. 잠시 후 다시 시도해주세요.",
    "GUARDRAIL_NOT_CONFIGURED": "검사 모델 설정이 누락되었거나 올바르지 않습니다. 설정을 확인해주세요.",
}


def print_error_notice(error: AppError) -> None:
    print(f"[알림] {_ERROR_NOTICES.get(error.code, error.message)}")
    print("[검사 미완료] 통과 처리하지 않았습니다.")
