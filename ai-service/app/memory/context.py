"""답변 전 기억 조회 깔때기 (S15P31C109-149 기본 경로, -80 의미 검색 연결). 담당: 윤성용

페르소나 모듈이 답변을 만들기 전에 부르는 `get_context(session, request, now, embedder)`다. 계약은 docs/memory-context-contract.md,
설계는 docs/memory-strategy.md §6.1이다. 같은 프로세스 안의 함수 호출이 기본이고 HTTP(GET /memory/context)는 디버깅용이다.

단계 (전략 §6.1)
  0 지름길   활성 기억(current·비삭제)이 10건 이하면 전부를 후보로 삼는다. 질문 임베딩·의미 검색·거리 하한을 생략한다.
  1 후보     (a) 의미 검색: 질문을 임베딩해 가까운 순 30건, 거리 하한(설정 MEMORY_SEARCH_MAX_DISTANCE, 0.70) 밖은 뺀다 (-80)
             (b) 시간 창: scheduled이고 event_date가 지난 1일~앞으로 7일(날짜만 비교, 시각 없는 일정 포함)
             (c) 보류(pending_review) 사건
  2 유효성   소유·deleted_at IS NULL·current 재검사. SQL이 걸렀어도 코드에서 한 번 더 본다.
  3 통합     같은 사건은 한 자리. 시간 창에서 왔다는 표시는 유지.
  4 우선순위 보류 전부 → 시간 창 일정 가까운 순 2건 → 나머지 거리순(의미 검색 결과 순서), 거리가 같으면 최근 언급순.
  5 예산     최대 max_items건, content 글자 수 합계 max_chars. 넘치면 그 사실을 통째로 뺀다. 하나라도 빠지면 truncated.
  6 반환     MemoryContext. ok / empty(돌려줄 것 없음) / unavailable(DB 오류, 있는지 없는지 모름).

의미 검색이 안 될 때(임베딩 설정 없음·호출 실패): 기억이 "있는지 없는지 모르는" 상황은 아니므로 unavailable로 하지 않고,
-149의 임시 정책(나머지를 최근 언급순)으로 내려간다. 경고 로그를 남기고, 이 결과는 관련도순이 아니다.

보류 후보(c)는 사건의 pending_review 표시로 읽는다. 작업 테이블(jobs)의 보류 결과를 읽는 것은 워커 티켓 뒤에 붙인다.
query가 None이면 선제발화용 조회다: 시간 창의 scheduled만 가까운 순으로 돌려주고 보류·그 밖의 기억은 넣지 않는다(§6.4).
기준 시각(now)은 테스트가 고정할 수 있게 인자로 받고, 없으면 서비스 시간대의 지금이다.
"""

from __future__ import annotations

import logging
from dataclasses import dataclass
from datetime import date, datetime, time, timedelta

from sqlalchemy import select
from sqlalchemy.orm import Session

from app.core.config import get_settings
from app.core.errors import AppError
from app.core.diagnostics import log_internal_failure
from app.memory import timing
from app.memory.embedding import Embedder, EmbeddingError
from app.memory.models import MemoryEvent, MemoryVersion
from app.memory.schemas import ContextRequest, MemoryContext, MemoryFact
from app.memory.service import WITHOUT_VECTOR, _db_errors, _to_fact, search_events

log = logging.getLogger(__name__)

# 지름길: 활성 기억이 이 수 이하면 의미 검색 없이 전부를 후보로(§6.1 0단계). 조회 쪽 상수라 추출의 5건과 다르다.
SHORTCUT_LIMIT = 10
# 의미 검색 후보 수 (§6.1 1단계 (a))
SEARCH_LIMIT = 30
# 시간 창: 지난 1일 ~ 앞으로 7일 (날짜 기준)
WINDOW_PAST_DAYS = 1
WINDOW_FUTURE_DAYS = 7
# 우선순위에서 시간 창 일정이 먼저 차지하는 자리. 일정이 8개인 사용자가 음식을 물었을 때 일정이 다 차지하지 않게.
# 이 수를 넘는 창 안 일정도 후보에는 남는다. 거리가 없어 줄의 맨 뒤에 서고 예산이 남을 때만 들어간다. "2건으로 제한"이 아니며
# 일부러 둔 동작이다: 일정을 통째로 묻는 질문이 여기에 기댄다(S15P31C109-370, eval/results/window-schedule-slots-2026-11-12.md).
WINDOW_SLOTS = 2


@dataclass
class Candidate:
    fact: MemoryFact
    last_source_message_id: int
    in_window: bool
    # 의미 검색에서 온 후보의 거리(0 가까움 ~ 2 반대). 지름길·시간 창·보류·임시 정책으로만 온 후보는 None.
    distance: float | None = None


def today_in_service_tz(now: datetime | None = None) -> date:
    """기준 날짜. event_date는 서비스 시간대 벽시계 값이므로 '지금'도 같은 시간대로 바꿔 날짜만 쓴다."""
    tz = get_settings().tz
    current = now.astimezone(tz) if now is not None else datetime.now(tz)
    return current.date()


def in_time_window(fact: MemoryFact, today: date) -> bool:
    """scheduled이고 event_date가 [today-1, today+7] 안이면 True. 시각은 보지 않는다(day 정밀도)."""
    if fact.kind != "schedule" or fact.event_state != "scheduled" or fact.event_date is None:
        return False
    return today - timedelta(days=WINDOW_PAST_DAYS) <= fact.event_date <= today + timedelta(days=WINDOW_FUTURE_DAYS)


def _window_sort_key(fact: MemoryFact, today: date) -> tuple[int, date, time]:
    """가까운 순: 오늘과의 날짜 차이가 작은 것 → 날짜 이른 것 → 시각 이른 것(시각 없음은 맨 앞)."""
    assert fact.event_date is not None
    return (abs((fact.event_date - today).days), fact.event_date, fact.event_time or time.min)


def load_candidates(session: Session, user_id: int, character_id: int, today: date) -> list[Candidate]:
    """이 사용자×캐릭터의 활성 기억 전부를 유효성 재검사와 함께 읽는다. 10건 이하면 이것이 곧 후보 전부다.

    -149는 임베딩이 없어 10건을 넘어도 전부 읽은 뒤 코드에서 고른다(사용자×캐릭터 단위라 행 수가 작다).
    -80이 의미 검색을 붙이면 10건 초과일 때 세 갈래 SQL로 바뀐다.
    """
    rows = session.execute(
        select(MemoryEvent, MemoryVersion)
        .join(MemoryVersion, MemoryVersion.event_id == MemoryEvent.id)
        .where(
            MemoryEvent.user_id == user_id,
            MemoryEvent.character_id == character_id,
            MemoryEvent.deleted_at.is_(None),
            MemoryVersion.version_status == "current",
        )
        .options(WITHOUT_VECTOR)  # 벡터 값은 쓰지 않는다. 같이 읽으면 건수에 비례해 느려진다(-384, -392)
        .order_by(MemoryEvent.id)
    ).all()
    candidates: list[Candidate] = []
    for event, version in rows:
        # 2단계 유효성. SQL이 이미 걸렀지만 어긋나면 조용히 빼지 않고 드러낸다(search_similar와 같은 태도).
        if (
            event.user_id != user_id
            or event.character_id != character_id
            or event.deleted_at is not None
            or version.version_status != "current"
        ):
            raise AppError("MEMORY_CONTEXT_INVALID_ROW", "조회 결과에 남의 사건·삭제·과거 버전이 섞였습니다.", status_code=500)
        fact = _to_fact(event, version)
        candidates.append(Candidate(fact=fact, last_source_message_id=event.last_source_message_id or 0, in_window=in_time_window(fact, today)))
    return candidates


def prioritize(candidates: list[Candidate], today: date) -> list[MemoryFact]:
    """4단계 우선순위. 보류 전부 → 시간 창 가까운 순 2건 → 나머지는 거리순(거리 없는 것은 뒤), 같으면 최근 언급순. 같은 사건은 한 번만.

    거리가 None인 후보끼리는 최근 언급순이다. 지름길(전부 후보)과 임시 정책(의미 검색 실패)에서는 모두 None이라 -149와 같은 순서가 된다.
    """
    pending = [c for c in candidates if c.fact.pending_review]
    window = sorted((c for c in candidates if c.in_window and not c.fact.pending_review), key=lambda c: _window_sort_key(c.fact, today))
    taken = {c.fact.event_id for c in pending}
    ordered = [c.fact for c in pending]
    for c in window[:WINDOW_SLOTS]:
        ordered.append(c.fact)
        taken.add(c.fact.event_id)
    rest = sorted(
        (c for c in candidates if c.fact.event_id not in taken),
        key=lambda c: (c.distance is None, c.distance or 0.0, -c.last_source_message_id, -c.fact.event_id),
    )
    ordered.extend(c.fact for c in rest)
    return ordered


def collect_beyond_shortcut(
    session: Session, embedder: Embedder | None, request: ContextRequest, everything: list[Candidate],
    trace: dict | None = None,
) -> list[Candidate]:
    """1단계 세 갈래 (활성 기억이 10건을 넘을 때). (a) 의미 검색 30건 + 하한, (b) 시간 창, (c) 보류. 3단계 통합까지.

    설정 memory_search_guarantee가 N이면 (a)에서 가장 가까운 N건은 하한 밖이어도 남긴다(-369. 기본 0 = 끔).

    (b)·(c)는 이미 읽어 둔 전체 목록에서 고른다(사용자×캐릭터 단위라 행 수가 작다). (a)는 질문을 임베딩해 SQL로 거리를 잰다.
    의미 검색이 안 되면 전체 목록을 그대로 돌려줘 -149의 임시 정책(최근 언급순)으로 내려간다.
    trace를 주면 어느 길로 갔는지(path: semantic|fallback) 적어 준다(-238 시간 기록용).
    """
    assert request.query is not None
    by_id = {c.fact.event_id: c for c in everything}
    settings = get_settings()
    floor, guarantee = settings.memory_search_max_distance, settings.memory_search_guarantee
    try:
        # guarantee가 있으면 하한 없이 가까운 순으로 받아 온 뒤 아래에서 거른다(가까운 guarantee건은 하한 밖이어도 남긴다).
        hits = search_events(
            session, embedder, request.user_id, request.character_id, request.query,
            limit=SEARCH_LIMIT, max_distance=None if guarantee else floor,
        )
    except EmbeddingError as exc:
        log_internal_failure("memory_semantic_fallback", exc)
        if trace is not None:
            trace["path"] = "fallback"
            trace["fallback_reason"] = exc.message[:120]  # 타임아웃·차단기 열림·설정 없음을 기록에서 구분한다(-306)
        return everything
    if trace is not None:
        trace["path"] = "semantic"
    chosen: dict[int, Candidate] = {}
    for index, hit in enumerate(hits):  # 가까운 순
        if guarantee and index >= guarantee and float(hit.distance) > floor:
            continue
        known = by_id.get(hit.fact.event_id)
        if known is None:
            # 전체 목록을 읽은 뒤 생긴 사건이거나 조건이 어긋난 것. 유효성 재검사 원칙대로 조용히 넣지 않는다.
            continue
        chosen[known.fact.event_id] = Candidate(known.fact, known.last_source_message_id, known.in_window, float(hit.distance))
    for c in everything:
        if (c.in_window or c.fact.pending_review) and c.fact.event_id not in chosen:
            chosen[c.fact.event_id] = c
    return list(chosen.values())


def apply_budget(ordered: list[MemoryFact], max_items: int, max_chars: int) -> tuple[list[MemoryFact], bool]:
    """5단계 예산. 넣으면 글자 수가 넘치는 사실은 통째로 건너뛰고(문장을 자르지 않음) 다음 것을 본다. 하나라도 빠지면 truncated."""
    chosen: list[MemoryFact] = []
    used = 0
    truncated = False
    for fact in ordered:
        if len(chosen) >= max_items:
            truncated = True
            break
        length = len(fact.content)
        if used + length > max_chars:
            truncated = True
            continue
        chosen.append(fact)
        used += length
    return chosen, truncated


def get_context(
    session: Session, request: ContextRequest, now: datetime | None = None, embedder: Embedder | None = None
) -> MemoryContext:
    """답변 전 기억 조회. DB 오류는 올리지 않고 status=unavailable로 돌려준다(계약 §3.1: 장애와 '기억 없음'을 구분).

    embedder가 None이면 의미 검색 없이 -149 경로(10건 초과 시 최근 언급순)로 동작한다.
    소요 시간과 경로(path)는 timing.measure("context")로 남긴다(-238). 답변 전 구간이라 30초 예산을 쓴다.
    """
    with timing.measure("context", user_id=request.user_id, character_id=request.character_id) as rec:
        result = _get_context(session, request, now, embedder, rec)
        rec["status"] = result.status
        rec["facts"] = len(result.facts)
    return result


def _get_context(
    session: Session, request: ContextRequest, now: datetime | None, embedder: Embedder | None, trace: dict
) -> MemoryContext:
    today = today_in_service_tz(now)
    trace["path"] = "proactive" if request.query is None else "shortcut"
    try:
        with _db_errors():
            candidates = load_candidates(session, request.user_id, request.character_id, today)
            if request.query is not None and len(candidates) > SHORTCUT_LIMIT:
                candidates = collect_beyond_shortcut(session, embedder, request, candidates, trace)
    except AppError as exc:
        log_internal_failure("memory_context_unavailable", exc)
        trace["ok"] = False
        trace["error"] = f"{exc.code}: {exc.message}"[:200]
        return MemoryContext(
            status="unavailable", user_id=request.user_id, character_id=request.character_id, message=exc.message
        )

    if request.query is None:
        # 선제발화용: 시간 창의 scheduled만 가까운 순. 보류·취소·완료·비일정은 넣지 않는다.
        ordered = [c.fact for c in sorted((c for c in candidates if c.in_window), key=lambda c: _window_sort_key(c.fact, today))]
    else:
        ordered = prioritize(candidates, today)

    facts, truncated = apply_budget(ordered, request.max_items, request.max_chars)
    return MemoryContext(
        status="ok" if facts else "empty",
        user_id=request.user_id,
        character_id=request.character_id,
        facts=facts,
        truncated=truncated,
    )
