"""GMS 호출 오류의 내부 분류. HTTP API나 CLI 출력에 의존하지 않는다."""

class ModelNotConfiguredError(Exception):
    """모델 호출에 필요한 설정이 없다."""

class GmsResponseError(ValueError):
    """호출은 수신했으나 모델 답변을 정상 완료하지 못했다."""
    def __init__(self, reason: str):
        self.reason = reason
        super().__init__("Provider response could not be completed.")

def incomplete_error(raw) -> GmsResponseError:
    details = raw.get("incomplete_details") if isinstance(raw, dict) else None
    reason = details.get("reason") if isinstance(details, dict) else None
    return GmsResponseError({
        "max_output_tokens": "output_limit",
        "content_filter": "content_filter",
    }.get(reason, "incomplete_response"))
