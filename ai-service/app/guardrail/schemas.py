"""문장 하나의 차단 여부와 짧은 판정 사유를 반환하는 가드레일 계약."""

from typing import Annotated, Literal, Self

from pydantic import AfterValidator, BaseModel, ConfigDict, Field, model_validator

DETECTION_NOTICE = "부적절한 표현 또는 요청을 감지했습니다."


def _non_blank(value: str) -> str:
    if not value.strip():
        raise ValueError("공백만 있는 문자열은 사용할 수 없습니다.")
    return value


class InspectionRequest(BaseModel):
    model_config = ConfigDict(extra="forbid")

    text: Annotated[str, Field(min_length=1), AfterValidator(_non_blank)]


class InputInspectionRequest(InspectionRequest):
    """현재 사용자 문장만 전달한다."""


class OutputInspectionRequest(InspectionRequest):
    """검사할 AI 출력 문장만 전달한다."""


class ModelVerdict(BaseModel):
    """차단이면 짧은 사유가 필수이고, 통과이면 reason은 null이다."""

    model_config = ConfigDict(extra="forbid")

    blocked: bool = Field(strict=True)
    reason: Annotated[str, Field(min_length=1, max_length=200), AfterValidator(_non_blank)] | None

    @model_validator(mode="after")
    def consistent_reason(self) -> Self:
        if self.blocked != (self.reason is not None):
            raise ValueError("차단된 경우에만 판정 사유가 있어야 합니다.")
        if self.reason is not None and not self.reason.isprintable():
            raise ValueError("판정 사유는 제어 문자가 없는 한 줄이어야 합니다.")
        return self


class GuardrailResult(ModelVerdict):
    message: Literal[DETECTION_NOTICE] | None = None

    @model_validator(mode="after")
    def consistent_notice(self) -> Self:
        if self.blocked != (self.message is not None):
            raise ValueError("차단된 경우에만 준비된 공지를 포함해야 합니다.")
        return self
