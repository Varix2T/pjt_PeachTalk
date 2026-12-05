"""장기기억 모듈 API. 담당: 윤성용

주소는 main.py에서 /memory 접두사로 연결된다.
입출력 형식은 schemas.py, 처리 로직은 service.py에 둔다. 라우터는 값을 꺼내 넘기기만 한다.
"""

from datetime import date
from typing import Annotated

from fastapi import APIRouter, Depends, Path, Query, status
from sqlalchemy.orm import Session

from app.core.db import get_session
from app.memory import context, extraction, proactive, service
from app.memory.embedding import Embedder, get_embedder
from app.memory.llm import MemoryLlm, get_extract_llm, get_gate_llm
from app.memory.schemas import (
    ContextRequest,
    ExtractionInput,
    ExtractionReport,
    MemoryChangeResult,
    MemoryContext,
    MemoryDeleteResult,
    MemoryEventChange,
    MemoryEventCreate,
    MemoryEventHistory,
    MemoryEventList,
    MemoryFact,
    MemorySchedules,
    ProactiveCheck,
)

router = APIRouter()

SessionDep = Annotated[Session, Depends(get_session)]
# 설정에 GMS 키가 없으면 None. 그러면 기억은 벡터 없이 저장된다(-82).
EmbedderDep = Annotated[Embedder | None, Depends(get_embedder)]
GateLlmDep = Annotated[MemoryLlm, Depends(get_gate_llm)]
ExtractLlmDep = Annotated[MemoryLlm, Depends(get_extract_llm)]
UserId = Annotated[int, Query(gt=0, description="사용자 ID")]
CharacterId = Annotated[int, Query(gt=0, description="캐릭터 ID")]


@router.get("/ping")
def ping() -> dict[str, str]:
    """모듈 연결 확인용."""
    return {"module": "memory"}


@router.get("/context")
def get_context(
    user_id: UserId,
    character_id: CharacterId,
    session: SessionDep,
    embedder: EmbedderDep,
    query: Annotated[str | None, Query(max_length=2000, description="현재 사용자 메시지. 없으면 선제발화용(예정 일정만)")] = None,
    max_items: Annotated[int, Query(ge=1, le=50)] = 10,
    max_chars: Annotated[int, Query(ge=100, le=8000)] = 1500,
) -> MemoryContext:
    """답변 전 기억 조회 (S15P31C109-149 기본 경로, -80 의미 검색). 디버깅용 주소이며 페르소나는 함수 호출(context.get_context)을 쓴다.

    활성 기억이 10건을 넘고 query가 있으면 질문 임베딩 1회(유료)가 든다. DB 장애는 오류가 아니라 200 + status=unavailable로
    돌려준다. 기억이 없으면 status=empty다.
    """
    request = ContextRequest(user_id=user_id, character_id=character_id, query=query, max_items=max_items, max_chars=max_chars)
    return context.get_context(session, request, embedder=embedder)


@router.get("/schedules", responses={422: {"description": "to가 from보다 앞섬"}})
def list_schedules(
    user_id: UserId,
    character_id: CharacterId,
    session: SessionDep,
    from_date: Annotated[date | None, Query(alias="from", description="기간 시작(포함). 기본 오늘")] = None,
    to_date: Annotated[date | None, Query(alias="to", description="기간 끝(포함). 기본 시작 + 7일")] = None,
) -> MemorySchedules:
    """선제발화 계획용 예정 일정 목록 (S15P31C109-81). 배치 서버가 SCHEDULE 트리거 계획을 세울 때 부른다.

    current·scheduled·삭제 안 된 일정만 날짜·시각 순. 없으면 빈 목록(200). DB 장애는 503 DB_UNAVAILABLE.
    """
    return proactive.list_schedules(session, user_id, character_id, from_date, to_date)


@router.get("/proactive-check")
def proactive_check(
    user_id: UserId,
    character_id: CharacterId,
    session: SessionDep,
    version_id: Annotated[int | None, Query(gt=0, description="계획이 근거로 삼은 일정의 version_id. 주면 최신성도 본다")] = None,
) -> ProactiveCheck:
    """선제발화 직전 확인 (S15P31C109-81). /proactive(-305)는 같은 프로세스라 함수(proactive.check_proactive)를 직접 부르고,
    이 주소는 배치·디버깅용이다.

    ready / stale(일정이 더는 유효하지 않음) / hold(기억 처리 중) / unavailable(DB 장애). DB 장애도 200이며 status로 구분한다.
    """
    return proactive.check_proactive(session, user_id, character_id, version_id)


@router.post("/events", status_code=status.HTTP_201_CREATED)
def create_event(body: MemoryEventCreate, session: SessionDep, embedder: EmbedderDep) -> MemoryFact:
    """사건 1개와 첫 버전(v1, current)을 저장한다. 같은 사건인지는 판단하지 않는다."""
    return service.create_event(session, body, embedder)


@router.get("/events")
def list_active_events(user_id: UserId, character_id: CharacterId, session: SessionDep) -> MemoryEventList:
    """이 사용자·캐릭터의 활성 기억(current·비삭제) 목록. 취소된 일정도 event_state와 함께 온다. 없으면 빈 목록(200)이다."""
    return service.list_active_events(session, user_id, character_id)


@router.get(
    "/events/{event_id}/versions",
    responses={404: {"description": "남의 사건, 삭제된 사건, 없는 사건 (구분하지 않음)"}},
)
def get_event_history(
    event_id: Annotated[int, Path(gt=0, description="사건 ID")],
    user_id: UserId,
    character_id: CharacterId,
    session: SessionDep,
) -> MemoryEventHistory:
    """사건 하나의 전체 버전 이력 (version 오름차순)."""
    return service.get_event_history(session, event_id, user_id, character_id)


@router.post(
    "/events/{event_id}/changes",
    responses={
        400: {"description": "일정이 아닌 기억에 cancel·done·날짜를 적용하려 함"},
        404: {"description": "남의 사건, 삭제된 사건, 없는 사건 (구분하지 않음)"},
        409: {"description": "같은 메시지인데 반영 근거가 없거나, 버전 저장이 DB 제약에 걸려 되돌림"},
    },
)
def apply_change(
    event_id: Annotated[int, Path(gt=0, description="대상 사건 ID")],
    body: MemoryEventChange,
    session: SessionDep,
    embedder: EmbedderDep,
) -> MemoryChangeResult:
    """기존 사건에 정정·취소·완료를 새 버전으로 적용한다 (S15P31C109-78).

    적용하지 않은 경우(늦게 도착한 옛 결과, 같은 메시지 재처리, 보류)도 200이며 outcome으로 구분한다.
    """
    return service.apply_change(session, event_id, body, embedder)


@router.post(
    "/extract",
    responses={503: {"description": "게이트·임베딩·추출 모델 호출 실패 또는 모델 출력이 JSON이 아님. 워커는 재시도한다"}},
)
async def extract(body: ExtractionInput, session: SessionDep, embedder: EmbedderDep, gate_llm: GateLlmDep, extract_llm: ExtractLlmDep) -> ExtractionReport:
    """메시지 하나에서 기억 후보를 추출·검증해 결과만 돌려준다 (S15P31C109-79). 저장·정정·삭제는 하지 않는다.

    디버깅·평가용 주소다. 실제 흐름에서는 워커가 같은 함수(extraction.extract)를 직접 부른다. 유료 호출이 2회(게이트·추출)
    + 임베딩 1회까지 든다.
    """
    return await extraction.extract(session, body, gate_llm, extract_llm, embedder)


@router.delete(
    "/events/{event_id}",
    responses={
        404: {"description": "남의 사건, 이미 지운 사건, 없는 사건 (구분하지 않음)"},
        409: {"description": "같은 메시지가 이미 이 사건에 반영돼 있음"},
    },
)
def delete_event(
    event_id: Annotated[int, Path(gt=0, description="대상 사건 ID")],
    user_id: UserId,
    character_id: CharacterId,
    source_message_id: Annotated[int, Query(gt=0, description="'잊어줘'라고 한 사용자 메시지 ID. 순서 검사 기준")],
    session: SessionDep,
) -> MemoryDeleteResult:
    """"잊어줘"를 사건 단위로 적용한다 (S15P31C109-147). 행은 남기고 모든 버전의 내용·근거를 비운다.

    더 나중 메시지가 이미 반영된 사건은 지우지 않고 200 + outcome=stale로 답한다.
    """
    return service.delete_event(session, event_id, user_id, character_id, source_message_id)
