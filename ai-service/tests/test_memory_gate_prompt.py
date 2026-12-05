"""게이트 지시문과 입력 조립 (S15P31C109-391). 모델을 부르지 않는다."""

from __future__ import annotations

from datetime import datetime, timezone

from app.memory.prompts import GATE_SYSTEM, gate_messages
from app.memory.schemas import ExtractionInput, RecentMessage, SourceMessage


def _given(text: str, previous: str | None = None) -> ExtractionInput:
    recent = [RecentMessage(role="assistant", text=previous)] if previous else []
    return ExtractionInput(
        user_id=1, character_id=1, recent=recent,
        message=SourceMessage(message_id=1, text=text, at=datetime.now(timezone.utc)),
    )


def test_gate_prompt_names_name_and_nickname_as_memory():
    # 이름·호칭이 빠지면 "뭐라고 부르면 돼?"에 이름만 답한 메시지를 다시 놓친다(-390: 운영 4/40, 재현 7/17).
    assert "이름" in GATE_SYSTEM and "호칭" in GATE_SYSTEM
    assert "낱말만 답해도" in GATE_SYSTEM


def test_gate_input_carries_previous_character_line_and_user_message():
    # 이름만 답한 메시지는 직전 캐릭터 말이 있어야 이름인지 알 수 있다.
    messages = gate_messages(_given("두부", previous="뭐라고 부르면 돼?"))
    assert messages[0] == {"role": "system", "content": GATE_SYSTEM}
    assert "[직전 캐릭터 발화]\n뭐라고 부르면 돼?" in messages[1]["content"]
    assert messages[1]["content"].endswith("[사용자 메시지]\n두부")


def test_gate_input_without_previous_line_has_only_user_message():
    assert gate_messages(_given("나 내일 면접이야"))[1]["content"] == "[사용자 메시지]\n나 내일 면접이야"
