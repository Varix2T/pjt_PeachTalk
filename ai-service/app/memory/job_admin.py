"""실패한 기억 작업 뒤의 멈춤을 푸는 운영자 명령 (S15P31C109-394). 담당: 윤성용

작업이 3번 실패해 failed가 되면 같은 사용자×캐릭터의 뒤 작업은 모두 기다린다(jobs.claim_next). 순서가 뒤집혀 옛 값이
되살아나는 것을 막기 위해서다(전략 §5.4). 이 멈춤은 자동으로 풀지 않는다. 사람이 원인을 보고 아래 둘 중 하나를 고른다.

  다시 시도 (retry)  failed → queued, 시도 횟수 0. 원인이 일시적 장애였고 지금은 고쳐졌을 때. 워커가 다시 집어 처리하고,
                     끝나면 뒤 작업이 순서대로 이어진다. 원문 사본(payload)이 이미 비워진 작업(-393, 실패 30일 뒤)은 재료가
                     없어 거절한다.
  건너뛰기 (skip)    failed → done. 다시 해도 실패할 때. 그 메시지에서 뽑았을 기억만 포기하고 뒤 작업을 푼다. result에
                     skipped="operator"를 남기고 원문 사본을 비운다. 되돌릴 수 없다.
                     주의: 건너뛴 메시지가 "날짜 변경" 같은 것이었으면 그 변경은 기억에 반영되지 않는다.

두 명령 모두 failed인 작업만 바꾼다. 한 번에 한 건, 작업 번호를 지정한다. 무엇을 했는지는 result.operator에 남긴다.
조회(list)는 작업 번호·사용자·오류 코드·막힌 작업 수만 보여 준다. 메시지 원문은 출력하지 않는다.

실행 (ai-service 폴더. 운영은 워커 컨테이너 안에서):

    python -m app.memory.job_admin list                 # 실패한 작업과 그 뒤에 막힌 작업 수
    python -m app.memory.job_admin retry 123 --dry-run  # 바꾸지 않고 대상만 확인
    python -m app.memory.job_admin retry 123
    python -m app.memory.job_admin skip 123
"""

from __future__ import annotations

import argparse
from datetime import datetime, timezone

from sqlalchemy import func, null, select
from sqlalchemy.orm import Session, aliased

from app.core.db import get_engine
from app.memory.models import MemoryJob


class JobReleaseError(Exception):
    """명령을 적용할 수 없는 작업이다(없음·failed 아님·원문 없음). 아무것도 바뀌지 않았다."""


def _now() -> datetime:
    return datetime.now(timezone.utc)


def _blocked_count(session: Session, job: MemoryJob) -> int:
    """이 작업 뒤에서 기다리는 작업 수: 같은 사용자×캐릭터, 더 뒤 메시지, 아직 안 끝남."""
    return session.scalar(
        select(func.count()).select_from(MemoryJob).where(
            MemoryJob.user_id == job.user_id,
            MemoryJob.character_id == job.character_id,
            MemoryJob.source_message_id > job.source_message_id,
            MemoryJob.status != "done",
        )
    ) or 0


def _describe(session: Session, job: MemoryJob) -> dict:
    return {
        "job_id": job.id,
        "user_id": job.user_id,
        "character_id": job.character_id,
        "message_id": job.source_message_id,
        "status": job.status,
        "attempts": job.attempts,
        "error": (job.result or {}).get("error"),
        "failed_at": job.updated_at,
        "has_payload": job.payload is not None,  # 없으면 다시 시도할 수 없다(건너뛰기만)
        "blocked": _blocked_count(session, job),
    }


def list_failed(session: Session) -> list[dict]:
    """failed 작업을 오래된 순으로. 같은 사용자×캐릭터에 failed가 여럿이면 맨 앞 것부터 풀어야 한다."""
    rows = session.scalars(select(MemoryJob).where(MemoryJob.status == "failed").order_by(MemoryJob.updated_at, MemoryJob.id)).all()
    described = [_describe(session, job) for job in rows]
    session.rollback()
    return described


def _locked_failed(session: Session, job_id: int) -> MemoryJob:
    job = session.scalar(select(MemoryJob).where(MemoryJob.id == job_id).with_for_update())
    if job is None:
        session.rollback()
        raise JobReleaseError(f"작업 {job_id}이(가) 없습니다.")
    if job.status != "failed":
        status = job.status
        session.rollback()
        raise JobReleaseError(f"작업 {job_id}은(는) failed가 아니라 {status}입니다. failed인 작업만 바꿉니다.")
    return job


def _earlier_failed(session: Session, job: MemoryJob) -> int | None:
    """같은 사용자×캐릭터에서 이 작업보다 앞선 failed 작업 번호(없으면 None). 있으면 그쪽을 먼저 풀어야 뒤가 움직인다."""
    earlier = aliased(MemoryJob)
    return session.scalar(
        select(earlier.id).where(
            earlier.user_id == job.user_id,
            earlier.character_id == job.character_id,
            earlier.source_message_id < job.source_message_id,
            earlier.status == "failed",
        ).order_by(earlier.source_message_id).limit(1)
    )


def _note(job: MemoryJob, action: str, now: datetime) -> dict:
    """result에 운영자 조치를 덧붙인 사본. 앞선 실패 기록(error·attempt)은 지우지 않는다."""
    result = dict(job.result or {})
    result["operator"] = {"action": action, "at": now.isoformat(), "attempts_before": job.attempts}
    return result


def preview(session: Session, job_id: int, action: str) -> dict:
    """바꾸지 않고 대상과 할 일을 돌려준다(--dry-run). 적용할 수 없으면 JobReleaseError."""
    job = _locked_failed(session, job_id)
    info = _describe(session, job)
    info["earlier_failed"] = _earlier_failed(session, job)
    session.rollback()
    if action == "retry" and not info["has_payload"]:
        raise JobReleaseError(f"작업 {job_id}은(는) 원문 사본이 비워져 다시 시도할 수 없습니다. 건너뛰기(skip)만 됩니다.")
    return info


def retry_failed(session: Session, job_id: int, now: datetime | None = None) -> dict:
    """failed → queued, 시도 횟수 0. 워커가 다음 주기에 다시 집는다. 바꾼 뒤의 요약을 돌려준다."""
    now = now or _now()
    job = _locked_failed(session, job_id)
    if job.payload is None:
        session.rollback()
        raise JobReleaseError(f"작업 {job_id}은(는) 원문 사본이 비워져 다시 시도할 수 없습니다. 건너뛰기(skip)만 됩니다.")
    job.result = _note(job, "retry", now)
    job.status = "queued"
    job.attempts = 0
    job.next_retry_at = None
    job.lease_until = None
    job.updated_at = now
    info = _describe(session, job)
    info["earlier_failed"] = _earlier_failed(session, job)
    session.commit()
    return info


def skip_failed(session: Session, job_id: int, now: datetime | None = None) -> dict:
    """failed → done. 그 메시지의 기억을 포기하고 뒤 작업을 푼다. 원문 사본을 비운다. 되돌릴 수 없다."""
    now = now or _now()
    job = _locked_failed(session, job_id)
    result = _note(job, "skip", now)
    result["skipped"] = "operator"
    job.result = result
    job.status = "done"
    job.payload = null()
    job.next_retry_at = None
    job.lease_until = None
    job.updated_at = now
    info = _describe(session, job)
    info["has_payload"] = False
    info["earlier_failed"] = _earlier_failed(session, job)
    session.commit()
    return info


# ---------------------------------------------------------------------------
# 명령줄
# ---------------------------------------------------------------------------


def _line(info: dict) -> str:
    return (
        f"작업 {info['job_id']} | 사용자 {info['user_id']} × 캐릭터 {info['character_id']} | 메시지 {info['message_id']} | "
        f"{info['status']} | 시도 {info['attempts']} | 오류 {info['error']} | 마지막 변경 {info['failed_at']:%Y-%m-%d %H:%M} UTC | "
        f"원문 {'있음' if info['has_payload'] else '없음'} | 뒤에 막힌 작업 {info['blocked']}건"
    )


def _warn_earlier(info: dict) -> None:
    if info.get("earlier_failed"):
        print(f"주의: 같은 사용자×캐릭터에 더 앞선 failed 작업 {info['earlier_failed']}이(가) 있습니다. 그것을 풀기 전에는 뒤 작업이 움직이지 않습니다.")


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="실패한 기억 작업 뒤의 멈춤 풀기 (S15P31C109-394)")
    commands = parser.add_subparsers(dest="command", required=True)
    commands.add_parser("list", help="failed 작업과 그 뒤에 막힌 작업 수")
    for name, text in (("retry", "failed → queued (다시 처리)"), ("skip", "failed → done (그 메시지의 기억을 포기)")):
        sub = commands.add_parser(name, help=text)
        sub.add_argument("job_id", type=int)
        sub.add_argument("--dry-run", action="store_true", help="바꾸지 않고 대상만 보여 준다")
    args = parser.parse_args(argv)

    with Session(get_engine()) as session:
        if args.command == "list":
            rows = list_failed(session)
            if not rows:
                print("failed 작업이 없습니다.")
            for info in rows:
                print(_line(info))
            return 0
        try:
            if args.dry_run:
                info = preview(session, args.job_id, args.command)
                print("(바꾸지 않음) " + _line(info))
                print("할 일: " + ("대기 상태로 되돌려 다시 처리" if args.command == "retry" else "끝남으로 닫고 이 메시지의 기억을 포기"))
            elif args.command == "retry":
                info = retry_failed(session, args.job_id)
                print("다시 시도로 돌림: " + _line(info))
            else:
                info = skip_failed(session, args.job_id)
                print("건너뜀: " + _line(info))
        except JobReleaseError as exc:
            print(f"바꾸지 않음: {exc}")
            return 1
        _warn_earlier(info)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
