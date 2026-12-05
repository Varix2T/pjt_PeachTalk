"""끝난 기억 작업 기록 정리 테스트 (S15P31C109-393). 실제 개발 DB를 쓰고 끝나면 되돌린다. LLM·GMS를 부르지 않는다.

완료 기준: 보관 기간이 지난 done 행만 지워진다. 끝나지 않은 작업과 기간 안의 행은 남는다. failed 행은 원문 사본만 비워진다.
나눠 지우기가 한도를 지키고 다음 실행이 이어서 한다. 설정 0이면 끈다. 워커가 시작할 때 정리를 부르고 실패해도 멈추지 않는다.
"""

import asyncio
from datetime import datetime, timedelta, timezone

import pytest
from sqlalchemy import select
from sqlalchemy.orm import Session

from app.core.config import get_settings
from app.memory import job_cleanup, jobs
from app.memory.models import MemoryJob

NOW = datetime(2026, 11, 13, 12, 0, tzinfo=timezone.utc)
# 로컬 DB에 실제로 있는 어떤 행보다도 오래되게 만든다. 오래된 것부터 지우므로 나눠 지우기 테스트가 다른 행에 흔들리지 않는다.
LONG_AGO = datetime(2020, 1, 1, tzinfo=timezone.utc)
USER = 993_001
CHAR = 993_101
PAYLOAD = {"message": {"text": "원문 사본"}}


def _add(session: Session, message_id: int, status: str, finished: datetime, *, payload: dict | None = None,
         created: datetime | None = None) -> int:
    job = MemoryJob(
        user_id=USER, character_id=CHAR, source_message_id=message_id, status=status, payload=payload,
        result={"stage": "gate"}, created_at=created or finished, updated_at=finished,
    )
    session.add(job)
    session.commit()
    return job.id


def _get(session: Session, job_id: int) -> MemoryJob | None:
    session.expire_all()
    return session.get(MemoryJob, job_id)


@pytest.fixture(autouse=True)
def _default_periods(monkeypatch: pytest.MonkeyPatch) -> None:
    monkeypatch.setattr(get_settings(), "memory_job_done_retention_days", 90)
    monkeypatch.setattr(get_settings(), "memory_job_failed_payload_days", 30)


def test_deletes_only_done_rows_older_than_retention(db_session: Session) -> None:
    old_done = _add(db_session, 1, "done", NOW - timedelta(days=91))
    recent_done = _add(db_session, 2, "done", NOW - timedelta(days=89))
    # 오래전에 등록됐지만 끝난 것은 최근인 작업: 끝난 시각(updated_at) 기준이라 남는다.
    slow_done = _add(db_session, 3, "done", NOW - timedelta(days=10), created=NOW - timedelta(days=200))
    unfinished = [
        _add(db_session, 10 + i, status, NOW - timedelta(days=400), payload=PAYLOAD)
        for i, status in enumerate(("registered", "queued", "running", "retry"))
    ]

    counts = job_cleanup.cleanup(db_session, NOW)

    assert counts["done_deleted"] >= 1
    assert _get(db_session, old_done) is None
    assert _get(db_session, recent_done) is not None and _get(db_session, slow_done) is not None
    for job_id in unfinished:  # 끝나지 않은 작업은 아무리 오래돼도 행과 원문이 그대로다
        assert _get(db_session, job_id).payload == PAYLOAD


def test_failed_rows_keep_row_and_result_but_lose_old_payload(db_session: Session) -> None:
    old_failed = _add(db_session, 1, "failed", NOW - timedelta(days=31), payload=PAYLOAD)
    recent_failed = _add(db_session, 2, "failed", NOW - timedelta(days=29), payload=PAYLOAD)

    counts = job_cleanup.cleanup(db_session, NOW)

    assert counts["failed_payload_cleared"] >= 1
    old = _get(db_session, old_failed)
    assert old is not None and old.status == "failed" and old.payload is None
    assert db_session.scalar(select(MemoryJob.id).where(MemoryJob.id == old_failed, MemoryJob.payload.is_(None))) == old_failed  # 진짜 NULL
    assert old.result == {"stage": "gate"} and old.updated_at == NOW - timedelta(days=31)  # 실패 시각은 그대로
    assert _get(db_session, recent_failed).payload == PAYLOAD
    # 뒤 작업을 막는 표시는 그대로다: 같은 범위에 미완료(failed)가 남아 있다.
    assert jobs.has_unfinished_jobs(db_session, USER, CHAR) is True
    # 이미 비운 행은 다시 대상이 되지 않는다.
    assert job_cleanup.cleanup(db_session, NOW)["failed_payload_cleared"] == 0


def test_batches_stop_at_limit_and_next_run_continues(db_session: Session) -> None:
    ids = [_add(db_session, i, "done", LONG_AGO + timedelta(minutes=i)) for i in range(1, 6)]

    first = job_cleanup.cleanup(db_session, NOW, batch=2, max_batches=1)

    assert first["done_deleted"] == 2
    assert [_get(db_session, job_id) is None for job_id in ids] == [True, True, False, False, False]  # 오래된 것부터

    second = job_cleanup.cleanup(db_session, NOW, batch=2, max_batches=2)  # 2건 + 1건(묶음이 덜 차면 멈춤)

    assert second["done_deleted"] >= 3
    assert all(_get(db_session, job_id) is None for job_id in ids)


def test_zero_days_turns_each_step_off(db_session: Session, monkeypatch: pytest.MonkeyPatch) -> None:
    monkeypatch.setattr(get_settings(), "memory_job_done_retention_days", 0)
    monkeypatch.setattr(get_settings(), "memory_job_failed_payload_days", 0)
    done = _add(db_session, 1, "done", LONG_AGO)
    failed = _add(db_session, 2, "failed", LONG_AGO, payload=PAYLOAD)

    assert job_cleanup.cleanup(db_session, NOW) == {"done_deleted": 0, "failed_payload_cleared": 0}
    assert job_cleanup.count_targets(db_session, NOW) == {"done_deleted": 0, "failed_payload_cleared": 0}
    assert _get(db_session, done) is not None and _get(db_session, failed).payload == PAYLOAD


def test_count_targets_changes_nothing(db_session: Session) -> None:
    before = job_cleanup.count_targets(db_session, NOW)
    done = _add(db_session, 1, "done", LONG_AGO)
    failed = _add(db_session, 2, "failed", LONG_AGO, payload=PAYLOAD)

    after = job_cleanup.count_targets(db_session, NOW)

    assert after["done_deleted"] == before["done_deleted"] + 1
    assert after["failed_payload_cleared"] == before["failed_payload_cleared"] + 1
    assert _get(db_session, done) is not None and _get(db_session, failed).payload == PAYLOAD


def test_deleted_message_can_be_registered_again(db_session: Session) -> None:
    """지운 뒤 같은 메시지가 다시 와도 고유 제약에 걸리지 않고 새 작업이 된다."""
    from tests.test_memory_jobs import _given

    given = _given(101, user_id=USER)
    job = MemoryJob(user_id=USER, character_id=given.character_id, source_message_id=101, status="done",
                    result={}, created_at=LONG_AGO, updated_at=LONG_AGO)
    db_session.add(job)
    db_session.commit()
    old_id = job.id

    job_cleanup.cleanup(db_session, NOW)
    again = jobs.register_job(db_session, given)

    assert again.id != old_id and again.status == "registered"
    assert len(db_session.scalars(select(MemoryJob).where(MemoryJob.user_id == USER)).all()) == 1


def test_worker_loop_runs_cleanup_at_start_and_survives_its_failure(monkeypatch: pytest.MonkeyPatch) -> None:
    calls: list[str] = []
    stop = asyncio.Event()

    def broken_cleanup() -> dict[str, int]:
        calls.append("cleanup")
        raise RuntimeError("정리 실패")

    async def fake_run_once(connection) -> int:
        calls.append("run_once")
        stop.set()
        return 0

    class _Engine:
        def connect(self):
            class _Conn:
                def __enter__(self):
                    return self

                def __exit__(self, *exc):
                    return False

            return _Conn()

    monkeypatch.setattr(job_cleanup, "cleanup_with_own_session", broken_cleanup)
    monkeypatch.setattr(jobs, "run_once", fake_run_once)
    monkeypatch.setattr(jobs, "get_engine", lambda: _Engine())

    asyncio.run(jobs.run_worker_loop(stop, interval_seconds=0.01))

    assert calls == ["cleanup", "run_once"]  # 정리가 실패해도 작업 처리로 넘어가고, 주기(1시간) 안에는 다시 부르지 않는다
