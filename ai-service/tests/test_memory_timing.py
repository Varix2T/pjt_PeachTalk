"""답변 전 기억 구간 시간 기록(S15P31C109-238): timing.measure, register_job·get_context 연결, 집계 스크립트."""

from __future__ import annotations

import importlib.util
import json
import sys
from datetime import date, datetime, time, timedelta, timezone
from pathlib import Path

import pytest
from sqlalchemy.orm import Session

from app.core.config import get_settings
from app.memory import jobs, timing
from app.memory.context import get_context
from app.memory.schemas import ContextRequest, ExtractionInput, SourceMessage
from tests.test_memory_context import _create, _eleven_embedded, _request
from tests.test_memory_embedding import CHAR_1, USER_A, FailingEmbedder, FakeEmbedder

ROOT = Path(__file__).resolve().parents[1]
_spec = importlib.util.spec_from_file_location("eval_memory_timing_report", ROOT / "eval" / "memory_timing_report.py")
report = importlib.util.module_from_spec(_spec)
sys.modules[_spec.name] = report
_spec.loader.exec_module(report)

KST = timezone(timedelta(hours=9))
NOW = datetime(2026, 10, 17, 19, 0, tzinfo=KST)


@pytest.fixture
def timing_file(tmp_path: Path, monkeypatch: pytest.MonkeyPatch) -> Path:
    path = tmp_path / "timing.jsonl"
    monkeypatch.setattr(get_settings(), "memory_timing_file", str(path))
    return path


def _lines(path: Path) -> list[dict]:
    return [json.loads(line) for line in path.read_text(encoding="utf-8").splitlines() if line.strip()]


# ---- measure ------------------------------------------------------------------


def test_measure_writes_one_line_with_fields_and_ms(timing_file: Path) -> None:
    with timing.measure("context", user_id=1, character_id=2) as rec:
        rec["path"] = "shortcut"
    (line,) = _lines(timing_file)
    assert line["stage"] == "context" and line["user_id"] == 1 and line["path"] == "shortcut"
    assert line["ok"] is True and isinstance(line["ms"], int) and line["ms"] >= 0 and "at" in line


def test_measure_records_failure_and_reraises(timing_file: Path) -> None:
    with pytest.raises(RuntimeError):
        with timing.measure("register", user_id=1, character_id=2, message_id=5):
            raise RuntimeError("DB down")
    (line,) = _lines(timing_file)
    assert line["ok"] is False and line["error"].startswith("RuntimeError: DB down") and line["message_id"] == 5


def test_measure_without_file_setting_only_logs(tmp_path: Path, monkeypatch: pytest.MonkeyPatch, caplog: pytest.LogCaptureFixture) -> None:
    monkeypatch.setattr(get_settings(), "memory_timing_file", None)
    with caplog.at_level("INFO", logger="app.memory.timing"):
        with timing.measure("context", user_id=1, character_id=2):
            pass
    assert any("memory.timing stage=context" in m for m in caplog.messages)
    assert list(tmp_path.iterdir()) == []


def test_measure_never_breaks_caller_when_file_unwritable(tmp_path: Path, monkeypatch: pytest.MonkeyPatch) -> None:
    monkeypatch.setattr(get_settings(), "memory_timing_file", str(tmp_path / "no-such-dir" / "t.jsonl"))
    with timing.measure("context", user_id=1, character_id=2):
        pass  # 쓰기 실패는 경고만. 예외 없음


def test_measure_rejects_unknown_stage() -> None:
    with pytest.raises(ValueError):
        with timing.measure("gate"):
            pass


# ---- register_job·get_context 연결 (DB) -------------------------------------------


def _given(message_id: int) -> ExtractionInput:
    return ExtractionInput(user_id=USER_A, character_id=CHAR_1,
                           message=SourceMessage(message_id=message_id, text="면접 있어", at=NOW))


def test_register_job_records_time_and_duplicate_flag(db_session: Session, timing_file: Path) -> None:
    first = jobs.register_job(db_session, _given(101))
    second = jobs.register_job(db_session, _given(101))
    assert first.id == second.id
    a, b = _lines(timing_file)
    assert a["stage"] == "register" and a["message_id"] == 101 and a["existing"] is False
    assert b["existing"] is True and b["ok"] is True


def test_get_context_shortcut_and_proactive_paths(db_session: Session, timing_file: Path) -> None:
    get_context(db_session, _request("면접 언제지?"), NOW, embedder=None)
    _create(db_session, "판교에서 근무함")
    get_context(db_session, _request("어디서 일해?"), NOW, embedder=None)
    get_context(db_session, _request(None), NOW, embedder=None)
    empty, one, proactive = _lines(timing_file)
    assert (empty["path"], empty["status"], empty["facts"]) == ("shortcut", "empty", 0)
    assert (one["path"], one["status"], one["facts"]) == ("shortcut", "ok", 1)
    assert proactive["path"] == "proactive"


def test_get_context_semantic_and_fallback_paths(db_session: Session, timing_file: Path, monkeypatch: pytest.MonkeyPatch) -> None:
    _eleven_embedded(db_session)
    monkeypatch.setattr(get_settings(), "memory_search_max_distance", 2.0)
    get_context(db_session, _request("매운 음식 먹어도 될까?"), NOW, FakeEmbedder())
    get_context(db_session, _request("매운 음식 먹어도 될까?"), NOW, FailingEmbedder())
    get_context(db_session, _request("뭐 하지?"), NOW, embedder=None)  # 임베딩 설정 없음 → 의미 검색 불가
    semantic, failing, none = _lines(timing_file)
    assert semantic["path"] == "semantic" and semantic["status"] == "ok"
    assert failing["path"] == "fallback" and failing["ok"] is True  # 내려가도 조회는 성공
    assert none["path"] == "fallback"


def test_get_context_db_error_is_recorded_as_failure(timing_file: Path) -> None:
    from sqlalchemy import create_engine

    engine = create_engine("postgresql+psycopg://nobody:nothing@127.0.0.1:1/none", connect_args={"connect_timeout": 1})
    with Session(engine) as session:
        result = get_context(session, _request("면접?"), NOW, embedder=None)
    assert result.status == "unavailable"
    (line,) = _lines(timing_file)
    assert line["ok"] is False and line["status"] == "unavailable" and line["error"]


# ---- 집계 스크립트 -----------------------------------------------------------------


def _rec(stage: str, ms: int, *, path: str | None = None, ok: bool = True, at: str | None = None, **more) -> dict:
    rec = {"stage": stage, "ms": ms, "ok": ok, "user_id": 1, "character_id": 1, "at": at or "2026-11-02T01:00:00.000+00:00"}
    if path:
        rec["path"] = path
    rec.update(more)
    return rec


def test_percentile_nearest_rank_small_samples() -> None:
    assert report.percentile_nearest_rank([5], 0.95) == 5
    assert report.percentile_nearest_rank(list(range(1, 21)), 0.95) == 19  # ceil(0.95*20)=19번째
    assert report.percentile_nearest_rank([3, 1, 2], 0.5) == 2


def test_summarize_groups_by_stage_and_path_and_counts_failures() -> None:
    records = [_rec("context", 10, path="shortcut"), _rec("context", 30, path="shortcut"), _rec("context", 50_000, path="shortcut", ok=False),
               _rec("context", 400, path="semantic"), _rec("register", 5), _rec("register", 7)]
    rows = {(r["stage"], r["path"]): r for r in report.summarize(records, over_ms=30_000)}
    shortcut = rows[("context", "shortcut")]
    assert (shortcut["count"], shortcut["median_ms"], shortcut["p95_ms"], shortcut["max_ms"]) == (3, 30, 50_000, 50_000)
    assert (shortcut["failed"], shortcut["over"]) == (1, 1)  # 실패도 분모에 들어간다
    assert rows[("register", "-")]["count"] == 2 and rows[("context", "semantic")]["median_ms"] == 400


def test_join_with_replay_links_register_by_message_and_nearest_context() -> None:
    t0 = datetime(2026, 11, 2, 1, 0, tzinfo=timezone.utc)
    iso = lambda s: (t0 + timedelta(seconds=s)).isoformat(timespec="milliseconds")  # noqa: E731
    records = [
        _rec("register", 5, message_id=10, at=iso(0)), _rec("context", 20, path="shortcut", at=iso(0.1)),
        _rec("register", 6, message_id=12, at=iso(5)), _rec("context", 300, path="semantic", at=iso(5.2)),
        _rec("context", 999, path="shortcut", at=iso(100)),  # 창 밖. 어느 턴에도 안 붙는다
    ]
    replay = {"turns": [
        {"turn": 1, "ref": "m101", "spring": {"ok": True, "user_message_id": 10, "elapsed_ms": 100}},
        {"turn": 2, "ref": None, "spring": {"ok": False}},
        {"turn": 3, "ref": "m125", "spring": {"ok": True, "user_message_id": 12, "elapsed_ms": 1000}},
        {"turn": 4, "ref": None, "spring": {"ok": True, "user_message_id": 14, "elapsed_ms": 50}},
    ]}
    rows = report.join_with_replay(records, replay)
    assert [r["turn"] for r in rows] == [1, 3, 4]
    assert (rows[0]["register_ms"], rows[0]["context_ms"], rows[0]["memory_ms"], rows[0]["memory_share"]) == (5, 20, 25, 0.25)
    assert (rows[1]["context_ms"], rows[1]["context_path"], rows[1]["memory_share"]) == (300, "semantic", 0.306)
    assert rows[2]["register_ms"] is None and rows[2]["memory_ms"] is None  # fake 경로처럼 기록 없음


def test_build_report_renders_tables_and_caveat(tmp_path: Path) -> None:
    records = [_rec("context", 10, path="shortcut"), _rec("register", 5, message_id=10)]
    replay = {"scenario": "DEV-02", "ai_client_mode": "fake", "turns": [{"turn": 1, "ref": "m101", "spring": {"ok": True, "user_message_id": 10, "elapsed_ms": 80}}]}
    text = report.build_report(records, 30_000, replay, "t.jsonl", note="샘플")
    assert "| context | shortcut | 1 |" in text and "| register | - | 1 |" in text
    assert "관측된 값" in text and "추정이다" in text and "**주의: 샘플**" in text
    assert "| 1 | m101 | 10 | 80ms | 5ms | 10ms(shortcut) | 15ms | 19% |" in text
    none_text = report.render_join([{"turn": 2, "ref": None, "message_id": 4, "spring_ms": 37, "register_ms": None,
                                     "context_ms": None, "context_path": None, "memory_ms": None, "memory_share": None}])
    assert "| 2 |  | 4 | 37ms | - | - | - | - |" in none_text  # 값 없음은 '-'로, 'ms' 안 붙임


def test_read_records_skips_broken_lines(tmp_path: Path) -> None:
    path = tmp_path / "t.jsonl"
    path.write_text('{"stage":"register","ms":1}\nnot json\n\n{"stage":"context","ms":2}\n', encoding="utf-8")
    assert [r["stage"] for r in timing.read_records(path)] == ["register", "context"]
