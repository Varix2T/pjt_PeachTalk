"""기억 추출 프롬프트 (S15P31C109-79). 담당: 윤성용

게이트와 본 추출이 모델에 보내는 글이다. 규칙의 출처는 docs/memory-strategy.md §4.1·§4.2다.
캐릭터 이름·성격은 넣지 않는다. 추출은 캐릭터와 무관하게 "사용자에 대한 사실"만 다룬다.
"""

from datetime import datetime

from app.core.config import get_settings
from app.memory.schemas import ExtractionInput, MemoryFact

GATE_SYSTEM = (
    "너는 대화 메모 담당이다. 사용자 메시지를 보고 다음 둘 중 하나라도 있으면 '예', 확실히 없을 때만 '아니오'라고 답한다.\n"
    "1) 나중에도 기억할 만한 사용자에 대한 사실: 일정(날짜·시각이 있는 약속·시험·면접 등), 취향(좋아함·싫어함·못 먹음), "
    "신상·상황(이름·불러 달라는 호칭·직장·거주지·가족·요즘 이어지는 상태), 사용자가 의미를 둔 사연.\n"
    "2) 이미 기억한 것을 바꾸는 말: 날짜·시각·내용이 바뀜, 취소됨, 끝남(했음), 잊어 달라는 요청. "
    "'응', '그래', '21일로', '취소됐어'처럼 짧아도 직전 캐릭터 말에 대한 답이면 변경일 수 있다.\n"
    # 이름을 묻는 말 뒤에 이름만 답한 메시지를 놓치던 것을 막는다(-390에서 발견, -391에서 수정).
    "직전 캐릭터 말이 사용자의 이름이나 부를 호칭을 물었으면, '민수', '그냥 콩이'처럼 낱말만 답해도 그것이 이름이므로 '예'다.\n"
    "지금 기분만 말한 것('오늘 우울해'), 감탄·웃음·인사만 있는 것은 '아니오'다. 애매하면 '예'.\n"
    "'예' 또는 '아니오' 한 단어만 답한다."
)


def gate_messages(given: ExtractionInput) -> list[dict[str, str]]:
    """게이트 입력: 직전 캐릭터 발화(있으면) + 현재 메시지. 짧게 유지한다(비용)."""
    previous = [item.text for item in given.recent if item.role == "assistant"]
    parts: list[str] = []
    if previous:
        parts.append(f"[직전 캐릭터 발화]\n{previous[-1]}")
    parts.append(f"[사용자 메시지]\n{given.message.text}")
    return [
        {"role": "system", "content": GATE_SYSTEM},
        {"role": "user", "content": "\n\n".join(parts)},
    ]


# ---------------------------------------------------------------------------
# 3단계 본 추출
# ---------------------------------------------------------------------------

EXTRACT_SYSTEM = """너는 대화에서 사용자에 대한 "기억할 사실"을 뽑는 담당이다. 현재 사용자 메시지 하나를 읽고 기억 후보 목록을 JSON으로만 답한다.

[무엇을 뽑나]
- kind: schedule(날짜가 있는 일정) / preference(취향·제약) / fact(신상·상황) / episode(사용자가 의미를 둔 사연)
- 지속되는 것만 뽑는다. 지금 기분("오늘 우울해"), 사용자가 의미를 두지 않은 일상 행동, 가정("면접이 있다면")은 뽑지 않는다. 뽑을 것이 없으면 빈 목록이 정상이다.
- "요즘 계속 ~"처럼 이어지는 상태는 시점을 넣어 저장한다. 예: "사용자는 2026년 10월 하순에 요즘 계속 우울하며 빵 사 먹는 것이 유일한 낙이라고 말함"
- 캐릭터 발화만으로는 사건을 만들지 않는다. 사용자가 직접 말했거나 확정한 것만 근거다.

[content 규칙]
- 3인칭 한 문장. 그 줄만 읽어도 이해되게. 메시지에 이유·시점이 있으면 같은 줄에 넣는다.
- 지금 상태만 쓴다. "19일에서 21일로 바뀜" 같은 이력 문장은 쓰지 않는다.
- 일정·사실에 그 순간의 감정을 섞지 않는다("면접이 있고 벌써 떨림" 금지).
- 제약과 예외는 한 사건으로: "사용자는 매운 음식은 잘 못 먹지만 순한 로제 떡볶이는 좋아함"
- 없는 것을 만들지 않는다. "매운 거 못 먹음"은 알레르기가 아니다. 말한 것보다 부풀리지 않는다.
- 일정 content에는 날짜·시각을 "10월 21일 오후 2시"처럼 적고, event_date·event_time과 같은 값이어야 한다.

[기존 사건과의 관계 action]
- create: 새 사건. 아래 후보 목록에 같은 사건이 없을 때만.
- correct: 후보 목록의 사건 내용·날짜·시각이 바뀜. target_event_id 필수. changed_fields에는 바뀐 항목만 넣는다("event_date", "event_time"). 목록에 없는 항목의 값은 null로 둔다(서버가 기존 값을 이어 쓴다). content는 바뀐 뒤의 전체 상태 문장.
- cancel: 일정이 취소됨. done: 일정이 끝남("면접 봤어"). target_event_id 필수. content는 회사·시각을 보존한 상태 문장(예: "사용자의 10월 21일 오후 2시 피치회사 면접은 취소됨").
- delete: 사용자가 잊어 달라고 함. target_event_id 필수. 되돌릴 수 없으니 대상이 조금이라도 애매하면 needs_review.
- target_event_id는 아래 후보 목록의 ID만 쓴다. 목록에 없는 사건을 가리키지 않는다.
- 대상이 둘 이상이거나 확신이 낮으면 needs_review=true로 두고 review_reason에 이유를 적는다.

[날짜·시각]
- event_date는 "YYYY-MM-DD", event_time은 "HH:MM". 지금 시각과 같은 시간대의 벽시계 값이다.
- 상대 표현("다음 주 금요일", "모레", "21일")은 지금 시각 기준으로 계산한다.
- 시각을 말하지 않았으면 event_time은 null. 지어내지 않는다. 일정이 아니면 event_date·event_time 모두 null.

[그 밖의 필드]
- evidence: content의 각 부분을 뒷받침하는 발화를 {"role": "user" 또는 "assistant", "quote": "원문 인용"}으로. 사연은 캐릭터 발화도 넣는다.
- event_key: 검색용 짧은 힌트. "interview:피치회사", "food:매운음식"처럼 "분류:핵심어".
- confidence: 0~1 사이 확신도.

[출력 형식] JSON만, 설명 없이:
{"candidates": [{"action": "create", "kind": "schedule", "content": "...", "event_key": "...", "event_date": "2026-10-19", "event_time": "14:00", "target_event_id": null, "changed_fields": [], "evidence": [{"role": "user", "quote": "..."}], "confidence": 0.9, "needs_review": false, "review_reason": null}]}"""

_WEEKDAYS = "월화수목금토일"


def format_now(at: datetime) -> str:
    """지금 시각(= 발화 시각)을 서비스 시간대의 벽시계로. 요일을 넣어 "다음 주 금요일" 계산을 돕는다."""
    local = at.astimezone(get_settings().tz)
    return f"{local.year}년 {local.month}월 {local.day}일 ({_WEEKDAYS[local.weekday()]}) {local:%H:%M} ({get_settings().app_timezone})"


def format_candidate(fact: MemoryFact) -> str:
    """후보 사건 한 줄. ID·종류·상태·날짜·시각·내용. 보류 중이면 표시한다."""
    parts = [f"id {fact.event_id}", fact.kind]
    if fact.kind == "schedule":
        parts.append(fact.event_state or "")
        when = fact.event_date.isoformat()
        if fact.event_time is not None:
            when += f" {fact.event_time:%H:%M}"
        parts.append(when)
    line = " | ".join(part for part in parts if part) + f" | {fact.content}"
    if fact.pending_review:
        line += " [확인 중: 아직 반영 안 된 변경 후보가 있음]"
    return "- " + line


def extraction_messages(given: ExtractionInput, candidates: list[MemoryFact]) -> list[dict[str, str]]:
    """본 추출 입력: 지금 시각, 후보 사건 목록, 직전 대화, 현재 메시지. 프롬프트의 대부분이 후보 목록이라 수를 제한한다(§4.2)."""
    candidate_lines = [format_candidate(fact) for fact in candidates] or ["- 없음"]
    recent_lines = [f"{'사용자' if item.role == 'user' else '캐릭터'}: {item.text}" for item in given.recent] or ["(없음)"]
    user = "\n\n".join(
        [
            f"[지금 시각] {format_now(given.message.at)}",
            "[기존 기억 후보] (target_event_id는 이 목록의 ID만)\n" + "\n".join(candidate_lines),
            "[직전 대화]\n" + "\n".join(recent_lines),
            f"[현재 사용자 메시지] (message_id {given.message.message_id})\n{given.message.text}",
        ]
    )
    return [{"role": "system", "content": EXTRACT_SYSTEM}, {"role": "user", "content": user}]
