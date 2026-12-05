"""장기기억 처리 로직. 담당: 윤성용

라우터는 요청을 받아 여기로 넘기기만 한다. DB 작업과 규칙 검사는 여기서 한다.

현재 범위: 사건 생성, 활성 기억 조회, 사건 이력 조회(S15P31C109-77, -146에서 v3 열로 맞춤),
정정·취소·완료 적용(-78), 사건 단위 삭제(-147), 재적용 무변경·롤백 복구·보류(-148),
임베딩 저장·의미 검색(-82). 추출은 -79, 조회 깔때기는 -80에서 추가한다.

규칙 (자세한 내용은 docs/memory-schema.md)
- 조회는 항상 user_id·character_id를 함께 조건으로 건다. 다른 사용자·캐릭터의 기억은 보이지 않는다.
- "활성 기억"은 deleted_at IS NULL인 사건의 version_status='current' 버전이다.
  취소·완료된 일정도 current로 남으므로 포함되고, event_state로 구분한다.
- 남의 사건, 삭제된 사건, 없는 사건은 모두 같은 404로 답한다. 존재 여부를 드러내지 않기 위해서다.
- 변경(정정·취소·완료)은 행을 고치지 않고 새 버전을 더한다. 기존 current를 superseded로 바꾼 뒤 새 current를 넣는다.
  순서가 중요하다. INSERT가 먼저면 "current 최대 하나" 인덱스에 걸린다.
- 변경 전에 사건 행을 잠근다(SELECT ... FOR UPDATE). 같은 사건에 두 변경이 동시에 오면 한쪽이 기다렸다가
  상대가 만든 current를 읽고 그 위에 적용한다. 그래서 125(날짜)와 126(시각)이 겹쳐도 21일 15:00이 된다.
- 순서 검사: 변경의 source_message_id가 events.last_source_message_id보다 커야 적용한다.
  작으면 늦게 도착한 옛 결과(stale)라 아무것도 바꾸지 않는다. 같으면 그 메시지로 만든 버전이 실제로 있을 때만
  already_applied이고, 없으면 근거를 확인할 수 없으므로 임의로 성공하지 않고 409로 거절한다(-148).
- 보류(held): 추출이 대상을 특정하지 못했거나(needs_review), 문장에 적힌 날짜·시각이 계산한 값과 다르면
  적용하지 않고 사건에 pending_review만 켠다. 마지막 반영 메시지는 갱신하지 않아 확인 뒤 같은 메시지로 다시 적용할 수 있다.
- 유일성 충돌 등 INSERT 실패는 전체를 되돌리고(기존 current 복구) 409로 답한다. 잠금 안에서는 DB만 만지고
  LLM·임베딩 호출은 하지 않는다. 작업 큐 순차 처리·lease·재시도·보류 영속 저장은 후속 워커 작업이다.
- 삭제("잊어줘")는 행을 지우지 않고 비운다. events.deleted_at을 적고 모든 버전의 content·evidence를 빈 값으로.
  뼈대(id·event_key·deleted_at·last_source)를 남겨 같은 메시지를 다시 처리해도 사건이 되살아나지 않게 한다.
  삭제에도 같은 순서 검사를 건다. 지운 뒤의 모든 조회·변경은 deleted_at IS NULL 조건에 걸려 404가 된다.
- 일정의 event_date·event_time은 시간대 없는 벽시계 값이라 변환 없이 그대로 내보낸다.
  created_at 같은 "순간" 값만 설정 시간대(APP_TIMEZONE)로 바꿔 내보낸다. DB는 UTC로 돌려줄 수 있다.
- 임베딩(-82)은 트랜잭션·잠금에 들어가기 전에 만든다. 못 만들면 기억은 저장하고 벡터만 비운다(의미 검색에서 빠짐).
  content가 바뀌지 않는 변경(취소·완료)은 기존 current의 벡터를 그대로 물려받아 호출을 아낀다.
  의미 검색은 소유·비삭제·current·벡터 있음 조건을 SQL에 걸고, 코드에서 한 번 더 확인한다(전략 §6.1 2단계).
"""

from collections.abc import Iterator
from contextlib import contextmanager
import re
from datetime import date, datetime, time, timezone

from sqlalchemy import select
from sqlalchemy.exc import IntegrityError, OperationalError
from sqlalchemy.orm import Session, defer

from app.core.config import get_settings
from app.core.errors import AppError
from app.memory.embedding import Embedder, EmbeddingError, embed_or_none
from app.memory.models import MemoryEvent, MemoryVersion
from app.memory.schemas import (
    EvidenceItem,
    MemoryChangeResult,
    MemoryDeleteResult,
    MemoryEventChange,
    MemoryEventCreate,
    MemoryEventHistory,
    MemoryEventList,
    MemoryFact,
    MemorySearchHit,
    MemoryVersionItem,
)


@contextmanager
def _db_errors() -> Iterator[None]:
    """DB 연결 실패를 공통 오류(503)로 바꾼다. 그대로 두면 500이 되어 원인을 알 수 없다."""
    try:
        yield
    except OperationalError as exc:
        raise AppError(
            "DB_UNAVAILABLE",
            "DB에 연결할 수 없습니다. DB 실행 상태와 DATABASE_URL의 주소·포트를 확인하세요.",
            status_code=503,
        ) from exc


def _to_app_tz(value: datetime) -> datetime:
    """같은 순간을 설정 시간대로 표시한다. 예: 05:00Z → 14:00+09:00. created_at 같은 '순간' 값에만 쓴다."""
    return value.astimezone(get_settings().tz)


def _to_evidence(raw: list[dict[str, str]] | None) -> list[EvidenceItem] | None:
    return [EvidenceItem(**item) for item in raw] if raw else None


def _to_fact(event: MemoryEvent, version: MemoryVersion) -> MemoryFact:
    return MemoryFact(
        event_id=event.id,
        version_id=version.id,
        version=version.version,
        kind=event.kind,
        content=version.content,
        event_date=version.event_date,
        event_time=version.event_time,
        event_state=version.event_state,
        source_message_id=version.source_message_id,
        pending_review=event.pending_review,
    )


def get_owned_event(session: Session, event_id: int, user_id: int, character_id: int) -> MemoryEvent:
    """이 사용자·캐릭터의, 삭제되지 않은 사건을 찾는다. 없으면 404.

    소유 확인을 꺼낸 뒤 비교하지 않고 조회 조건에 넣는다. 정정·취소(S15P31C109-78)에서도 쓴다.
    """
    event = session.scalar(
        select(MemoryEvent).where(
            MemoryEvent.id == event_id,
            MemoryEvent.user_id == user_id,
            MemoryEvent.character_id == character_id,
            MemoryEvent.deleted_at.is_(None),
        )
    )
    if event is None:
        raise AppError("MEMORY_EVENT_NOT_FOUND", "기억 사건을 찾을 수 없습니다.", status_code=404)
    return event


def create_event(
    session: Session, request: MemoryEventCreate, embedder: Embedder | None = None
) -> MemoryFact:
    """사건 1개와 첫 버전(v1, current)을 한 트랜잭션으로 저장한다. 일정이면 event_state는 scheduled.

    임베딩은 트랜잭션 밖에서 먼저 만든다. embedder가 없거나 실패하면 벡터 없이 저장한다(-82).
    """
    vector = embed_or_none(embedder, request.content)
    with _db_errors():
        event = MemoryEvent(
            user_id=request.user_id,
            character_id=request.character_id,
            kind=request.kind,
            event_key=request.event_key,
            last_source_message_id=request.source_message_id,
        )
        version = MemoryVersion(
            version=1,
            content=request.content,
            event_date=request.event_date,
            event_time=request.event_time,
            version_status="current",
            event_state="scheduled" if request.kind == "schedule" else None,
            evidence=[item.model_dump() for item in request.evidence] if request.evidence else None,
            source_message_id=request.source_message_id,
            embedding=vector,
            embedding_model=embedder.model if (vector is not None and embedder is not None) else None,
        )
        event.versions.append(version)
        session.add(event)
        session.flush()  # INSERT를 보내 id를 받는다. 아직 확정(commit)은 아니다.
        fact = _to_fact(event, version)
        session.commit()
    return fact


_DATE_IN_CONTENT = re.compile(r"(\d{1,2})월\s*(\d{1,2})일")
_TIME_IN_CONTENT = re.compile(r"(오전|오후|낮|밤|새벽)?\s*(\d{1,2})시\s*(?:(\d{1,2})분|(반))?")


def content_schedule_conflict(content: str, event_date: date | None, event_time: time | None) -> str | None:
    """문장에 적힌 날짜·시각이 계산한 event_date·event_time과 다르면 그 이유를, 같거나 언급이 없으면 None을 돌려준다.

    전략 §4.3 "content에 적힌 날짜·시각과 계산한 값이 다르면 보류"의 서버 쪽 검사. 규칙 기반이라 한계가 있다:
    "10월 21일"·"오후 2시"·"14시 30분"·"3시 반" 꼴만 읽고, 연도·요일·"다음 주"·"21일"(월 없음)은 읽지 않는다.
    오전·오후가 없는 "2시"는 14시와 같은 것으로 본다. 추출(-79)이 같은 함수를 후보 검증에 쓴다.
    """
    date_match = _DATE_IN_CONTENT.search(content)
    if date_match and event_date is not None:
        month, day = int(date_match.group(1)), int(date_match.group(2))
        if (month, day) != (event_date.month, event_date.day):
            return f"문장의 날짜({month}월 {day}일)와 event_date({event_date.month}월 {event_date.day}일)가 다릅니다."

    time_match = _TIME_IN_CONTENT.search(content)
    if time_match:
        meridiem, hour = time_match.group(1), int(time_match.group(2))
        minute = int(time_match.group(3)) if time_match.group(3) else (30 if time_match.group(4) else 0)
        if event_time is None:
            return f"문장에 시각({time_match.group(0).strip()})이 있는데 event_time이 비어 있습니다."
        if meridiem in ("오후", "낮", "밤") and hour < 12:
            hour += 12
        elif meridiem in ("오전", "새벽") and hour == 12:
            hour = 0
        same_hour = hour == event_time.hour or (meridiem is None and hour % 12 == event_time.hour % 12)
        if not same_hour or minute != event_time.minute:
            spoken = time_match.group(0).strip()
            return f"문장의 시각({spoken})과 event_time({event_time.strftime('%H:%M')})이 다릅니다."
    return None


def _current_version(event: MemoryEvent) -> MemoryVersion:
    """사건의 current 버전. "반드시 하나"는 코드가 지키는 규칙이라 없으면 데이터 손상으로 본다."""
    for version in event.versions:
        if version.version_status == "current":
            return version
    raise AppError("MEMORY_EVENT_CORRUPT", "현재 버전이 없는 기억 사건입니다.", status_code=500)


def apply_change(
    session: Session, event_id: int, request: MemoryEventChange, embedder: Embedder | None = None
) -> MemoryChangeResult:
    """기존 사건에 정정·취소·완료를 새 버전으로 적용한다 (S15P31C109-78, 전략 문서 §5.2·§5.3).

    한 트랜잭션에서: 사건 행 잠금 → 순서 검사 → 기존 current를 superseded로 → 새 current INSERT
    → last_source_message_id 갱신·pending_review 해제. 어느 단계든 실패하면 전부 되돌아간다.
    LLM·임베딩 호출은 이 함수 밖에서 끝내 둔다(잠금 시간을 줄이기 위해).

    정정은 changed_fields에 있는 항목만 요청 값을 쓰고, 목록 밖의 날짜·시각은 기존 current에서 가져온다(A안, 전략 §4.3).
    목록에 event_time이 있고 값이 None이면 "시각 없음"으로 바꾼다. 목록·값의 형식 규칙은 스키마가 먼저 거른다.
    cancel·done은 event_state만 바뀌고 content·날짜·시각은 기존 값을 유지한다(content는 줄 수 있다).
    정정은 event_state를 건드리지 않는다. 취소된 일정을 다시 잡는 동작은 이 티켓 범위 밖이다.
    content가 바뀌면 잠금 전에 새 임베딩을 만들고, 바뀌지 않으면 기존 current의 벡터를 물려받는다(-82).
    """
    new_vector = embed_or_none(embedder, request.content) if request.content is not None else None
    with _db_errors():
        event = _lock_owned_event(session, event_id, request.user_id, request.character_id)

        if request.action in ("cancel", "done") and event.kind != "schedule":
            raise AppError(
                "MEMORY_CHANGE_NOT_SCHEDULE",
                f"{request.action}은 일정(schedule) 기억에만 적용할 수 있습니다.",
                status_code=400,
            )
        if event.kind != "schedule" and request.changed_fields:
            raise AppError(
                "MEMORY_CHANGE_DATE_ON_NON_SCHEDULE",
                f"{event.kind} 기억에는 날짜·시각이 없으므로 changed_fields를 비워야 합니다.",
                status_code=400,
            )

        session.refresh(event, attribute_names=["versions"])  # 잠근 뒤의 최신 버전 목록을 읽는다
        current = _current_version(event)

        # 순서 검사. 더 오래된 메시지면 늦게 도착한 옛 결과다. 같은 메시지는 그 메시지로 만든 버전이 있어야 "이미 반영"이다.
        last = event.last_source_message_id or 0
        if request.source_message_id < last:
            unchanged = MemoryChangeResult(outcome="stale", fact=_to_fact(event, current))
            session.rollback()  # 아무것도 안 바꿨다. 잠금만 푼다.
            return unchanged
        if request.source_message_id == last:
            if any(v.source_message_id == request.source_message_id for v in event.versions):
                unchanged = MemoryChangeResult(outcome="already_applied", fact=_to_fact(event, current))
                session.rollback()
                return unchanged
            session.rollback()
            raise AppError(
                "MEMORY_CHANGE_CONFLICT",
                "같은 메시지가 마지막 반영으로 기록돼 있지만 그 메시지로 만든 버전이 없습니다. 임의로 성공 처리하지 않습니다.",
                status_code=409,
            )

        # 보류. 적용하지 않고 표시만 켠다. 마지막 반영 메시지는 그대로 두어 확인 뒤 같은 메시지로 다시 적용할 수 있게 한다.
        reason = request.review_reason if request.needs_review else None
        if reason is None and request.action == "correct":
            reason = content_schedule_conflict(
                request.content or "",
                request.event_date if "event_date" in request.changed_fields else current.event_date,
                request.event_time if "event_time" in request.changed_fields else current.event_time,
            )
        if reason is not None:
            event.pending_review = True
            session.flush()
            held = MemoryChangeResult(outcome="held", fact=_to_fact(event, current), review_reason=reason)
            session.commit()
            return held

        # 새 버전 값. changed_fields에 있는 항목만 요청 값을 쓰고, 나머지는 기존 current에서 가져온다.
        if request.action == "correct":
            event_state = current.event_state
            changed = request.changed_fields
            event_date = request.event_date if "event_date" in changed else current.event_date
            event_time = request.event_time if "event_time" in changed else current.event_time
        else:
            event_state = "cancelled" if request.action == "cancel" else "done"
            event_date, event_time = current.event_date, current.event_time
        content = request.content if request.content is not None else current.content
        if request.content is not None:
            embedding = new_vector
            embedding_model = embedder.model if (new_vector is not None and embedder is not None) else None
        else:
            embedding, embedding_model = current.embedding, current.embedding_model

        current.version_status = "superseded"
        session.flush()  # UPDATE를 먼저 보낸다. 아니면 새 current INSERT가 유니크 인덱스에 걸린다.

        new_version = MemoryVersion(
            version=current.version + 1,
            content=content,
            event_date=event_date,
            event_time=event_time,
            version_status="current",
            event_state=event_state,
            evidence=[item.model_dump() for item in request.evidence] if request.evidence else None,
            source_message_id=request.source_message_id,
            embedding=embedding,
            embedding_model=embedding_model,
        )
        event.versions.append(new_version)
        event.last_source_message_id = request.source_message_id
        event.pending_review = False
        try:
            session.flush()
        except IntegrityError as exc:
            # 유일성 충돌(같은 사건·같은 메시지 버전, current 둘 등). 전부 되돌려 기존 current를 복구한다.
            session.rollback()
            raise AppError(
                "MEMORY_CHANGE_CONFLICT",
                "버전 저장이 DB 제약에 걸려 변경을 되돌렸습니다. 기존 최신 버전은 그대로입니다.",
                status_code=409,
            ) from exc
        result = MemoryChangeResult(outcome="applied", fact=_to_fact(event, new_version))
        session.commit()
    return result


def _lock_owned_event(session: Session, event_id: int, user_id: int, character_id: int) -> MemoryEvent:
    """get_owned_event와 같은 조건으로 찾되 행을 잠근다(SELECT ... FOR UPDATE). 변경·삭제의 첫 단계.

    잠금을 조회 조건에 넣는 이유: 꺼낸 뒤 비교하면 그 사이 다른 트랜잭션이 바꿀 수 있다.
    """
    event = session.scalar(
        select(MemoryEvent)
        .where(
            MemoryEvent.id == event_id,
            MemoryEvent.user_id == user_id,
            MemoryEvent.character_id == character_id,
            MemoryEvent.deleted_at.is_(None),
        )
        .with_for_update()
    )
    if event is None:
        raise AppError("MEMORY_EVENT_NOT_FOUND", "기억 사건을 찾을 수 없습니다.", status_code=404)
    return event


def delete_event(
    session: Session, event_id: int, user_id: int, character_id: int, source_message_id: int
) -> MemoryDeleteResult:
    """"잊어줘"를 사건 단위로 적용한다 (S15P31C109-147, 전략 §5.5·스키마 §5.3).

    한 트랜잭션에서: 사건 행 잠금 → 순서 검사 → deleted_at 기록 → 모든 버전의 content·evidence 비움
    → last_source_message_id 갱신·pending_review 해제. 행은 지우지 않는다.
    임베딩·모델 이름도 함께 비운다(-82). 지운 기억이 의미 검색에 되살아나지 않게.
    부분 삭제는 없다. 대상이 애매하면 호출 쪽(추출·보류, -79·-148)이 이 함수를 부르지 않는다.
    """
    with _db_errors():
        event = _lock_owned_event(session, event_id, user_id, character_id)
        session.refresh(event, attribute_names=["versions"])

        # 순서 검사. 더 나중 메시지가 이미 반영됐다면 사용자가 그 뒤에 다시 말한 것이므로 지우지 않는다(새 동의).
        last = event.last_source_message_id or 0
        if source_message_id < last:
            unchanged = MemoryDeleteResult(outcome="stale", event_id=event.id, versions_cleared=0)
            session.rollback()
            return unchanged
        if source_message_id == last:
            # 이 메시지가 이미 이 사건을 바꿨다(살아 있으니 지운 건 아니다). 같은 메시지로 변경과 삭제를 둘 다 할 수는 없다.
            session.rollback()
            raise AppError(
                "MEMORY_CHANGE_CONFLICT",
                "같은 메시지가 이미 이 사건에 반영돼 있어 삭제로 처리할 수 없습니다. 임의로 성공 처리하지 않습니다.",
                status_code=409,
            )

        now = datetime.now(timezone.utc)
        event.deleted_at = now
        event.last_source_message_id = source_message_id
        event.pending_review = False
        for version in event.versions:
            version.content = ""  # NOT NULL 열이라 빈 문자열. 비었다는 뜻이다.
            version.evidence = None
            version.embedding = None
            version.embedding_model = None
        session.flush()
        result = MemoryDeleteResult(
            outcome="deleted",
            event_id=event.id,
            deleted_at=_to_app_tz(now),
            versions_cleared=len(event.versions),
        )
        session.commit()
    return result


# 기억을 읽기만 하는 조회(답변 전 조회·의미 검색·활성 목록)는 벡터 열을 가져오지 않는다 (S15P31C109-392).
# 벡터는 1건당 숫자 1,536개라 같이 읽으면 건수에 비례해 느려지는데(1,000건 0.4초, -384), 이 조회들은 벡터 값을 쓰지 않는다.
# 거리는 DB가 계산한다. 같은 세션에서 나중에 벡터가 필요하면(정정 때 이어 쓰기) 그 속성을 읽는 순간 그 행만 따로 가져온다.
WITHOUT_VECTOR = defer(MemoryVersion.embedding)


def list_active_events(session: Session, user_id: int, character_id: int) -> MemoryEventList:
    """삭제되지 않은 사건의 current 버전만 사건 생성 순서대로 돌려준다.

    취소·완료된 일정도 current이므로 포함된다. 예정 일정만 고르거나 관련도로 좁히는 것은
    조회 깔때기(S15P31C109-80)에서 한다.
    """
    with _db_errors():
        rows = session.execute(
            select(MemoryEvent, MemoryVersion)
            .join(MemoryVersion, MemoryVersion.event_id == MemoryEvent.id)
            .where(
                MemoryEvent.user_id == user_id,
                MemoryEvent.character_id == character_id,
                MemoryEvent.deleted_at.is_(None),
                MemoryVersion.version_status == "current",
            )
            .options(WITHOUT_VECTOR)
            .order_by(MemoryEvent.id)
        ).all()
    return MemoryEventList(
        user_id=user_id,
        character_id=character_id,
        facts=[_to_fact(event, version) for event, version in rows],
    )


def get_event_history(
    session: Session, event_id: int, user_id: int, character_id: int
) -> MemoryEventHistory:
    """사건 하나의 전체 버전 이력 (version 오름차순)."""
    with _db_errors():
        event = get_owned_event(session, event_id, user_id, character_id)
        versions = [
            MemoryVersionItem(
                version_id=v.id,
                version=v.version,
                content=v.content,
                event_date=v.event_date,
                event_time=v.event_time,
                version_status=v.version_status,
                event_state=v.event_state,
                evidence=_to_evidence(v.evidence),
                source_message_id=v.source_message_id,
                created_at=_to_app_tz(v.created_at),
            )
            for v in event.versions  # models.py에서 version 순으로 정렬해 둠
        ]
    return MemoryEventHistory(
        event_id=event.id,
        user_id=event.user_id,
        character_id=event.character_id,
        kind=event.kind,
        event_key=event.event_key,
        pending_review=event.pending_review,
        versions=versions,
    )


# ---------------------------------------------------------------------------
# 의미 검색 (S15P31C109-82). 조회 깔때기(-80)의 1단계 (a) 갈래 재료.
# ---------------------------------------------------------------------------


def search_similar(
    session: Session,
    user_id: int,
    character_id: int,
    query_vector: list[float],
    limit: int = 30,
    max_distance: float | None = None,
) -> list[MemorySearchHit]:
    """질문 벡터와 가까운 순으로 이 사용자×캐릭터의 활성 기억을 돌려준다 (전략 §6.1 1단계 (a)).

    - 정확 계산(순차 비교). 근사 인덱스는 쓰지 않는다. 사용자×캐릭터 단위라 행 수가 작다.
    - 취소·완료된 일정도 current이면 포함된다. event_state로 구분한다.
    - 벡터가 없는 행(임베딩 실패·백필 전)은 건너뛴다. 그 행은 시간 창·지름길 갈래에서만 나올 수 있다.
    - 거리가 같으면 최근에 언급한 사건(last_source_message_id 큰 것)을 앞에 둔다(전략 §6.1 4단계).
    - max_distance(하한)를 주면 그보다 먼 기억은 뺀다. 기본은 자르지 않는다. 제안값은 설정
      memory_search_max_distance(0.70, 2026-10-30 측정)이며 적용 여부는 호출 쪽(-80)이 정한다.
    """
    expected = MemoryVersion.embedding.type.dim
    if len(query_vector) != expected:
        raise AppError(
            "MEMORY_EMBEDDING_DIMENSION",
            f"질문 벡터 길이가 {len(query_vector)}입니다. {expected}이어야 합니다.",
            status_code=400,
        )
    distance_expr = MemoryVersion.embedding.cosine_distance(query_vector)
    distance = distance_expr.label("distance")
    conditions = [
        MemoryEvent.user_id == user_id,
        MemoryEvent.character_id == character_id,
        MemoryEvent.deleted_at.is_(None),
        MemoryVersion.version_status == "current",
        MemoryVersion.embedding.is_not(None),
    ]
    if max_distance is not None:
        conditions.append(distance_expr <= max_distance)
    with _db_errors():
        rows = session.execute(
            select(MemoryEvent, MemoryVersion, distance)
            .join(MemoryVersion, MemoryVersion.event_id == MemoryEvent.id)
            .where(*conditions)
            .options(WITHOUT_VECTOR)  # 거리 계산에는 쓰지만(SQL 안) 벡터 값 자체는 받아 오지 않는다
            .order_by(distance, MemoryEvent.last_source_message_id.desc(), MemoryEvent.id)
            .limit(limit)
        ).all()
    hits: list[MemorySearchHit] = []
    for event, version, dist in rows:
        # SQL이 이미 걸렀지만 코드에서 한 번 더 확인한다(전략 §6.1 2단계). 어긋나면 조용히 빼지 않고 드러낸다.
        if event.deleted_at is not None or version.version_status != "current":
            raise AppError("MEMORY_SEARCH_INVALID_ROW", "검색 결과에 삭제·과거 버전이 섞였습니다.", status_code=500)
        hits.append(MemorySearchHit(fact=_to_fact(event, version), distance=float(dist)))
    return hits


def search_events(
    session: Session,
    embedder: Embedder | None,
    user_id: int,
    character_id: int,
    query: str,
    limit: int = 30,
    max_distance: float | None = None,
) -> list[MemorySearchHit]:
    """질문 문장으로 의미 검색. 질문 임베딩은 비울 수 없으므로 실패하면 503으로 알린다."""
    if embedder is None:
        raise EmbeddingError("임베딩 설정(GMS_API_KEY)이 없어 의미 검색을 할 수 없습니다.")
    if not query.strip():
        raise AppError("MEMORY_SEARCH_EMPTY_QUERY", "검색할 문장이 비어 있습니다.", status_code=400)
    query_vector = embedder.embed([query])[0]  # EmbeddingError(503)는 그대로 올린다
    return search_similar(session, user_id, character_id, query_vector, limit=limit, max_distance=max_distance)
