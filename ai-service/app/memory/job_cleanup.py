"""끝난 기억 작업 기록 정리 (S15P31C109-393). 담당: 윤성용

`ai.memory_jobs`는 메시지 1개마다 행 1개를 만들고 지우지 않는다. 속도에는 영향이 없지만(-327: 100만 건에서도 그대로)
디스크는 끝없이 늘고(100만 건에 약 0.9GB), 실패(failed) 행에는 사용자 원문 사본(payload)이 기한 없이 남는다.
여기서는 오래된 것만 조금씩 정리한다.

하는 일 (둘 다 설정으로 끌 수 있다. 0이면 끔)
  1) 끝난(done) 지 MEMORY_JOB_DONE_RETENTION_DAYS(기본 90일)가 지난 행을 지운다.
  2) 실패(failed)한 지 MEMORY_JOB_FAILED_PAYLOAD_DAYS(기본 30일)가 지난 행은 원문 사본(payload)만 비운다.
     행·result는 남는다(원인 조회, 같은 범위의 뒤 작업을 막는 표시). 비운 뒤에는 그 작업을 다시 처리할 수 없다.

하지 않는 일
  - 끝나지 않은 작업(registered·queued·running·retry)과 failed 행 자체는 지우지 않는다.
  - 기억(memory_events·memory_versions)은 건드리지 않는다.

done 행을 지워도 되는 이유
  - claim_next의 "앞선 미완료 작업" 검사는 done이 아닌 행만 본다.
  - 같은 메시지 중복 등록 방지(-119 재시도)는 초 단위 재전송을 막는 것이라 90일 뒤에는 필요 없다. 혹시 다시 등록돼도
    그 메시지가 만든 기억이 있으면 추출 없이 닫힌다(worker.already_processed).
  - 잃는 것: 그 작업의 처리 기록(게이트 판정·호출 기록). 게이트 놓침 측정(-390) 같은 분석은 보관 기간 안의 것만 할 수 있다.

나눠 지우기: 한 번에 batch건씩, 한 번 실행에 max_batches번까지. 묶음마다 commit하고 FOR UPDATE SKIP LOCKED로 집어
채팅의 작업 등록·워커의 집기를 기다리게 하지 않는다. 워커가 여러 개여도 서로 다른 행을 집는다.

실행
  - 기억 워커(jobs.run_worker_loop)가 시작할 때 한 번, 그 뒤 MEMORY_JOB_CLEANUP_INTERVAL_SECONDS(기본 1시간)마다 부른다.
  - 수동 (ai-service 폴더):
        python -m app.memory.job_cleanup --dry-run     # 대상 건수만 센다(지우지 않음)
        python -m app.memory.job_cleanup               # 대상이 없어질 때까지 정리
"""

from __future__ import annotations

import argparse
import logging
from datetime import datetime, timedelta, timezone

from sqlalchemy import delete, func, null, select, update
from sqlalchemy.orm import Session

from app.core.config import get_settings
from app.core.db import get_engine
from app.memory.models import MemoryJob

log = logging.getLogger(__name__)


def _now() -> datetime:
    return datetime.now(timezone.utc)


def _old_done(cutoff: datetime):
    # 끝난 시각은 updated_at이다. created_at <= updated_at이므로 created_at 조건을 같이 걸어 인덱스(status, created_at)를 쓰게 한다.
    return (MemoryJob.status == "done", MemoryJob.created_at < cutoff, MemoryJob.updated_at < cutoff)


def _old_failed_with_payload(cutoff: datetime):
    return (
        MemoryJob.status == "failed",
        MemoryJob.created_at < cutoff,
        MemoryJob.updated_at < cutoff,
        # 원문이 남아 있는 행만. 칸이 비어 있는 모양은 두 가지다: SQL NULL과 JSON null(-393 전의 done 처리가 이렇게 적었다).
        # jsonb_typeof는 SQL NULL이면 NULL, JSON null이면 'null'을 돌려주므로 이 조건 하나로 둘 다 빠진다.
        func.jsonb_typeof(MemoryJob.payload) != "null",
    )


def _cutoffs(now: datetime) -> tuple[datetime | None, datetime | None]:
    """(done 삭제 기준 시각, failed 원문 비움 기준 시각). 설정이 0이면 None(끔)."""
    settings = get_settings()
    done_days, failed_days = settings.memory_job_done_retention_days, settings.memory_job_failed_payload_days
    return (
        now - timedelta(days=done_days) if done_days > 0 else None,
        now - timedelta(days=failed_days) if failed_days > 0 else None,
    )


def count_targets(session: Session, now: datetime | None = None) -> dict[str, int]:
    """지금 정리하면 대상이 될 건수. 아무것도 바꾸지 않는다(--dry-run)."""
    done_cutoff, failed_cutoff = _cutoffs(now or _now())
    counts = {"done_deleted": 0, "failed_payload_cleared": 0}
    if done_cutoff is not None:
        counts["done_deleted"] = session.scalar(select(func.count()).select_from(MemoryJob).where(*_old_done(done_cutoff))) or 0
    if failed_cutoff is not None:
        counts["failed_payload_cleared"] = (
            session.scalar(select(func.count()).select_from(MemoryJob).where(*_old_failed_with_payload(failed_cutoff))) or 0
        )
    return counts


def delete_old_done(session: Session, cutoff: datetime, batch: int) -> int:
    """cutoff 전에 끝난 done 행을 오래된 것부터 batch건까지 지우고 commit한다. 지운 수를 돌려준다."""
    picked = (
        select(MemoryJob.id)
        .where(*_old_done(cutoff))
        .order_by(MemoryJob.created_at)
        .limit(batch)
        .with_for_update(skip_locked=True)
    )
    result = session.execute(
        delete(MemoryJob).where(MemoryJob.id.in_(picked)).execution_options(synchronize_session=False)
    )
    session.commit()
    return result.rowcount or 0


def clear_old_failed_payload(session: Session, cutoff: datetime, batch: int) -> int:
    """cutoff 전에 실패한 failed 행의 원문 사본만 batch건까지 비우고 commit한다. 상태·result·updated_at은 그대로 둔다."""
    picked = (
        select(MemoryJob.id)
        .where(*_old_failed_with_payload(cutoff))
        .order_by(MemoryJob.created_at)
        .limit(batch)
        .with_for_update(skip_locked=True)
    )
    result = session.execute(
        update(MemoryJob).where(MemoryJob.id.in_(picked)).values(payload=null())  # None을 넘기면 SQL NULL이 아니라 JSON null이 들어간다.execution_options(synchronize_session=False)
    )
    session.commit()
    return result.rowcount or 0


def cleanup(
    session: Session,
    now: datetime | None = None,
    *,
    batch: int | None = None,
    max_batches: int | None = None,
) -> dict[str, int]:
    """정리를 한 번 돌린다. 종류마다 batch건씩 max_batches번까지(None이면 설정값). 바꾼 건수를 돌려준다.

    한도에 걸려 남은 것은 다음 실행이 이어서 한다. 대상이 없으면 아무것도 바꾸지 않는다.
    """
    settings = get_settings()
    batch = batch or settings.memory_job_cleanup_batch
    max_batches = max_batches or settings.memory_job_cleanup_max_batches
    done_cutoff, failed_cutoff = _cutoffs(now or _now())
    counts = {"done_deleted": 0, "failed_payload_cleared": 0}
    steps = (
        ("done_deleted", done_cutoff, delete_old_done),
        ("failed_payload_cleared", failed_cutoff, clear_old_failed_payload),
    )
    for key, cutoff, step in steps:
        if cutoff is None:
            continue
        for _ in range(max_batches):
            changed = step(session, cutoff, batch)
            counts[key] += changed
            if changed < batch:
                break
    return counts


def cleanup_with_own_session() -> dict[str, int]:
    """워커 주기용. 자기 세션으로 정리하고, 바꾼 것이 있을 때만 로그를 남긴다."""
    with Session(get_engine()) as session:
        counts = cleanup(session)
    if any(counts.values()):
        log.info("작업 기록 정리: done 삭제 %s건, failed 원문 비움 %s건", counts["done_deleted"], counts["failed_payload_cleared"])
    return counts


def main() -> None:
    parser = argparse.ArgumentParser(description="끝난 기억 작업 기록 정리 (S15P31C109-393)")
    parser.add_argument("--dry-run", action="store_true", help="대상 건수만 세고 아무것도 바꾸지 않는다")
    args = parser.parse_args()
    settings = get_settings()
    print(f"보관 기간: done {settings.memory_job_done_retention_days}일, failed 원문 {settings.memory_job_failed_payload_days}일 (0이면 끔)")
    with Session(get_engine()) as session:
        if args.dry_run:
            counts = count_targets(session)
            print(f"대상(바꾸지 않음): done 삭제 {counts['done_deleted']}건, failed 원문 비움 {counts['failed_payload_cleared']}건")
            return
        total = {"done_deleted": 0, "failed_payload_cleared": 0}
        while True:  # 한 번 실행의 한도에 걸리면 이어서 돈다
            counts = cleanup(session)
            for key, value in counts.items():
                total[key] += value
            if not any(counts.values()):
                break
        print(f"정리함: done 삭제 {total['done_deleted']}건, failed 원문 비움 {total['failed_payload_cleared']}건")


if __name__ == "__main__":
    logging.basicConfig(level=logging.INFO)
    main()
