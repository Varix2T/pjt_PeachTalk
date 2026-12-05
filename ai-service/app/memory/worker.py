"""응답 뒤 기억 추출·적용 최소판 (S15P31C109-228). 담당: 윤성용

대화 응답이 나간 뒤 그 메시지에서 기억을 추출(-79)하고 통과 후보를 사건에 적용(-78·-147·-148)한다.
작업 테이블·재시도·순차 처리는 없고, FastAPI BackgroundTasks에 한 줄로 붙이는 모양이다.
-229(app/memory/jobs.py)가 이것을 대체한다: 요청 쪽은 jobs.register_job + jobs.mark_queued_later, 처리는 워커 루프.
run_after_reply는 워커를 띄우지 않는 개발 환경·시연용으로 남긴다. apply_candidate·already_processed는 두 경로가 같이 쓴다.

페르소나 `/chat`(-151)에서의 연결 (제안. 페르소나 코드는 담당자가 넣는다):

    from app.memory import worker
    ...
    # 입력 검사 통과 → 기억 조회 → 답변 → 출력 검사 → 응답 직전
    background_tasks.add_task(worker.run_after_reply, worker.extraction_input_from_chat(body))

- 입력 차단이면 부르지 않는다(사용자 메시지 자체가 거부됨). 출력 차단은 사용자 메시지가 정상이므로 부른다(전략 §2).
- run_after_reply는 자기 DB 세션·LLM·임베더를 스스로 만든다. 요청 세션은 응답 뒤 닫히기 때문이다.
- 어떤 실패도 올리지 않는다. 응답은 이미 나갔고, 막을 것도 되돌릴 것도 없다. 로그에 남기고 끝낸다.

한계 (문서에 적는다): 응답 뒤 서버가 죽으면 그 메시지의 기억은 유실된다. 같은 사용자×캐릭터의 두 메시지가 겹치면
순서가 뒤바뀔 수 있다(서비스의 순서 검사가 늦은 결과를 거부해 안전망은 된다). 둘 다 -229가 작업 행·lease·순차 처리로 푼다.

재처리: 같은 메시지로 두 번 불려도 사건이 늘지 않아야 한다. 이 사용자×캐릭터에 그 메시지로 만든 버전이나
그 메시지를 마지막 반영으로 적은 사건이 있으면 "이미 처리됨"으로 보고 추출을 하지 않는다. 저장할 것이 없었던 메시지는
표시가 안 남아 다시 추출되지만(LLM 비용만), 사건은 생기지 않는다. 이 표시도 -229의 작업 행이 대신한다.
"""

from __future__ import annotations

import json
import logging
from datetime import datetime

from pydantic import BaseModel, ConfigDict, Field
from sqlalchemy import exists, or_, select
from sqlalchemy.orm import Session

from app.core.db import get_engine
from app.core.errors import AppError
from app.memory import extraction, service
from app.memory.embedding import Embedder, get_embedder
from app.memory.llm import MemoryLlm, get_extract_llm, get_gate_llm
from app.memory.models import MemoryEvent, MemoryVersion
from app.memory.schemas import (
    ExtractionInput,
    ExtractionReport,
    MemoryCandidate,
    MemoryEventChange,
    MemoryEventCreate,
    RecentMessage,
    SourceMessage,
)

log = logging.getLogger(__name__)

# 추출에 넣는 직전 발화 수 상한(= ExtractionInput.recent 상한). 턴 수는 미확정(전략 §12).
RECENT_LIMIT = 4


# ---------------------------------------------------------------------------
# /chat 요청(-118 계약, camelCase) → ExtractionInput
# ---------------------------------------------------------------------------


class ChatMessage(BaseModel):
    """계약의 메시지 한 개. 키는 camelCase(createdAt)이고 snake_case도 받는다."""

    model_config = ConfigDict(populate_by_name=True, extra="ignore")

    id: int | None = None
    role: str
    text: str
    created_at: datetime | None = Field(default=None, alias="createdAt")


class ChatTurn(BaseModel):
    """계약에서 추출에 필요한 부분만. persona 등 다른 필드는 무시한다."""

    model_config = ConfigDict(populate_by_name=True, extra="ignore")

    user_id: int = Field(alias="userId")
    character_id: int = Field(alias="characterId")
    message: ChatMessage
    history: list[ChatMessage] = Field(default_factory=list, description="현재 메시지를 뺀 최근 대화, 오래된 순")


def extraction_input_from_chat(body: ChatTurn | dict) -> ExtractionInput:
    """계약의 현재 메시지·이력에서 추출 입력을 만든다. 이력의 마지막 4발화(2턴)만 직전 대화로 넣는다.

    현재 메시지에 id·createdAt이 없으면 ValueError. 메시지 번호가 없으면 근거(source_message_id)를 남길 수 없다.
    """
    turn = body if isinstance(body, ChatTurn) else ChatTurn.model_validate(body)
    if turn.message.id is None or turn.message.created_at is None:
        raise ValueError("현재 메시지에 id와 createdAt이 있어야 추출할 수 있습니다(-118 계약).")
    if turn.message.role != "user":
        raise ValueError("추출 대상은 사용자 메시지여야 합니다.")
    recent = [
        RecentMessage(role="user" if item.role == "user" else "assistant", text=item.text, message_id=item.id)
        for item in turn.history[-RECENT_LIMIT:]
        if item.text.strip()
    ]
    return ExtractionInput(
        user_id=turn.user_id,
        character_id=turn.character_id,
        message=SourceMessage(message_id=turn.message.id, text=turn.message.text, at=turn.message.created_at),
        recent=recent,
    )


# ---------------------------------------------------------------------------
# 후보 적용
# ---------------------------------------------------------------------------


def apply_candidate(
    session: Session, candidate: MemoryCandidate, user_id: int, character_id: int, message_id: int, embedder: Embedder | None
) -> str:
    """통과 후보 하나를 사건에 적용하고 결과를 한 줄로 돌려준다. 보류(needs_review)는 서비스가 held로 처리한다.

    delete는 보류면 건너뛴다. 삭제는 되돌릴 수 없어 서비스에 보류 경로가 없다(-147). 사용자가 다시 말하면 그때 지운다.
    """
    if candidate.action == "create":
        fact = service.create_event(
            session,
            MemoryEventCreate(
                user_id=user_id, character_id=character_id, kind=candidate.kind, event_key=candidate.event_key,
                content=candidate.content, event_date=candidate.event_date, event_time=candidate.event_time,
                evidence=candidate.evidence or None, source_message_id=message_id,
            ),
            embedder,
        )
        return f"create -> event {fact.event_id}"
    assert candidate.target_event_id is not None  # 스키마가 보장
    if candidate.action == "delete":
        if candidate.needs_review:
            return f"delete event {candidate.target_event_id} skipped (held): {candidate.review_reason}"
        result = service.delete_event(session, candidate.target_event_id, user_id, character_id, message_id)
        return f"delete event {candidate.target_event_id} -> {result.outcome}"
    change = MemoryEventChange(
        user_id=user_id, character_id=character_id, action=candidate.action, content=candidate.content,
        changed_fields=candidate.changed_fields, event_date=candidate.event_date, event_time=candidate.event_time,
        evidence=candidate.evidence or None, source_message_id=message_id,
        needs_review=candidate.needs_review, review_reason=candidate.review_reason,
    )
    result = service.apply_change(session, candidate.target_event_id, change, embedder)
    fact = result.fact
    return f"{candidate.action} event {candidate.target_event_id} -> {result.outcome} v{fact.version} {fact.event_date} {fact.event_time} {fact.event_state}"


def already_processed(session: Session, user_id: int, character_id: int, message_id: int) -> bool:
    """이 메시지가 이미 이 사용자×캐릭터의 사건을 만들거나 바꿨는가. 재처리로 사건이 늘지 않게 하는 최소 표시."""
    owned = (MemoryEvent.user_id == user_id) & (MemoryEvent.character_id == character_id)
    by_version = exists().where(
        MemoryVersion.event_id == MemoryEvent.id, MemoryVersion.source_message_id == message_id
    )
    return bool(
        session.scalar(
            select(exists().where(owned, or_(MemoryEvent.last_source_message_id == message_id, by_version)))
        )
    )


# ---------------------------------------------------------------------------
# 응답 뒤 한 번 실행
# ---------------------------------------------------------------------------


class AfterReplyResult(BaseModel):
    """한 번 실행의 기록. 로그로 남기고 돌려준다(-229에서 jobs.result가 된다)."""

    model_config = ConfigDict(extra="forbid")

    message_id: int
    skipped: str | None = Field(default=None, description="추출을 하지 않은 이유(이미 처리됨)")
    report: ExtractionReport | None = None
    applied: list[str] = Field(default_factory=list, description="후보별 적용 결과 한 줄")
    error: str | None = Field(default=None, description="실패 분류. 키·원문은 넣지 않는다")


async def run_after_reply(
    given: ExtractionInput,
    *,
    session: Session | None = None,
    gate_llm: MemoryLlm | None = None,
    extract_llm: MemoryLlm | None = None,
    embedder: Embedder | None = None,
) -> AfterReplyResult:
    """추출 → 적용. 어떤 예외도 올리지 않는다. 인자를 주지 않으면 설정으로 만든다(BackgroundTasks용).

    테스트는 session과 가짜 LLM을 넣는다. session을 넘기면 닫지 않는다.
    """
    result = AfterReplyResult(message_id=given.message.message_id)
    own_session = session is None
    try:
        if own_session:
            session = Session(get_engine())
        assert session is not None
        if already_processed(session, given.user_id, given.character_id, given.message.message_id):
            result.skipped = "already_processed"
            return result
        if gate_llm is None:
            gate_llm = get_gate_llm()
        if extract_llm is None:
            extract_llm = get_extract_llm()
        if embedder is None:
            embedder = get_embedder()

        result.report = await extraction.extract(session, given, gate_llm, extract_llm, embedder)
        for candidate in result.report.result.candidates:
            try:
                outcome = apply_candidate(
                    session, candidate, given.user_id, given.character_id, given.message.message_id, embedder
                )
            except AppError as exc:  # 한 후보의 실패(404·409 등)가 다른 후보를 막지 않는다
                session.rollback()
                outcome = f"{candidate.action} event {candidate.target_event_id} failed: {exc.code}"
            result.applied.append(outcome)
        return result
    except extraction.ExtractionError as exc:
        result.error = exc.code
        if exc.usage:
            result.report = None
        log.warning("응답 뒤 추출 실패(메시지 %s): %s", given.message.message_id, exc.message)
        return result
    except AppError as exc:
        result.error = exc.code
        log.warning("응답 뒤 기억 처리 실패(메시지 %s): %s", given.message.message_id, exc.message)
        return result
    except Exception as exc:  # noqa: BLE001  응답은 이미 나갔다. 무엇이든 삼키고 로그만 남긴다
        result.error = f"unexpected:{type(exc).__name__}"
        log.exception("응답 뒤 기억 처리 중 예상 못 한 오류(메시지 %s)", given.message.message_id)
        return result
    finally:
        if own_session and session is not None:
            session.close()
        log.info("after_reply %s", json.dumps(_summary(result), ensure_ascii=False))


def _summary(result: AfterReplyResult) -> dict:
    """로그용 요약. 후보 원문은 넣지 않고 수와 단계·호출 기록만."""
    summary: dict = {"message_id": result.message_id, "skipped": result.skipped, "error": result.error, "applied": result.applied}
    if result.report is not None:
        summary["stage"] = result.report.stage
        summary["candidates"] = len(result.report.result.candidates)
        summary["rejected"] = len(result.report.rejected)
        summary["usage"] = [u.model_dump() for u in result.report.usage]
    return summary
