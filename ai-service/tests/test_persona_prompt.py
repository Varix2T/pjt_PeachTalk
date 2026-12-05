"""36번 명세의 프롬프트 조회 계약을 독립적으로 검증한다."""

import pytest

from app.persona.prompt import get_system_prompt


@pytest.mark.parametrize(
    "character_code, name",
    [("ayaa", "아야"), ("komi", "코미"), ("niah", "니아")],
)
def test_get_system_prompt_returns_selected_character(character_code, name):
    prompt = get_system_prompt(character_code)
    own_profile = prompt.split("[자신의 전체 프로필]\n", 1)[1]
    assert own_profile.startswith(f"이름: {name}")
    assert "헤헷" not in prompt


def test_get_system_prompt_rejects_undefined_character():
    with pytest.raises(KeyError):
        get_system_prompt("undefined-character")
