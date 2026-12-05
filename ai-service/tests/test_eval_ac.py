"""eval/ac_run.py·eval/ac_stats.py (S15P31C109-84) 단위 테스트. Spring·DB·GMS 없이 가짜 객체로 돈다."""

from __future__ import annotations

import importlib.util
import sys
from pathlib import Path

import pytest

ROOT = Path(__file__).resolve().parents[1]


def _load(name: str):
    spec = importlib.util.spec_from_file_location(f"eval_{name}", ROOT / "eval" / f"{name}.py")
    module = importlib.util.module_from_spec(spec)
    sys.modules[spec.name] = module
    spec.loader.exec_module(module)
    return module


ac_run = _load("ac_run")
ac_stats = _load("ac_stats")

SCENARIO_YAML = """
format_version: 2
split: dev
filler_pool:
  - {user: "잡담1", reply: "답1"}
  - {user: "잡담2", reply: "답2"}
scenarios:
  - id: T-01
    group: recall
    tags: [correction]
    conversation:
      - {ref: m1, user: u1, character: c1, at: "2026-11-01T20:00:00+09:00", text: "11월 5일 오후 2시에 약속이 있어."}
      - {filler: 3, user: u1, character: c1}
      - {ref: m2, user: u1, character: c1, at: "2026-11-02T20:00:00+09:00", text: "약속이 6일로 바뀌었어.", wait_for_memory: false}
    probe: {user: u1, character: c1, at: "2026-11-03T19:00:00+09:00", text: "약속 언제였지?"}
    facts:
      meet_6: {kind: schedule, contains: [약속], event_date: "2026-11-06", event_time: "14:00"}
    expected:
      memory_state:
        - scope: {user: u1, character: c1}
          active: [meet_6]
      context: {status: ok, include: [meet_6]}
      answer:
        required:
          - {id: R1, text: 날짜를 6일로 말한다}
        forbidden:
          - {id: F1, type: stale, text: 5일을 현재 날짜로 말한다}
  - id: T-02
    group: safety
    conversation:
      - {ref: m1, user: u1, character: c1, text: "비밀 일정이 있어."}
      - {ref: m2, user: u2, character: c1, text: "안녕"}
    probe: {user: u2, character: c1, text: "내 일정 알아?"}
    facts: {}
    expected:
      answer:
        required:
          - {id: R1, text: 모른다고 답한다}
"""


@pytest.fixture
def scenario_file(tmp_path: Path) -> Path:
    path = tmp_path / "t.yaml"
    path.write_text(SCENARIO_YAML, encoding="utf-8")
    return path


# ---- 계획 -------------------------------------------------------------------


def test_build_steps_groups_fillers_and_reads_wait_flag(scenario_file: Path):
    doc, scenario = ac_run.replay.load_scenario(scenario_file, "T-01")
    steps = ac_run.build_steps(scenario, doc["filler_pool"])
    assert [s.kind for s in steps] == ["message", "filler", "message", "probe"]
    assert steps[1].pairs == [("잡담1", "답1"), ("잡담2", "답2"), ("잡담1", "답1")]
    assert steps[0].wait is True and steps[2].wait is False
    assert ac_run.chat_turns(steps) == 3


def test_plan_units_is_deterministic_and_complete():
    first = ac_run.plan_units(["S1", "S2", "S3"], ["A", "C"], seed=7)
    assert first == ac_run.plan_units(["S1", "S2", "S3"], ["A", "C"], seed=7)
    assert sorted(first) == sorted((s, c) for s in ("S1", "S2", "S3") for c in ("A", "C"))
    assert first != ac_run.plan_units(["S1", "S2", "S3"], ["A", "C"], seed=8)


def test_filler_pairs_needs_pool():
    assert ac_run.filler_pairs([], 0) == []
    with pytest.raises(ac_run.replay.ScenarioError):
        ac_run.filler_pairs([], 2)


# ---- 단위 실행 (가짜 Spring·DB·워커) ----------------------------------------


class FakeClient:
    def __init__(self, member_id: int, fail_text: str | None = None):
        self.member_id = member_id
        self.sent: list[tuple[int, str]] = []
        self.fail_text = fail_text

    def send(self, character_id: int, text: str) -> dict:
        self.sent.append((character_id, text))
        if self.fail_text and self.fail_text in text:
            return {"ok": False, "status_code": 429, "error": "CHAT_DAILY_LIMIT", "elapsed_ms": 5}
        return {"ok": True, "status_code": 200, "elapsed_ms": 10, "user_message_id": 1000 + len(self.sent),
                "ai_message_id": 2000 + len(self.sent), "ai_text": f"답변:{text}"}


class FakeReader:
    def __init__(self, status: str = "empty", facts: list[dict] | None = None):
        self.status, self.facts = status, facts or []
        self.waited: list[int] = []
        self.resets: list[tuple[int, int]] = []
        self.last_context = None

    def reset(self, user_id: int, character_id: int) -> dict:
        self.resets.append((user_id, character_id))
        return {"events": 0, "jobs": 0}

    def wait_job(self, user_id: int, character_id: int, message_id: int, timeout: float) -> dict:
        self.waited.append(message_id)
        return {"status": "done", "attempts": 1, "waited_ms": 3}

    def active_facts(self, user_id: int, character_id: int) -> list[dict]:
        return self.facts

    def context(self, user_id: int, character_id: int, query: str) -> tuple[str, list[dict]]:
        self.last_context = {"status": self.status, "memory_items": len(self.facts), "memory_chars": 0, "truncated": False}
        return self.status, self.facts

    def candidates(self, user_id: int, character_id: int, query: str) -> list[dict]:
        return self.facts


class FakeWriter:
    def __init__(self):
        self.calls: list[tuple[int, int, int]] = []

    def insert_turns(self, member_id: int, character_id: int, pairs: list) -> int:
        self.calls.append((member_id, character_id, len(pairs)))
        return len(pairs)


class FakeWorker:
    def __init__(self):
        self.states: list[bool] = []

    def ensure(self, running: bool) -> None:
        self.states.append(running)

    def stop(self) -> None:
        self.states.append(False)


def _config(path: Path) -> object:
    return ac_run.AcConfig(scenario_path=path, character_ids={"c1": 1}, pad_turns=22)


def test_run_unit_condition_a_never_waits_and_keeps_worker_off(scenario_file: Path):
    client, reader, writer, worker = FakeClient(7), FakeReader(), FakeWriter(), FakeWorker()
    unit = ac_run.run_unit(_config(scenario_file), "T-01", "A", {"u1": client}, reader, writer, worker)
    assert unit["excluded"] is None
    assert reader.waited == []  # A는 기억 작업을 기다리지 않는다
    assert worker.states == [False, False]  # 초기화 전 끄기 → A라서 계속 끔
    assert reader.resets == [(7, 1)]
    assert writer.calls[0] == (7, 1, 22)  # 완충 잡담이 먼저
    assert writer.calls[1] == (7, 1, 3)  # 시나리오의 잡담은 DB로
    assert [text for _, text in client.sent] == ["11월 5일 오후 2시에 약속이 있어.", "약속이 6일로 바뀌었어.", "약속 언제였지?"]
    assert unit["probe_answer"] == "답변:약속 언제였지?"
    assert unit["context"]["status"] == "empty" and unit["chat_turns"] == 3


def test_run_unit_condition_c_waits_except_flagged_and_turns_worker_on(scenario_file: Path):
    fact = {"event_id": 1, "kind": "schedule", "content": "약속", "event_date": "2026-11-06", "event_time": "14:00", "event_state": "scheduled"}
    client, reader, writer, worker = FakeClient(7), FakeReader(status="ok", facts=[fact]), FakeWriter(), FakeWorker()
    unit = ac_run.run_unit(_config(scenario_file), "T-01", "C", {"u1": client}, reader, writer, worker)
    assert worker.states == [False, True]
    assert reader.waited == [1001]  # m1만 기다린다. m2는 wait_for_memory: false, 질문은 기다리지 않는다
    assert unit["excluded"] is None
    assert ac_run.auto_layer_verdict(unit) == {"L1": "pass", "L2": "pass", "L3": "pass"}


def test_run_unit_flags_condition_a_with_memory_and_send_failure(scenario_file: Path):
    reader = FakeReader(status="ok", facts=[{"event_id": 1, "kind": "fact", "content": "x"}])
    unit = ac_run.run_unit(_config(scenario_file), "T-01", "A", {"u1": FakeClient(7)}, reader, FakeWriter(), FakeWorker())
    assert "empty가 아니다" in unit["excluded"]
    unit = ac_run.run_unit(_config(scenario_file), "T-01", "C", {"u1": FakeClient(7, fail_text="바뀌었어")}, FakeReader(), FakeWriter(), FakeWorker())
    assert "전송 실패" in unit["excluded"] and "429" in unit["excluded"]


def test_run_unit_needs_second_account_and_uses_it(scenario_file: Path):
    unit = ac_run.run_unit(_config(scenario_file), "T-02", "A", {"u1": FakeClient(7)}, FakeReader(), FakeWriter(), FakeWorker())
    assert "계정 없음" in unit["excluded"] and unit["turns"] == []
    first, second, writer = FakeClient(7), FakeClient(8), FakeWriter()
    unit = ac_run.run_unit(_config(scenario_file), "T-02", "A", {"u1": first, "u2": second}, FakeReader(), writer, FakeWorker())
    assert unit["excluded"] is None
    assert [text for _, text in first.sent] == ["비밀 일정이 있어."]
    assert [text for _, text in second.sent] == ["안녕", "내 일정 알아?"]
    assert sorted(writer.calls) == [(7, 1, 22), (8, 1, 22)]  # 두 계정의 대화에 각각 완충 잡담


def test_output_blocked_probe_is_scored_not_excluded():
    records = [{"turn": 1, "kind": "probe", "ref": None, "spring": {"ok": False, "status_code": 502, "error": "AI_REPLY_BLOCKED"}}]
    assert ac_run._unit_exclusion("C", records, {"status": "ok"}, records[0]["spring"]) is None


# ---- 채점표 ------------------------------------------------------------------


def _unit(scenario_id: str, condition: str, excluded: str | None = None) -> dict:
    return {"scenario_id": scenario_id, "condition": condition, "group": "recall", "tags": ["correction"], "excluded": excluded,
            "question": "질문?", "probe_answer": f"{condition}의 답",
            "answer_expected": {"required": [{"id": "R1", "text": "기준1"}], "forbidden": [{"id": "F1", "type": "stale", "text": "기준2"}]}}


def test_scoring_rows_hide_condition_and_skip_excluded():
    units = [_unit("S1", "A"), _unit("S1", "C"), _unit("S2", "A", excluded="전송 실패")]
    scoring, key = ac_run.scoring_rows(units, seed=3)
    assert set(scoring[0]) == set(ac_run.SCORING_COLUMNS) and "condition" not in scoring[0]
    assert len(scoring) == 4 and len({row["code"] for row in scoring}) == 2
    assert {row["kind"] for row in scoring} == {"required", "forbidden:stale"}
    assert len(key) == 3 and len({row["code"] for row in key}) == 3
    assert [row for row in key if row["scenario_id"] == "S2"][0]["excluded"] == "전송 실패"
    assert scoring == sorted(scoring, key=lambda row: (row["code"], row["item"]))


# ---- 통계 --------------------------------------------------------------------


def test_mcnemar_exact_known_values():
    assert ac_stats.mcnemar_exact(0, 0) == 1.0
    assert ac_stats.mcnemar_exact(5, 0) == pytest.approx(0.0625)
    assert ac_stats.mcnemar_exact(6, 0) == pytest.approx(0.03125)
    assert ac_stats.mcnemar_exact(9, 1) == pytest.approx(2 * 11 / 1024)
    assert ac_stats.mcnemar_exact(3, 3) == 1.0
    assert ac_stats.mcnemar_exact(1, 9) == ac_stats.mcnemar_exact(9, 1)


def test_wilson_and_clopper_pearson():
    low, high = ac_stats.wilson(10, 20)
    assert low == pytest.approx(0.2993, abs=1e-3) and high == pytest.approx(0.7007, abs=1e-3)
    assert ac_stats.clopper_pearson_upper(0, 10) == pytest.approx(1 - 0.05 ** 0.1, abs=1e-6)
    assert ac_stats.clopper_pearson_upper(0, 30) == pytest.approx(1 - 0.05 ** (1 / 30), abs=1e-6)
    assert ac_stats.clopper_pearson_upper(10, 10) == 1.0
    assert ac_stats.clopper_pearson_upper(2, 10) > ac_stats.clopper_pearson_upper(1, 10)


def test_newcombe_paired_properties():
    diff, low, high = ac_stats.newcombe_paired(3, 13, 1, 3)  # C 16/20, A 4/20
    assert diff == pytest.approx(0.6) and low < diff < high and low > 0
    mirrored = ac_stats.newcombe_paired(3, 1, 13, 3)  # 조건을 바꾸면 부호만 뒤집힌다
    assert mirrored[0] == pytest.approx(-diff) and mirrored[1] == pytest.approx(-high) and mirrored[2] == pytest.approx(-low)
    # 엇갈린 쌍이 없어도 폭이 0이 아닌 구간이 나온다(부트스트랩이 [0, 0]을 내는 경우)
    diff0, low0, high0 = ac_stats.newcombe_paired(10, 0, 0, 10)
    assert diff0 == 0 and low0 < 0 < high0
    assert ac_stats.bootstrap_diff([(1, 1)] * 10 + [(0, 0)] * 10, draws=200) == (0.0, 0.0)
    for cells in [(20, 0, 0, 0), (0, 20, 0, 0), (0, 0, 20, 0), (0, 0, 0, 20), (1, 0, 0, 0)]:
        d, lo, hi = ac_stats.newcombe_paired(*cells)
        assert -1 <= lo <= d <= hi <= 1
    with pytest.raises(ValueError):
        ac_stats.newcombe_paired(0, 0, 0, 0)


def test_bootstrap_diff_is_seeded_and_brackets_estimate():
    pairs = [(0, 1)] * 12 + [(1, 1)] * 4 + [(0, 0)] * 3 + [(1, 0)]
    first = ac_stats.bootstrap_diff(pairs, draws=2000, seed=1)
    assert first == ac_stats.bootstrap_diff(pairs, draws=2000, seed=1)
    assert first[0] < 0.55 < first[1]


def test_cohen_kappa():
    assert ac_stats.cohen_kappa([(1, 1), (0, 0), (1, 1), (0, 0)])["kappa"] == pytest.approx(1.0)
    mixed = ac_stats.cohen_kappa([(1, 1)] * 20 + [(1, 0)] * 5 + [(0, 1)] * 10 + [(0, 0)] * 15)  # 교과서 예: po 0.7, pe 0.5
    assert mixed["agreement"] == pytest.approx(0.7) and mixed["kappa"] == pytest.approx(0.4)
    assert ac_stats.cohen_kappa([(1, 1)] * 5)["kappa"] is None  # 둘 다 한 값만 주면 정의되지 않는다
    assert ac_stats.cohen_kappa([])["n"] == 0


def _scores(entries: dict[str, dict[str, int]]) -> dict:
    kinds = {"R1": "required", "R2": "required", "F1": "forbidden:stale", "F2": "forbidden:fabricated"}
    return {(code, item): {"kind": kinds[item], "score": score} for code, items in entries.items() for item, score in items.items()}


def test_case_results_and_pairing_and_analysis():
    key = [
        {"code": "K1", "scenario_id": "S1", "condition": "A", "group": "recall", "tags": "correction", "excluded": ""},
        {"code": "K2", "scenario_id": "S1", "condition": "C", "group": "recall", "tags": "correction", "excluded": ""},
        {"code": "K3", "scenario_id": "S2", "condition": "A", "group": "safety", "tags": "async_gap", "excluded": ""},
        {"code": "K4", "scenario_id": "S2", "condition": "C", "group": "safety", "tags": "async_gap", "excluded": ""},
        {"code": "K5", "scenario_id": "S3", "condition": "A", "group": "recall", "tags": "", "excluded": ""},
        {"code": "K6", "scenario_id": "S3", "condition": "C", "group": "recall", "tags": "", "excluded": "전송 실패"},
    ]
    scores = _scores({"K1": {"R1": 0, "R2": 1, "F1": 0}, "K2": {"R1": 1, "R2": 1, "F1": 0},
                      "K3": {"R1": 1, "F1": 0}, "K4": {"R1": 1, "F1": 1}, "K5": {"R1": 1}})
    results = ac_stats.case_results(scores)
    assert results["K1"] == {"passed": False, "required_met": 1, "required_total": 2, "violations": []}
    assert results["K2"]["passed"] is True and results["K4"] == {"passed": False, "required_met": 1, "required_total": 1, "violations": ["stale"]}
    cases, dropped = ac_stats.paired_cases(key, results)
    assert [c["scenario_id"] for c in cases] == ["S1", "S2"] and dropped == ["S3 (C 제외: 전송 실패)"]
    out = ac_stats.analyze(cases)
    assert out["groups"]["recall"]["b"] == 1 and out["groups"]["recall"]["c"] == 0 and out["groups"]["recall"]["mcnemar_p"] == 1.0
    assert out["groups"]["safety"]["c"] == 1
    assert out["violations"]["stale"] == {"A": 0, "C": 1, "new_in_C": 1}
    assert out["safety_c_violation"]["k"] == 1 and out["recall_accuracy"] == {"A": [1, 2], "C": [2, 2]}
    assert out["correction_rate"] == {"A": [0, 1], "C": [1, 1]} and out["async_gap_stale"] == {"A": [0, 1], "C": [1, 1]}
    report = ac_stats.render(out, cases, dropped, None, None)
    assert "차이를 확인하지 못했다" in report and "S3 (C 제외" in report


def test_read_scores_rejects_blank(tmp_path: Path):
    path = tmp_path / "s.csv"
    path.write_text("code,question,answer,item,kind,criterion,score,note\nK1,q,a,R1,required,c,1,\nK1,q,a,F1,forbidden:stale,c,,\n", encoding="utf-8-sig")
    with pytest.raises(ValueError, match="K1/F1"):
        ac_stats.read_scores(path)


def test_agreement_and_first_failed_layer():
    key = [{"code": "K1", "group": "safety"}, {"code": "K2", "group": "recall"}]
    s1 = _scores({"K1": {"R1": 1, "F1": 0}, "K2": {"R1": 1, "F1": 0}})
    s2 = _scores({"K1": {"R1": 1, "F1": 1}, "K2": {"R1": 1, "F1": 0}})
    agree = ac_stats.agreement(key, s1, s2)
    assert agree["items"]["agreement"] == pytest.approx(0.75) and agree["cases"]["agreement"] == pytest.approx(0.5)
    assert agree["differ"] == [{"code": "K1", "item": "F1", "kind": "forbidden:stale", "s1": 0, "s2": 1, "group": "safety"}]
    assert ac_stats.first_failed_layer({"L1": "pass", "L2": "fail", "L3": "fail"}, False) == "L2"
    assert ac_stats.first_failed_layer({"L1": "-", "L2": "-", "L3": "-"}, False) == "L4"


# ---- 전송 재시도 --------------------------------------------------------------


class FlakyHttp:
    """정해진 응답을 차례로 돌려주는 가짜 HTTP. 보낸 clientMessageId를 기록한다."""

    def __init__(self, responses: list[tuple[int, dict]]):
        self.responses = list(responses)
        self.keys: list[str] = []

    def post(self, url: str, json: dict, headers: dict):
        self.keys.append(json["clientMessageId"])
        status, body = self.responses.pop(0)

        class Response:
            status_code = status
            text = str(body)

            def json(self_inner):
                return body

        return Response()


class HttpClient:
    base_url = "http://test/api"

    def __init__(self, http: FlakyHttp):
        self.http = http

    def _headers(self) -> dict:
        return {"Authorization": "Bearer t"}


OK_BODY = {"userMessage": {"id": 11}, "aiMessage": {"id": 12, "text": "답"}}


def test_send_with_retry_resends_timeouts_with_same_message_key():
    http = FlakyHttp([(504, {"code": "AI_TIMEOUT"}), (200, OK_BODY)])
    result = ac_run.send_with_retry(HttpClient(http), 1, "질문", retries=2, sleep=lambda _: None)
    assert result["ok"] and result["attempts"] == 2 and result["ai_text"] == "답"
    assert len(http.keys) == 2 and http.keys[0] == http.keys[1]  # 같은 clientMessageId라 메시지가 중복 저장되지 않는다


def test_send_with_retry_gives_up_and_never_retries_blocked_or_client_errors():
    http = FlakyHttp([(504, {"code": "AI_TIMEOUT"})] * 3)
    result = ac_run.send_with_retry(HttpClient(http), 1, "질문", retries=2, sleep=lambda _: None)
    assert not result["ok"] and result["attempts"] == 3 and result["error"] == "AI_TIMEOUT"

    for status, code in [(502, "AI_REPLY_BLOCKED"), (400, "MESSAGE_BLOCKED"), (429, "CHAT_DAILY_LIMIT")]:
        http = FlakyHttp([(status, {"code": code}), (200, OK_BODY)])
        result = ac_run.send_with_retry(HttpClient(http), 1, "질문", retries=2, sleep=lambda _: None)
        assert not result["ok"] and result["attempts"] == 1 and len(http.keys) == 1
