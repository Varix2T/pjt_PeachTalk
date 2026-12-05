"""기억 작업 테이블과 워커 (S15P31C109-229). 담당: 윤성용

응답 뒤 비동기 추출을 "작업 행"으로 남겨 서버가 죽어도 잃지 않고, 같은 사용자×캐릭터는 메시지 순서대로 하나씩 처리하며,
실패는 대기 시간을 두고 재시도한다. 전략 §2(상태 전이)·§5.3(적용 트랜잭션)·§5.4(실패 처리). -228의 최소판을 대체한다.

상태 전이
  registered ─(응답 반환)─▶ queued ─(워커 집음)─▶ running ─┬─▶ done
        │ 응답 전 서버 사망: registered_timeout 뒤 queued로 회수     ├─(오류)─▶ retry ─(next_retry_at 뒤)─▶ running
        ▼                                                           └─(횟수 초과)─▶ failed → 같은 범위의 뒤 작업은 대기
     queued

페르소나 /chat(-151)에서의 연결 (제안)
    job = jobs.register_job(session, worker.extraction_input_from_chat(body), request_id)   # 입력 검사 통과 직후
    ... 기억 조회 → 답변 → 출력 검사 ...
    background_tasks.add_task(jobs.mark_queued_later, job.id)                                 # 응답 반환 뒤 queued
입력 차단이면 등록하지 않는다. 출력 차단은 사용자 메시지가 정상이므로 등록·queued 그대로.
queued 전환을 FastAPI가 스스로 하는 것은 가정이다(-85 미확정). Spring 신호로 바꾸려면 mark_queued를 라우터에서 부르면 된다.

워커가 집는 규칙 (claim_next)
- queued이거나, retry이면서 next_retry_at이 지난 작업.
- 같은 사용자×캐릭터에 그보다 앞선(source_message_id 작은) 미완료(done이 아닌) 작업이 있으면 집지 않는다.
  그래서 한 범위에서는 하나씩, 메시지 순서대로 돌고, failed가 생기면 그 뒤는 멈춘다(전략 §5.4의 이유).
- FOR UPDATE SKIP LOCKED로 여러 워커가 서로 다른 작업을 집는다. 집으면 running, attempts+1, lease_until.

처리 (process_job)
- LLM·임베딩 호출(추출)은 잠금 밖에서 먼저 끝낸다.
- 그다음 한 트랜잭션에서: 작업 행 잠금 → done이면 끝(다른 워커가 끝냄) → 후보 적용(사건 행 잠금·순서 검사는 서비스가) →
  result 기록·payload 비움·done. 어느 단계든 실패하면 전부 되돌아간다.
- 이 "한 트랜잭션"을 위해 세션은 연결(connection)에 묶고 join_transaction_mode="create_savepoint"로 만든다. 서비스 함수가
  부르는 session.commit()이 저장점(savepoint) 해제가 되고, 진짜 확정은 run_once가 바깥 트랜잭션을 commit할 때 한 번만 한다.
- 실패하면 바깥 트랜잭션을 되돌린 뒤 새 트랜잭션에서 retry/failed를 적는다. 그래서 DB는 깨끗하고 작업 행만 바뀐다.
- 같은 메시지가 이미 사건을 만들었으면(워커 사망 뒤 재실행 등) 추출 없이 done으로 닫는다(worker.already_processed).

회수 (recover_stale): registered가 registered_timeout보다 오래됐으면 queued, running인데 lease_until이 지났으면 queued.

보류 결과: result.held에 보류된 후보(대상 사건·이유)를 남긴다. 조회(-80)와 선제발화(-81)가 "미해결 작업 있음"을 볼 때는
has_unfinished_jobs(done이 아닌 작업이 있는가)를 쓴다.

실행 형태: 설정 MEMORY_WORKER_ENABLED=true면 FastAPI 프로세스 안에서 run_worker_loop가 돈다(main.py). 별도 프로세스는
`python -m app.memory.jobs`. 어느 쪽으로 배포할지는 인프라와 합의 전이다(전략 §12).
"""

from __future__ import annotations

import asyncio
import logging
import time
from collections.abc import Iterator
from contextlib import contextmanager
from datetime import datetime, timedelta, timezone

from sqlalchemy import exists, null, or_, select
from sqlalchemy.engine import Connection
from sqlalchemy.exc import IntegrityError
from sqlalchemy.orm import Session, aliased

from app.core.config import get_settings
from app.core.db import get_engine
from app.core.errors import AppError
from app.core.diagnostics import log_internal_failure
from app.memory import extraction, job_cleanup, timing
from app.memory.embedding import Embedder, get_embedder
from app.memory.llm import MemoryLlm, get_extract_llm, get_gate_llm
from app.memory.models import MemoryJob
from app.memory.schemas import ExtractionInput
from app.memory.worker import already_processed, apply_candidate

log = logging.getLogger(__name__)

UNFINISHED_STATUSES = ("registered", "queued", "running", "retry", "failed")
# claim_next의 "같은 범위에 앞선 미완료 작업이 있는가" 자기 조인용 별칭
_Earlier = aliased(MemoryJob, name="earlier")


def _now() -> datetime:
    return datetime.now(timezone.utc)


# ---------------------------------------------------------------------------
# 등록·전환·조회 (요청 처리 쪽에서 부른다)
# ---------------------------------------------------------------------------


def register_job(session: Session, given: ExtractionInput, request_id: str | None = None) -> MemoryJob:
    """입력 안전성 검사 직후 registered로 등록한다. 같은 (사용자, 캐릭터, 메시지)가 이미 있으면 그 행을 돌려준다(-119 재시도).

    소요 시간은 timing.measure("register")로 남긴다(-238). 답변 전 구간이라 30초 예산을 쓴다.
    """
    with timing.measure("register", user_id=given.user_id, character_id=given.character_id,
                        message_id=given.message.message_id) as rec:
        job, existing = _register_job(session, given, request_id)
        rec["existing"] = existing  # 같은 메시지 재등록(-119 재시도)이면 True
    return job


def _register_job(session: Session, given: ExtractionInput, request_id: str | None) -> tuple[MemoryJob, bool]:
    job = MemoryJob(
        request_id=request_id,
        user_id=given.user_id,
        character_id=given.character_id,
        source_message_id=given.message.message_id,
        payload=given.model_dump(mode="json"),
        status="registered",
    )
    session.add(job)
    try:
        session.flush()
    except IntegrityError:
        session.rollback()
        existing = session.scalar(select(MemoryJob).where(*_scope(given.user_id, given.character_id, given.message.message_id)))
        if existing is None:
            raise AppError("MEMORY_JOB_CONFLICT", "작업 등록이 제약에 걸렸는데 기존 행을 찾지 못했습니다.", status_code=409)
        return existing, True
    session.commit()
    return job, False


def mark_queued(session: Session, job_id: int) -> bool:
    """응답을 돌려준 뒤 registered → queued. 이미 다른 상태면 건드리지 않고 False."""
    job = session.scalar(select(MemoryJob).where(MemoryJob.id == job_id).with_for_update())
    if job is None or job.status != "registered":
        session.rollback()
        return False
    job.status = "queued"
    job.updated_at = _now()
    session.commit()
    return True


def mark_queued_later(job_id: int) -> None:
    """BackgroundTasks용. 자기 세션을 만들어 queued로 바꾸고 실패는 로그만 남긴다(응답은 이미 나갔다)."""
    try:
        with Session(get_engine()) as session:
            mark_queued(session, job_id)
    except Exception as exc:  # noqa: BLE001
        log_internal_failure("memory_mark_queued", exc, job_id=job_id)


def has_unfinished_jobs(session: Session, user_id: int, character_id: int) -> bool:
    """이 사용자×캐릭터에 done이 아닌 작업(등록·대기·실행·재시도·실패)이 있는가. 선제발화(-81)의 보류 조건."""
    return bool(
        session.scalar(
            select(
                exists().where(
                    MemoryJob.user_id == user_id,
                    MemoryJob.character_id == character_id,
                    MemoryJob.status.in_(UNFINISHED_STATUSES),
                )
            )
        )
    )


def _scope(user_id: int, character_id: int, source_message_id: int):
    return (
        MemoryJob.user_id == user_id,
        MemoryJob.character_id == character_id,
        MemoryJob.source_message_id == source_message_id,
    )


# ---------------------------------------------------------------------------
# 워커 쪽
# ---------------------------------------------------------------------------


def recover_stale(session: Session, now: datetime | None = None) -> dict[str, int]:
    """registered에 오래 머문 작업과 lease가 지난 running 작업을 queued로 되돌린다. 돌려준 수를 상태별로 센다."""
    now = now or _now()
    settings = get_settings()
    registered_before = now - timedelta(seconds=settings.memory_job_registered_timeout_seconds)
    counts = {"registered": 0, "running": 0}
    stale = session.scalars(
        select(MemoryJob)
        .where(
            or_(
                (MemoryJob.status == "registered") & (MemoryJob.created_at < registered_before),
                (MemoryJob.status == "running") & (MemoryJob.lease_until.is_not(None)) & (MemoryJob.lease_until < now),
            )
        )
        .with_for_update(skip_locked=True)
    ).all()
    for job in stale:
        counts[job.status] += 1
        job.status = "queued"
        job.lease_until = None
        job.updated_at = now
    session.commit()
    return counts


def claim_next(session: Session, now: datetime | None = None) -> MemoryJob | None:
    """집을 수 있는 가장 오래된 작업 하나를 running으로 바꿔 돌려준다. 없으면 None.

    같은 범위에 앞선 미완료 작업이 있으면 집지 않는다(순차 처리, failed 뒤 대기). SKIP LOCKED로 다른 워커와 겹치지 않는다.
    """
    now = now or _now()
    settings = get_settings()
    earlier = select(_Earlier.id).where(
        _Earlier.user_id == MemoryJob.user_id,
        _Earlier.character_id == MemoryJob.character_id,
        _Earlier.source_message_id < MemoryJob.source_message_id,
        _Earlier.status != "done",
    )
    job = session.scalar(
        select(MemoryJob)
        .where(
            or_(
                MemoryJob.status == "queued",
                (MemoryJob.status == "retry") & (MemoryJob.next_retry_at.is_not(None)) & (MemoryJob.next_retry_at <= now),
            ),
            ~earlier.exists(),
        )
        .order_by(MemoryJob.created_at, MemoryJob.id)
        .limit(1)
        .with_for_update(skip_locked=True, of=MemoryJob)
    )
    if job is None:
        session.rollback()
        return None
    job.status = "running"
    job.attempts += 1
    job.lease_until = now + timedelta(seconds=settings.memory_job_lease_seconds)
    job.next_retry_at = None
    job.updated_at = now
    session.commit()
    return job



async def process_job(
    session: Session,
    job: MemoryJob,
    gate_llm: MemoryLlm,
    extract_llm: MemoryLlm,
    embedder: Embedder | None,
) -> dict:
    """running 작업 하나를 추출·적용하고 done으로 적는다. 실패하면 예외를 올린다(호출자가 되돌리고 retry/failed를 적는다).

    session은 연결에 묶여 join_transaction_mode="create_savepoint"여야 한다(모듈 설명 참고). 서비스의 commit이 저장점이 되고
    진짜 확정은 호출자가 한다. 돌려주는 dict가 result 열에 들어간다.
    """
    if job.payload is None:
        raise AppError("MEMORY_JOB_NO_PAYLOAD", f"작업 {job.id}에 원문(payload)이 없습니다.", status_code=500)
    given = ExtractionInput.model_validate(job.payload)
    result: dict = {"attempt": job.attempts}

    if already_processed(session, given.user_id, given.character_id, given.message.message_id):
        result["skipped"] = "already_processed"
    else:
        report = await extraction.extract(session, given, gate_llm, extract_llm, embedder)  # 잠금 밖
        result.update(
            stage=report.stage,
            gate=report.gate.model_dump() if report.gate else None,
            presented_event_ids=report.presented_event_ids,
            rejected=[r.reason for r in report.rejected],
            adjusted=report.adjusted,
            usage=[u.model_dump() for u in report.usage],
            applied=[],
            held=[],
        )
        locked = session.scalar(select(MemoryJob).where(MemoryJob.id == job.id).with_for_update())
        if locked is None or locked.status == "done":
            session.rollback()
            return {"skipped": "finished_elsewhere"}
        for candidate in report.result.candidates:
            try:
                outcome = apply_candidate(
                    session, candidate, given.user_id, given.character_id, given.message.message_id, embedder
                )
            except AppError as exc:  # 한 후보의 404·409가 다른 후보를 막지 않는다
                session.rollback()
                outcome = f"{candidate.action} event {candidate.target_event_id} failed: {exc.code}"
            result["applied"].append(outcome)
            if candidate.needs_review:
                result["held"].append({"target_event_id": candidate.target_event_id, "action": candidate.action, "reason": candidate.review_reason})
        job = locked

    job.status = "done"
    job.result = result
    # null(): JSONB 칸에 None을 넣으면 SQL NULL이 아니라 JSON null이 들어가 `payload IS NULL` 조회에 안 잡힌다(-393에서 발견).
    job.payload = null()
    job.lease_until = None
    job.updated_at = _now()
    session.commit()
    return result


def record_failure(session: Session, job_id: int, error: str, now: datetime | None = None) -> str:
    """처리 실패를 적는다. 횟수가 남았으면 retry(+next_retry_at), 초과면 failed. 바뀐 상태를 돌려준다."""
    now = now or _now()
    settings = get_settings()
    job = session.scalar(select(MemoryJob).where(MemoryJob.id == job_id).with_for_update())
    if job is None:
        session.rollback()
        return "missing"
    previous = dict(job.result or {})
    previous.update(error=error, attempt=job.attempts)
    job.result = previous
    job.lease_until = None
    if job.attempts >= settings.memory_job_max_attempts:
        job.status = "failed"
        job.next_retry_at = None
    else:
        job.status = "retry"
        job.next_retry_at = now + timedelta(seconds=settings.memory_job_retry_base_seconds * job.attempts)
    job.updated_at = now
    session.commit()
    return job.status


@contextmanager
def unit_of_work(connection: Connection) -> Iterator[tuple[Session, object]]:
    """연결 위에 '바깥 트랜잭션 + 저장점 세션'을 만든다. 호출자가 tx.commit()/tx.rollback()으로 확정·취소한다.

    이미 트랜잭션 안인 연결(테스트)에서는 중첩 트랜잭션(저장점)을 쓴다. 그래서 테스트 끝의 rollback이 모두 지운다.
    """
    tx = connection.begin_nested() if connection.in_transaction() else connection.begin()
    # expire_on_commit=False: commit 뒤 세션을 닫아도 집은 작업의 값(id·attempts·payload)을 읽을 수 있게.
    session = Session(bind=connection, join_transaction_mode="create_savepoint", expire_on_commit=False)
    try:
        yield session, tx
    finally:
        session.close()


async def run_once(
    connection: Connection,
    *,
    gate_llm: MemoryLlm | None = None,
    extract_llm: MemoryLlm | None = None,
    embedder: Embedder | None = None,
    now: datetime | None = None,
    max_jobs: int = 100,
) -> int:
    """회수 → (집기 → 처리 → 확정 또는 되돌리고 실패 기록) 반복. 처리한 작업 수를 돌려준다. 예외는 밖으로 내지 않는다."""
    gate_llm = gate_llm or get_gate_llm()
    extract_llm = extract_llm or get_extract_llm()
    embedder = embedder if embedder is not None else get_embedder()

    with unit_of_work(connection) as (session, tx):
        recover_stale(session, now)
        tx.commit()

    processed = 0
    while processed < max_jobs:
        with unit_of_work(connection) as (session, tx):
            job = claim_next(session, now)
            tx.commit()
        if job is None:
            break
        job_id, attempts = job.id, job.attempts
        with unit_of_work(connection) as (session, tx):
            try:
                job = session.merge(job, load=False)
                await process_job(session, job, gate_llm, extract_llm, embedder)
                tx.commit()
                log.info("작업 %s 완료 (시도 %s)", job_id, attempts)
            except Exception as exc:  # noqa: BLE001  무엇이든 되돌리고 실패를 적는다
                log_internal_failure("memory_job", exc, job_id=job_id)
                session.rollback()  # 세션 저장점을 먼저 되돌려야 바깥 트랜잭션 rollback과 순서가 맞는다
                if tx.is_active:
                    tx.rollback()
                kind = exc.code if isinstance(exc, AppError) else f"unexpected:{type(exc).__name__}"
                with unit_of_work(connection) as (session2, tx2):
                    status = record_failure(session2, job_id, kind, now)
                    tx2.commit()
                log.warning("작업 %s 실패 → %s (시도 %s): %s", job_id, status, attempts, kind)
        processed += 1
    return processed


async def run_worker_loop(stop: asyncio.Event, interval_seconds: float | None = None) -> None:
    """stop이 켜질 때까지 interval마다 run_once. DB 연결 실패 등은 로그만 남기고 다음 주기에 다시 한다."""
    interval = interval_seconds or get_settings().memory_worker_interval_seconds
    log.info("기억 워커 시작 (주기 %.1fs)", interval)
    next_cleanup = time.monotonic()  # 끝난 작업 기록 정리(-393): 시작할 때 한 번, 그 뒤 설정 주기마다
    while not stop.is_set():
        if time.monotonic() >= next_cleanup:
            next_cleanup = time.monotonic() + get_settings().memory_job_cleanup_interval_seconds
            try:
                # 다른 스레드에서: 워커를 FastAPI 프로세스 안에서 돌릴 때(MEMORY_WORKER_ENABLED) 요청 처리를 막지 않게.
                await asyncio.to_thread(job_cleanup.cleanup_with_own_session)
            except Exception as exc:  # noqa: BLE001  정리가 실패해도 작업 처리는 계속한다
                log_internal_failure("memory_job_cleanup", exc)
        try:
            with get_engine().connect() as connection:
                await run_once(connection)
        except Exception as exc:  # noqa: BLE001
            log_internal_failure("memory_worker_cycle", exc)
        try:
            await asyncio.wait_for(stop.wait(), timeout=interval)
        except TimeoutError:
            continue
    log.info("기억 워커 종료")


if __name__ == "__main__":  # 별도 프로세스 실행: python -m app.memory.jobs
    logging.basicConfig(level=logging.INFO)
    asyncio.run(run_worker_loop(asyncio.Event()))
