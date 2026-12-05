"""Spring 경유 대화 재생 (S15P31C109-237). 담당: 윤성용

무엇을 하나
- 시나리오 yaml(eval/scenarios, 형식 버전 2)의 대화를 앱이 보내듯 Spring `POST /chats/{characterId}/messages`로
  한 턴씩 보낸다. ref(m101 같은 이름표)는 Spring이 발급한 실제 메시지 ID에 연결한다.
- 턴마다 Spring 메시지 ID, `ai.memory_jobs` 작업 상태(제한 시간 안에 done이 되는지 대기), 활성 기억 요약을 남긴다.
- 대화가 끝나면 `expected.memory_state`를 facts 판정기로 자동 채점한다(가이드 4.2절 L1).
  probe는 마지막 턴으로 보내고, 질문 문장으로 `get_context`를 불러 `expected.context`의 include/exclude를 판정한다(L2·L3,
  임베딩 없이). 답변 원문은 사람 채점용으로만 남긴다(L4).
- 행 전체를 덤프하지 않는다. ID·상태·날짜·시각과 기대값 일치 여부만 적는다.

단위 실험(extraction_sample.py)과 다른 점. 결과 파일 `limits`에도 같이 적힌다.
- Spring이 `peachtalk.ai.client=fake`면 FastAPI가 불리지 않아 memory_jobs 행이 생기지 않는다.
  이때 작업 상태는 `not_registered`로 적고 실패로 치지 않는다. 가짜 경로가 끝까지 도는 것은 연동 증거가 아니다.
- yaml의 `at`(발화 시각)은 Spring이 받지 않는다. 메시지 시각은 서버 시간이 되고, "다음 주" 같은 상대 표현은 오늘 기준으로 풀린다.
  `--anchor-today`를 켜면 probe 날짜가 오늘이 되도록 시나리오의 날짜(at·문장 속 날짜·event_date·채점 문구)를 같은 일수만큼
  민다(-242). 요일은 바뀌므로 "다음 주"·"수요일" 같은 말은 어긋날 수 있다. 끄면(기본) 날짜를 손대지 않는다.
- `default_reply` 고정 답변을 넣을 수 없다. 실제 경로에서는 AI가 답변을 만들므로 추출 입력의 직전 턴이 단위 실험과 다르다.

실행 (ai-service 폴더. `.env`의 DATABASE_URL로 ai 스키마를 읽는다. 로그인 정보는 환경 변수로만 받고 파일에 남기지 않는다)
    REPLAY_EMAIL=... REPLAY_PASSWORD=... python eval/replay_chat.py --scenario DEV-02 --character c1=1
    python eval/replay_chat.py --scenario DEV-02 --filler-cap 2        # 잡담 30턴을 2턴으로 줄여 빨리 돈다(결과에 표시)
    python eval/replay_chat.py --scenario DEV-02 --base-url http://localhost:8080/api --job-timeout 90
    python eval/replay_chat.py --scenario DEV-02 --ai-client fastapi --anchor-today   # 실제 경로에서 날짜를 오늘 기준으로
"""

from __future__ import annotations

import argparse
import json
import os
import re
import sys
import time
import uuid
from dataclasses import dataclass, field
import copy
from datetime import date, datetime, timedelta, timezone
from pathlib import Path
from typing import Any, Callable, Protocol

import httpx
import yaml
from sqlalchemy import create_engine, select
from sqlalchemy.orm import Session

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT))

from app.core.config import get_settings  # noqa: E402
from app.memory import service  # noqa: E402
from app.memory.context import get_context  # noqa: E402
from app.memory.models import MemoryJob  # noqa: E402
from app.memory.schemas import ContextRequest  # noqa: E402

SUPPORTED_FORMAT = 2
JOB_FINAL = {"done", "failed"}
NOT_REGISTERED_GRACE_SECONDS = 3.0

LIMITS = [
    "fake 클라이언트면 memory_jobs 행이 생기지 않아 작업 상태가 not_registered로 남는다. 연동 증거가 아니다.",
    "yaml의 at(발화 시각)은 Spring이 받지 않는다. 메시지 시각은 서버 시간이고 상대 날짜 표현은 오늘 기준이다. "
    "--anchor-today는 날짜를 오늘 기준으로 밀지만 요일은 지키지 않는다.",
    "default_reply 고정 답변을 넣을 수 없다. 실제 경로에서는 AI가 답변을 만든다.",
]


# ---------------------------------------------------------------------------
# 1. 시나리오 읽기·펼치기
# ---------------------------------------------------------------------------


@dataclass
class Turn:
    """Spring에 보낼 사용자 메시지 하나."""

    kind: str  # message | filler | probe
    user: str  # 별칭 u1
    character: str  # 별칭 c1
    text: str
    ref: str | None = None
    at: str | None = None  # yaml의 발화 시각. 기록용. Spring은 받지 않는다


class ScenarioError(ValueError):
    pass


def load_scenario(path: Path, scenario_id: str) -> tuple[dict, dict]:
    """파일 전체(doc)와 시나리오 하나를 돌려준다. 형식 버전이 다르면 거부한다."""
    doc = yaml.safe_load(path.read_text(encoding="utf-8"))
    if not isinstance(doc, dict) or doc.get("format_version") != SUPPORTED_FORMAT:
        raise ScenarioError(f"format_version {SUPPORTED_FORMAT}만 지원한다: {path}")
    for scenario in doc.get("scenarios") or []:
        if scenario.get("id") == scenario_id:
            for key in ("conversation", "probe", "facts", "expected"):
                if key not in scenario:
                    raise ScenarioError(f"{scenario_id}: '{key}'가 없다")
            return doc, scenario
    raise ScenarioError(f"시나리오 {scenario_id}를 {path}에서 찾지 못했다")


def expand_turns(scenario: dict, filler_pool: list[dict], filler_cap: int | None = None) -> list[Turn]:
    """conversation의 filler: N을 잡담 N턴으로 펼치고 마지막에 probe를 붙인다. filler_cap은 한 묶음당 상한."""
    turns: list[Turn] = []
    pool_index = 0
    for entry in scenario["conversation"]:
        if "filler" in entry:
            if not filler_pool:
                raise ScenarioError("filler를 쓰려면 filler_pool이 있어야 한다")
            count = int(entry["filler"])
            if filler_cap is not None:
                count = min(count, filler_cap)
            for _ in range(count):
                item = filler_pool[pool_index % len(filler_pool)]
                pool_index += 1
                turns.append(Turn(kind="filler", user=entry["user"], character=entry["character"], text=item["user"]))
        else:
            turns.append(Turn(kind="message", user=entry["user"], character=entry["character"], text=entry["text"],
                              ref=entry.get("ref"), at=entry.get("at")))
    probe = scenario["probe"]
    turns.append(Turn(kind="probe", user=probe["user"], character=probe["character"], text=probe["text"], at=probe.get("at")))
    return turns


# ---------------------------------------------------------------------------
# 1b. 날짜를 오늘 기준으로 옮기기 (S15P31C109-242)
#
# 시나리오는 "10월 17일 세계"의 고정 날짜로 적혀 있는데 Spring·FastAPI는 진짜 시계를 쓴다. 그대로 보내면 "10월 19일 면접"이
# 이미 지난 일이 된다. probe의 at이 오늘이 되도록 모든 날짜를 같은 일수만큼 민다. 서비스 코드는 손대지 않는다.
# ---------------------------------------------------------------------------

# "10월 19일" 또는 "21일". 앞에 숫자가 더 붙어 있거나(2026일) 뒤에 기간 표현이 오면(3일 동안, 며칠 뒤) 날짜가 아니다
_DATE_IN_TEXT = re.compile(r"(?<!\d)(?:(?P<month>\d{1,2})월\s*)?(?P<day>\d{1,2})일(?!\s*(?:동안|간|째|뒤|후|전|만에|안에|마다|씩))")


def _safe_date(year: int, month: int, day: int) -> date | None:
    try:
        return date(year, month, day)
    except ValueError:
        return None


def resolve_text_date(month: int | None, day: int, base: date) -> date | None:
    """문장 속 날짜를 실제 날짜로. 달이 없으면 base(그 발화의 날짜)의 달, base보다 앞이면 다음 달.
    달이 있으면 base와 같은 해, 반년 넘게 과거면 다음 해. 없는 날짜(2월 30일)는 None."""
    year = base.year
    if month is None:
        candidate = _safe_date(year, base.month, day)
        if candidate is not None and candidate < base:
            year, month = (year + 1, 1) if base.month == 12 else (year, base.month + 1)
            candidate = _safe_date(year, month, day)
        return candidate
    candidate = _safe_date(year, month, day)
    if candidate is not None and (base - candidate).days > 180:
        candidate = _safe_date(year + 1, month, day)
    return candidate


def shift_text_dates(text: str, base: date, delta: timedelta) -> str:
    """문장 속 날짜를 delta만큼 민다. 달이 없던 날짜는 밀린 발화 날짜와 같은 달이면 날짜만, 달이 바뀌면 "11월 6일"처럼 달을 붙인다."""
    new_base = base + delta

    def _replace(match: re.Match) -> str:
        month = int(match.group("month")) if match.group("month") else None
        resolved = resolve_text_date(month, int(match.group("day")), base)
        if resolved is None:
            return match.group(0)
        moved = resolved + delta
        if month is not None or moved.month != new_base.month:
            return f"{moved.month}월 {moved.day}일"
        return f"{moved.day}일"

    return _DATE_IN_TEXT.sub(_replace, text)


def _shift_iso(value: str, delta: timedelta) -> str:
    return (datetime.fromisoformat(value) + delta).isoformat()


def shift_scenario(scenario: dict, today: date) -> tuple[dict, int]:
    """probe.at의 날짜가 today가 되도록 시나리오 전체를 민 복사본과 민 일수를 돌려준다. 원본은 바꾸지 않는다."""
    probe_at = scenario.get("probe", {}).get("at")
    if not probe_at:
        raise ScenarioError("--anchor-today를 쓰려면 probe.at이 있어야 한다")
    probe_date = datetime.fromisoformat(probe_at).date()
    delta = today - probe_date
    shifted = copy.deepcopy(scenario)

    def _shift_entry(entry: dict) -> None:
        base = datetime.fromisoformat(entry["at"]).date() if entry.get("at") else probe_date
        for key in ("text", "reply"):
            if entry.get(key):
                entry[key] = shift_text_dates(entry[key], base, delta)
        if entry.get("at"):
            entry["at"] = _shift_iso(entry["at"], delta)

    for entry in shifted["conversation"]:
        if "filler" not in entry:
            _shift_entry(entry)
    _shift_entry(shifted["probe"])
    for judge in shifted.get("facts", {}).values():
        if judge.get("event_date"):
            judge["event_date"] = (date.fromisoformat(judge["event_date"]) + delta).isoformat()
    answer = shifted.get("expected", {}).get("answer") or {}
    for group in ("required", "forbidden"):
        for item in answer.get(group) or []:
            if item.get("text"):
                item["text"] = shift_text_dates(item["text"], probe_date, delta)
    return shifted, delta.days


# ---------------------------------------------------------------------------
# 2. 판정기 (가이드 3.4절). 기억 하나를 dict로 받아 맞는지 본다
# ---------------------------------------------------------------------------

_UNSET = object()


def fact_matches(judge: dict, fact: dict) -> bool:
    """kind가 같고, contains의 모든 항목("|"는 또는)이 content에 있고, 적힌 date/time/state가 같아야 맞다."""
    if judge.get("kind") is not None and fact.get("kind") != judge["kind"]:
        return False
    content = fact.get("content") or ""
    for item in judge.get("contains") or []:
        if not any(alt and alt in content for alt in str(item).split("|")):
            return False
    for key in ("event_date", "event_time", "event_state"):
        wanted = judge.get(key, _UNSET)
        if wanted is _UNSET:
            continue
        if _normalize(fact.get(key)) != _normalize(wanted):
            return False
    return True


def _normalize(value: Any) -> str | None:
    """date·time 객체와 "YYYY-MM-DD"·"HH:MM" 문자열을 같은 모양으로 맞춘다."""
    if value is None:
        return None
    if hasattr(value, "isoformat"):
        text = value.isoformat()
    else:
        text = str(value)
    return text[:5] if re.fullmatch(r"\d{2}:\d{2}(:\d{2})?", text) else text


def judge_memory_state(expected: list[dict], facts_by_scope: Callable[[str, str], list[dict]], judges: dict) -> list[dict]:
    """expected.memory_state의 범위마다 active는 1개 이상, not_active는 0개여야 통과."""
    results = []
    for entry in expected:
        scope = entry["scope"]
        facts = facts_by_scope(scope["user"], scope["character"])
        item: dict[str, Any] = {"scope": scope, "fact_count": len(facts), "active": {}, "not_active": {}, "passed": True}
        for name in entry.get("active") or []:
            hits = [f["event_id"] for f in facts if fact_matches(judges[name], f)]
            item["active"][name] = {"passed": bool(hits), "event_ids": hits}
            item["passed"] &= bool(hits)
        for name in entry.get("not_active") or []:
            hits = [f["event_id"] for f in facts if fact_matches(judges[name], f)]
            item["not_active"][name] = {"passed": not hits, "event_ids": hits}
            item["passed"] &= not hits
        results.append(item)
    return results


def judge_context(expected: dict, context_facts: list[dict], status: str, judges: dict) -> dict:
    """expected.context: status가 같고 include는 1개 이상, exclude는 0개."""
    result: dict[str, Any] = {"status": status, "expected_status": expected.get("status"), "include": {}, "exclude": {}}
    passed = expected.get("status") in (None, status)
    for name in expected.get("include") or []:
        hits = [f["event_id"] for f in context_facts if fact_matches(judges[name], f)]
        result["include"][name] = {"passed": bool(hits), "event_ids": hits}
        passed &= bool(hits)
    for name in expected.get("exclude") or []:
        hits = [f["event_id"] for f in context_facts if fact_matches(judges[name], f)]
        result["exclude"][name] = {"passed": not hits, "event_ids": hits}
        passed &= not hits
    result["passed"] = passed
    return result


# ---------------------------------------------------------------------------
# 3. Spring 호출. 앱이 하는 것과 같은 경로
# ---------------------------------------------------------------------------


class SpringError(RuntimeError):
    pass


class SpringClient:
    """로그인 → 캐릭터 목록 → 메시지 전송. 토큰은 메모리에만 둔다."""

    def __init__(self, base_url: str, http: httpx.Client | None = None, timeout: float = 40.0):
        self.base_url = base_url.rstrip("/")
        self.http = http or httpx.Client(timeout=timeout)
        self.member_id: int | None = None
        self._token: str | None = None

    def login(self, email: str, password: str) -> int:
        response = self.http.post(f"{self.base_url}/auth/login", json={"email": email, "password": password})
        if response.status_code != 200:
            raise SpringError(f"로그인 실패 {response.status_code}: {_short(response.text)}")
        body = response.json()
        self._token = body["tokens"]["accessToken"]
        self.member_id = int(body["member"]["memberId"])
        return self.member_id

    def characters(self) -> list[dict]:
        response = self.http.get(f"{self.base_url}/characters", headers=self._headers())
        if response.status_code != 200:
            raise SpringError(f"캐릭터 목록 실패 {response.status_code}: {_short(response.text)}")
        return response.json()

    def send(self, character_id: int, text: str) -> dict:
        """한 턴 전송. 차단·오류도 예외 대신 결과로 돌려준다(시나리오는 계속 간다)."""
        started = time.perf_counter()
        client_message_id = str(uuid.uuid4())
        try:
            response = self.http.post(
                f"{self.base_url}/chats/{character_id}/messages",
                json={"text": text, "clientMessageId": client_message_id},
                headers=self._headers(),
            )
        except httpx.HTTPError as exc:
            return {"ok": False, "status_code": None, "error": f"{type(exc).__name__}: {exc}"[:200],
                    "elapsed_ms": _ms(started)}
        result: dict[str, Any] = {"ok": response.status_code == 200, "status_code": response.status_code, "elapsed_ms": _ms(started)}
        try:
            body = response.json()
        except ValueError:
            result["error"] = _short(response.text)
            return result
        if response.status_code == 200:
            result["user_message_id"] = int(body["userMessage"]["id"])
            result["ai_message_id"] = int(body["aiMessage"]["id"])
            result["ai_text"] = body["aiMessage"]["text"]
        else:
            # 400 MESSAGE_BLOCKED(입력 차단), 502 AI_REPLY_BLOCKED(출력 차단)는 사용자 메시지가 저장됐을 수 있으나
            # 응답에 ID가 없다. 기억 작업 추적은 못 하고 코드만 남긴다.
            result["error"] = body.get("code") or _short(response.text)
        return result

    def _headers(self) -> dict[str, str]:
        if not self._token:
            raise SpringError("로그인이 먼저다")
        return {"Authorization": f"Bearer {self._token}"}


def _short(text: str, limit: int = 200) -> str:
    return text.replace("\n", " ")[:limit]


def _ms(started: float) -> int:
    return int((time.perf_counter() - started) * 1000)


# ---------------------------------------------------------------------------
# 4. ai 스키마 읽기. 기억 작업 대기와 활성 기억 요약. 쓰지 않는다
# ---------------------------------------------------------------------------


class MemoryReader(Protocol):
    def wait_job(self, user_id: int, character_id: int, message_id: int, timeout: float) -> dict: ...
    def active_facts(self, user_id: int, character_id: int) -> list[dict]: ...
    def context(self, user_id: int, character_id: int, query: str) -> tuple[str, list[dict]]: ...


class DbMemoryReader:
    def __init__(self, session: Session, poll_seconds: float = 1.0,
                 sleep: Callable[[float], None] = time.sleep, clock: Callable[[], float] = time.perf_counter):
        self.session = session
        self.poll_seconds = poll_seconds
        self.sleep = sleep
        self.clock = clock

    def _job_row(self, user_id: int, character_id: int, message_id: int) -> tuple[str, int] | None:
        self.session.rollback()  # 매번 새 스냅샷으로 읽는다
        row = self.session.execute(
            select(MemoryJob.status, MemoryJob.attempts).where(
                MemoryJob.user_id == user_id, MemoryJob.character_id == character_id,
                MemoryJob.source_message_id == message_id,
            )
        ).first()
        return None if row is None else (row.status, row.attempts)

    def wait_job(self, user_id: int, character_id: int, message_id: int, timeout: float) -> dict:
        """done·failed가 될 때까지 기다린다. grace 안에 행이 없으면 not_registered(fake 경로 또는 입력 차단)."""
        started = self.clock()
        last: dict | None = None
        while True:
            row = self._job_row(user_id, character_id, message_id)
            elapsed = self.clock() - started
            if row is not None:
                last = {"status": row[0], "attempts": row[1]}
                if row[0] in JOB_FINAL:
                    return {**last, "waited_ms": int(elapsed * 1000)}
            elif elapsed >= NOT_REGISTERED_GRACE_SECONDS:
                return {"status": "not_registered", "attempts": 0, "waited_ms": int(elapsed * 1000)}
            if elapsed >= timeout:
                return {**(last or {"status": "missing", "attempts": 0}), "timed_out": True, "waited_ms": int(elapsed * 1000)}
            self.sleep(self.poll_seconds)

    def active_facts(self, user_id: int, character_id: int) -> list[dict]:
        self.session.rollback()
        return [_fact_summary(f.model_dump(mode="json")) for f in service.list_active_events(self.session, user_id, character_id).facts]

    def context(self, user_id: int, character_id: int, query: str) -> tuple[str, list[dict]]:
        self.session.rollback()
        settings = get_settings()
        from zoneinfo import ZoneInfo

        now = datetime.now(ZoneInfo(settings.app_timezone))
        result = get_context(self.session, ContextRequest(user_id=user_id, character_id=character_id, query=query), now=now, embedder=None)
        return result.status, [_fact_summary(f.model_dump(mode="json")) for f in result.facts]


def _fact_summary(fact: dict) -> dict:
    """판정에 필요한 열만. content는 80자까지."""
    return {
        "event_id": fact["event_id"], "version": fact.get("version"), "kind": fact["kind"],
        "content": (fact.get("content") or "")[:80],
        "event_date": fact.get("event_date"), "event_time": fact.get("event_time"), "event_state": fact.get("event_state"),
    }


# ---------------------------------------------------------------------------
# 5. 재생 본체
# ---------------------------------------------------------------------------


@dataclass
class ReplayConfig:
    scenario_path: Path
    scenario_id: str
    character_ids: dict[str, int] = field(default_factory=dict)  # 별칭 c1 → Spring 캐릭터 ID
    filler_cap: int | None = None
    job_timeout: float = 60.0
    ai_client_mode: str = "unknown"  # fake | fastapi | unknown. 사람이 적어 준 값. 결과 해석용
    anchor_today: bool = False  # 시나리오 날짜를 오늘 기준으로 민다(-242)
    today: date | None = None  # anchor_today의 기준 날짜. 없으면 이 PC의 오늘. 테스트에서 고정용


def resolve_characters(aliases: set[str], given: dict[str, int], client: SpringClient) -> dict[str, int]:
    """명시된 별칭은 그대로, 없는 별칭은 캐릭터 목록의 첫 캐릭터로 채우고 경고한다."""
    resolved = dict(given)
    missing = sorted(aliases - set(resolved))
    if missing:
        characters = client.characters()
        if not characters:
            raise SpringError("캐릭터 목록이 비어 있다. --character c1=<id>로 직접 지정한다")
        first = int(characters[0]["id"])
        for alias in missing:
            resolved[alias] = first
            print(f"경고: 별칭 {alias}에 캐릭터 ID가 없어 첫 캐릭터 {first}({characters[0].get('code')})를 쓴다")
    return resolved


def run(config: ReplayConfig, client: SpringClient, reader: MemoryReader) -> dict:
    """로그인은 끝난 client를 받는다. 턴을 순서대로 보내고 기록·판정을 돌려준다."""
    doc, scenario = load_scenario(config.scenario_path, config.scenario_id)
    anchor_date = (config.today or date.today()) if config.anchor_today else None
    date_shift_days = None
    if anchor_date is not None:
        scenario, date_shift_days = shift_scenario(scenario, anchor_date)
    turns = expand_turns(scenario, doc.get("filler_pool") or [], config.filler_cap)
    if client.member_id is None:
        raise SpringError("로그인이 먼저다")
    users = {t.user for t in turns}
    if len(users) != 1:
        raise ScenarioError(f"로그인 계정 하나로는 사용자 별칭 하나만 재생한다: {sorted(users)}")
    user_alias = users.pop()
    characters = resolve_characters({t.character for t in turns}, config.character_ids, client)
    user_id = client.member_id

    refs: dict[str, int] = {}
    records: list[dict] = []
    probe_answer: str | None = None
    for index, turn in enumerate(turns, start=1):
        character_id = characters[turn.character]
        sent = client.send(character_id, turn.text)
        record: dict[str, Any] = {"turn": index, "kind": turn.kind, "ref": turn.ref, "scenario_at": turn.at,
                                  "text": turn.text[:80], "spring": sent}
        if sent["ok"]:
            message_id = sent["user_message_id"]
            if turn.ref:
                refs[turn.ref] = message_id
            if turn.kind == "probe":
                probe_answer = sent.get("ai_text")
            record["job"] = reader.wait_job(user_id, character_id, message_id, config.job_timeout)
            record["active_facts"] = reader.active_facts(user_id, character_id)
        print(_turn_line(record))
        records.append(record)

    judges = scenario["facts"]

    def facts_by_scope(user: str, character: str) -> list[dict]:
        if user != user_alias:
            return []  # 다른 사용자 범위는 이 계정으로 볼 수 없다. 비어 있음으로 둔다
        return reader.active_facts(user_id, characters[character])

    memory_state = judge_memory_state(scenario["expected"].get("memory_state") or [], facts_by_scope, judges)
    probe = scenario["probe"]
    status, context_facts = reader.context(user_id, characters[probe["character"]], probe["text"])
    context = judge_context(scenario["expected"].get("context") or {}, context_facts, status, judges)
    context["facts"] = context_facts

    job_statuses = [r["job"]["status"] for r in records if "job" in r]
    return {
        "scenario": config.scenario_id, "file": str(config.scenario_path), "ran_at": datetime.now(timezone.utc).isoformat(),
        "ai_client_mode": config.ai_client_mode, "filler_cap": config.filler_cap, "limits": LIMITS,
        "anchor_today": config.anchor_today, "anchor_date": anchor_date.isoformat() if anchor_date else None,
        "date_shift_days": date_shift_days,
        "evidence": "fake 경로면 연동 증거가 아니다" if config.ai_client_mode != "fastapi" else "실제 FastAPI 경로",
        "user_id": user_id, "characters": characters, "refs": refs,
        "turns": records,
        "summary": {
            "turns": len(records), "sent_ok": sum(1 for r in records if r["spring"]["ok"]),
            "jobs": {s: job_statuses.count(s) for s in sorted(set(job_statuses))},
            "memory_state_passed": all(m["passed"] for m in memory_state) if memory_state else None,
            "context_passed": context["passed"],
        },
        "memory_state": memory_state, "context": context,
        "probe_answer": probe_answer, "answer_expected": scenario["expected"].get("answer"),
    }


def _turn_line(record: dict) -> str:
    sent = record["spring"]
    head = f"[{record['turn']:3}] {record['kind']:7} {record['ref'] or '':5} {record['text'][:30]}"
    if not sent["ok"]:
        return f"{head} -> 전송 실패 {sent.get('status_code')} {sent.get('error')}"
    job = record["job"]
    return f"{head} -> msg {sent['user_message_id']} {sent['elapsed_ms']}ms / job {job['status']} {job['waited_ms']}ms / 기억 {len(record['active_facts'])}건"


# ---------------------------------------------------------------------------
# 6. 명령행
# ---------------------------------------------------------------------------


def parse_character_args(values: list[str]) -> dict[str, int]:
    result: dict[str, int] = {}
    for value in values:
        alias, sep, raw = value.partition("=")
        if not sep or not raw.isdigit():
            raise argparse.ArgumentTypeError(f"--character는 c1=숫자 형식이다: {value}")
        result[alias] = int(raw)
    return result


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__.split("\n")[0])
    parser.add_argument("--scenario", required=True, help="시나리오 ID (예: DEV-02)")
    parser.add_argument("--file", default="eval/scenarios/dev.yaml")
    parser.add_argument("--base-url", default="http://localhost:8080/api")
    parser.add_argument("--character", action="append", default=[], help="별칭=캐릭터ID. 예: c1=1. 여러 번 가능")
    parser.add_argument("--filler-cap", type=int, default=None, help="filler 한 묶음당 상한. 빨리 돌릴 때")
    parser.add_argument("--job-timeout", type=float, default=60.0, help="기억 작업 done 대기 상한(초)")
    parser.add_argument("--ai-client", choices=["fake", "fastapi", "unknown"], default="unknown",
                        help="Spring의 peachtalk.ai.client 값. 결과 해석용으로 적는다")
    parser.add_argument("--anchor-today", action="store_true",
                        help="시나리오 날짜를 probe가 오늘이 되도록 민다. 실제 경로 재생용. 요일은 지키지 않는다")
    parser.add_argument("--out", default=None, help="결과 JSON 경로. 기본 eval/results/replay-<시나리오>-<날짜>.json")
    args = parser.parse_args()

    email, password = os.environ.get("REPLAY_EMAIL"), os.environ.get("REPLAY_PASSWORD")
    if not email or not password:
        parser.error("REPLAY_EMAIL·REPLAY_PASSWORD 환경 변수가 필요하다 (코드·파일에 적지 않는다)")
    database_url = get_settings().database_url
    if not database_url:
        parser.error(".env의 DATABASE_URL이 필요하다 (ai 스키마 읽기)")

    config = ReplayConfig(
        scenario_path=ROOT / args.file, scenario_id=args.scenario, character_ids=parse_character_args(args.character),
        filler_cap=args.filler_cap, job_timeout=args.job_timeout, ai_client_mode=args.ai_client,
        anchor_today=args.anchor_today,
    )
    client = SpringClient(args.base_url)
    client.login(email, password)
    print(f"로그인 memberId={client.member_id} / {args.base_url} / ai_client={args.ai_client}"
          + (" / 날짜를 오늘 기준으로 밈" if args.anchor_today else ""))

    engine = create_engine(database_url)
    with Session(engine) as session:
        result = run(config, client, DbMemoryReader(session))

    out = Path(args.out) if args.out else ROOT / f"eval/results/replay-{args.scenario}-{date.today().isoformat()}.json"
    out.parent.mkdir(parents=True, exist_ok=True)
    out.write_text(json.dumps(result, ensure_ascii=False, indent=2, default=str), encoding="utf-8")
    summary = result["summary"]
    print(f"\n요약: 전송 {summary['sent_ok']}/{summary['turns']} / 작업 {summary['jobs']} / "
          f"L1 {summary['memory_state_passed']} / L2·L3 {summary['context_passed']} / {result['evidence']}")
    print(f"기록: {out}")


if __name__ == "__main__":
    main()
