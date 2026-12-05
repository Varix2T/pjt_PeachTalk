"""로컬 CLI의 캐릭터 설정 공급 계약. 운영 DB나 서비스 매핑을 다루지 않는다."""
from typing import Protocol

from pydantic import BaseModel, ConfigDict, Field


class CharacterSettings(BaseModel):
    model_config = ConfigDict(extra="forbid", frozen=True, str_strip_whitespace=True)

    code: str = Field(min_length=1)
    group_context: str = Field(default="", max_length=30000)
    profile: str = Field(min_length=1)
    style_rules: str = Field(min_length=1)


class CharacterSettingsProvider(Protocol):
    def get(self, code: str) -> CharacterSettings:
        """없는 코드는 KeyError. 미정의 캐릭터를 다른 캐릭터로 대체하지 않는다."""
        ...

    def others(self, code: str) -> list[CharacterSettings]:
        """선택한 캐릭터와 같은 그룹의 참고 설정을 반환한다."""
        ...


class DraftCharacterSettingsProvider:
    """36번의 초기 설정을 읽는 임시 공급자. DB 전환 완료가 아니다."""

    def get(self, code: str) -> CharacterSettings:
        from app.persona.prompt import CHARACTER_PROFILES, CHARACTER_STYLE_RULES
        from app.persona.conversation_rules import PEACHGIRLS_CONTEXT
        return CharacterSettings(
            code=code,
            group_context=PEACHGIRLS_CONTEXT,
            profile=CHARACTER_PROFILES[code],
            style_rules=CHARACTER_STYLE_RULES[code],
        )

    def others(self, code: str) -> list[CharacterSettings]:
        from app.persona.prompt import CHARACTER_PROFILES
        self.get(code)
        return [self.get(key) for key in CHARACTER_PROFILES if key != code]


def get_character_settings_provider() -> CharacterSettingsProvider:
    return DraftCharacterSettingsProvider()
