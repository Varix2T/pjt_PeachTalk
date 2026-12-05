"""실패한 작업 뒤의 멈춤을 푸는 운영자 명령 테스트 (S15P31C109-394). 실제 개발 DB를 쓰고 끝나면 되돌린다. LLM은 가짜.

완료 기준: 다시 시도 뒤 워커가 그 작업과 뒤 작업을 순서대로 처리한다. 건너뛰기 뒤 뒤 작업이 풀린다.
원문이 없는 작업의 다시 시도는 거절한다. failed가 아닌 작업·없는 작업은 거절하고 아무것도 바꾸지 않는다.
"""

import asyncio
from datetime import timedelta

import pytest
from sqlalchemy import null, select
from sqlalchemy.orm import Session

from app.core.config import get_settings
from app.memory import job_admin, jobs
from app.memory.llm import MemoryLlmError
from app.memory.models import MemoryJob
from tests.test_memory_extraction import FakeLlm
from tests.test_memory_jobs import CHAR_1, NOW, USER_A, USER_B, _job, _queued, _run_once

BOOM = MemoryLlmError("timeout", elapsed_ms=25_000, model="gate")
LATER = NOW + timedelta(hours=1)


@pytest.fixture
def failed_then_waiting(db_session: Session, monkeypatch: pytest.MonkeyPatch) -> tuple[MemoryJob, MemoryJob]:
    """메시지 125가 3번 실패해 failed, 126은 그 뒤에서 대기."""
    monkeypatch.setattr(get_settings(), "memory_job_retry_base_seconds", 30)
    monkeypatch.setattr(get_settings(), "memory_job_max_attempts", 3)
    failed = _queued(db_session, 125, "그 면접 21일로 바뀌었어")
    waiting = _queued(db_session, 126)
    for seconds in (0, 30, 90):
        assert _run_once(db_session, BOOM, now=NOW + timedelta(seconds=seconds)) == 1
    assert _job(db_session, failed.id).status == "failed" and _job(db_session, waiting.id).status == "queued"
    # 여기까지를 확정해 둔다. 워커(run_once)는 같은 연결의 다른 세션으로 일했으므로, 이 세션이 한 번도 확정하지 않은 채
    # 명령이 거절되어 rollback하면 위의 실패 기록까지 되돌아간다(테스트 연결에서만 생기는 일).
    db_session.commit()
    return failed, waiting


def test_list_shows_failed_job_with_blocked_count_and_no_message_text(db_session: Session, failed_then_waiting) -> None:
    failed, _ = failed_then_waiting

    mine = [row for row in job_admin.list_failed(db_session) if row["job_id"] == failed.id]

    assert len(mine) == 1
    info = mine[0]
    assert (info["user_id"], info["character_id"], info["message_id"]) == (USER_A, CHAR_1, 125)
    assert (info["status"], info["attempts"], info["blocked"], info["has_payload"]) == ("failed", 3, 1, True)
    assert info["error"] == "MEMORY_EXTRACTION_UNAVAILABLE"
    assert "21일" not in job_admin._line(info)  # 메시지 원문은 출력하지 않는다


def test_retry_requeues_and_worker_then_processes_both_in_order(db_session: Session, failed_then_waiting) -> None:
    failed, waiting = failed_then_waiting

    info = job_admin.retry_failed(db_session, failed.id, LATER)

    after = _job(db_session, failed.id)
    assert (after.status, after.attempts, after.next_retry_at) == ("queued", 0, None)
    assert after.payload is not None  # 원문은 그대로라 다시 처리할 수 있다
    assert after.result["operator"]["action"] == "retry" and after.result["operator"]["attempts_before"] == 3
    assert after.result["error"] == "MEMORY_EXTRACTION_UNAVAILABLE"  # 앞선 실패 기록은 남는다
    assert info["blocked"] == 1

    # 가짜 게이트는 한 번 실행에 답을 하나만 준다. max_jobs=1로 한 건씩 돌려 순서를 본다: 125가 먼저, 그다음 126.
    def run_one() -> int:
        return asyncio.run(jobs.run_once(db_session.connection(), gate_llm=FakeLlm("아니오"), extract_llm=FakeLlm(),
                                         embedder=None, now=LATER, max_jobs=1))

    assert run_one() == 1
    assert _job(db_session, failed.id).status == "done" and _job(db_session, waiting.id).status == "queued"
    assert run_one() == 1
    assert _job(db_session, waiting.id).status == "done"
    assert _job(db_session, failed.id).attempts == 1
    assert jobs.has_unfinished_jobs(db_session, USER_A, CHAR_1) is False


def test_skip_closes_job_clears_payload_and_frees_later_jobs(db_session: Session, failed_then_waiting) -> None:
    failed, waiting = failed_then_waiting

    job_admin.skip_failed(db_session, failed.id, LATER)

    after = _job(db_session, failed.id)
    assert after.status == "done" and after.result["skipped"] == "operator"
    assert after.result["operator"]["action"] == "skip" and after.result["error"] == "MEMORY_EXTRACTION_UNAVAILABLE"
    assert db_session.scalar(select(MemoryJob.id).where(MemoryJob.id == failed.id, MemoryJob.payload.is_(None))) == failed.id

    assert _run_once(db_session, "아니오", now=LATER) == 1  # 건너뛴 125는 다시 돌지 않고 126만 처리된다
    assert _job(db_session, waiting.id).status == "done"


def test_retry_refuses_job_whose_payload_was_cleared_but_skip_works(db_session: Session, failed_then_waiting) -> None:
    failed, waiting = failed_then_waiting
    _job(db_session, failed.id).payload = null()  # -393: 실패 30일 뒤 원문 사본이 비워진 상태
    db_session.commit()

    with pytest.raises(job_admin.JobReleaseError, match="다시 시도할 수 없습니다"):
        job_admin.retry_failed(db_session, failed.id, LATER)
    with pytest.raises(job_admin.JobReleaseError):
        job_admin.preview(db_session, failed.id, "retry")
    assert _job(db_session, failed.id).status == "failed"  # 바뀐 것이 없다

    assert job_admin.preview(db_session, failed.id, "skip")["has_payload"] is False
    job_admin.skip_failed(db_session, failed.id, LATER)
    assert _run_once(db_session, "아니오", now=LATER) == 1 and _job(db_session, waiting.id).status == "done"


def test_only_failed_jobs_can_be_changed(db_session: Session, failed_then_waiting) -> None:
    _, waiting = failed_then_waiting
    other = _queued(db_session, 201, user_id=USER_B)

    for action in (job_admin.retry_failed, job_admin.skip_failed):
        with pytest.raises(job_admin.JobReleaseError, match="failed가 아니라 queued"):
            action(db_session, waiting.id, LATER)
        with pytest.raises(job_admin.JobReleaseError, match="없습니다"):
            action(db_session, 10**12, LATER)
    assert _job(db_session, waiting.id).status == "queued" and _job(db_session, other.id).status == "queued"
    assert _job(db_session, waiting.id).result is None


def test_preview_changes_nothing_and_points_at_earlier_failed_job(db_session: Session, failed_then_waiting) -> None:
    failed, waiting = failed_then_waiting
    # 126도 failed라고 가정: 앞선 125를 먼저 풀어야 한다고 알려 준다.
    second = _job(db_session, waiting.id)
    second.status = "failed"
    db_session.commit()

    first_info = job_admin.preview(db_session, failed.id, "skip")
    second_info = job_admin.preview(db_session, waiting.id, "retry")

    assert first_info["earlier_failed"] is None and first_info["blocked"] == 1
    assert second_info["earlier_failed"] == failed.id
    assert _job(db_session, failed.id).status == "failed" and _job(db_session, failed.id).result.get("operator") is None


def test_cli_reports_refusal_with_exit_code_1(db_session: Session, failed_then_waiting, monkeypatch: pytest.MonkeyPatch, capsys) -> None:
    failed, waiting = failed_then_waiting

    class _Shared:  # 명령줄이 테스트 트랜잭션 안의 세션을 쓰게 한다
        def __init__(self, *_args, **_kwargs) -> None:
            pass

        def __enter__(self) -> Session:
            return db_session

        def __exit__(self, *exc) -> bool:
            return False

    monkeypatch.setattr(job_admin, "Session", _Shared)
    monkeypatch.setattr(job_admin, "get_engine", lambda: None)

    assert job_admin.main(["retry", str(waiting.id)]) == 1
    assert "바꾸지 않음" in capsys.readouterr().out
    assert job_admin.main(["skip", str(failed.id), "--dry-run"]) == 0
    assert "(바꾸지 않음)" in capsys.readouterr().out and _job(db_session, failed.id).status == "failed"
    assert job_admin.main(["skip", str(failed.id)]) == 0
    assert "건너뜀" in capsys.readouterr().out and _job(db_session, failed.id).status == "done"
    assert job_admin.main(["list"]) == 0
