"""Spring → FastAPI /chat 계약(-118). 로컬 CLI 스키마와 분리한다."""
from datetime import datetime
from typing import Annotated, Literal, Self

from pydantic import AwareDatetime, BaseModel, ConfigDict, Field, StringConstraints, field_validator, model_validator

from app.persona.history_limits import MAX_HISTORY_MESSAGES

PositiveId = Annotated[int, Field(strict=True, gt=0, le=9223372036854775807)]
NonBlank = Annotated[str, StringConstraints(min_length=1, pattern=r"\S")]


class ContractModel(BaseModel):
    model_config = ConfigDict(extra="forbid")


class ChatMessage(ContractModel):
    id: PositiveId
    role: Literal["user", "assistant"]
    text: Annotated[NonBlank, Field(max_length=4000)]
    createdAt: AwareDatetime

    @field_validator("createdAt", mode="before")
    @classmethod
    def reject_epoch_timestamp(cls, value):
        if not isinstance(value, (str, datetime)):
            raise ValueError("createdAt은 시간대가 포함된 ISO 8601 시각이어야 합니다.")
        return value


class Persona(ContractModel):
    name: NonBlank
    profile: NonBlank
    version: Annotated[int, Field(strict=True, gt=0)]


class ChatRequest(ContractModel):
    userId: PositiveId
    characterId: PositiveId
    message: ChatMessage
    history: list[ChatMessage] = Field(max_length=MAX_HISTORY_MESSAGES)
    persona: Persona

    @model_validator(mode="after")
    def validate_messages(self) -> Self:
        if self.message.role != "user":
            raise ValueError("현재 message.role은 user여야 합니다.")
        previous = None
        for item in self.history:
            if item.id >= self.message.id:
                raise ValueError("history에는 현재 메시지보다 이전 발화만 담습니다.")
            # Spring의 실제 조회는 ID 기준 정렬이다. createdAt은 서버 시계 차이로
            # 역전될 수 있으므로 발화 순서 판정에 쓰지 않는다.
            if previous and item.id <= previous.id:
                raise ValueError("history는 중복 없이 오래된 순으로 전달합니다.")
            previous = item
        # OUTPUT 차단 뒤에는 user가 연속될 수 있다. CLI의 완결 쌍 제약을 적용하지 않는다.
        return self


class Answer(ContractModel):
    text: NonBlank
    emotion: Literal['neutral', 'happy', 'shy', 'worried', 'surprised'] | None = None


class Blocked(ContractModel):
    stage: Literal["INPUT", "OUTPUT"]
    code: str
    message: str


class AnswerResponse(ContractModel):
    result: Literal["ANSWER"] = "ANSWER"
    answer: Answer


class BlockedResponse(ContractModel):
    result: Literal["BLOCKED"] = "BLOCKED"
    blocked: Blocked


class IdleTrigger(ContractModel):
    type: Literal["IDLE"]
    idleHours: Annotated[int, Field(strict=True, ge=0)]


class ScheduleTrigger(ContractModel):
    type: Literal["SCHEDULE"]
    eventId: PositiveId
    versionId: PositiveId


class ProactiveRequest(ContractModel):
    userId: PositiveId
    characterId: PositiveId
    history: list[ChatMessage] = Field(max_length=MAX_HISTORY_MESSAGES)
    persona: Persona
    trigger: Annotated[IdleTrigger | ScheduleTrigger, Field(discriminator="type")]

    @field_validator("history")
    @classmethod
    def validate_history(cls, history: list[ChatMessage]) -> list[ChatMessage]:
        if any(earlier.id >= later.id for earlier, later in zip(history, history[1:])):
            raise ValueError("history는 중복 없이 오래된 순으로 전달합니다.")
        return history


class ProactiveMessageResponse(ContractModel):
    result: Literal["MESSAGE"]
    message: Answer


class ProactiveSkipResponse(ContractModel):
    result: Literal["SKIP"] = "SKIP"
    reason: str | None = None
