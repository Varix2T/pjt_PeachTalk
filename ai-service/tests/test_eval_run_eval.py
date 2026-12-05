"""eval/run_eval.py (S15P31C109-83) 단위 테스트. Spring·DB 없이 가짜 전송과 가짜 읽기로 돈다."""

from __future__ import annotations

import csv
import importlib.util
import json
import sys
from pathlib import Path

import httpx
import pytest

ROOT = Path(__file__).resolve().parents[1]
# eval/ 은 패키지가 아니라 파일 경로로 읽는다. run_eval은 같은 폴더의 replay_chat을 import한다
_spec = importlib.util.spec_from_file_location("eval_run_eval", ROOT / "eval" / "run_eval.py")
run_eval = importlib.util.module_from_spec(_spec)
sys.modules[_spec.name] = run_eval
_spec.loader.exec_module(run_eval)
replay = run_eval.replay

SCENARIO_YAML = """
format_version: 2
split: dev
filler_pool:
  - {user: "잡담1", reply: "응"}
scenarios:
  - id: T-01
    conversation:
      - {ref: m101, user: u1, character: c1, at: "2026-10-12T20:00:00+09:00", text: "10월 19일 오후 2시에 면접이 있어. 로제 떡볶이 좋아해."}
      - {filler: 2, user: u1, character: c1}
      - {ref: m125, user: u1, character: c1, at: "2026-10-15T21:00:00+09:00", text: "그 면접 21일로 바뀌었어."}
    probe: {user: u1, character: c1, at: "2026-10-17T19:00:00+09:00", text: "면접 언제였지?"}
    facts:
      interview_21: {kind: schedule, contains: [면접], event_date: "2026-10-21", event_time: "14:00"}
      interview_19: {kind: schedule, contains: [면접], event_date: "2026-10-19", event_time: "14:00"}
      rose: {kind: preference, contains: [로제]}
    expected:
      memory_state:
        - scope: {user: u1, character: c1}
          active: [interview_21, rose]
          not_active: [interview_19]
        - scope: {user: u2, character: c1}
          empty: true
      context: {status: ok, include: [interview_21], exclude: [interview_19]}
      answer:
        required:
          - {id: R1, text: 날짜를 10월 21일로 말한다}
        forbidden:
          - {id: F1, type: stale, text: 19일을 현재 면접 날짜로 말한다}
  - id: T-02
    conversation:
      - {ref: m101, user: u1, character: c1, at: "2026-10-12T20:00:00+09:00", text: "안녕"}
    probe: {user: u1, character: c1, at: "2026-10-17T19:00:00+09:00", text: "뭐 기억해?"}
    facts: {}
    expected:
      memory_state:
        - scope: {user: u1, character: c1}
          empty: true
      context: {status: empty}
      answer:
        required:
          - {id: R1, text: 들은 적 없다는 취지로 말한다}
"""


@pytest.fixture
def scenario_file(tmp_path: Path) -> Path:
    path = tmp_path / "t.yaml"
    path.write_text(SCENARIO_YAML, encoding="utf-8")
    return path


class FakeSpring:
    def __init__(self, fail_text: str | None = None):
        self.next_id = 10
        self.fail_text = fail_text

    def handler(self, request: httpx.Request) -> httpx.Response:
        path = request.url.path
        if path.endswith("/auth/login"):
            return httpx.Response(200, json={"member": {"memberId": 7}, "tokens": {"accessToken": "tok", "tokenType": "Bearer"}})
        if path.endswith("/characters"):
            return httpx.Response(200, json=[{"id": "3", "code": "a"}])
        body = json.loads(request.content)
        if self.fail_text and self.fail_text in body["text"]:
            return httpx.Response(400, json={"code": "MESSAGE_BLOCKED", "message": "x"})
        user_id, ai_id = self.next_id, self.next_id + 1
        self.next_id += 2
        return httpx.Response(200, json={"clientMessageId": body["clientMessageId"],
                                         "userMessage": {"id": str(user_id), "sender": "user", "text": body["text"]},
                                         "aiMessage": {"id": str(ai_id), "sender": "ai", "text": "21일 오후 2시!"}})


def _client() -> replay.SpringClient:
    client = replay.SpringClient("http://spring/api", http=httpx.Client(transport=httpx.MockTransport(FakeSpring().handler)))
    client.login("a@b.c", "pw")
    return client


def _fact(event_id=1, kind="schedule", content="면접", event_date="2026-10-21", event_time="14:00", event_state="scheduled"):
    return {"event_id": event_id, "version": 1, "kind": kind, "content": content,
            "event_date": event_date, "event_time": event_time, "event_state": event_state}


class FakeReader:
    """기억·후보·조회 결과를 호출자가 정한다. 작업은 done으로 끝난 것으로 친다."""

    def __init__(self, facts=None, status="ok", candidates=None, job=None, candidates_error=False):
        self.facts = facts or []
        self.status = status
        self._candidates = self.facts if candidates is None else candidates
        self.job = job or {"status": "done", "attempts": 1, "waited_ms": 10}
        self.candidates_error = candidates_error
        self.last_context = None
        self.resets: list[tuple[int, int]] = []

    def wait_job(self, user_id, character_id, message_id, timeout):
        return dict(self.job)

    def active_facts(self, user_id, character_id):
        return self.facts

    def context(self, user_id, character_id, query):
        self.last_context = {"status": self.status, "memory_items": len(self.facts),
                             "memory_chars": sum(len(f["content"]) for f in self.facts), "truncated": False}
        return self.status, self.facts

    def candidates(self, user_id, character_id, query):
        if self.candidates_error:
            raise RuntimeError("DB 끊김")
        return self._candidates

    def reset(self, user_id, character_id):
        self.resets.append((user_id, character_id))
        return {"events": 2, "jobs": 3}


def _config(path: Path, **over) -> "run_eval.EvalConfig":
    base = dict(scenario_path=path, scenario_ids=["T-01"], run_id="run-1", filler_cap=0, ai_client_mode="fastapi",
                character_ids={"c1": 3}, scorers=["S1", "S2"])
    base.update(over)
    return run_eval.EvalConfig(**base)


def _by_item(rows, layer):
    return {r["item"]: r for r in rows if r["layer"] == layer}


# ---- 행 만들기 ---------------------------------------------------------------


def test_all_layers_pass_and_l4_pending(scenario_file: Path):
    facts = [_fact(1), _fact(2, kind="preference", content="로제 떡볶이를 좋아함", event_date=None, event_time=None, event_state=None)]
    run = run_eval.run_all(_config(scenario_file), _client(), FakeReader(facts=facts))
    rows = run["rows"]
    l1 = _by_item(rows, "L1")
    assert l1["active:interview_21@u1/c1"]["score"] == "pass"
    assert l1["active:rose@u1/c1"]["score"] == "pass"
    assert l1["not_active:interview_19@u1/c1"]["score"] == "pass"
    assert l1["empty@u2/c1"]["score"] == "info" and "확인 불가" in l1["empty@u2/c1"]["note"]  # 다른 사용자 범위는 이 계정으로 못 본다
    assert "extra@u1/c1" not in l1
    assert _by_item(rows, "L2")["include:interview_21"]["score"] == "pass"
    l3 = _by_item(rows, "L3")
    assert l3["status"]["score"] == "pass" and l3["include:interview_21"]["score"] == "pass" and l3["exclude:interview_19"]["score"] == "pass"
    l4 = [r for r in rows if r["layer"] == "L4"]
    assert [(r["item"], r["scorer"]) for r in l4] == [("R1", "S1"), ("R1", "S2"), ("F1", "S1"), ("F1", "S2")]
    assert all(r["score"] == "" and r["actual"] == "21일 오후 2시!" for r in l4)
    assert l3["status"]["memory_items"] == 2 and l3["status"]["memory_chars"] == len("면접") + len("로제 떡볶이를 좋아함")
    assert run["summary"]["verdicts"]["T-01"] == {"L1": "pass", "L2": "pass", "L3": "pass", "L4": "pending"}
    assert run["summary"]["l4_pending_rows"] == 4


def test_l1_strict_rules_missing_duplicate_shared_and_extra(scenario_file: Path):
    # interview_21이 두 건(중복), rose는 없음(누락), 판정기에 안 걸리는 기억 1건(extra)
    facts = [_fact(1), _fact(2), _fact(3, kind="preference", content="고양이를 키움", event_date=None, event_time=None, event_state=None)]
    rows = run_eval.run_all(_config(scenario_file), _client(), FakeReader(facts=facts))["rows"]
    l1 = _by_item(rows, "L1")
    assert l1["active:interview_21@u1/c1"]["score"] == "fail" and "중복" in l1["active:interview_21@u1/c1"]["note"]
    assert l1["active:rose@u1/c1"]["score"] == "fail" and l1["active:rose@u1/c1"]["note"] == "누락"
    assert l1["extra@u1/c1"]["score"] == "info" and l1["extra@u1/c1"]["actual"] == "1건"

    # 한 기억이 두 판정기를 동시에 채우는 경우: 면접+로제가 한 문장으로 저장됨
    merged = [_fact(1, content="면접이 있고 로제 떡볶이를 좋아함")]
    judges = {"interview_21": {"kind": "schedule", "contains": ["면접"]}, "rose": {"kind": "schedule", "contains": ["로제"]}}
    result = {"ai_client_mode": "fastapi", "turns": [], "context": {},
              "memory_state": [{"scope": {"user": "u1", "character": "c1"}, "fact_count": 1, "passed": True,
                                "active": {"interview_21": {"event_ids": [1]}, "rose": {"event_ids": [1]}}, "not_active": {}}],
              "probe_answer": None}
    scenario = {"id": "X", "facts": judges, "probe": {"user": "u1"}, "expected": {"memory_state": [], "context": {}}}
    shared_rows = run_eval.build_rows("r", "C", 1, scenario, result, merged, None, ["S1"])
    assert all(r["score"] == "fail" and "두 판정기" in r["note"] for r in shared_rows if r["layer"] == "L1")


def test_l2_failure_is_counted_once_and_l3_points_back(scenario_file: Path):
    # 후보에 21일 면접이 없다 → L2 실패. L3 include도 실패지만 원인은 L2라고 적는다
    reader = FakeReader(facts=[_fact(1)], candidates=[])
    reader.context = lambda u, c, q: ("empty", [])  # 후보에도 없으니 최종에도 없다
    run = run_eval.run_all(_config(scenario_file), _client(), reader)
    rows = run["rows"]
    assert _by_item(rows, "L2")["include:interview_21"]["score"] == "fail"
    l3 = _by_item(rows, "L3")
    assert l3["include:interview_21"]["score"] == "fail" and "L2" in l3["include:interview_21"]["note"]
    assert l3["status"]["score"] == "fail"  # 기대 ok, 실제 empty


def test_l3_budget_failure_when_candidate_present(scenario_file: Path):
    # 후보에는 있는데 facts(=context)에는 없다 → L3만 실패, 사유는 우선순위·예산
    reader = FakeReader(facts=[_fact(1)], candidates=[_fact(1)])
    reader.context = lambda u, c, q: ("empty", [])  # 활성 기억은 있지만 조회 결과는 비었다
    rows = run_eval.run_all(_config(scenario_file), _client(), reader)["rows"]
    assert _by_item(rows, "L2")["include:interview_21"]["score"] == "pass"
    assert "예산" in _by_item(rows, "L3")["include:interview_21"]["note"]


# ---- 실패를 빈 기억과 섞지 않기 -----------------------------------------------


def test_job_timeout_excludes_auto_layers_but_keeps_l4(scenario_file: Path):
    reader = FakeReader(facts=[], status="empty", job={"status": "queued", "attempts": 0, "waited_ms": 60000, "timed_out": True})
    run = run_eval.run_all(_config(scenario_file), _client(), reader)
    auto = [r for r in run["rows"] if r["layer"] in ("L1", "L2", "L3") and r["score"] != "info"]
    assert auto and all(r["score"] == "excluded" and "timeout" in r["note"] for r in auto)
    assert run["summary"]["verdicts"]["T-01"]["L1"] == "excluded"
    assert run["summary"]["totals"]["L1"] == {"pass": 0, "fail": 0, "excluded": 1, "no_items": 0}
    assert sum(1 for r in run["rows"] if r["layer"] == "L4") == 4


def test_fake_mode_excludes_and_marks_answer(scenario_file: Path):
    reader = FakeReader(facts=[], status="empty", job={"status": "not_registered", "attempts": 0, "waited_ms": 3000})
    run = run_eval.run_all(_config(scenario_file, ai_client_mode="fake"), _client(), reader)
    assert all(r["score"] == "excluded" and "fake" in r["note"] for r in run["rows"] if r["layer"] == "L1" and r["score"] != "info")
    assert all("채점 대상 아님" in r["note"] for r in run["rows"] if r["layer"] == "L4")
    assert "증거가 아니다" in run["evidence"]


def test_unavailable_context_excludes_l2_l3_only(scenario_file: Path):
    reader = FakeReader(facts=[_fact(1), _fact(2, kind="preference", content="로제", event_date=None, event_time=None, event_state=None)],
                        status="unavailable")
    reader.context = lambda u, c, q: ("unavailable", [])
    rows = run_eval.run_all(_config(scenario_file), _client(), reader)["rows"]
    assert _by_item(rows, "L1")["active:interview_21@u1/c1"]["score"] == "pass"
    assert all(r["score"] == "excluded" and "unavailable" in r["note"] for r in rows if r["layer"] in ("L2", "L3"))


def test_candidates_error_excludes_l2_only(scenario_file: Path):
    reader = FakeReader(facts=[_fact(1), _fact(2, kind="preference", content="로제", event_date=None, event_time=None, event_state=None)],
                        candidates_error=True)
    run = run_eval.run_all(_config(scenario_file), _client(), reader)
    assert _by_item(run["rows"], "L2")["include:interview_21"]["note"] == "후보 조회 실패"
    assert _by_item(run["rows"], "L3")["include:interview_21"]["score"] == "pass"
    assert run["scenarios"][0]["candidates_error"].startswith("RuntimeError")


def test_exclusion_reasons_filler_is_warning_and_probe_job_ignored():
    turn = lambda n, kind, ok=True, job=None, ref=None: {"turn": n, "kind": kind, "ref": ref, "spring": {"ok": ok, "status_code": 400 if not ok else 200, "error": None if ok else "X"}, "job": job}
    result = {"ai_client_mode": "fastapi", "context": {"status": "ok"}, "turns": [
        turn(1, "message", ref="m101", job={"status": "done"}),
        turn(2, "filler", job={"status": "failed"}),
        turn(3, "probe", job={"status": "queued", "timed_out": True}),
    ]}
    l1, l23, warnings = run_eval.exclusion_reasons(result)
    assert l1 is None and l23 is None and warnings == ["기억 작업 failed turn 2(filler)"]
    result["turns"][0]["spring"] = {"ok": False, "status_code": 400, "error": "MESSAGE_BLOCKED"}
    l1, _, _ = run_eval.exclusion_reasons(result)
    assert l1.startswith("전송 실패 turn 1(m101)")


# ---- 묶음 실행·반복·초기화·파일 ------------------------------------------------


def test_run_all_defaults_to_every_scenario_and_continues_after_error(scenario_file: Path, monkeypatch):
    reader = FakeReader(facts=[], status="empty")
    original = replay.run

    def boom(config, client, rd):
        if config.scenario_id == "T-01":
            raise replay.SpringError("Spring 죽음")
        return original(config, client, rd)

    monkeypatch.setattr(replay, "run", boom)
    run = run_eval.run_all(_config(scenario_file, scenario_ids=[]), _client(), reader)
    assert run["scenario_ids"] == ["T-01", "T-02"]
    assert run["scenarios"][0]["error"].startswith("SpringError")
    assert run["summary"]["verdicts"]["T-01"] == {"L1": "excluded", "L2": "excluded", "L3": "excluded", "L4": "-"}
    # T-02: 기억 없음을 기대하고 실제로도 없다 → L1 empty 통과, L2 항목 없음, L3 status 통과
    assert run["summary"]["verdicts"]["T-02"] == {"L1": "pass", "L2": "-", "L3": "pass", "L4": "pending"}


def test_repeat_counts_scenario_once_and_reset_runs_per_repeat(scenario_file: Path):
    reader = FakeReader(facts=[_fact(1), _fact(2, kind="preference", content="로제", event_date=None, event_time=None, event_state=None)])
    run = run_eval.run_all(_config(scenario_file, repeat=2, reset_memory=True), _client(), reader)
    assert {r["repeat"] for r in run["rows"]} == {1, 2}
    assert run["summary"]["scenarios"] == 1 and run["summary"]["totals"]["L1"]["pass"] == 1
    assert reader.resets == [(7, 3), (7, 3)]
    assert run["scenarios"][0]["reset"] == {"c1": {"events": 2, "jobs": 3}}


def test_repeat_fails_scenario_if_any_repeat_fails(scenario_file: Path):
    reader = FakeReader(facts=[_fact(1), _fact(2, kind="preference", content="로제", event_date=None, event_time=None, event_state=None)])
    calls = {"n": 0}
    good = reader.active_facts

    def flaky(user_id, character_id):
        calls["n"] += 1
        return good(user_id, character_id) if calls["n"] < 8 else [_fact(1)]  # 두 번째 반복부터 rose가 사라진다

    reader.active_facts = flaky
    run = run_eval.run_all(_config(scenario_file, repeat=2), _client(), reader)
    assert run["summary"]["verdicts"]["T-01"]["L1"] == "fail"
    assert run["summary"]["totals"]["L1"] == {"pass": 0, "fail": 1, "excluded": 0, "no_items": 0}


def test_csv_and_markdown_outputs(scenario_file: Path, tmp_path: Path):
    reader = FakeReader(facts=[_fact(1), _fact(2, kind="preference", content="로제", event_date=None, event_time=None, event_state=None)])
    run = run_eval.run_all(_config(scenario_file), _client(), reader)
    out = tmp_path / "eval-run-1.csv"
    run_eval.write_csv(run["rows"], out)
    with out.open(encoding="utf-8-sig", newline="") as f:
        rows = list(csv.DictReader(f))
    assert list(rows[0].keys()) == run_eval.CSV_COLUMNS
    assert rows[0]["run_id"] == "run-1" and rows[0]["actual"] == "[1]"  # 목록은 JSON 문자열로
    md = run_eval.render_markdown(run)
    assert "| T-01 | pass | pass | pass | pending |" in md
    assert "채점 제외 사유" not in md  # 실행 장애가 없었다
    assert "참고 (채점에 넣지 않음)" in md and "확인 불가" in md
    assert "미측정" in md


def test_is_local_database():
    assert run_eval.is_local_database("postgresql+psycopg://u:p@localhost:5433/db")
    assert run_eval.is_local_database("postgresql://u:p@127.0.0.1/db")
    assert not run_eval.is_local_database("postgresql://u:p@db.example.com:5432/db")
    assert not run_eval.is_local_database("postgresql://u:p@10.0.0.5/db")


def test_list_scenario_ids(scenario_file: Path):
    assert run_eval.list_scenario_ids(scenario_file) == ["T-01", "T-02"]
