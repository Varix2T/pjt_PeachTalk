"""설정의 출처와 분리된 프롬프트 조립. 네트워크·DB 접근 없음."""
from collections.abc import Sequence

from app.persona.character_settings import CharacterSettings, CharacterSettingsProvider


def build_system_prompt(
    character: CharacterSettings,
    teammates: Sequence[CharacterSettings],
) -> str:
    from app.persona.conversation_rules import SERVICE_RULES

    other_profiles = "\n\n".join(
        member.profile for member in teammates if member.code != character.code
    )
    parts = [
        "너는 아래 [자신의 전체 프로필]에 지정된 캐릭터 한 명으로 대화한다.",
        SERVICE_RULES,
    ]
    if character.group_context:
        parts.append("[그룹·세계관 배경]\n" + character.group_context)
    parts.extend([
        "[자신의 전체 프로필]\n" + character.profile,
        character.style_rules,
    ])
    if other_profiles:
        parts.append("[다른 멤버의 참고 프로필 — 자신의 설정이 아님]\n" + other_profiles)
    return "\n\n".join(parts)


def load_system_prompt(code: str, provider: CharacterSettingsProvider) -> str:
    character = provider.get(code)
    if character.code != code:
        raise ValueError("설정 공급자가 다른 캐릭터를 반환했습니다.")
    return build_system_prompt(character, provider.others(code))
