"""캐릭터 답변과 시네마 표정 메타데이터 분리. 사용자 심리 진단이 아니다."""
import json
import re

from app.persona.schemas import Answer
from app.persona.output_style import strip_output_artifact_tail

EMOTIONS = frozenset({'neutral', 'happy', 'shy', 'worried', 'surprised'})
CHAT_ANSWER_SCHEMA = {
    "type": "object",
    "properties": {
        "text": {"type": "string"},
        "emotion": {"type": "string", "enum": sorted(EMOTIONS)},
    },
    "required": ["text", "emotion"],
    "additionalProperties": False,
}

# A missing opening text field must not turn the remaining metadata into dialogue.
_ORPHAN_EMOTION = re.compile(r'"\s*,\s*"emotion"\s*:')

CHAT_OUTPUT_RULES = """[이 API 호출의 최종 출력 형식]
대화 내용·말투는 앞선 캐릭터 규칙을 그대로 따른다. 다만 이 API에서는 대사와 표정 정보를 분리해야 하므로
최종 응답의 포장 형식은 아래 JSON 객체 하나로 한다. 코드 블록·앞뒤 설명은 붙이지 않는다.
{"text": "팬에게 보내는 실제 채팅 대사", "emotion": "neutral"}
앞의 '채팅 말만 출력' 규칙은 text 값에 적용한다. text 안에 JSON·감정 태그·분석·행동지문을 넣지 않는다. 대사 뒤에 오류 필드나 빈 객체 등 추가 JSON 조각을 붙이지 않는다.
emotion은 사용자의 감정이나 진단이 아니라, 방금 만든 캐릭터 대사에 어울리는 자신의 표정이다.
현재 사용자 메시지 한 줄만 보지 말고 전달된 최근 대화·관련 기억·캐릭터 성격을 함께 참고한다.
대화 전체에 감정 하나를 고정하는 것이 아니라 이번 답변을 말하는 순간의 주된 표정 하나를 고른다.
사용자가 슬프거나 기쁘다고 해서 그 감정을 그대로 복사하지 않는다. 캐릭터가 어떻게 반응하는지가 기준이다.
neutral: 담백한 설명·평범한 대화·애매하거나 복합적인 감정의 기본값.
happy: 자신의 기쁨·반가움·즐거움이 드러나는 대사.
shy: 자신의 쑥스러움·수줍음이 실제로 드러나는 대사. 모든 칭찬·호의를 수줍음으로 처리하지 않는다.
worried: 진지한 걱정·염려·안타까움이 드러나는 대사.
surprised: 실제로 뜻밖인 소식에 놀라는 대사. 물음표나 느낌표만으로 선택하지 않는다.
다섯 값 중 하나만 쓴다. 표정 변화를 만들려고 대사를 바꾸거나 매번 과장된 감정을 붙이지 않는다.
text의 길이 제한과 모든 대화 규칙은 유지한다. 감정 선택 이유는 출력하지 않는다.
"""


def parse_chat_answer(raw: str) -> Answer:
    """JSON을 분리하고 기존 텍스트 응답은 neutral로 수용한다.

    JSON처럼 시작한 잘못된 출력은 대사로 노출하지 않고 호출자가 오류로 처리한다.
    """
    text = strip_output_artifact_tail(raw.strip())
    if text.startswith('```'):
        lines = text.splitlines()
        if len(lines) < 3 or lines[-1].strip() != '```':
            raise ValueError('incomplete_chat_envelope')
        text = '\n'.join(lines[1:-1]).strip()
    payload = None
    if text.startswith(('{', '[')):
        payload = json.loads(text)
    else:
        # 일부 모델은 대사를 먼저 쓰고 같은 대사의 JSON을 뒤에 덧붙인다.
        # 포장을 그대로 저장하지 않는다. 다른 내용이 섞이면 조용히 버리지 않고 실패한다.
        for match in re.finditer(r'\{\s*"(?:text|emotion)"\s*:', text):
            suffix = text[match.start():].strip().removesuffix('```').strip()
            try:
                candidate = json.loads(suffix)
            except ValueError:
                raise ValueError('invalid_chat_envelope') from None
            if not isinstance(candidate, dict) or 'emotion' not in candidate:
                continue
            prefix = text[:match.start()].strip().removesuffix('```json').removesuffix('```').strip()
            spoken = candidate.get('text')
            if not isinstance(spoken, str) or ' '.join(prefix.split()) != ' '.join(spoken.split()):
                raise ValueError('ambiguous_chat_envelope')
            payload = candidate
            break
    if payload is not None:
        if not isinstance(payload, dict) or not isinstance(payload.get('text'), str):
            raise ValueError('invalid_chat_envelope')
        if re.search(r'\{\s*"(?:text|emotion)"\s*:', payload['text']) or _ORPHAN_EMOTION.search(payload['text']):
            raise ValueError('nested_chat_envelope')
        emotion = payload.get('emotion')
        emotion = emotion if isinstance(emotion, str) and emotion in EMOTIONS else 'neutral'
        return Answer(text=payload['text'], emotion=emotion)
    if _ORPHAN_EMOTION.search(text):
        raise ValueError('incomplete_chat_envelope')
    return Answer(text=text, emotion='neutral')
