"""로컬 CLI 입력 검증. 서비스 HTTP 계약이나 운영 ID 매핑이 아니다."""

from typing import Literal

from pydantic import BaseModel, ConfigDict, Field, field_validator


from app.persona.history_limits import MAX_HISTORY_MESSAGES


class ConversationMessage(BaseModel):
    model_config = ConfigDict(extra="forbid")

    role: Literal["user", "assistant"]
    content: str = Field(min_length=1, max_length=4000)

    @field_validator("content")
    @classmethod
    def reject_blank_content(cls, value: str) -> str:
        if not value.strip():
            raise ValueError("대화 내용은 공백일 수 없습니다.")
        return value


class ChatRequest(BaseModel):
    model_config = ConfigDict(extra="forbid")

    character_id: Literal["komi", "ayaa", "niah"]
    message: str = Field(min_length=1, max_length=4000)
    history: list[ConversationMessage] = Field(default_factory=list, max_length=MAX_HISTORY_MESSAGES)

    @field_validator("message")
    @classmethod
    def reject_blank_message(cls, value: str) -> str:
        if not value.strip():
            raise ValueError("메시지는 공백일 수 없습니다.")
        return value

    @field_validator("history")
    @classmethod
    def validate_history_order(
        cls, history: list[ConversationMessage]
    ) -> list[ConversationMessage]:
        for index, message in enumerate(history):
            expected = "user" if index % 2 == 0 else "assistant"
            if message.role != expected:
                raise ValueError("이력은 user와 assistant가 번갈아 와야 합니다.")
        if len(history) % 2:
            raise ValueError("이력에는 완료된 대화 쌍을 전달하세요.")
        return history
