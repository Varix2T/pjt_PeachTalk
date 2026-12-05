"""페르소나 표현 후처리. 유해성 판정/가드레일 검사가 아니다."""
import re
from app.persona.emoji_data import EMOJI_RANGES

# 문자 하트/별 및 한자 입력의 도형·화살표·카드/음표는 텍스트로 유지한다.
_TEXT_SYMBOLS = frozenset("♡♥☆★♠♣♦♤♧♢♩♪♫♬")
_EMOJI = "[" + "".join(chr(a) + "-" + chr(b) for a, b in EMOJI_RANGES) + "]"
_UNIT = _EMOJI + r"[\ufe0e\ufe0f\U0001f3fb-\U0001f3ff]*"
_JOINED = re.compile(_UNIT + r"(?:\u200d" + _UNIT + r")+")
_KEYCAP = re.compile(r"[0-9#*]\ufe0f?\u20e3")
_PARTS = re.compile(r"[\u200d\ufe0e\ufe0f\u20e3\U000e0020-\U000e007f]")

# A known empty generation artifact, only at the end; preserve meaningful JSON and quotes.
_EMPTY_OUTPUT_ARTIFACT_TAIL = re.compile(
    r'(?:\s*\{\s*"(?:oops|opps)"\s*:\s*""\s*\})+\s*$', re.IGNORECASE,
)


def strip_output_artifact_tail(text: str) -> str:
    return _EMPTY_OUTPUT_ARTIFACT_TAIL.sub("", text)


def clean_persona_text(text: str) -> str:
    text = strip_output_artifact_tail(text)
    # Remove whole compound emoji before allowing standalone text hearts/stars.
    text = _JOINED.sub("", text)
    text = _KEYCAP.sub("", text)
    def replace(match):
        char = match[0]
        code = ord(char)
        if char in _TEXT_SYMBOLS or 0x2190 <= code <= 0x21FF or 0x25A0 <= code <= 0x25FF:
            return char
        return ""
    text = re.sub(_EMOJI, replace, text)
    return _PARTS.sub("", text).strip()
