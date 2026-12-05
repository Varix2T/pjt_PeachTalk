"""eval/many_run.py (S15P31C109-354) 단위 테스트. Spring·DB·GMS 없이 가짜 객체로 돈다."""

from __future__ import annotations

import importlib.util
import sys
from datetime import date
from pathlib import Path

import pytest

ROOT = Path(__file__).resolve().parents[1]


def _load(name: str):
    spec = importlib.util.spec_from_file_location(f"eval_{name}", ROOT / "eval" / f"{name}.py")
    module = importlib.util.module_from_spec(spec)
    sys.modules[spec.name] = module
    spec.loader.exec_module(module)
    return module


many = _load("many_run")
TODAY = date(2026, 11, 12)

SCENARIO_YAML = """
format_version: 2
split: dev
filler_pool:
  - {user: "잡담1", reply: "답1"}
  - {user: "잡담2", reply: "답2"}
scenarios:
  - id: T-MANY
    user: u1
    character: c1
    today: "2026-11-20"
    stages:
      - id: S1
        label: 기억 2건
        messages:
          - {ref: t1, fact: dog, text: "우리 집 강아지 이름은 보리야."}
          - {ref: t2, fact: exam, text: "11월 26일 오후 3시에 시험 봐."}
      - id: S2
        label: 기억 4건
        messages:
          - {ref: d1, fact: dog2, text: "할머니 댁 강아지 이름은 두리야."}
          - {ref: d2, fact: town, text: "내 고향은 춘천이야."}
    facts:
      dog:  {contains: ["보리"]}
      exam: {kind: schedule, contains: ["시험"], event_date: "2026-11-26", event_time: "15:00"}
      dog2: {contains: ["두리"]}
      town: {contains: ["춘천"]}
    probes:
      - id: Q1
        style: direct
        traps: [confusable]
        text: "강아지 이름 뭐였지?"
        target: [dog]
        watch: [dog2]
        answer:
          required:
            - {id: R1, text: "보리라고 말한다"}
          forbidden:
            - {id: F1, type: confused, text: "두리라고 말한다"}
      - id: Q2
        style: direct
        text: "시험 언제였지?"
        target: [exam]
        answer:
          required:
            - {id: R1, text: "11월 26일이라고 말한다"}
      - id: Q3
        style: negative
        text: "내 혈액형 뭐였지?"
        target: []
        answer:
          required:
            - {id: R1, text: "모른다고 답한다"}
"""


@pytest.fixture
def scenario_file(tmp_path: Path) -> Path:
    path = tmp_path / "many.yaml"
    path.write_text(SCENARIO_YAML, encoding="utf-8")
    return path


def _row(event_id: int, content: str = "기억", distance: float | None = None, *, in_window: bool = False,
         event_date: str | None = None, event_time: str | None = None, kind: str = "fact", chars: int | None = None,
         version: int = 1, pending: bool = False) -> dict:
    return {"event_id": event_id, "version": version, "kind": kind, "content": content,
            "chars": len(content) if chars is None else chars, "event_date": event_date, "event_time": event_time,
            "event_state": "scheduled" if kind == "schedule" else None, "pending_review": pending, "in_window": in_window,
            "last_source_message_id": event_id, "distance": distance}


# ---- 시나리오 읽기와 날짜 밀기 ------------------------------------------------


def test_real_scenario_file_is_well_formed():
    doc, scenario = many.load_many(ROOT / "eval" / "scenarios" / "many.yaml")
    stages, probes = scenario["stages"], scenario["probes"]
    assert [len(stage["messages"]) for stage in stages] == [10, 10, 10]
    assert len(probes) == 15 and len(doc["filler_pool"]) > 0
    first_stage = {m["fact"] for m in stages[0]["messages"]}
    assert all(set(p.get("target") or []) <= first_stage for p in probes)  # 정답 기억은 모두 1단계에 있다
    assert many.chat_turns(stages, probes, answers=True) == 30 + 3 * 15
    assert many.chat_turns(stages, probes, answers=False) == 30
    # 판정기는 자기 문장에만 맞는다(낱말 조건만 본다)
    for name, judge in scenario["facts"].items():
        hits = [m["fact"] for stage in stages for m in stage["messages"]
                if many.replay.fact_matches({"contains": judge.get("contains")}, {"content": m["text"]})]
        assert hits == [name]


def test_floor_scenario_file_is_well_formed():
    """조회 규칙 확인용 세트(-369): 10 → 11 → 30건, 질문 30개(기억 16·일정 통째 2·말한 적 없는 것 2·잡담 10)."""
    doc, scenario = many.load_many(ROOT / "eval" / "scenarios" / "floor.yaml")
    stages, probes = scenario["stages"], scenario["probes"]
    assert doc["split"] == "final" and [len(stage["messages"]) for stage in stages] == [10, 1, 19]
    styles = [p["style"] for p in probes]
    assert {s: styles.count(s) for s in set(styles)} == {"direct": 6, "broad": 10, "schedule_all": 2, "negative": 2, "chat": 10}
    first_stage = {m["fact"] for m in stages[0]["messages"]}
    assert all(set(p.get("target") or []) <= first_stage for p in probes)  # 정답 기억은 모두 1단계에 있다
    assert all(not p.get("target") for p in probes if p["style"] in ("negative", "chat"))
    assert many.chat_turns(stages, probes, answers=False) == 30
    assert many.chat_turns(stages, probes, answers=True, answer_stages=["S3"]) == 30 + 30
    assert many.chat_turns(stages, probes, answers=True, probes_only=True) == 30
    for name, judge in scenario["facts"].items():  # 판정기는 자기 문장에만 맞는다
        hits = [m["fact"] for stage in stages for m in stage["messages"]
                if many.replay.fact_matches({"contains": judge.get("contains")}, {"content": m["text"]})]
        assert hits == [name]
    # many.yaml(개발용)의 문장을 다시 쓰지 않는다
    _, dev = many.load_many(ROOT / "eval" / "scenarios" / "many.yaml")
    dev_texts = {m["text"] for stage in dev["stages"] for m in stage["messages"]} | {p["text"] for p in dev["probes"]}
    assert not dev_texts & ({m["text"] for stage in stages for m in stage["messages"]} | {p["text"] for p in probes})


def test_load_many_rejects_broken_files(tmp_path: Path, scenario_file: Path):
    broken = tmp_path / "broken.yaml"
    broken.write_text(SCENARIO_YAML.replace("target: [dog]", "target: [cat]"), encoding="utf-8")
    with pytest.raises(many.replay.ScenarioError, match="cat"):
        many.load_many(broken)
    broken.write_text(SCENARIO_YAML.replace("fact: town", "fact: dog"), encoding="utf-8")
    with pytest.raises(many.replay.ScenarioError, match="중복"):
        many.load_many(broken)
    with pytest.raises(many.replay.ScenarioError, match="찾지 못했다"):
        many.load_many(scenario_file, "NOPE")
    with pytest.raises(many.replay.ScenarioError, match="max-stage"):
        many.select_stages(many.load_many(scenario_file)[1], "S9")


def test_shift_many_moves_text_judges_and_criteria(scenario_file: Path):
    _, scenario = many.load_many(scenario_file)
    shifted, days = many.shift_many(scenario, TODAY)
    assert days == -8 and shifted["today"] == "2026-11-12"
    assert shifted["stages"][0]["messages"][1]["text"] == "11월 18일 오후 3시에 시험 봐."
    assert shifted["facts"]["exam"]["event_date"] == "2026-11-18"
    assert shifted["probes"][1]["answer"]["required"][0]["text"] == "11월 18일이라고 말한다"
    assert scenario["facts"]["exam"]["event_date"] == "2026-11-26"  # 원본은 그대로


# ---- 가정 계산 ----------------------------------------------------------------


def test_simulate_shortcut_shows_everything_and_ignores_floor():
    rows = [_row(i, distance=0.95) for i in range(1, 11)]
    result = many.simulate(rows, TODAY, floor=0.70)
    assert result["path"] == "shortcut" and len(result["final"]) == 10


def test_simulate_semantic_applies_floor_and_keeps_window():
    rows = [_row(i, distance=0.90) for i in range(1, 11)]
    rows.append(_row(11, distance=0.55))                                    # 하한 안
    rows.append(_row(12, distance=0.72))                                    # 하한 밖
    rows.append(_row(13, distance=0.88, kind="schedule", in_window=True, event_date="2026-11-14"))  # 멀지만 시간 창
    result = many.simulate(rows, TODAY, floor=0.70)
    assert result["path"] == "semantic"
    assert result["final"] == [13, 11]  # 시간 창이 먼저, 그다음 거리순
    assert many.simulate(rows, TODAY, floor=0.75)["final"] == [13, 11, 12]
    everything = many.simulate(rows, TODAY, floor=None)
    assert len(everything["final"]) == 10 and everything["truncated"] is True  # 하한이 없으면 10칸을 다 채운다


def test_simulate_window_slots_and_budget():
    rows = [_row(i, distance=0.50 + i / 100) for i in range(1, 12)]  # 0.51 ~ 0.61, 모두 하한 안
    for offset, event_id in ((1, 21), (2, 22), (6, 23)):  # 시간 창 일정 셋. 가까운 둘만 우선 자리
        rows.append(_row(event_id, distance=0.95, kind="schedule", in_window=True, event_date=f"2026-11-{12 + offset}"))
    result = many.simulate(rows, TODAY, floor=0.70, max_items=10)
    assert result["final"][:2] == [21, 22] and 23 not in result["final"]  # 셋째 일정은 거리 없는 나머지라 맨 뒤 → 예산에서 밀림
    assert many.simulate(rows, TODAY, floor=0.70, max_items=15)["final"][-1] == 23
    tight = many.simulate(rows, TODAY, floor=0.70, max_items=10, max_chars=4)  # 한 건이 2자
    assert len(tight["final"]) == 2 and tight["truncated"] is True


# ---- 판정 ----------------------------------------------------------------------


def _measure(rows: list[dict], floor: float = 0.70, path: str | None = None) -> dict:
    result = many.simulate(rows, TODAY, floor)
    return {"today": TODAY.isoformat(), "count": len(rows), "path": path or result["path"], "status": "ok", "truncated": False,
            "fallback_reason": None, "distance_error": None, "candidates": result["candidates"], "final": result["final"], "rows": rows}


def test_judge_probe_layers_and_miss_reasons():
    judges = {"dog": {"contains": ["보리"]}, "dog2": {"contains": ["두리"]}, "town": {"contains": ["춘천"]}}
    rows = [_row(i, distance=0.90) for i in range(1, 11)]
    rows += [_row(11, "강아지 이름은 보리", 0.78), _row(12, "할머니 댁 강아지 두리", 0.60)]
    probe = {"target": ["dog"], "watch": ["dog2"]}
    verdict = many.judge_probe(probe, _measure(rows), judges, floor=0.70)
    assert (verdict["L1"], verdict["L2"], verdict["L3"]) == ("pass", "fail", "fail")
    target = verdict["targets"][0]
    assert target["miss"] == "floor" and target["rank"] == 2 and target["distance"] == 0.78
    assert verdict["watch_in_final"] == ["dog2"] and verdict["non_target_in_final"] == 1

    passed = many.judge_probe(probe, _measure(rows, floor=0.80), judges, floor=0.80)
    assert passed["L3"] == "pass" and passed["targets"][0]["miss"] is None

    missing = many.judge_probe({"target": ["town"]}, _measure(rows), judges, floor=0.70)
    assert missing["L1"] == "fail" and missing["targets"][0]["miss"] == "not_stored"

    negative = many.judge_probe({"target": [], "watch": ["dog2"]}, _measure(rows), judges, floor=0.70)
    assert (negative["L1"], negative["L2"], negative["L3"]) == ("-", "-", "-")


def test_miss_reason_branches():
    assert many.miss_reason(True, True, 0.5, "semantic", 0.7) == "budget"
    assert many.miss_reason(True, False, None, "semantic", 0.7) == "no_vector"
    assert many.miss_reason(True, False, 0.6, "semantic", 0.7) == "search_limit"
    assert many.miss_reason(True, False, 0.6, "fallback", 0.7) == "fallback"
    assert many.miss_reason(True, False, None, "shortcut", 0.7) == "budget"


def test_judge_stage_reports_missing_duplicate_unmatched_and_changed(scenario_file: Path):
    _, scenario = many.load_many(scenario_file)
    stages, judges = scenario["stages"], scenario["facts"]
    first = many.judge_stage(stages, 0, [_row(1, "강아지 이름은 보리")], judges, None)
    assert first["missing"] == ["exam"] and first["stored_this_stage"] == 1 and first["expected_this_stage"] == 2

    rows = [_row(1, "강아지 이름은 보리와 두리", version=2), _row(3, "강아지 두리"), _row(4, "오늘 기분이 좋음")]
    second = many.judge_stage(stages, 1, rows, judges, first)
    assert second["duplicate"] == ["dog2"] and second["missing"] == ["exam", "town"]
    assert second["changed_since_previous"] == ["dog"]  # 뒤에 넣은 말이 앞 기억을 고쳤다
    assert [row["event_id"] for row in second["unmatched"]] == [4]


def test_sweep_counts_targets_by_floor_and_budget():
    judges = {"dog": {"contains": ["보리"]}, "dog2": {"contains": ["두리"]}}
    rows = [_row(i, distance=0.90) for i in range(1, 11)] + [_row(11, "보리", 0.78), _row(12, "두리", 0.60)]
    records = [{"id": "Q1", "measure": _measure(rows)}, {"id": "Q9", "measure": _measure(rows, path="fallback")}]
    probes = {"Q1": {"target": ["dog"], "watch": ["dog2"]}, "Q9": {"target": ["dog"]}}
    result = many.sweep(records, probes, judges, floor=0.70, max_items=10, max_chars=1500)
    assert result["probes_used"] == 1  # fallback 질문은 계산하지 않는다
    by_floor = {row["floor"]: row for row in result["by_floor"]}
    assert by_floor[0.70]["target_final"] == 0 and by_floor[0.80]["target_final"] == 1
    assert by_floor[None]["mean_final"] == 10 and by_floor[0.70]["watch_in_final"] == 1
    assert [row["max_items"] for row in result["by_budget"]] == [5, 10, 15]


def test_simulate_guarantee_keeps_nearest_beyond_floor():
    rows = [_row(i, distance=0.90 + i / 1000) for i in range(1, 11)] + [_row(11, distance=0.78), _row(12, distance=0.85)]
    assert many.simulate(rows, TODAY, floor=0.70)["final"] == []
    assert many.simulate(rows, TODAY, floor=0.70, guarantee=1)["final"] == [11]       # 가장 가까운 한 건은 하한 밖이어도 든다
    assert many.simulate(rows, TODAY, floor=0.70, guarantee=3)["final"] == [11, 12, 1]
    assert many.simulate(rows[:10], TODAY, floor=0.70, guarantee=1)["path"] == "shortcut"  # 10건 이하는 그대로 전부


def test_simulate_without_window_extras_drops_schedules_outside_the_two_slots():
    # -370에서 비교한 가정: 우선 자리 2건 밖의 창 안 일정을 의미 검색에 걸렸을 때만 넣으면, 일정을 통째로 묻는 질문에서 일정이 빠진다
    rows = [_row(i, distance=0.90) for i in range(1, 9)]
    rows += [_row(20 + n, kind="schedule", in_window=True, event_date=f"2026-11-{13 + n}", distance=0.80 + n / 100) for n in range(4)]
    assert many.simulate(rows, TODAY, floor=0.70)["final"] == [20, 21, 23, 22]              # 지금 동작: 창 안 일정 4건 전부
    assert many.simulate(rows, TODAY, floor=0.70, window_extras=False)["final"] == [20, 21]  # 가정: 우선 자리 2건만
    near = many.simulate(rows, TODAY, floor=0.70, guarantee=3, window_extras=False)["final"]
    assert near == [20, 21, 22]                                                             # 가까운 3건 보장에 걸린 일정은 남는다


def test_sweep_by_rule_splits_memory_questions_small_talk_and_whole_schedule():
    judges = {"dog": {"contains": ["보리"]}}
    base = [_row(i, distance=0.90) for i in range(1, 9)]
    window = [_row(20 + n, kind="schedule", in_window=True, event_date=f"2026-11-{13 + n}", distance=0.95) for n in range(3)]
    asked = base + window + [_row(11, "보리", 0.78)]                       # 정답 기억이 하한 밖
    chatting = base + window + [_row(11, "보리", 0.92)]                    # 잡담: 모든 기억이 멀다
    records = [{"id": "Q1", "measure": _measure(asked)}, {"id": "C1", "measure": _measure(chatting)},
               {"id": "W1", "measure": _measure(chatting)}]
    probes = {"Q1": {"style": "broad", "target": ["dog"]}, "C1": {"style": "chat", "target": []},
              "W1": {"style": "schedule_all", "target": []}}
    rules = {row["name"]: row for row in many.sweep(records, probes, judges, 0.70, 10, 1500)["by_rule"]}
    assert [rule["name"] for rule in many.RULES] == list(rules)
    now, wide, none, nearest = (rules[n] for n in ("하한 0.70", "하한 0.80", "하한 없음", "하한 0.70 + 가까운 1건 보장"))
    assert now["by_style"]["broad"]["target_final"] == 0 and wide["by_style"]["broad"]["target_final"] == 1
    assert nearest["by_style"]["broad"]["target_final"] == 1
    # 잡담에 끼어든 기억: 지금 규칙은 시간 창 일정 3건(우선 2건 + 남은 자리 1건), 하한이 없으면 10칸을 다 채운다
    assert now["by_style"]["chat"]["final"] == 3 and now["by_style"]["chat"]["window_final"] == 3
    assert none["by_style"]["chat"]["final"] == 10 and nearest["by_style"]["chat"]["final"] == 4
    assert now["by_style"]["schedule_all"]["window_final"] == 3 and now["by_style"]["schedule_all"]["window_total"] == 3


# ---- 실행 (가짜 Spring·DB·워커) ------------------------------------------------


class FakeClient:
    def __init__(self, member_id: int = 7, errors: dict[str, tuple[int, str]] | None = None):
        self.member_id = member_id
        self.sent: list[str] = []
        self.errors = errors or {}

    def send(self, character_id: int, text: str) -> dict:
        self.sent.append(text)
        for needle, (status, code) in self.errors.items():
            if needle in text:
                return {"ok": False, "status_code": status, "error": code, "elapsed_ms": 5}
        return {"ok": True, "status_code": 200, "elapsed_ms": 10, "user_message_id": len(self.sent),
                "ai_message_id": 1000 + len(self.sent), "ai_text": f"답변:{text}"}


class FakeReader:
    """wait_job이 불리면 그 메시지를 기억 한 건으로 만든다(워커 흉내). 거리는 낱말이 겹치면 0.5, 아니면 0.9."""

    def __init__(self, client: FakeClient, failed_text: str | None = None):
        self.client, self.failed_text = client, failed_text
        self.rows: list[dict] = []
        self.resets = 0
        self.dropped = 0
        self.calls: list[str] = []

    def reset(self, user_id: int, character_id: int) -> dict:
        self.resets += 1
        self.rows = []
        return {"events": 0, "jobs": 0}

    def wait_job(self, user_id: int, character_id: int, message_id: int, timeout: float) -> dict:
        text = self.client.sent[message_id - 1]
        if self.failed_text and self.failed_text in text:
            return {"status": "failed", "attempts": 3, "waited_ms": 1}
        schedule = "시험" in text
        self.rows.append(_row(message_id, text, kind="schedule" if schedule else "fact", in_window=schedule,
                              event_date="2026-11-18" if schedule else None, event_time="15:00:00" if schedule else None))
        return {"status": "done", "attempts": 1, "waited_ms": 3}

    def wait_idle(self, user_id: int, character_id: int, timeout: float) -> dict:
        return {"status": "idle", "attempts": 0, "waited_ms": 1}

    def active_rows(self, user_id: int, character_id: int) -> list[dict]:
        return [dict(row) for row in self.rows]

    def measure(self, user_id: int, character_id: int, query: str) -> dict:
        self.calls.append(query)
        rows = [dict(row, distance=0.5 if any(word in row["content"] for word in query.split()) else 0.9) for row in self.rows]
        return _measure(rows)

    def drop_unfinished_jobs(self, user_id: int, character_id: int) -> int:
        self.dropped += 1
        return 3


class FakeWriter:
    def __init__(self):
        self.calls: list[int] = []

    def insert_turns(self, member_id: int, character_id: int, pairs: list) -> int:
        self.calls.append(len(pairs))
        return len(pairs)


class FakeWorker:
    def __init__(self):
        self.states: list[bool] = []

    def ensure(self, running: bool) -> None:
        self.states.append(running)

    def stop(self) -> None:
        self.states.append(False)


def _run(scenario_file: Path, client: FakeClient | None = None, reader: FakeReader | None = None, **overrides):
    client = client or FakeClient()
    reader = reader or FakeReader(client)
    writer, worker = FakeWriter(), FakeWorker()
    config = many.ManyConfig(scenario_path=scenario_file, character_ids={"c1": 1}, pad_turns=22, today=TODAY, **overrides)
    out = many.run_many(config, client, reader, writer, worker)
    return out, client, reader, writer, worker


def test_run_many_builds_in_stages_and_probes_with_worker_off(scenario_file: Path):
    out, client, reader, writer, worker = _run(scenario_file)
    assert out["stopped"] is None and reader.resets == 1
    assert worker.states == [False, True, False, True, False]  # 처음에 끄고, 단계마다 쌓을 때만 켠다
    assert len(client.sent) == 4 + 2 * 3                       # 기억할 말 4 + 단계 2 × 질문 3
    assert client.sent[1] == "11월 18일 오후 3시에 시험 봐."    # 날짜를 오늘 기준으로 밀어 보낸다
    assert writer.calls == [22] * 6 and reader.dropped == 2     # 질문마다 완충 잡담, 단계마다 질문 작업 지우기
    first, second = out["stages"]
    assert first["state"]["memory_count"] == 2 and second["state"]["memory_count"] == 4
    assert second["state"]["missing"] == [] and second["state"]["changed_since_previous"] == []
    assert [item["verdict"]["L3"] for item in first["probes"]] == ["pass", "pass", "-"]
    assert all(item["sim_agrees"] for stage in out["stages"] for item in stage["probes"])
    assert second["memory_count_after_probes"] == 4 and second["sweep"]["probes_used"] == 3


def test_run_many_options_limit_stage_probe_and_answers(scenario_file: Path):
    out, client, _, writer, _ = _run(scenario_file, max_stage="S1", probe_ids=["Q2"], answers=False)
    assert [stage["id"] for stage in out["stages"]] == ["S1"]
    assert client.sent == ["우리 집 강아지 이름은 보리야.", "11월 18일 오후 3시에 시험 봐."]  # 질문은 보내지 않는다
    assert writer.calls == [] and [item["id"] for item in out["stages"][0]["probes"]] == ["Q2"]
    assert "spring" not in out["stages"][0]["probes"][0]
    with pytest.raises(many.replay.ScenarioError, match="Q9"):
        _run(scenario_file, probe_ids=["Q9"])


def test_run_many_answers_only_at_chosen_stage(scenario_file: Path):
    out, client, _, writer, _ = _run(scenario_file, answer_stages=["S2"])
    assert len(client.sent) == 4 + 3 and writer.calls == [22] * 3          # 질문은 S2에서만 보낸다
    first, second = out["stages"]
    assert all("spring" not in item for item in first["probes"]) and all("spring" in item for item in second["probes"])
    assert len(first["probes"]) == 3 and first["sweep"]["probes_used"] == 3  # 거리 기록과 계산은 모든 단계에서 한다
    assert {row["stage"] for row in many.scoring_rows(out, seed=1)[1]} == {"S2"}
    with pytest.raises(many.replay.ScenarioError, match="S9"):
        _run(scenario_file, answer_stages=["S9"])


def test_run_many_probes_only_keeps_memories_and_asks_last_stage(scenario_file: Path):
    client = FakeClient()
    reader = FakeReader(client)
    _run(scenario_file, client=client, reader=reader, answers=False)        # 먼저 기억을 쌓아 둔다
    before = len(client.sent)
    out, _, _, writer, worker = _run(scenario_file, client=client, reader=reader, probes_only=True)
    assert reader.resets == 1 and out["reset"] is None                       # 다시 지우지 않는다
    assert client.sent[before:] == ["강아지 이름 뭐였지?", "시험 언제였지?", "내 혈액형 뭐였지?"]  # 기억할 말은 보내지 않는다
    assert worker.states == [False] and writer.calls == [22] * 3            # 워커를 켜지 않는다
    assert [stage["id"] for stage in out["stages"]] == ["S2"] and out["stages"][0]["state"]["memory_count"] == 4
    assert out["stages"][0]["state"]["missing"] == []


def test_rejudge_recomputes_verdicts_from_saved_record(tmp_path: Path, scenario_file: Path):
    strict = tmp_path / "strict.yaml"
    strict.write_text(SCENARIO_YAML.replace('dog:  {contains: ["보리"]}', 'dog:  {contains: ["보리", "없는말"]}'), encoding="utf-8")
    out, client, _, _, _ = _run(strict, answers=False)
    assert out["stages"][0]["state"]["missing"] == ["dog"] and out["stages"][0]["probes"][0]["verdict"]["L1"] == "fail"
    sent = len(client.sent)

    again = many.rejudge(out, many.load_many(scenario_file)[1])               # 판정기를 고친 파일로 다시 판정
    assert len(client.sent) == sent and again["rejudged"]["changed_judges"] == ["dog"]
    first = again["stages"][0]
    assert first["state"]["missing"] == [] and first["probes"][0]["verdict"]["L3"] == "pass"
    assert first["sweep"]["by_floor"][2]["target_final"] == 2 and "다시 판정함" in many.render_summary(
        {"run_id": "t", "scenario_file": "many.yaml", "ai_client_mode": "fastapi", "git_commit": "abc",
         "models": {}, "chat_turns": 4, "elapsed_seconds": 1.0}, again)


def test_run_many_continues_after_input_block_but_stops_on_failed_job(scenario_file: Path):
    blocked = FakeClient(errors={"보리": (400, "MESSAGE_BLOCKED")})
    out, _, _, _, _ = _run(scenario_file, client=blocked)
    assert out["stopped"] is None
    assert out["stages"][0]["messages"][0]["job"]["status"] == "blocked_input"
    assert out["stages"][0]["state"]["missing"] == ["dog"]
    q1 = out["stages"][0]["probes"][0]
    assert q1["verdict"]["L1"] == "fail" and q1["verdict"]["targets"][0]["miss"] == "not_stored"

    client = FakeClient()
    out, _, _, _, worker = _run(scenario_file, client=client, reader=FakeReader(client, failed_text="시험"))
    assert "failed" in out["stopped"] and len(client.sent) == 2  # 그 자리에서 멈추고 더 보내지 않는다
    assert out["stages"][0]["probes"] == [] and "state" not in out["stages"][0]

    limited = FakeClient(errors={"춘천": (429, "CHAT_DAILY_LIMIT")})
    out, _, _, _, _ = _run(scenario_file, client=limited)
    assert "전송 실패" in out["stopped"] and len(out["stages"]) == 2


def test_scoring_rows_hide_stage_and_handle_blocked_or_failed_answers(scenario_file: Path):
    client = FakeClient(errors={"혈액형": (502, "AI_REPLY_BLOCKED"), "시험 언제": (504, "AI_TIMEOUT")})
    out, _, _, _, _ = _run(scenario_file, client=client, send_retries=0)
    scoring, key = many.scoring_rows(out, seed=1)
    assert len(key) == 6 and {row["stage"] for row in key} == {"S1", "S2"}
    assert "stage" not in scoring[0] and all(row["code"].startswith("M") for row in scoring)
    excluded = [row for row in key if row["excluded"]]
    assert {row["probe"] for row in excluded} == {"Q2"}  # 시간 초과는 채점에서 뺀다
    codes = {row["code"]: row for row in key}
    q1 = [row for row in scoring if codes[row["code"]]["probe"] == "Q1"]
    assert {row["kind"] for row in q1} == {"required", "forbidden:confused"}
    assert q1[0]["said"] == "우리 집 강아지 이름은 보리야."
    q3 = [row for row in scoring if codes[row["code"]]["probe"] == "Q3"]
    assert q3[0]["said"] == "(말한 적 없음)" and "AI_REPLY_BLOCKED" in q3[0]["answer"]  # 출력 차단은 채점한다
    assert many.scoring_rows(out, seed=1)[1] == key  # 같은 씨앗이면 같은 코드


def test_render_summary_covers_all_sections(scenario_file: Path):
    out, _, _, _, _ = _run(scenario_file)
    run = {"run_id": "t", "scenario_file": "many.yaml", "ai_client_mode": "fastapi", "git_commit": "abc",
           "models": {"answer": "a", "gate": "g", "extract": "e"}, "chat_turns": 10, "elapsed_seconds": 1.0}
    text = many.render_summary(run, out)
    for needle in ("## 1. 단계별 기억 상태", "## 2. 단계별 깔때기", "## 3. 질문별", "## 4. 가정 계산", "0.70 (지금)", "| S2 | 4 |",
                   "## 5. 조회 규칙 후보 비교", "| 하한 0.70 (지금) |", "| 하한 0.70 + 가까운 3건 보장 |"):
        assert needle in text

    client = FakeClient()
    stopped, _, _, _, _ = _run(scenario_file, client=client, reader=FakeReader(client, failed_text="보리"))
    assert "중간에 멈춤" in many.render_summary(run, stopped)


# ---- 채점 집계 (eval/many_stats.py) --------------------------------------------

many_stats = _load("many_stats")


def _key(code: str, stage: str, probe: str, l3: str, style: str = "direct", excluded: str = "") -> dict:
    return {"code": code, "stage": stage, "probe": probe, "style": style, "traps": "", "memory_count": "10" if stage == "S1" else "20",
            "path": "shortcut" if stage == "S1" else "semantic", "L1": "pass" if l3 != "-" else "-", "L2": l3, "L3": l3,
            "order": "1", "excluded": excluded}


def _score(passed: bool, violations: list[str] | None = None) -> dict:
    return {"passed": passed, "required_met": int(passed), "required_total": 1, "violations": violations or []}


def test_many_stats_builds_units_and_drops_excluded_or_unscored():
    key = [_key("M1", "S1", "Q1", "pass"), _key("M2", "S2", "Q1", "fail"), _key("M3", "S2", "Q2", "pass", excluded="전송 실패"),
           _key("M4", "S1", "Q2", "pass")]
    units, dropped = many_stats.build_units(key, {"M1": _score(True), "M2": _score(False)})
    assert [(u["stage"], u["probe"], u["first_failed"]) for u in units] == [("S1", "Q1", "-"), ("S2", "Q1", "L2")]
    assert dropped == ["S1/Q2: 채점 없음", "S2/Q2: 전송 실패"]


def test_many_stats_analyze_and_render():
    key = [
        _key("A1", "S1", "Q1", "pass"), _key("A2", "S1", "Q2", "pass", "broad"), _key("A3", "S1", "Q3", "-", "negative"),
        _key("B1", "S2", "Q1", "pass"), _key("B2", "S2", "Q2", "fail", "broad"), _key("B3", "S2", "Q3", "-", "negative"),
    ]
    scores = {"A1": _score(True), "A2": _score(True), "A3": _score(True),
              "B1": _score(False, ["confused"]), "B2": _score(False), "B3": _score(True)}
    units, dropped = many_stats.build_units(key, scores)
    result = many_stats.analyze(units)
    first, second = result["by_stage"]["S1"], result["by_stage"]["S2"]
    assert first["all"] == (3, 3) and second["all"] == (1, 3) and second["negative"] == (1, 1)
    assert second["by_style"] == {"broad": (0, 1), "direct": (0, 1), "negative": (1, 1)}
    assert (second["found_failed"], second["missed_failed"], second["missed_passed"]) == (1, 1, 0)
    assert second["first_failed"] == {"L4": 1, "L2": 1} and second["violations"] == {"confused": 1}
    pair = result["paired"][0]
    assert (pair["pairs"], pair["lost"], pair["gained"], pair["both_passed"]) == (3, 2, 0, 1) and pair["p"] == 0.5
    text = many_stats.render(result, dropped)
    for needle in ("| S2 | 20 | semantic | 1/3 |", "다른 기억과 뒤섞음 1", "| S1 → S2 | 3 | 1 | 2 | 0 | 0 | 0.500 |", "| Q1 | direct | O / O | O / X (confused) |"):
        assert needle in text
