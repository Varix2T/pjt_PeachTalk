"""원문 없이 호출 결과를 구조화 로그로 기록한다. 별도 파일·외부 전송은 없다."""
from contextlib import contextmanager
from datetime import datetime, timezone
import hashlib
import json
import logging
from time import perf_counter
from uuid import uuid4

from app.core.errors import AppError

logger = logging.getLogger("app.persona.generation")
PROMPT_TEMPLATE_VERSION = "persona-v9"


@contextmanager
def generation_attempt(messages: list[dict[str, str]]):
    """모델 호출 경계의 성공·실패·취소를 기록한다. 입력 조립 실패는 범위 밖이다."""
    system_text = "\n\n".join(m["content"] for m in messages if m["role"] == "system")
    record = {
        "event": "persona_generation",
        "attempt_id": uuid4().hex,
        "started_at": datetime.now(timezone.utc).isoformat(),
        "prompt_template_version": PROMPT_TEMPLATE_VERSION,
        "system_input_sha256": hashlib.sha256(system_text.encode("utf-8")).hexdigest(),
        "message_count": len(messages),
        "input_chars": sum(len(m["content"]) for m in messages),
        # 제공업체 계약 연결 전에는 추측한 모델·파라미터·토큰 수를 기록하지 않는다.
        "model_id": None,
        "generation_parameters": None,
        "token_usage": None,
        "status": "cancelled",
        "error_code": None,
    }
    started = perf_counter()
    try:
        yield
        record["status"] = "success"
    except AppError as error:
        record["status"] = "error"
        record["error_code"] = error.code
        raise
    except Exception:
        record["status"] = "error"
        record["error_code"] = "PERSONA_UNEXPECTED_ERROR"
        raise
    finally:
        record["elapsed_ms"] = round((perf_counter() - started) * 1000, 3)
        # 실제 운영 로그의 출력·저장·보관 정책은 인프라 설정에서 정한다.
        logger.info(json.dumps(record, ensure_ascii=False))
