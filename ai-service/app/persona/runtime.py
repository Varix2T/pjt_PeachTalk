"""페르소나 연결 설정. 키는 서버 환경변수/.env에서만 읽는다."""
from functools import lru_cache
from typing import Literal
from pydantic import Field
from app.core.config import Settings

class PersonaRuntime(Settings):
    gms_model: str | None = None
    # 전체 호출 URL. 공급자별 경로를 추측해서 덧붙이지 않는다.
    gms_chat_url: str | None = None
    gms_protocol: str = "openai"
    gms_timeout_seconds: float = Field(default=25, gt=0, le=120)
    # /chat 전체 처리 제한. Spring의 30초보다 먼저 504를 반환한다.
    chat_timeout_seconds: float = Field(default=25, gt=0, le=25, allow_inf_nan=False)
    gms_reasoning_effort: Literal["none", "minimal", "low", "medium", "high"] | None = None
    gms_text_verbosity: Literal["low", "medium", "high"] | None = None
    gms_max_output_tokens: int | None = Field(default=None, ge=128, le=8192)

@lru_cache
def get_persona_runtime() -> PersonaRuntime:
    return PersonaRuntime()
