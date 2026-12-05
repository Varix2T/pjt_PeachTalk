"""대화가 길어질 때 답변 생성 프롬프트가 얼마나 커지는지 잰다 (S15P31C109-389).

피치톡은 긴 대화를 요약(압축)하지 않는다. 답변 프롬프트에는 최근 20턴(메시지 40개) 원문과 기억 최대 10건·1,500자만 들어간다.
그래서 "대화가 아무리 길어도 프롬프트 크기에 상한이 있다"는 것이 설계상 주장인데 숫자가 없었다. 여기서는 실제 조립 함수
(`app/persona/chat_prompt.py`의 build_chat_messages, 읽기만 한다)에 가짜 대화를 길이별로 넣어 크기를 잰다. GMS 호출 0회.

재는 것
  턴 수별 프롬프트 글자 수   지금 방식(최근 20턴만) vs 이력을 전부 넣는다고 가정했을 때
  구성 요소별 글자 수        규칙·프로필(고정) / 기억 / 최근 이력 / 현재 메시지
  토큰 수(환산)              글자 수 × 환산 비율. 비율은 로컬 DB에 남은 예전 실제 호출 기록에서 구한다(--calibrate, 기본 켬)

입력
  캐릭터 프로필   로컬 DB `public.characters`·`character_groups`에서 읽는다(읽기 전용). 못 읽으면 --profile-chars 길이의 가짜 글
  메시지 길이     세 가지 가정(사용자/답변 글자 수): 짧게 10/15 · 보통 30/60 · 길게 500/200. 500은 앱의 메시지 길이 한도다
  기억            없음(empty) · 보통(10건 × 35자) · 상한(10건, 합계 1,500자)

환산 비율(토큰 ÷ 글자): 기억 워커가 남긴 게이트 호출 기록(`ai.memory_jobs.result.usage`의 prompt_tokens)과, 그때의 게이트 프롬프트를
`public.messages` 원문으로 다시 조립한 글자 수를 짝지어 구한다. 게이트 모델과 답변 모델이 달라 답변 모델의 정확한 토큰 수는 아니다.

실행 (ai-service 폴더):

    python eval/prompt_size.py
    python eval/prompt_size.py --turns 5,20,100 --no-calibrate --tokens-per-char 0.8

결과: 표준 출력(markdown 표).
"""

from __future__ import annotations

import argparse
import json
import sys
from datetime import datetime, timedelta
from pathlib import Path

from sqlalchemy import create_engine, text

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT))

from app.core.config import get_settings  # noqa: E402
from app.memory import prompts as memory_prompts  # noqa: E402
from app.memory.schemas import MemoryContext, MemoryFact  # noqa: E402
from app.persona.chat_prompt import build_chat_messages  # noqa: E402
from app.persona.history_limits import MAX_HISTORY_TURNS  # noqa: E402
from app.persona.schemas import ChatRequest  # noqa: E402

USER_ID, CHARACTER_ID = 1, 1
# 메시지 길이 가정: 이름 → (사용자 글자 수, 답변 글자 수)
LENGTH_PROFILES = {"짧게": (10, 15), "보통": (30, 60), "길게": (500, 200)}
# 기억 가정: 이름 → (건수, 건당 글자 수). 상한은 조회 예산(10건·1,500자)을 꽉 채운 경우다
MEMORY_PROFILES = {"없음": (0, 0), "보통": (10, 35), "상한": (10, 150)}
FILLER = "가나다라마바사아자차카타파하"


def filler(length: int) -> str:
    """정해진 글자 수의 한글 글. 크기만 재므로 뜻은 없다."""
    return (FILLER * (length // len(FILLER) + 1))[:length]


def parse_turns(raw: str) -> list[int]:
    turns = [int(part) for part in raw.split(",") if part.strip()]
    if not turns or turns != sorted(set(turns)) or turns[0] < 0:
        raise ValueError(f"0 이상의 서로 다른 수를 오름차순으로 적어야 한다: {raw!r}")
    return turns


def make_request(turns: int, user_chars: int, reply_chars: int, persona: dict) -> ChatRequest:
    """이전 대화 turns턴 중 계약이 허용하는 최근 20턴만 history에 담은 /chat 요청. 메인 API가 보내는 모양과 같다."""
    kept = min(turns, MAX_HISTORY_TURNS)
    started = datetime(2026, 11, 13, 9, 0, tzinfo=get_settings().tz)
    history = []
    for index in range(kept):
        at = (started + timedelta(minutes=index)).isoformat()
        history.append({"id": 2 * index + 1, "role": "user", "text": filler(user_chars), "createdAt": at})
        history.append({"id": 2 * index + 2, "role": "assistant", "text": filler(reply_chars), "createdAt": at})
    message = {"id": 2 * kept + 1, "role": "user", "text": filler(user_chars), "createdAt": (started + timedelta(hours=1)).isoformat()}
    return ChatRequest.model_validate(
        {"userId": USER_ID, "characterId": CHARACTER_ID, "message": message, "history": history, "persona": persona}
    )


def make_context(count: int, chars_each: int) -> MemoryContext:
    facts = [
        MemoryFact(event_id=i + 1, version_id=i + 1, version=1, kind="fact", content=filler(chars_each), source_message_id=i + 1)
        for i in range(count)
    ]
    return MemoryContext(status="ok" if facts else "empty", user_id=USER_ID, character_id=CHARACTER_ID, facts=facts)


def measure(turns: int, lengths: tuple[int, int], memory: tuple[int, int], persona: dict) -> dict:
    """프롬프트 한 개의 글자 수를 구성 요소별로 잰다. full은 이력을 전부 넣는다고 가정한 크기다."""
    user_chars, reply_chars = lengths
    request = make_request(turns, user_chars, reply_chars, persona)
    now = datetime(2026, 11, 13, 10, 0, tzinfo=get_settings().tz)
    messages = build_chat_messages(request, make_context(*memory), now)
    empty = build_chat_messages(request, make_context(0, 0), now)

    system = len(messages[0]["content"])
    system_without_memory = len(empty[0]["content"])
    history = sum(len(item["content"]) for item in messages[1:-1])
    current = len(messages[-1]["content"])
    total = system + history + current
    dropped_turns = max(turns - MAX_HISTORY_TURNS, 0)
    return {
        "turns": turns,
        "fixed": system_without_memory,  # 규칙·프로필·빈 기억 틀
        "profile": len(persona["profile"]),
        "memory": system - system_without_memory,  # 기억이 들어가서 늘어난 만큼
        "history": history,
        "current": current,
        "total": total,
        "full": total + dropped_turns * (user_chars + reply_chars),
        "messages": len(messages),
    }


def load_persona(engine, code: str | None, fallback_chars: int) -> tuple[dict, str]:
    """로컬 DB에서 캐릭터 프로필(그룹 배경 + 캐릭터 프로필)을 읽는다. 못 읽으면 가짜 글. (persona, 출처 설명)을 돌려준다."""
    try:
        with engine.connect() as connection:
            row = connection.execute(
                text(
                    "SELECT c.code, c.name, g.context, c.persona_profile, c.persona_version "
                    "FROM public.characters c JOIN public.character_groups g ON g.id = c.group_id "
                    "WHERE (CAST(:code AS text) IS NULL OR c.code = :code) ORDER BY c.id LIMIT 1"
                ),
                {"code": code},
            ).first()
    except Exception as exc:  # noqa: BLE001 - DB가 없어도 가짜 글로 잴 수 있게
        row, reason = None, f"DB를 읽지 못함({type(exc).__name__})"
    else:
        reason = "해당 캐릭터 없음"
    if row is None or not (row[2] or row[3]):
        return {"name": "가짜", "profile": filler(fallback_chars), "version": 1}, f"가짜 글 {fallback_chars:,}자 ({reason})"
    profile = "\n\n".join(part for part in (row[2], row[3]) if part)
    return {"name": row[1], "profile": profile, "version": int(row[4] or 1)}, f"로컬 DB 캐릭터 `{row[0]}` (그룹 배경 + 프로필 {len(profile):,}자)"


def calibrate(engine, limit: int = 500) -> dict | None:
    """예전 실제 게이트 호출의 (프롬프트 글자 수, 입력 토큰 수) 짝에서 토큰 ÷ 글자 비율을 구한다. 기록이 없으면 None."""
    sql = text(
        """
        SELECT (u->>'prompt_tokens')::int AS tokens, m.text AS message,
               (SELECT p.text FROM public.messages p
                 WHERE p.conversation_id = m.conversation_id AND p.id < m.id AND p.role = 'ASSISTANT'
                 ORDER BY p.id DESC LIMIT 1) AS previous
        FROM ai.memory_jobs j
        JOIN LATERAL jsonb_array_elements(j.result->'usage') u ON u->>'stage' = 'gate' AND u->>'prompt_tokens' IS NOT NULL
        JOIN public.messages m ON m.id = j.source_message_id
        WHERE j.status = 'done'
        ORDER BY j.id DESC LIMIT :limit
        """
    )
    try:
        with engine.connect() as connection:
            rows = connection.execute(sql, {"limit": limit}).all()
    except Exception:  # noqa: BLE001 - 기록이 없거나 DB가 없으면 환산 없이 간다
        return None
    pairs = []
    for tokens, message, previous in rows:
        parts = ([f"[직전 캐릭터 발화]\n{previous}"] if previous else []) + [f"[사용자 메시지]\n{message}"]
        chars = len(memory_prompts.GATE_SYSTEM) + len("\n\n".join(parts))
        pairs.append((chars, tokens))
    if len(pairs) < 10:
        return None
    ratios = sorted(tokens / chars for chars, tokens in pairs)
    return {
        "pairs": len(pairs),
        "ratio": sum(tokens for _, tokens in pairs) / sum(chars for chars, _ in pairs),
        "ratio_low": ratios[int(len(ratios) * 0.05)],
        "ratio_high": ratios[int(len(ratios) * 0.95) - 1],
    }


def render(args, persona_source: str, ratio: float | None, ratio_note: str, turns_list: list[int], persona: dict) -> str:
    def tokens(chars: int) -> str:
        return f"{chars * ratio:,.0f}" if ratio else "-"

    lines = [
        "## 대화 길이별 답변 프롬프트 크기", "",
        f"- 캐릭터 프로필: {persona_source}",
        f"- 토큰 환산: {ratio_note}",
        f"- 지금 방식은 최근 {MAX_HISTORY_TURNS}턴(메시지 {MAX_HISTORY_TURNS * 2}개)만 넣는다. \"전부 넣기\"는 요약도 자르기도 안 한다고 가정한 크기다.",
    ]
    for name, lengths in LENGTH_PROFILES.items():
        lines += [
            "", f"### 메시지 길이 {name} (사용자 {lengths[0]}자 · 답변 {lengths[1]}자), 기억 {args.memory}", "",
            "| 이전 대화 | 지금 방식: 글자 | 토큰(환산) | 전부 넣기: 글자 | 토큰(환산) | 전부 넣기 ÷ 지금 방식 |",
            "| ---: | ---: | ---: | ---: | ---: | ---: |",
        ]
        for turns in turns_list:
            m = measure(turns, lengths, MEMORY_PROFILES[args.memory], persona)
            lines.append(
                f"| {turns:,}턴 | {m['total']:,} | {tokens(m['total'])} | {m['full']:,} | {tokens(m['full'])} | {m['full'] / m['total']:.1f}배 |"
            )

    lines += [
        "", f"### 구성 요소별 글자 수 (이전 대화 {MAX_HISTORY_TURNS}턴 이상, 지금 방식의 상한)", "",
        "| 메시지 길이 | 기억 | 규칙·프로필(고정) | 기억 | 최근 이력 | 현재 메시지 | 합계 | 토큰(환산) |",
        "| --- | --- | ---: | ---: | ---: | ---: | ---: | ---: |",
    ]
    for name, lengths in LENGTH_PROFILES.items():
        for memory_name, memory in MEMORY_PROFILES.items():
            m = measure(MAX_HISTORY_TURNS, lengths, memory, persona)
            lines.append(
                f"| {name} | {memory_name} | {m['fixed']:,} | {m['memory']:,} | {m['history']:,} | {m['current']:,} | {m['total']:,} | {tokens(m['total'])} |"
            )
    lines += ["", f"규칙·프로필(고정) 중 캐릭터 프로필은 {len(persona['profile']):,}자다."]
    return "\n".join(lines)


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--turns", default="0,5,20,100,300,1000,3000", help="이전 대화 턴 수 단계. 쉼표, 오름차순")
    parser.add_argument("--memory", default="보통", choices=list(MEMORY_PROFILES), help="턴 수별 표에 쓸 기억 가정")
    parser.add_argument("--character-code", default=None, help="프로필을 읽을 캐릭터 코드. 없으면 첫 캐릭터")
    parser.add_argument("--profile-chars", type=int, default=3000, help="DB에서 프로필을 못 읽을 때 쓰는 가짜 글 길이")
    parser.add_argument("--no-calibrate", action="store_true", help="로컬 DB 기록으로 토큰 환산 비율을 구하지 않는다")
    parser.add_argument("--tokens-per-char", type=float, default=None, help="토큰 ÷ 글자 비율을 직접 준다")
    args = parser.parse_args()
    try:
        turns_list = parse_turns(args.turns)
    except ValueError as exc:
        parser.error(str(exc))

    settings = get_settings()
    engine = create_engine(settings.database_url) if settings.database_url else None
    if engine is not None:
        persona, persona_source = load_persona(engine, args.character_code, args.profile_chars)
    else:
        persona, persona_source = {"name": "가짜", "profile": filler(args.profile_chars), "version": 1}, f"가짜 글 {args.profile_chars:,}자"

    ratio, ratio_note = args.tokens_per_char, "직접 준 비율"
    if ratio is None:
        found = None if (args.no_calibrate or engine is None) else calibrate(engine)
        if found:
            ratio = found["ratio"]
            ratio_note = (
                f"글자 1개당 {ratio:.2f}토큰. 로컬 DB의 실제 게이트 호출 {found['pairs']}건에서 구함"
                f"(호출별 비율의 5~95% 범위 {found['ratio_low']:.2f}~{found['ratio_high']:.2f}). 게이트 모델 기준이라 답변 모델과 다를 수 있다"
            )
        else:
            ratio_note = "환산 안 함(기록 없음)"
    else:
        ratio_note = f"글자 1개당 {ratio:.2f}토큰 (직접 준 비율)"

    print(render(args, persona_source, ratio, ratio_note, turns_list, persona))
    print("\n" + json.dumps({"tokens_per_char": ratio}, ensure_ascii=False))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
