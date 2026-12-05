"""선제발화용 기억 확인 (S15P31C109-81). 담당: 윤성용

배치 서버의 선제발화(backend/docs/proactive-message.md, Notion `/proactive`)가 기억 쪽에 필요로 하는 두 가지다.
설계는 docs/memory-strategy.md §6.4, 계약은 docs/memory-context-contract.md 12절.

1. 일정 조회 `list_schedules`  — 배치가 계획을 세울 때. 기간 안의 예정 일정(current·scheduled·비삭제)을 날짜·시각 순으로.
2. 발화 직전 확인 `check_proactive` — 배치가 계획 시각에 FastAPI `/proactive`(-305)를 부르면, 그 안에서 이 함수를 불러
   말을 걸어도 되는지와 프롬프트에 넣을 예정 일정을 받는다.

   | status | 뜻 | /proactive 쪽 처리 |
   | --- | --- | --- |
   | ready | 말 걸어도 됨. facts에 시간 창의 예정 일정(없으면 빈 목록) | 프롬프트에 facts를 넣고 생성 |
   | stale | 배치가 들고 온 version_id가 더는 current·scheduled가 아님(정정·취소·완료·삭제) | SKIP. 그 계획은 닫는다 |
   | hold | 같은 범위에 끝나지 않은 기억 작업이 있거나 보류 중인 사건이 있음 | SKIP(reason "기억 처리 중"). 다음 회차에 다시 |
   | unavailable | DB 장애로 알 수 없음 | SKIP. 기억 없이 말 걸지 않는다 |

   stale을 hold보다 먼저 본다. 정정·취소가 이미 반영된 계획은 기다려도 살아나지 않기 때문이다.
   version 확인만으로는 "취소됐어"가 아직 작업 큐에 있을 때를 못 잡으므로 hold 조건이 따로 있다(§6.4).
   확인 직후 새 메시지가 들어오는 틈은 여기서 못 막는다. 배치가 Redis 잠금(chat:lock)을 잡고 부르는 것으로 막는다(-215·-279).

DB는 읽기만 한다. DB 오류는 올리지 않고 unavailable로 돌려준다(조회 계약 §3.1과 같은 태도).
"""

from __future__ import annotations

from datetime import date, datetime, timedelta

from sqlalchemy import exists, select
from sqlalchemy.orm import Session

from app.core.config import get_settings
from app.core.errors import AppError
from app.memory import jobs
from app.memory.context import WINDOW_FUTURE_DAYS, get_context, today_in_service_tz
from app.memory.models import MemoryEvent, MemoryVersion
from app.memory.schemas import ContextRequest, MemorySchedules, ProactiveCheck
from app.memory.service import _db_errors, _to_fact

# 일정 조회 기본 기간: 오늘부터 시간 창과 같은 7일. 배치가 다른 기간을 원하면 from·to로 준다.
DEFAULT_RANGE_DAYS = WINDOW_FUTURE_DAYS
# 한 번에 돌려주는 일정 상한. 사용자×캐릭터 단위라 보통 몇 건이지만, 상한 없이 돌려주지 않는다.
MAX_SCHEDULES = 100


def list_schedules(
    session: Session, user_id: int, character_id: int, from_date: date | None = None, to_date: date | None = None, now: datetime | None = None
) -> MemorySchedules:
    """기간 [from_date, to_date] 안의 예정 일정. current·scheduled·deleted_at IS NULL. 날짜 → 시각(없음이 먼저) → 사건 ID 순.

    from_date 기본은 서비스 시간대의 오늘, to_date 기본은 from_date + 7일. to가 from보다 앞이면 422.
    취소·완료된 일정은 돌려주지 않는다(계획을 세울 대상이 아니다). 날짜만 아는 일정(event_time 없음)은 그대로 준다.
    당일 몇 시에 알릴지는 배치 계약이 정한다.
    """
    start = from_date or today_in_service_tz(now)
    end = to_date or start + timedelta(days=DEFAULT_RANGE_DAYS)
    if end < start:
        raise AppError("VALIDATION_ERROR", "to는 from보다 앞설 수 없습니다.", status_code=422)
    with _db_errors():
        rows = session.execute(
            select(MemoryEvent, MemoryVersion)
            .join(MemoryVersion, MemoryVersion.event_id == MemoryEvent.id)
            .where(
                MemoryEvent.user_id == user_id,
                MemoryEvent.character_id == character_id,
                MemoryEvent.deleted_at.is_(None),
                MemoryEvent.kind == "schedule",
                MemoryVersion.version_status == "current",
                MemoryVersion.event_state == "scheduled",
                MemoryVersion.event_date >= start,
                MemoryVersion.event_date <= end,
            )
            .order_by(MemoryVersion.event_date, MemoryVersion.event_time.nulls_first(), MemoryEvent.id)
            .limit(MAX_SCHEDULES)
        ).all()
    return MemorySchedules(
        user_id=user_id, character_id=character_id, from_date=start, to_date=end,
        facts=[_to_fact(event, version) for event, version in rows],
    )


def version_is_fresh(session: Session, version_id: int, user_id: int, character_id: int) -> bool:
    """그 버전이 아직 이 사용자×캐릭터의 current이고 scheduled이며 사건이 삭제되지 않았는가. 남의 버전·없는 버전은 False."""
    return bool(
        session.scalar(
            select(
                exists().where(
                    MemoryVersion.id == version_id,
                    MemoryVersion.version_status == "current",
                    MemoryVersion.event_state == "scheduled",
                    MemoryEvent.id == MemoryVersion.event_id,
                    MemoryEvent.user_id == user_id,
                    MemoryEvent.character_id == character_id,
                    MemoryEvent.deleted_at.is_(None),
                )
            )
        )
    )


def has_pending_review(session: Session, user_id: int, character_id: int) -> bool:
    """보류 중인(pending_review) 삭제 안 된 사건이 있는가. 정정·취소가 확정되지 않은 상태라 말을 걸면 옛 값을 말할 수 있다."""
    return bool(
        session.scalar(
            select(
                exists().where(
                    MemoryEvent.user_id == user_id,
                    MemoryEvent.character_id == character_id,
                    MemoryEvent.deleted_at.is_(None),
                    MemoryEvent.pending_review.is_(True),
                )
            )
        )
    )


def check_proactive(
    session: Session, user_id: int, character_id: int, version_id: int | None = None, now: datetime | None = None
) -> ProactiveCheck:
    """선제발화 직전 확인. 모듈 설명의 표대로 stale → hold → ready 순으로 가른다. DB 오류는 unavailable."""
    checked_at = now or datetime.now(get_settings().tz)
    base = {"user_id": user_id, "character_id": character_id, "checked_at": checked_at}
    try:
        with _db_errors():
            fresh = None if version_id is None else version_is_fresh(session, version_id, user_id, character_id)
            unfinished = jobs.has_unfinished_jobs(session, user_id, character_id)
            pending = has_pending_review(session, user_id, character_id)
    except AppError as exc:
        return ProactiveCheck(status="unavailable", reason=exc.message, unfinished_jobs=False, pending_review=False, version_fresh=None, **base)

    flags = {"unfinished_jobs": unfinished, "pending_review": pending, "version_fresh": fresh}
    if fresh is False:
        return ProactiveCheck(status="stale", reason="그 일정은 정정·취소·완료·삭제됐거나 최신 버전이 아닙니다.", **flags, **base)
    if unfinished or pending:
        why = " · ".join(filter(None, ["끝나지 않은 기억 작업" if unfinished else None, "보류 중인 사건" if pending else None]))
        return ProactiveCheck(status="hold", reason=f"기억 처리 중 ({why})", **flags, **base)

    context = get_context(session, ContextRequest(user_id=user_id, character_id=character_id, query=None), now=checked_at, embedder=None)
    if context.status == "unavailable":
        return ProactiveCheck(status="unavailable", reason=context.message, **flags, **base)
    return ProactiveCheck(status="ready", reason=None, facts=context.facts, **flags, **base)
