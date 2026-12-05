"""기억 추출 (S15P31C109-79). 담당: 윤성용

메시지 하나에서 기억 후보를 뽑아 검증까지 하고 결과만 돌려준다. 적용(저장·정정·삭제)은 하지 않는다.
단계는 전략 §4.2의 넷이고, 비싼 호출 앞에 싼 단계를 둔다.

  0 규칙   감탄·웃음·이모지뿐이고 이 사용자×캐릭터에 보류 중인 것이 없으면 건너뜀. 글자 수로는 거르지 않는다.
  1 게이트 작은 모델에 "기억할 것·변경 요청이 있나" 예/아니오. 확실히 없을 때만 아니오(재현율 우선).
  2 후보   현재 메시지 임베딩 → 가까운 사건 5건 + 보류 중인 사건.
  3 추출   본 모델에 규칙·후보·지금 시각을 주고 후보 JSON을 받는다.
  4 검증   서버가 §4.3 규칙으로 거부·보류를 정한다. LLM은 제안만 한다.

호출 기록: 외부 호출(게이트·임베딩·추출)마다 LlmCallUsage를 남기고, 실패하면 ExtractionError에 그때까지의 기록을 실어 올린다.
"""

from __future__ import annotations

import json
import re
import time as clock
import unicodedata
from datetime import date, time

from sqlalchemy.orm import Session

import logging

from pydantic import ValidationError

from app.core.config import get_settings
from app.core.errors import AppError
from app.memory import service
from app.memory.embedding import Embedder, EmbeddingError
from app.memory.llm import MemoryLlm, MemoryLlmError
from app.memory.prompts import extraction_messages, gate_messages
from app.memory.schemas import (
    ExtractionInput,
    ExtractionReport,
    ExtractionResult,
    GateVerdict,
    LlmCallUsage,
    MemoryCandidate,
    MemoryFact,
    RejectedCandidate,
    SourceMessage,
)

log = logging.getLogger(__name__)

# 본 추출에 보여 주는 기존 사건 수. 프롬프트 대부분이 이 목록이라 기억이 늘어도 비용이 따라 늘지 않게 한다(전략 §4.2).
CANDIDATE_LIMIT = 5
# 확신도 하한. 이보다 낮으면 자동 반영하지 않고 보류한다. 삭제는 되돌릴 수 없어 더 높다(전략 §5.5 "정정보다 보수적으로").
# 값은 가정이다. 평가(-83·-84)에서 보류 비율을 보고 다시 정한다.
REVIEW_CONFIDENCE_MIN = 0.5
DELETE_CONFIDENCE_MIN = 0.8


class ExtractionError(AppError):
    """외부 호출 실패로 추출을 끝내지 못했다. usage에 실패한 호출까지의 기록이 있다(워커가 jobs에 적는다)."""

    def __init__(self, message: str, usage: list[LlmCallUsage]) -> None:
        super().__init__("MEMORY_EXTRACTION_UNAVAILABLE", message, status_code=503)
        self.usage = usage


# ---------------------------------------------------------------------------
# 0단계 규칙
# ---------------------------------------------------------------------------

# 뜻이 없는 감탄만 모은다. "응"·"네"·"ㅇㅇ"은 직전 질문에 대한 답(= 변경 확인)일 수 있어 넣지 않는다.
_INTERJECTIONS = {"와", "우와", "오", "오오", "헐", "앗", "엥", "음", "흠", "아", "어", "휴", "후", "하", "호"}
_LAUGH_CRY = re.compile(r"[ㅋㅎㅠㅜ]+")


def rule_skips(text: str) -> bool:
    """감탄·웃음·울음·이모지·문장부호만 있으면 True. 글자 하나라도 남으면 False.

    "ㅋㅋㅋ", "😂😂", "와...!!", "ㅠㅠ 헐"은 True. "응", "21일로", "취소됐어", "ㅋㅋ 면접 취소됐어"는 False.
    보류 중인 사건이 있으면 이 결과와 무관하게 게이트로 넘긴다(호출 쪽이 본다).
    """
    rest = _LAUGH_CRY.sub("", text)
    rest = "".join(ch for ch in rest if not _is_symbol(ch))
    tokens = rest.split()
    return all(token in _INTERJECTIONS for token in tokens)


def _is_symbol(ch: str) -> bool:
    """문장부호·기호·이모지·공백·제어 문자는 True. 한글·숫자·영문은 False."""
    if ch.isspace():
        return True
    category = unicodedata.category(ch)
    return category[0] in ("P", "S", "M", "C")


# ---------------------------------------------------------------------------
# 1단계 게이트
# ---------------------------------------------------------------------------

_QUOTES = "\"'“”‘’([ "


def parse_gate(raw: str) -> bool:
    """'아니오'로 시작할 때만 False. 그 밖의 모든 답(예, 빈 답, 설명)은 True로 본다(재현율 우선)."""
    head = raw.strip().lstrip(_QUOTES).lower()
    return not (head.startswith("아니") or head.startswith("no"))


async def run_gate(llm: MemoryLlm, given: ExtractionInput, usage: list[LlmCallUsage]) -> GateVerdict:
    """게이트 호출 1회. usage에 기록을 덧붙이고 판정을 돌려준다. 실패하면 ExtractionError."""
    reply_text = await call_llm(llm, "gate", gate_messages(given), usage)
    return GateVerdict(has_memory=parse_gate(reply_text), raw=reply_text[:200])


async def call_llm(llm: MemoryLlm, stage: str, messages: list[dict[str, str]], usage: list[LlmCallUsage]) -> str:
    """호출하고 성공·실패를 usage에 남긴다. 실패는 ExtractionError(503)로 바꿔 올린다."""
    try:
        reply = await llm.complete(messages)
    except MemoryLlmError as exc:
        usage.append(LlmCallUsage(stage=stage, model=exc.model, elapsed_ms=exc.elapsed_ms, ok=False, error=exc.kind))
        raise ExtractionError(f"{stage} 모델 호출에 실패했습니다: {exc.kind}", usage) from exc
    usage.append(
        LlmCallUsage(
            stage=stage,
            model=reply.model,
            prompt_tokens=reply.prompt_tokens,
            completion_tokens=reply.completion_tokens,
            elapsed_ms=reply.elapsed_ms,
        )
    )
    return reply.text


# ---------------------------------------------------------------------------
# 2단계 후보 수집
# ---------------------------------------------------------------------------


def collect_candidates(
    session: Session, embedder: Embedder | None, given: ExtractionInput, usage: list[LlmCallUsage]
) -> list[MemoryFact]:
    """본 추출에 보여 줄 기존 사건: 가까운 순 5건 + 보류 중인 사건. 보류가 앞, 그다음 거리순.

    활성 기억이 5건 이하면 임베딩을 생략하고 전부 보여 준다. "상위 5건"이 전부와 같아 결과가 달라지지 않고
    호출 1회를 아낀다(조회 깔때기의 지름길과 같은 생각). 5건을 넘으면 현재 메시지를 임베딩해 search_events로 고른다.
    임베딩이 없거나 실패하면 후보 없이 진행하지 않고 ExtractionError를 올린다. 후보가 비면 정정이 새 사건으로
    저장돼 중복이 생기므로, 워커가 나중에 다시 시도하는 쪽이 안전하다.
    """
    active = service.list_active_events(session, given.user_id, given.character_id).facts
    if len(active) <= CANDIDATE_LIMIT:
        return active
    pending = [fact for fact in active if fact.pending_review]

    if embedder is None:
        raise ExtractionError("임베딩 설정(GMS_API_KEY)이 없어 후보 사건을 고를 수 없습니다.", usage)
    started = clock.perf_counter()
    try:
        hits = service.search_events(
            session, embedder, given.user_id, given.character_id, given.message.text, limit=CANDIDATE_LIMIT
        )
    except EmbeddingError as exc:
        usage.append(
            LlmCallUsage(stage="embedding", model=embedder.model, elapsed_ms=_ms(started), ok=False, error="embedding_unavailable")
        )
        raise ExtractionError("현재 메시지를 임베딩하지 못해 후보 사건을 고를 수 없습니다.", usage) from exc
    usage.append(LlmCallUsage(stage="embedding", model=embedder.model, elapsed_ms=_ms(started)))

    chosen = list(pending)
    seen = {fact.event_id for fact in pending}
    for hit in hits:
        if hit.fact.event_id not in seen:
            chosen.append(hit.fact)
            seen.add(hit.fact.event_id)
    return chosen


def _ms(started: float) -> int:
    return max(0, int((clock.perf_counter() - started) * 1000))


# ---------------------------------------------------------------------------
# 3단계 본 추출: 모델 출력 읽기
# ---------------------------------------------------------------------------

_FENCE = re.compile(r"^\s*```(?:json)?\s*|\s*```\s*$", re.IGNORECASE)


def parse_extraction_output(text: str) -> list[dict]:
    """모델이 돌려준 글에서 후보 목록(JSON)을 꺼낸다. 코드 울타리(```)는 벗긴다.

    {"candidates": [...]} 또는 [...] 둘 다 받는다. 형식이 아니면 ValueError. 항목 하나하나의 검증(필수 필드 등)은
    여기서 하지 않고 4단계가 MemoryCandidate로 바꾸면서 한다. 그래야 "어느 후보가 왜 거부됐는지"를 남길 수 있다.
    """
    cleaned = _FENCE.sub("", text.strip())
    try:
        data = json.loads(cleaned)
    except json.JSONDecodeError as exc:
        raise ValueError(f"추출 결과가 JSON이 아닙니다: {exc.msg}") from None
    if isinstance(data, dict):
        data = data.get("candidates")
    if not isinstance(data, list):
        raise ValueError('추출 결과에 "candidates" 목록이 없습니다.')
    if not all(isinstance(item, dict) for item in data):
        raise ValueError("후보 목록의 항목이 객체가 아닙니다.")
    return data


# ---------------------------------------------------------------------------
# 4단계 서버 검증 (전략 §4.3). LLM은 제안만 하고 규칙은 여기서 지킨다.
# ---------------------------------------------------------------------------


def validate_candidates(
    items: list[dict], presented: list[MemoryFact], adjusted: list[str] | None = None, source: SourceMessage | None = None
) -> tuple[list[MemoryCandidate], list[RejectedCandidate]]:
    """모델이 낸 후보를 하나씩 MemoryCandidate로 바꾸며 거부·보류를 정한다. 거부는 이유와 원문을 남긴다.

    거부하기 전에 "일정 모양"을 맞춰 준다(_fit_schedule_shape, -332). adjusted 목록을 주면 무엇을 바꿨는지 한 줄씩 적어 준다.
    확인이 필요한 새 일정은 추정한 날짜를 저장하지 않고 사용자의 말 그대로 사실로 바꾼다(_keep_uncertain_schedule_as_said, -333).
    source는 현재 사용자 메시지다. 주면 "언제 한 말인지"를 문장에 넣는다.

    거부(저장 안 함): 형식 오류, 보여 준 목록 밖의 target_event_id(설계 위반 로그), 대상 사건과 종류 불일치,
      캐릭터 발화만을 근거로 한 새 사건, 같은 사건을 두 후보가 바꾸려 함.
    보류(needs_review로 바꿔 돌려줌): 문장의 날짜·시각이 계산한 event_date·event_time과 다름(승계 계산 뒤 비교),
      확신도가 하한보다 낮음(삭제는 더 높은 하한).
    action "none"은 "이 메시지엔 없음"이므로 조용히 버린다. 소유·삭제 여부는 presented가 소유 조건으로 조회된 목록이라
    "목록 안에 있음"으로 함께 보장된다.
    """
    by_id = {fact.event_id: fact for fact in presented}
    accepted: list[MemoryCandidate] = []
    rejected: list[RejectedCandidate] = []
    touched: set[int] = set()

    for raw in items:
        if raw.get("action") == "none":
            continue
        cleaned = {key: value for key, value in raw.items() if not (key in ("changed_fields", "evidence") and value is None)}
        cleaned = _fit_schedule_shape(cleaned, by_id, adjusted)
        cleaned = _drop_echoed_values(cleaned, by_id)
        try:
            candidate = MemoryCandidate.model_validate(cleaned)
        except ValidationError as exc:
            first = exc.errors()[0]
            where = ".".join(str(part) for part in first.get("loc", ()))
            rejected.append(RejectedCandidate(reason=f"형식 오류 {where}: {first.get('msg', '')}"[:300], raw=raw))
            continue

        reason = _rejection_reason(candidate, by_id, touched)
        if reason is not None:
            rejected.append(RejectedCandidate(reason=reason, raw=raw))
            continue

        hold = _hold_reason(candidate, by_id)
        if hold is not None and not candidate.needs_review:
            candidate = candidate.model_copy(update={"needs_review": True, "review_reason": hold})
        candidate = _keep_uncertain_schedule_as_said(candidate, source, adjusted)
        if candidate.target_event_id is not None:
            touched.add(candidate.target_event_id)
        accepted.append(candidate)
    return accepted, rejected


def _fit_schedule_shape(raw: dict, by_id: dict[int, MemoryFact], adjusted: list[str] | None) -> dict:
    """날짜가 있고 없음에 따라 후보의 모양을 맞춘다. 거부하면 기억이 통째로 사라지는 두 경우를 받아 준다 (-332).

    2026-11-10 실제 호출로 둘 다 재현했다(eval/results/date-only-schedule-2026-11-10.md).
    - 날짜 없는 일정 만들기("나 면접 보게 됐어") → 사실(fact)로 바꾼다. 일정은 날짜가 필수라 그대로 두면 형식 오류로 거부되고
      "면접을 본다"는 것 자체가 남지 않는다. 시각만 있는 값은 버린다(문장에는 남아 있다).
    - 일정이 아닌 사건에 날짜를 넣는 정정("면접 날짜는 19일이야", 대상이 날짜 없는 사실) → 새 일정 만들기로 바꾼다.
      사건의 종류는 바꿀 수 없어 그대로 두면 거부되고 날짜가 영영 저장되지 않는다. 옛 사실은 그대로 둔다(틀린 내용이 아니다).
    모델을 고쳐 쓰게 하지 않고 서버가 바꾸는 이유: 모델의 제안 자체는 맞았고, 서버 규칙으로 바꾸면 매번 같은 결과가 나온다.
    """
    action, kind = raw.get("action"), raw.get("kind")
    if action == "create" and kind == "schedule" and not raw.get("event_date"):
        _note(adjusted, "날짜 없는 일정 후보를 사실(fact)로 바꿔 받았습니다.")
        return {**raw, "kind": "fact", "event_date": None, "event_time": None}
    if action == "correct" and raw.get("event_date"):
        target = by_id.get(raw.get("target_event_id"))
        if target is not None and target.kind != "schedule":
            _note(adjusted, f"사건 {target.event_id}({target.kind})에 날짜를 넣는 정정을 새 일정 만들기로 바꿔 받았습니다.")
            return {**raw, "action": "create", "kind": "schedule", "target_event_id": None, "changed_fields": []}
    return raw


# 사용자의 말을 문장에 옮길 때의 길이 상한. content는 500자까지라 앞뒤 문구를 빼고 여유를 둔다.
_SAID_QUOTE_LIMIT = 300


def _keep_uncertain_schedule_as_said(
    candidate: MemoryCandidate, source: SourceMessage | None, adjusted: list[str] | None
) -> MemoryCandidate:
    """확인이 필요한 새 일정은 날짜를 확정하지 않고, 사용자가 한 말을 그대로 담은 사실로 바꾼다 (-333).

    2026-11-10 실제 호출에서 "다음 주에 면접이 있어"는 추정한 날짜로, "5일에 면접이 잡혔어"(오늘 10일)는 이미 지난 날짜로
    저장됐다. 모델은 둘 다 needs_review로 표시했지만 새로 만드는 기억에는 보류할 대상 사건이 없어 그대로 저장되고 있었다.
    그러면 캐릭터가 틀린 날짜를 사실처럼 말한다. 모른다고 하는 것보다 나쁘다.
    - 바꾼 뒤: kind fact, 날짜·시각 없음, content는 `사용자는 2026년 11월 10일에 "다음 주에 면접이 있어"라고 말함`.
      말한 날짜를 넣는 이유는 "다음 주"·"5일" 같은 표현을 나중에 읽을 때 기준이 필요해서다. 지어낸 내용이 없다.
    - 사용자가 뒤에 날짜를 말하면 _fit_schedule_shape가 새 일정으로 받아 준다.
    - 대안이던 "추정 날짜로 저장하고 pending_review 표시"는 택하지 않았다. 확인 중인 기억이 있으면 그 사용자의 선제발화가
      멈추고(proactive.has_pending_review), 확인 중이 언제 풀리는지가 정해져 있지 않다(전략 §12).
    서버가 건 보류(문장의 날짜와 계산한 날짜가 다름, 확신도 낮음)도 같은 길로 간다. 일정이 아닌 새 기억과 기존 사건의
    정정·취소·삭제는 건드리지 않는다.
    """
    if not (candidate.action == "create" and candidate.kind == "schedule" and candidate.needs_review):
        return candidate
    quotes = [item.quote for item in candidate.evidence if item.role == "user"]
    said = " ".join(quotes) or (source.text if source is not None else "")
    if not said:
        return candidate  # 옮길 말이 없으면 바꾸지 않는다(근거 없는 문장을 만들지 않는다)
    said = said[:_SAID_QUOTE_LIMIT]
    when = ""
    if source is not None:
        local = source.at.astimezone(get_settings().tz)
        when = f"{local.year}년 {local.month}월 {local.day}일에 "
    _note(adjusted, f"확인이 필요한 새 일정을 날짜 없이 사용자의 말 그대로 사실(fact)로 바꿔 받았습니다: {candidate.review_reason}"[:300])
    return MemoryCandidate.model_validate({
        **candidate.model_dump(), "kind": "fact", "content": f'사용자는 {when}"{said}"라고 말함',
        "event_date": None, "event_time": None, "needs_review": False, "review_reason": None,
    })


def _note(adjusted: list[str] | None, text: str) -> None:
    log.info("추출 후보 조정: %s", text)
    if adjusted is not None:
        adjusted.append(text)


def _drop_echoed_values(raw: dict, by_id: dict[int, MemoryFact]) -> dict:
    """모델이 바꾸지 않은 날짜·시각을 되풀이해 적은 것을 비운다. 2026-10-30 실제 호출에서 둘 다 실제로 나왔다.

    - cancel·done·delete: 상태만 바뀌므로 날짜·시각·changed_fields를 비운다(125 뒤 130에서 "21일 14:00"을 그대로 적어 옴).
    - correct: changed_fields 밖의 값이 기존 current와 같으면 비운다("시간은 그대로"인데 event_time=14:00을 적어 옴).
      다르면 두지 않고 그대로 두어 형식 검증이 거부하게 한다. "바뀐 건지 아닌지"를 서버가 짐작하지 않기 위해서다.
    """
    action = raw.get("action")
    if action in ("cancel", "done", "delete"):
        return {**raw, "event_date": None, "event_time": None, "changed_fields": []}
    if action != "correct":
        return raw
    target = by_id.get(raw.get("target_event_id"))
    if target is None:
        return raw
    changed = raw.get("changed_fields") or []
    cleaned = dict(raw)
    for field, parse in (("event_date", date.fromisoformat), ("event_time", time.fromisoformat)):
        value = cleaned.get(field)
        if value is None or field in changed:
            continue
        try:
            same = parse(str(value)) == getattr(target, field)
        except ValueError:
            same = False
        if same:
            cleaned[field] = None
    return cleaned


def _rejection_reason(candidate: MemoryCandidate, by_id: dict[int, MemoryFact], touched: set[int]) -> str | None:
    target_id = candidate.target_event_id
    if target_id is not None:
        target = by_id.get(target_id)
        if target is None:
            log.warning("설계 위반: 추출이 보여 주지 않은 사건 %s를 가리켰습니다.", target_id)
            return f"target_event_id {target_id}는 보여 준 후보 목록 밖입니다."
        if target_id in touched:
            return f"사건 {target_id}를 바꾸는 후보가 이미 있습니다. 한 메시지에서 같은 사건은 한 번만 바꿉니다."
        if candidate.action in ("cancel", "done") and target.kind != "schedule":
            return f"{candidate.action}은 일정에만 쓸 수 있는데 사건 {target_id}는 {target.kind}입니다."
        if candidate.kind != target.kind:
            return f"후보 종류({candidate.kind})가 사건 {target_id}의 종류({target.kind})와 다릅니다."
    if candidate.action == "create" and candidate.evidence and all(item.role == "assistant" for item in candidate.evidence):
        return "캐릭터 발화만을 근거로 새 사건을 만들 수 없습니다. 사용자 발화가 근거여야 합니다."
    return None


def _hold_reason(candidate: MemoryCandidate, by_id: dict[int, MemoryFact]) -> str | None:
    """보류 사유. 승계 계산(changed_fields 밖은 기존 값)을 한 뒤 문장과 비교한다."""
    if candidate.action == "delete" and candidate.confidence < DELETE_CONFIDENCE_MIN:
        return f"삭제 확신도 {candidate.confidence:.2f}가 하한 {DELETE_CONFIDENCE_MIN}보다 낮습니다."
    if candidate.confidence < REVIEW_CONFIDENCE_MIN:
        return f"확신도 {candidate.confidence:.2f}가 하한 {REVIEW_CONFIDENCE_MIN}보다 낮습니다."
    if candidate.kind != "schedule" or candidate.action not in ("create", "correct"):
        return None
    if candidate.action == "create":
        event_date, event_time = candidate.event_date, candidate.event_time
    else:
        current = by_id[candidate.target_event_id]  # 거부 검사에서 존재를 확인했다
        event_date = candidate.event_date if "event_date" in candidate.changed_fields else current.event_date
        event_time = candidate.event_time if "event_time" in candidate.changed_fields else current.event_time
    return service.content_schedule_conflict(candidate.content, event_date, event_time)


# ---------------------------------------------------------------------------
# 전체 흐름
# ---------------------------------------------------------------------------


async def extract(
    session: Session,
    given: ExtractionInput,
    gate_llm: MemoryLlm,
    extract_llm: MemoryLlm,
    embedder: Embedder | None,
) -> ExtractionReport:
    """메시지 하나를 0 규칙 → 1 게이트 → 2 후보 → 3 추출 → 4 검증으로 처리하고 보고를 돌려준다. 적용은 하지 않는다.

    외부 호출이 실패하면 ExtractionError(503, usage 포함)를 올린다. 모델이 JSON이 아닌 글을 돌려준 것도 같은 오류다.
    """
    usage: list[LlmCallUsage] = []
    result = ExtractionResult(
        user_id=given.user_id,
        character_id=given.character_id,
        source_message_id=given.message.message_id,
        message_at=given.message.at,
    )

    if rule_skips(given.message.text) and not _has_pending(session, given):
        return ExtractionReport(result=result, stage="rule")

    gate = await run_gate(gate_llm, given, usage)
    if not gate.has_memory:
        return ExtractionReport(result=result, stage="gate", gate=gate, usage=usage)

    presented = collect_candidates(session, embedder, given, usage)
    text = await call_llm(extract_llm, "extract", extraction_messages(given, presented), usage)
    try:
        items = parse_extraction_output(text)
    except ValueError as exc:
        raise ExtractionError(str(exc), usage) from None
    adjusted: list[str] = []
    accepted, rejected = validate_candidates(items, presented, adjusted, given.message)

    return ExtractionReport(
        result=result.model_copy(update={"candidates": accepted}),
        stage="extract",
        gate=gate,
        presented_event_ids=[fact.event_id for fact in presented],
        rejected=rejected,
        adjusted=adjusted,
        usage=usage,
    )


def _has_pending(session: Session, given: ExtractionInput) -> bool:
    """보류 중인 사건이 있으면 0단계 규칙을 적용하지 않는다. "응" 한 마디가 보류를 푸는 답일 수 있다(§4.2)."""
    active = service.list_active_events(session, given.user_id, given.character_id).facts
    return any(fact.pending_review for fact in active)
