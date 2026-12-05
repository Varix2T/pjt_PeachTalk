"""기억 작업 테이블·워커 테스트 (S15P31C109-229). 실제 개발 DB를 쓰고 끝나면 되돌린다. LLM은 가짜.

완료 기준: 같은 메시지 두 번 등록 → 작업 하나. 125·126이 순서대로 → 21일 15:00. LLM 실패 3회 → failed, 뒤 작업 대기,
next_retry_at 없이 연달아 실패하지 않음. lease 만료 뒤 다른 워커가 이어서 done. done의 payload NULL. registered → queued 회수.
"""

import asyncio
from datetime import date, datetime, time, timedelta, timezone

import pytest
from sqlalchemy import select
from sqlalchemy.orm import Session

from app.core.config import get_settings
from app.memory import jobs, service
from app.memory.llm import MemoryLlmError
from app.memory.models import MemoryJob
from app.memory.schemas import ExtractionInput, SourceMessage
from tests.test_memory_extraction import FakeLlm
from tests.test_memory_extraction_flow import _llm_json, _raw

KST = timezone(timedelta(hours=9))
NOW = datetime(2026, 10, 15, 21, 0, tzinfo=KST)
USER_A = 990_001
USER_B = 990_002
CHAR_1 = 990_101


def _given(message_id: int, text: str = "면접 있어", user_id: int = USER_A) -> ExtractionInput:
    return ExtractionInput(
        user_id=user_id, character_id=CHAR_1,
        message=SourceMessage(message_id=message_id, text=text, at=NOW + timedelta(minutes=message_id)),
    )


def _queued(session: Session, message_id: int, text: str = "면접 있어", user_id: int = USER_A) -> MemoryJob:
    job = jobs.register_job(session, _given(message_id, text, user_id))
    assert jobs.mark_queued(session, job.id)
    return job


def _job(session: Session, job_id: int) -> MemoryJob:
    session.expire_all()
    return session.get(MemoryJob, job_id)


def _run_once(session: Session, gate: str | MemoryLlmError, extract_json: str | None = None, now: datetime = NOW) -> int:
    extract_llm = FakeLlm(extract_json) if extract_json is not None else FakeLlm()
    return asyncio.run(
        jobs.run_once(session.connection(), gate_llm=FakeLlm(gate), extract_llm=extract_llm, embedder=None, now=now)
    )


# --- 등록·전환·조회 ---------------------------------------------------------------------------


def test_register_same_message_twice_keeps_one_job(db_session: Session) -> None:
    first = jobs.register_job(db_session, _given(101), request_id="req-1")
    second = jobs.register_job(db_session, _given(101), request_id="req-1-retry")

    assert first.id == second.id and second.request_id == "req-1"
    assert first.status == "registered" and first.payload["message"]["message_id"] == 101
    assert db_session.scalar(select(MemoryJob).where(MemoryJob.source_message_id == 101)).attempts == 0


def test_mark_queued_only_from_registered(db_session: Session) -> None:
    job = jobs.register_job(db_session, _given(101))

    assert jobs.mark_queued(db_session, job.id) is True
    assert _job(db_session, job.id).status == "queued"
    assert jobs.mark_queued(db_session, job.id) is False  # 이미 queued
    assert jobs.mark_queued(db_session, 10**9) is False  # 없는 작업


def test_has_unfinished_jobs_counts_everything_but_done(db_session: Session) -> None:
    assert jobs.has_unfinished_jobs(db_session, USER_A, CHAR_1) is False
    job = _queued(db_session, 101)
    assert jobs.has_unfinished_jobs(db_session, USER_A, CHAR_1) is True
    assert jobs.has_unfinished_jobs(db_session, USER_B, CHAR_1) is False

    _run_once(db_session, "아니오")

    assert _job(db_session, job.id).status == "done"
    assert jobs.has_unfinished_jobs(db_session, USER_A, CHAR_1) is False


# --- 집기 ----------------------------------------------------------------------------------------


def test_claim_takes_oldest_message_per_scope_and_waits_for_earlier_ones(db_session: Session) -> None:
    later = _queued(db_session, 126)
    earlier = _queued(db_session, 125)
    other = _queued(db_session, 130, user_id=USER_B)

    first = jobs.claim_next(db_session, NOW)
    second = jobs.claim_next(db_session, NOW)
    third = jobs.claim_next(db_session, NOW)

    assert first.id == earlier.id and first.status == "running" and first.attempts == 1
    assert first.lease_until == NOW + timedelta(seconds=get_settings().memory_job_lease_seconds)
    assert second.id == other.id  # 다른 범위는 막히지 않는다
    assert third is None  # 126은 125가 running이라 기다린다
    assert _job(db_session, later.id).status == "queued"


def test_claim_skips_retry_until_its_time_and_registered_blocks_later_messages(db_session: Session) -> None:
    waiting = _queued(db_session, 125)
    waiting.status, waiting.next_retry_at = "retry", NOW + timedelta(seconds=30)
    db_session.commit()
    registered_only = jobs.register_job(db_session, _given(126))  # queued 전환 전
    _queued(db_session, 127)

    assert jobs.claim_next(db_session, NOW) is None  # 125는 아직, 126은 registered, 127은 앞이 미완료
    claimed = jobs.claim_next(db_session, NOW + timedelta(seconds=30))
    assert claimed.id == waiting.id and claimed.next_retry_at is None
    assert _job(db_session, registered_only.id).status == "registered"


def test_failed_job_blocks_later_messages_in_the_same_scope(db_session: Session) -> None:
    failed = _queued(db_session, 125)
    failed.status = "failed"
    db_session.commit()
    _queued(db_session, 126)

    assert jobs.claim_next(db_session, NOW) is None


# --- 처리·실패 기록·회수 ------------------------------------------------------------------------------


def test_run_once_processes_job_applies_memories_and_clears_payload(db_session: Session) -> None:
    job = _queued(db_session, 101, "10월 19일 오후 2시에 피치회사 면접이 있어")
    extract_json = _llm_json([
        _raw(kind="schedule", content="사용자는 10월 19일 오후 2시에 피치회사 면접이 있음", event_key="interview", event_date="2026-10-19", event_time="14:00"),
    ])

    processed = _run_once(db_session, "예", extract_json)

    assert processed == 1
    done = _job(db_session, job.id)
    assert done.status == "done" and done.payload is None and done.lease_until is None and done.attempts == 1
    # DB에서도 진짜 NULL이어야 한다. JSON null이면 `payload IS NULL` 조회에 안 잡힌다(-393).
    assert db_session.scalar(select(MemoryJob.id).where(MemoryJob.id == done.id, MemoryJob.payload.is_(None))) == done.id
    assert done.result["stage"] == "extract" and done.result["applied"][0].startswith("create -> event")
    assert [u["stage"] for u in done.result["usage"]] == ["gate", "extract"]
    facts = service.list_active_events(db_session, USER_A, CHAR_1).facts
    assert [(f.event_date, f.event_time) for f in facts] == [(date(2026, 10, 19), time(14, 0))]


def test_two_corrections_in_order_give_21st_15_00(db_session: Session) -> None:
    interview = service.create_event(db_session, __import__("app.memory.schemas", fromlist=["MemoryEventCreate"]).MemoryEventCreate(
        user_id=USER_A, character_id=CHAR_1, source_message_id=101, kind="schedule", event_key="interview",
        content="사용자는 10월 19일 오후 2시에 피치회사 면접이 있음", event_date=date(2026, 10, 19), event_time=time(14, 0),
    )).event_id
    _queued(db_session, 125, "그 면접 21일로 바뀌었어")
    _queued(db_session, 126, "시간은 3시로")
    date_fix = _llm_json([_raw(action="correct", kind="schedule", content="사용자는 10월 21일 오후 2시에 피치회사 면접이 있음", target_event_id=interview, changed_fields=["event_date"], event_date="2026-10-21")])
    time_fix = _llm_json([_raw(action="correct", kind="schedule", content="사용자는 10월 21일 오후 3시에 피치회사 면접이 있음", target_event_id=interview, changed_fields=["event_time"], event_time="15:00")])

    # 한 번의 run_once는 125를 처리하고, 같은 범위라 126은 125가 done이 된 뒤 같은 루프에서 이어서 집는다.
    extract_llm = FakeLlm(date_fix, time_fix)
    processed = asyncio.run(jobs.run_once(db_session.connection(), gate_llm=FakeLlm("예", "예"), extract_llm=extract_llm, embedder=None, now=NOW))

    assert processed == 2
    fact = service.list_active_events(db_session, USER_A, CHAR_1).facts[0]
    assert (fact.version, fact.event_date, fact.event_time) == (3, date(2026, 10, 21), time(15, 0))


def test_llm_failure_retries_with_backoff_then_fails_and_blocks_later_jobs(db_session: Session, monkeypatch: pytest.MonkeyPatch) -> None:
    monkeypatch.setattr(get_settings(), "memory_job_retry_base_seconds", 30)
    monkeypatch.setattr(get_settings(), "memory_job_max_attempts", 3)
    job = _queued(db_session, 125, "그 면접 21일로 바뀌었어")
    later = _queued(db_session, 126)
    boom = MemoryLlmError("timeout", elapsed_ms=25_000, model="gate")

    assert _run_once(db_session, boom, now=NOW) == 1
    after_first = _job(db_session, job.id)
    assert (after_first.status, after_first.attempts) == ("retry", 1)
    assert after_first.next_retry_at == NOW + timedelta(seconds=30)
    assert after_first.payload is not None and after_first.result["error"] == "MEMORY_EXTRACTION_UNAVAILABLE"

    # 대기 시간 전에는 다시 집지 않는다(연달아 세 번 실패시키지 않음). 126도 앞이 미완료라 대기.
    assert _run_once(db_session, boom, now=NOW + timedelta(seconds=10)) == 0

    assert _run_once(db_session, boom, now=NOW + timedelta(seconds=30)) == 1
    assert _job(db_session, job.id).status == "retry" and _job(db_session, job.id).next_retry_at == NOW + timedelta(seconds=90)
    assert _run_once(db_session, boom, now=NOW + timedelta(seconds=90)) == 1
    final = _job(db_session, job.id)
    assert (final.status, final.attempts, final.next_retry_at) == ("failed", 3, None)
    assert _job(db_session, later.id).status == "queued"
    assert _run_once(db_session, "아니오", now=NOW + timedelta(hours=1)) == 0  # failed 뒤 126은 계속 대기
    assert jobs.has_unfinished_jobs(db_session, USER_A, CHAR_1) is True


def test_failed_apply_rolls_back_memory_changes_and_records_retry(db_session: Session) -> None:
    # 추출은 성공했는데 적용 단계에서 예상 못 한 오류 → 사건 변경이 전부 되돌아가고 작업은 retry.
    job = _queued(db_session, 101)
    extract_json = _llm_json([_raw(), _raw(content="사용자는 고양이를 키움", event_key="pet")])
    original = jobs.apply_candidate

    calls = {"n": 0}

    def flaky(*args, **kwargs):
        calls["n"] += 1
        if calls["n"] == 2:
            raise RuntimeError("disk full")
        return original(*args, **kwargs)

    import app.memory.jobs as jobs_module

    jobs_module.apply_candidate = flaky
    try:
        _run_once(db_session, "예", extract_json)
    finally:
        jobs_module.apply_candidate = original

    assert service.list_active_events(db_session, USER_A, CHAR_1).facts == []  # 첫 후보 저장도 되돌아갔다
    after = _job(db_session, job.id)
    assert after.status == "retry" and after.result["error"] == "unexpected:RuntimeError" and after.payload is not None


def test_expired_lease_is_recovered_and_finished_by_the_next_run(db_session: Session) -> None:
    job = _queued(db_session, 101)
    running = jobs.claim_next(db_session, NOW)  # 워커 1이 집고 죽었다고 가정
    assert running.id == job.id

    assert _run_once(db_session, "아니오", now=NOW + timedelta(seconds=10)) == 0  # lease 안: 건드리지 않는다
    later = NOW + timedelta(seconds=get_settings().memory_job_lease_seconds + 1)
    assert _run_once(db_session, "아니오", now=later) == 1

    done = _job(db_session, job.id)
    assert done.status == "done" and done.attempts == 2  # 회수 뒤 다시 집어 시도 2


def test_registered_job_left_behind_is_requeued_after_timeout(db_session: Session, monkeypatch: pytest.MonkeyPatch) -> None:
    monkeypatch.setattr(get_settings(), "memory_job_registered_timeout_seconds", 60)
    stuck = jobs.register_job(db_session, _given(101))
    fresh = jobs.register_job(db_session, _given(102))
    stuck.created_at = NOW - timedelta(seconds=61)
    fresh.created_at = NOW - timedelta(seconds=10)
    db_session.commit()

    counts = jobs.recover_stale(db_session, NOW)

    assert counts == {"registered": 1, "running": 0}
    assert _job(db_session, stuck.id).status == "queued" and _job(db_session, fresh.id).status == "registered"


def test_registered_timeout_default_sits_between_chat_limit_and_delay_budget() -> None:
    # -356: 답변이 아직 만들어지는 중에 회수하면 안 되고(/chat 전체 제한 25초), 20턴이 지나가기 전에는 회수해야 한다(240초).
    from app.core.config import Settings
    from app.persona.runtime import PersonaRuntime

    default = Settings.model_fields["memory_job_registered_timeout_seconds"].default
    chat_limit = PersonaRuntime.model_fields["chat_timeout_seconds"].default

    assert default == 60
    assert chat_limit * 2 <= default < 240


def test_failed_reply_job_frees_later_jobs_after_timeout(db_session: Session, monkeypatch: pytest.MonkeyPatch) -> None:
    # -356: 답변 생성이 실패하면 그 작업은 registered에 남는다. 회수 전에는 같은 대화의 뒤 작업도 못 집고, 회수 뒤에는 순서대로 풀린다.
    monkeypatch.setattr(get_settings(), "memory_job_registered_timeout_seconds", 60)
    stuck = jobs.register_job(db_session, _given(101))  # 답변 실패: queued 전환 없음
    later = jobs.register_job(db_session, _given(102))
    jobs.mark_queued(db_session, later.id)  # 다음 메시지는 답변이 나가 queued
    stuck.created_at = NOW - timedelta(seconds=50)
    db_session.commit()

    # 50초: 아직 회수 전이라 앞 작업이 막고 있어 뒤 작업도 못 집는다
    assert jobs.recover_stale(db_session, NOW) == {"registered": 0, "running": 0}
    assert jobs.claim_next(db_session, NOW) is None

    after = NOW + timedelta(seconds=11)  # 61초: 회수되어 앞 작업부터 집힌다
    assert jobs.recover_stale(db_session, after) == {"registered": 1, "running": 0}
    first = jobs.claim_next(db_session, after)
    assert first is not None and first.id == stuck.id
    assert _job(db_session, later.id).status == "queued"  # 뒤 작업은 앞 작업이 끝날 때까지 그대로


def test_already_processed_message_is_closed_without_extraction(db_session: Session) -> None:
    _queued(db_session, 101)
    assert _run_once(db_session, "예", _llm_json([_raw()])) == 1
    # 같은 메시지의 작업이 (제약을 우회해) 다시 들어왔다고 가정: 상태만 되돌린다
    job = db_session.scalar(select(MemoryJob).where(MemoryJob.source_message_id == 101))
    job.status, job.payload = "queued", _given(101).model_dump(mode="json")
    db_session.commit()
    gate = FakeLlm("예")

    asyncio.run(jobs.run_once(db_session.connection(), gate_llm=gate, extract_llm=FakeLlm(), embedder=None, now=NOW))

    assert _job(db_session, job.id).status == "done" and _job(db_session, job.id).result["skipped"] == "already_processed"
    assert gate.calls == []  # LLM을 부르지 않았다
    assert len(service.list_active_events(db_session, USER_A, CHAR_1).facts) == 1
