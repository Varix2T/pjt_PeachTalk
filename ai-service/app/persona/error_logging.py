"""운영 진단: 원문·URL·헤더·예외 메시지는 기록하지 않는다."""
import json
import logging

import httpx
from app.persona.gms_errors import GmsResponseError

logger = logging.getLogger(__name__)
SAFE_REASONS = frozenset({
    "invalid_response", "model_refusal", "empty_reply", "output_limit",
    "incomplete_response", "content_filter", "stream_failed", "stream_interrupted",
    "incomplete_chat_envelope", "invalid_chat_envelope", "ambiguous_chat_envelope",
    "nested_chat_envelope",
})


def log_chat_failure(body, stage, error, code, *, action="terminate", attempt=None):
    # ValidationError/HTTPError의 문자열에는 사용자 입력이나 인증 URL이 포함될 수 있다.
    reason = error.reason if isinstance(error, GmsResponseError) else (
        error.args[0] if type(error) is ValueError and error.args else None
    )
    record = {
        "event": "persona_chat_failure", "stage": stage, "error_code": code, "action": action,
        "exception_type": type(error).__name__,
        "reason": reason if isinstance(reason, str) and reason in SAFE_REASONS else None,
        "upstream_status": error.response.status_code if isinstance(error, httpx.HTTPStatusError) else None,
        "message_id": body.message.id, "character_id": body.characterId,
    }
    if attempt is not None:
        record["attempt"] = attempt
    logger.warning(json.dumps(record, ensure_ascii=False))
