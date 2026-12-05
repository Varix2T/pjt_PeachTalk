"""eval/worker_failure_check.py (S15P31C109-264) 단위 테스트. DB·워커 없이 판정(judge)과 표(render)만 확인한다."""

from __future__ import annotations

import importlib.util
import sys
from types import SimpleNamespace
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
_spec = importlib.util.spec_from_file_location("eval_worker_failure_check", ROOT / "eval" / "worker_failure_check.py")
wf = importlib.util.module_from_spec(_spec)
sys.modules[_spec.name] = wf
_spec.loader.exec_module(wf)

SETTINGS = SimpleNamespace(
    memory_worker_interval_seconds=2.0,
    memory_job_retry_base_seconds=30,
    memory_job_max_attempts=3,
    memory_job_lease_seconds=120,
    memory_job_registered_timeout_seconds=600,
)
T0 = "2026-11-09T07:00:"


def _at(mmss: str) -> str:  # "01:38" → 07:01:38+00:00
    return f"2026-11-09T07:{mmss}+00:00"


def _tr(t, case, status, attempts, at, *, next_retry_at=None, lease_until=None, error=None):
    return {"t": t, "case": case, "job_id": hash(case) % 1000, "status": status, "attempts": attempts, "at": _at(at),
            "next_retry_at": _at(next_retry_at) if next_retry_at else None,
            "lease_until": _at(lease_until) if lease_until else None, "error": error}


def _cases():
    return {
        "C-lease": {"job_id": 1, "expect": "done", "lease_until": _at("02:00")},
        "A-fail": {"job_id": 2, "expect": "failed"},
        "A-wait": {"job_id": 3, "expect": "queued"},
        "B-other": {"job_id": 4, "expect": "done"},
        "D-registered": {"job_id": 5, "expect": "done", "created_at": _at("00:00")},
    }


def _good_transitions():
    err = "MEMORY_EXTRACTION_UNAVAILABLE"
    return [
        _tr(0, "C-lease", "running", 1, "00:00", lease_until="02:00"),
        _tr(0, "A-fail", "queued", 0, "00:00"),
        _tr(0, "A-wait", "queued", 0, "00:00"),
        _tr(0, "B-other", "queued", 0, "00:00"),
        _tr(0, "D-registered", "registered", 0, "00:00"),
        _tr(2, "A-fail", "running", 1, "00:02", lease_until="02:02"),
        _tr(4, "A-fail", "retry", 1, "00:04", next_retry_at="00:34", error=err),
        _tr(4, "B-other", "done", 1, "00:04"),
        _tr(35, "A-fail", "running", 2, "00:35", lease_until="02:35", error=err),
        _tr(37, "A-fail", "retry", 2, "00:37", next_retry_at="01:37", error=err),
        _tr(121, "C-lease", "done", 2, "02:01"),  # queued는 순간이라 안 보이고 done(attempts 2)만 보인다
        _tr(139, "A-fail", "running", 3, "01:39", lease_until="03:39", error=err),
        _tr(141, "A-fail", "failed", 3, "01:41", error=err),
        _tr(601, "D-registered", "done", 1, "10:01"),
    ]


def _final(wait_status="queued", wait_attempts=0):
    return {3: {"status": wait_status, "attempts": wait_attempts}}


def test_all_rules_pass_on_expected_timeline():
    checks = wf.judge(_cases(), _good_transitions(), _final(), SETTINGS)
    assert len(checks) == 11
    assert all(c["ok"] for c in checks), [c for c in checks if not c["ok"]]
    text = wf.render(_cases(), _good_transitions(), checks, SETTINGS, fast=False)
    assert "통과 11/11" in text and "| 2 | A-fail | running | 1 |" in text


def test_wrong_retry_interval_and_claimed_wait_fail():
    transitions = _good_transitions()
    transitions[6] = _tr(4, "A-fail", "retry", 1, "00:04", next_retry_at="00:49", error="x")  # 45초: 30×1이 아니다
    checks = wf.judge(_cases(), transitions, _final("running", 1), SETTINGS)
    by_rule = {c["rule"]: c for c in checks}
    assert not by_rule["1. 1번째 실패 뒤 다음 시도까지 예약 간격"]["ok"]
    assert not by_rule["2. failed 뒤 같은 범위 다음 작업은 대기"]["ok"]
    assert "**불일치**" in wf.render(_cases(), transitions, checks, SETTINGS, fast=False)


def test_late_recovery_is_flagged():
    transitions = _good_transitions()
    transitions[10] = _tr(130, "C-lease", "done", 2, "02:10")  # lease 만료 뒤 10초: 주기 2초보다 늦다
    transitions[13] = _tr(620, "D-registered", "done", 1, "10:20")  # 620초: 600+슬랙 초과
    checks = wf.judge(_cases(), transitions, _final(), SETTINGS)
    by_rule = {c["rule"]: c for c in checks}
    assert not by_rule["3. 죽은 워커의 running 작업은 lease 만료 뒤 회수돼 다시 집힘"]["ok"]
    assert not by_rule["4. registered에 남은 작업은 registered_timeout 뒤 회수"]["ok"]


def test_skip_registered_has_fewer_checks():
    cases = _cases()
    cases.pop("D-registered")
    transitions = [t for t in _good_transitions() if t["case"] != "D-registered"]
    checks = wf.judge(cases, transitions, _final(), SETTINGS)
    assert len(checks) == 9


def test_rule_skip_text_and_fail_text_choose_the_right_stage():
    from app.memory.extraction import rule_skips

    assert rule_skips(wf.SKIP_TEXT) is True  # LLM 없이 done
    assert rule_skips(wf.FAIL_TEXT) is False  # 게이트까지 가서 연결 거부로 실패
