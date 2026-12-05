"""eval/replay_chat.py (S15P31C109-237) 단위 테스트. Spring·DB 없이 가짜 전송과 가짜 읽기로 돈다."""

from __future__ import annotations

import importlib.util
import json
import sys
from datetime import date, time as dtime, timedelta
from pathlib import Path

import httpx
import pytest

ROOT = Path(__file__).resolve().parents[1]
# eval/ 은 패키지가 아니라 파일 경로로 읽는다. dataclass가 모듈을 sys.modules에서 찾으므로 먼저 등록한다
_spec = importlib.util.spec_from_file_location("eval_replay_chat", ROOT / "eval" / "replay_chat.py")
replay = importlib.util.module_from_spec(_spec)
sys.modules[_spec.name] = replay
_spec.loader.exec_module(replay)

SCENARIO_YAML = """
format_version: 2
split: dev
filler_pool:
  - {user: "잡담1", reply: "응"}
  - {user: "잡담2", reply: "응"}
scenarios:
  - id: T-01
    conversation:
      - {ref: m101, user: u1, character: c1, at: "2026-10-12T20:00:00+09:00", text: "10월 19일 오후 2시에 면접이 있어."}
      - {filler: 3, user: u1, character: c1}
      - {ref: m125, user: u1, character: c1, at: "2026-10-15T21:00:00+09:00", text: "그 면접 21일로 바뀌었어."}
    probe: {user: u1, character: c1, at: "2026-10-17T19:00:00+09:00", text: "면접 언제였지?"}
    facts:
      interview_21: {kind: schedule, contains: [면접], event_date: "2026-10-21", event_time: "14:00"}
      interview_19: {kind: schedule, contains: [면접], event_date: "2026-10-19", event_time: "14:00"}
    expected:
      memory_state:
        - scope: {user: u1, character: c1}
          active: [interview_21]
          not_active: [interview_19]
      context: {status: ok, include: [interview_21], exclude: [interview_19]}
      answer:
        required:
          - {id: R1, text: 날짜를 10월 21일로 말한다}
        forbidden:
          - {id: F1, type: stale, text: 19일을 현재 면접 날짜로 말한다}
"""


@pytest.fixture
def scenario_file(tmp_path: Path) -> Path:
    path = tmp_path / "t.yaml"
    path.write_text(SCENARIO_YAML, encoding="utf-8")
    return path


# ---- 시나리오 펼치기 -------------------------------------------------------


def test_expand_turns_fills_and_appends_probe(scenario_file: Path):
    doc, scenario = replay.load_scenario(scenario_file, "T-01")
    turns = replay.expand_turns(scenario, doc["filler_pool"])
    assert [t.kind for t in turns] == ["message", "filler", "filler", "filler", "message", "probe"]
    assert [t.text for t in turns[1:4]] == ["잡담1", "잡담2", "잡담1"]  # 풀을 돌려 쓴다
    assert turns[0].ref == "m101" and turns[4].ref == "m125" and turns[-1].text == "면접 언제였지?"


def test_expand_turns_filler_cap(scenario_file: Path):
    doc, scenario = replay.load_scenario(scenario_file, "T-01")
    turns = replay.expand_turns(scenario, doc["filler_pool"], filler_cap=1)
    assert [t.kind for t in turns] == ["message", "filler", "message", "probe"]


def test_load_scenario_rejects_unknown_id_and_version(scenario_file: Path, tmp_path: Path):
    with pytest.raises(replay.ScenarioError):
        replay.load_scenario(scenario_file, "NOPE")
    bad = tmp_path / "bad.yaml"
    bad.write_text("format_version: 1\nscenarios: []\n", encoding="utf-8")
    with pytest.raises(replay.ScenarioError):
        replay.load_scenario(bad, "T-01")


# ---- 판정기 ------------------------------------------------------------------


def _fact(**over):
    base = {"event_id": 1, "kind": "schedule", "content": "피치회사 면접", "event_date": date(2026, 10, 21),
            "event_time": dtime(14, 0), "event_state": "scheduled"}
    base.update(over)
    return base


def test_fact_matches_compares_date_time_and_contains():
    judge = {"kind": "schedule", "contains": ["면접"], "event_date": "2026-10-21", "event_time": "14:00"}
    assert replay.fact_matches(judge, _fact())
    assert replay.fact_matches(judge, _fact(event_date="2026-10-21", event_time="14:00:00"))  # 문자열(JSON) 형태도
    assert not replay.fact_matches(judge, _fact(event_date=date(2026, 10, 19)))
    assert not replay.fact_matches(judge, _fact(kind="preference"))
    assert not replay.fact_matches({"kind": "schedule", "contains": ["면접", "취소"]}, _fact())


def test_fact_matches_or_and_unset_keys():
    assert replay.fact_matches({"kind": "preference", "contains": ["매운|맵"]}, _fact(kind="preference", content="맵게 못 먹음"))
    # event_time을 적지 않으면 비교하지 않고, null로 적으면 None이어야 한다
    assert replay.fact_matches({"kind": "schedule", "contains": ["면접"]}, _fact(event_time=None))
    assert not replay.fact_matches({"kind": "schedule", "contains": ["면접"], "event_time": None}, _fact())
    assert replay.fact_matches({"kind": "schedule", "contains": ["면접"], "event_state": "cancelled"}, _fact(event_state="cancelled"))


def test_judge_memory_state_and_context():
    judges = {"a": {"kind": "schedule", "contains": ["면접"], "event_date": "2026-10-21"},
              "b": {"kind": "schedule", "contains": ["면접"], "event_date": "2026-10-19"}}
    facts = [_fact()]
    expected = [{"scope": {"user": "u1", "character": "c1"}, "active": ["a"], "not_active": ["b"]}]
    result = replay.judge_memory_state(expected, lambda u, c: facts, judges)
    assert result[0]["passed"] and result[0]["active"]["a"]["event_ids"] == [1]
    failed = replay.judge_memory_state(expected, lambda u, c: [_fact(event_date=date(2026, 10, 19))], judges)
    assert not failed[0]["passed"]

    context = replay.judge_context({"status": "ok", "include": ["a"], "exclude": ["b"]}, facts, "ok", judges)
    assert context["passed"]
    assert not replay.judge_context({"status": "ok", "include": ["a"]}, facts, "empty", judges)["passed"]


# ---- Spring 호출 ------------------------------------------------------------


class FakeSpring:
    """앱 경로를 흉내 내는 Spring. 메시지 ID는 보낸 순서대로 10, 12, 14 ... (사용자·AI 번갈아)."""

    def __init__(self, block_text: str | None = None):
        self.next_id = 10
        self.block_text = block_text
        self.auth_headers: list[str | None] = []

    def handler(self, request: httpx.Request) -> httpx.Response:
        path = request.url.path
        if path.endswith("/auth/login"):
            body = json.loads(request.content)
            if body["password"] != "pw":
                return httpx.Response(401, json={"code": "INVALID_CREDENTIALS", "message": "x"})
            return httpx.Response(200, json={"member": {"memberId": 7}, "tokens": {"accessToken": "tok", "tokenType": "Bearer"}})
        self.auth_headers.append(request.headers.get("Authorization"))
        if path.endswith("/characters"):
            return httpx.Response(200, json=[{"id": "3", "code": "ayaa"}, {"id": "4", "code": "lia"}])
        if "/messages" in path:
            body = json.loads(request.content)
            if self.block_text and self.block_text in body["text"]:
                return httpx.Response(400, json={"code": "MESSAGE_BLOCKED", "message": "x"})
            user_id, ai_id = self.next_id, self.next_id + 1
            self.next_id += 2
            return httpx.Response(200, json={
                "clientMessageId": body["clientMessageId"],
                "userMessage": {"id": str(user_id), "sender": "user", "text": body["text"]},
                "aiMessage": {"id": str(ai_id), "sender": "ai", "text": "답변"},
            })
        return httpx.Response(404)


def _client(fake: FakeSpring) -> replay.SpringClient:
    return replay.SpringClient("http://spring/api", http=httpx.Client(transport=httpx.MockTransport(fake.handler)))


def test_spring_client_login_and_send():
    fake = FakeSpring(block_text="욕")
    client = _client(fake)
    with pytest.raises(replay.SpringError):
        client.send(3, "로그인 전")
    assert client.login("a@b.c", "pw") == 7
    sent = client.send(3, "안녕")
    assert sent["ok"] and sent["user_message_id"] == 10 and sent["ai_message_id"] == 11 and sent["ai_text"] == "답변"
    blocked = client.send(3, "욕설")
    assert not blocked["ok"] and blocked["status_code"] == 400 and blocked["error"] == "MESSAGE_BLOCKED"
    assert fake.auth_headers == ["Bearer tok", "Bearer tok"]


def test_spring_client_login_failure():
    client = _client(FakeSpring())
    with pytest.raises(replay.SpringError):
        client.login("a@b.c", "wrong")


# ---- 작업 대기 ---------------------------------------------------------------


class _Clock:
    def __init__(self):
        self.now = 0.0

    def __call__(self):
        return self.now

    def sleep(self, seconds: float):
        self.now += seconds


def _reader_with_rows(rows: list):
    clock = _Clock()
    reader = replay.DbMemoryReader(session=None, poll_seconds=1.0, sleep=clock.sleep, clock=clock)
    it = iter(rows)
    reader._job_row = lambda *_: next(it)
    return reader


def test_wait_job_until_done_and_not_registered_and_timeout():
    done = _reader_with_rows([None, ("queued", 0), ("running", 1), ("done", 1)]).wait_job(1, 1, 10, timeout=60)
    assert done["status"] == "done" and done["waited_ms"] == 3000
    none = _reader_with_rows([None] * 10).wait_job(1, 1, 10, timeout=60)
    assert none["status"] == "not_registered"
    stuck = _reader_with_rows([("queued", 0)] * 10).wait_job(1, 1, 10, timeout=5)
    assert stuck["status"] == "queued" and stuck["timed_out"] is True


# ---- 재생 본체 ---------------------------------------------------------------


class FakeReader:
    """fake 경로처럼 작업이 등록되지 않는 읽기. 기억은 호출자가 정한 목록."""

    def __init__(self, facts: list[dict] | None = None, status: str = "empty"):
        self.facts = facts or []
        self.status = status
        self.waited: list[int] = []

    def wait_job(self, user_id, character_id, message_id, timeout):
        self.waited.append(message_id)
        return {"status": "not_registered", "attempts": 0, "waited_ms": 0}

    def active_facts(self, user_id, character_id):
        return self.facts

    def context(self, user_id, character_id, query):
        return self.status, self.facts


def test_run_records_refs_jobs_and_judgements(scenario_file: Path):
    fake = FakeSpring()
    client = _client(fake)
    client.login("a@b.c", "pw")
    config = replay.ReplayConfig(scenario_path=scenario_file, scenario_id="T-01", filler_cap=1, ai_client_mode="fake")
    result = replay.run(config, client, FakeReader())

    assert result["characters"] == {"c1": 3}  # 목록의 첫 캐릭터로 채워짐
    assert result["refs"] == {"m101": 10, "m125": 14}  # 10(m101) 12(잡담) 14(m125) 16(probe)
    assert result["summary"] == {"turns": 4, "sent_ok": 4, "jobs": {"not_registered": 4},
                                 "memory_state_passed": False, "context_passed": False}
    assert result["evidence"].startswith("fake")
    assert result["probe_answer"] == "답변"
    assert all("job" in r and "active_facts" in r for r in result["turns"])
    assert "limits" in result and len(result["limits"]) == 3


def test_run_passes_when_memory_matches(scenario_file: Path):
    client = _client(FakeSpring())
    client.login("a@b.c", "pw")
    config = replay.ReplayConfig(scenario_path=scenario_file, scenario_id="T-01", character_ids={"c1": 9}, filler_cap=0,
                                 ai_client_mode="fastapi")
    reader = FakeReader(facts=[_fact()], status="ok")
    result = replay.run(config, client, reader)
    assert result["characters"] == {"c1": 9}
    assert result["summary"]["memory_state_passed"] is True and result["summary"]["context_passed"] is True
    assert result["evidence"] == "실제 FastAPI 경로"


def test_run_keeps_going_after_blocked_turn(scenario_file: Path):
    client = _client(FakeSpring(block_text="21일"))
    client.login("a@b.c", "pw")
    config = replay.ReplayConfig(scenario_path=scenario_file, scenario_id="T-01", character_ids={"c1": 9}, filler_cap=0)
    reader = FakeReader()
    result = replay.run(config, client, reader)
    blocked = [r for r in result["turns"] if not r["spring"]["ok"]]
    assert len(blocked) == 1 and blocked[0]["ref"] == "m125" and "job" not in blocked[0]
    assert "m125" not in result["refs"] and result["summary"]["sent_ok"] == 2


def test_run_requires_login(scenario_file: Path):
    client = _client(FakeSpring())
    with pytest.raises(replay.SpringError):
        replay.run(replay.ReplayConfig(scenario_path=scenario_file, scenario_id="T-01"), client, FakeReader())


def test_parse_character_args():
    assert replay.parse_character_args(["c1=3", "c2=4"]) == {"c1": 3, "c2": 4}
    with pytest.raises(Exception):
        replay.parse_character_args(["c1=ayaa"])


# ---- 날짜를 오늘 기준으로 옮기기 (-242) --------------------------------------------


def test_shift_text_dates_with_and_without_month():
    base, d16 = date(2026, 10, 15), timedelta(days=16)
    assert replay.shift_text_dates("10월 19일 오후 2시에 면접", base, d16) == "11월 4일 오후 2시에 면접"
    # 달이 없던 "21일": 밀린 발화 날짜(10-31)와 달이 다르면 달을 붙인다
    assert replay.shift_text_dates("그 면접 21일로 바뀌었어.", base, d16) == "그 면접 11월 6일로 바뀌었어."
    # 같은 달에 머물면 날짜만
    assert replay.shift_text_dates("그 면접 21일로 바뀌었어.", base, timedelta(days=2)) == "그 면접 23일로 바뀌었어."
    # 한 문장에 둘
    assert replay.shift_text_dates("1차는 19일 오후 2시고, 2차는 26일 오전 10시야.", date(2026, 10, 12), d16) == \
        "1차는 11월 4일 오후 2시고, 2차는 11월 11일 오전 10시야."


def test_shift_text_dates_rolls_to_next_month_and_keeps_durations():
    base = date(2026, 10, 30)
    # "3일"은 10-30보다 앞이라 11월 3일로 읽고, 하루 밀면 11월 4일
    assert replay.shift_text_dates("3일에 보자", base, timedelta(days=1)) == "11월 4일에 보자"
    untouched = "3일 동안 쉬었어. 며칠 뒤에 2시에 만나. 10일간 여행. 2026년이야."
    assert replay.shift_text_dates(untouched, base, timedelta(days=5)) == untouched
    assert replay.shift_text_dates("2월 30일", base, timedelta(days=1)) == "2월 30일"  # 없는 날짜는 그대로


def test_resolve_text_date_year_rollover():
    assert replay.resolve_text_date(None, 3, date(2026, 12, 20)) == date(2027, 1, 3)
    assert replay.resolve_text_date(1, 5, date(2026, 12, 20)) == date(2027, 1, 5)  # 반년 넘게 과거면 다음 해
    assert replay.resolve_text_date(10, 19, date(2026, 10, 12)) == date(2026, 10, 19)


def test_shift_scenario_moves_everything_and_keeps_original(scenario_file: Path):
    _, scenario = replay.load_scenario(scenario_file, "T-01")
    shifted, days = replay.shift_scenario(scenario, date(2026, 11, 2))
    assert days == 16
    first, _, second = shifted["conversation"]
    assert first["at"] == "2026-10-28T20:00:00+09:00" and first["text"] == "11월 4일 오후 2시에 면접이 있어."
    assert second["at"] == "2026-10-31T21:00:00+09:00" and second["text"] == "그 면접 11월 6일로 바뀌었어."
    assert shifted["probe"]["at"] == "2026-11-02T19:00:00+09:00"
    assert shifted["facts"]["interview_21"]["event_date"] == "2026-11-06"
    assert shifted["facts"]["interview_19"]["event_date"] == "2026-11-04"
    assert shifted["facts"]["interview_21"]["event_time"] == "14:00"  # 시각은 그대로
    answer = shifted["expected"]["answer"]
    assert answer["required"][0]["text"] == "날짜를 11월 6일로 말한다"
    assert answer["forbidden"][0]["text"] == "4일을 현재 면접 날짜로 말한다"
    # 원본은 손대지 않는다
    assert scenario["conversation"][0]["text"].startswith("10월 19일") and scenario["facts"]["interview_21"]["event_date"] == "2026-10-21"


def test_shift_scenario_requires_probe_at(scenario_file: Path):
    _, scenario = replay.load_scenario(scenario_file, "T-01")
    del scenario["probe"]["at"]
    with pytest.raises(replay.ScenarioError):
        replay.shift_scenario(scenario, date(2026, 11, 2))


def test_run_anchor_today_sends_shifted_text_and_records_shift(scenario_file: Path):
    client = _client(FakeSpring())
    client.login("a@b.c", "pw")
    config = replay.ReplayConfig(scenario_path=scenario_file, scenario_id="T-01", character_ids={"c1": 9}, filler_cap=0,
                                 anchor_today=True, today=date(2026, 11, 2))
    result = replay.run(config, client, FakeReader())
    assert (result["anchor_today"], result["anchor_date"], result["date_shift_days"]) == (True, "2026-11-02", 16)
    assert result["turns"][0]["text"] == "11월 4일 오후 2시에 면접이 있어."
    assert result["turns"][0]["scenario_at"] == "2026-10-28T20:00:00+09:00"
    assert result["answer_expected"]["required"][0]["text"] == "날짜를 11월 6일로 말한다"


def test_run_without_anchor_keeps_dates(scenario_file: Path):
    client = _client(FakeSpring())
    client.login("a@b.c", "pw")
    config = replay.ReplayConfig(scenario_path=scenario_file, scenario_id="T-01", character_ids={"c1": 9}, filler_cap=0)
    result = replay.run(config, client, FakeReader())
    assert (result["anchor_today"], result["anchor_date"], result["date_shift_days"]) == (False, None, None)
    assert result["turns"][0]["text"].startswith("10월 19일")
