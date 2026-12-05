"""기억이 많이 쌓인 사용자에서 조회·답변 품질 확인 (S15P31C109-354). 담당: 윤성용

한 사용자에게 기억할 말을 단계별로 쌓고(10 → 20 → 30건), 단계가 끝날 때마다 같은 질문 전부를 던져 맞는 기억이
저장(L1)·후보(L2)·최종 조회(L3)·답변(L4) 중 어디서 빠지는지 본다. 시나리오는 eval/scenarios/many.yaml(단계·질문 여럿)이다.
기존 실행 도구(run_eval.py·ac_run.py)는 바꾸지 않고 함수만 가져다 쓴다.

ac_run.py와 다른 점
- 기억을 단계 사이에 비우지 않는다. 시작할 때 한 번만 비운다.
- 기억할 말은 실제 채팅(Spring → FastAPI → 워커 추출)으로 보내고, 그 메시지의 기억 작업이 끝난 뒤 다음 말을 보낸다.
- 질문을 던지는 동안에는 워커를 끈다. 질문 문장("해물찜 먹으러 가자는데")이 기억으로 저장돼 기억 수가 바뀌는 것을 막는다.
  질문이 남긴 미완료 기억 작업은 단계가 끝날 때 지운다(지우지 않으면 다음 단계에서 워커가 순서대로 처리해 버린다).
- 질문마다 그 전에 완충 잡담(--pad-turns, 기본 22턴)을 대화 기록에 직접 넣는다. 기억할 말과 앞 질문의 답변이 최근 대화
  범위(20턴)에 남아 있으면 기억 없이도 맞히기 때문이다.
- 질문마다 **모든 활성 기억과의 거리**를 기록한다. 서비스는 하한(0.70) 안쪽 30건만 보지만, 전부 기록해 두면 하한·예산을
  바꿨을 때의 결과를 다시 채팅하지 않고 계산할 수 있다(simulate). 계산이 서비스 결과와 같은지도 질문마다 확인해 남긴다.
- 날짜는 항상 실제 오늘 기준으로 민다(시나리오의 today → 오늘). 메시지를 실제로 오늘 보내기 때문이다.

안전장치
- 로컬 DB에서만 돈다(대화 기록을 넣고 기억을 지운다).
- 다른 워커가 떠 있으면 안 된다(FastAPI의 MEMORY_WORKER_ENABLED=false, 따로 띄운 워커 없음). 질문 전후의 기억 수가
  다르면 요약에 표시한다.
- 기억할 말의 전송 실패·기억 작업 실패·timeout은 그 자리에서 멈춘다(그때까지의 결과는 남는다). 입력 차단은 기록하고 계속 간다.
- `--dry-run`은 아무것도 보내지 않고 단계·턴 수만 보여 준다. `--no-answers`는 질문을 채팅으로 보내지 않고 L1~L3와 거리만 잰다.

실행 (ai-service 폴더. Spring은 AI_CLIENT=fastapi로, FastAPI는 지금 코드로 떠 있어야 한다)
    python eval/many_run.py --dry-run
    REPLAY_EMAIL=... REPLAY_PASSWORD=... python eval/many_run.py --character c1=1 --ai-client fastapi --max-stage S1 --no-answers
    REPLAY_EMAIL=... REPLAY_PASSWORD=... python eval/many_run.py --character c1=1 --ai-client fastapi --seed 354

결과 (eval/results/, json·csv·log는 git 제외)
    many-<run_id>.json           전체 기록(단계, 기억 상태, 질문별 거리·후보·최종, 답변, 가정 계산)
    many-<run_id>-scoring.csv    단계를 가린 채점표. score 칸에 0/1을 적는다
    many-<run_id>-key.csv        코드 → 단계·질문·L1~L3. 채점이 끝난 뒤에만 연다
    many-<run_id>.md             실행 요약(단계별 깔때기, 질문별 거리와 놓친 이유, 하한·예산 가정 계산)
"""

from __future__ import annotations

import argparse
import copy
import json
import os
import random
import secrets
import sys
import time
from dataclasses import dataclass, field
from datetime import date, datetime, timezone
from datetime import time as clock_time
from pathlib import Path
from types import SimpleNamespace
from typing import Any, Callable

import yaml
from sqlalchemy import create_engine, delete, func, select
from sqlalchemy.orm import Session

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT))
sys.path.insert(0, str(Path(__file__).resolve().parent))

import ac_run  # noqa: E402  (eval/은 패키지가 아니라 같은 폴더에서 읽는다)
import replay_chat as replay  # noqa: E402
import run_eval  # noqa: E402
from app.core.config import get_settings  # noqa: E402
from app.core.errors import AppError  # noqa: E402
from app.memory.context import (  # noqa: E402
    SEARCH_LIMIT, SHORTCUT_LIMIT, WINDOW_SLOTS, Candidate, _window_sort_key, apply_budget, collect_beyond_shortcut, get_context,
    load_candidates, prioritize, today_in_service_tz,
)
from app.memory.models import MemoryJob  # noqa: E402
from app.memory.schemas import ContextRequest  # noqa: E402
from app.memory.service import search_similar  # noqa: E402

RESULTS_DIR = ROOT / "eval" / "results"
UNFINISHED_JOBS = ("registered", "queued", "running", "retry")
FLOORS: list[float | None] = [0.60, 0.65, 0.70, 0.75, 0.80, 0.85, None]  # None = 하한 없음
BUDGETS = [5, 10, 15]
# 조회 규칙 후보(-369). floor None = 하한 없음(가까운 순으로 예산까지), guarantee N = 가장 가까운 N건은 하한과 무관하게 후보에 넣는다.
RULES: list[dict] = [
    {"name": "하한 0.70", "floor": 0.70, "guarantee": 0},
    {"name": "하한 0.75", "floor": 0.75, "guarantee": 0},
    {"name": "하한 0.80", "floor": 0.80, "guarantee": 0},
    {"name": "하한 없음", "floor": None, "guarantee": 0},
    {"name": "하한 0.70 + 가까운 1건 보장", "floor": 0.70, "guarantee": 1},
    {"name": "하한 0.70 + 가까운 3건 보장", "floor": 0.70, "guarantee": 3},
    {"name": "하한 0.70 + 가까운 5건 보장", "floor": 0.70, "guarantee": 5},
]
SCORING_COLUMNS = ["code", "said", "question", "answer", "item", "kind", "criterion", "score", "note"]
KEY_COLUMNS = ["code", "stage", "probe", "style", "traps", "memory_count", "path", "L1", "L2", "L3", "order", "excluded"]
MISS_LABELS = {
    "not_stored": "저장 안 됨",
    "no_vector": "벡터 없음",
    "floor": "거리 하한 밖",
    "search_limit": f"가까운 순 {SEARCH_LIMIT}건 밖",
    "budget": "예산(건수·글자 수)에서 밀림",
    "fallback": "의미 검색 실패(최근 언급순)에서 밀림",
}


class StopRun(RuntimeError):
    """기억을 쌓다가 더 가면 안 되는 실패. 그때까지의 결과를 남기고 멈춘다."""


# ---------------------------------------------------------------------------
# 1. 시나리오 읽기와 날짜 밀기
# ---------------------------------------------------------------------------


def load_many(path: Path, scenario_id: str | None = None) -> tuple[dict, dict]:
    """파일 전체(doc)와 단계형 시나리오 하나. 형식이 어긋나면 ScenarioError로 무엇이 틀렸는지 알린다."""
    doc = yaml.safe_load(path.read_text(encoding="utf-8"))
    if not isinstance(doc, dict) or doc.get("format_version") != replay.SUPPORTED_FORMAT:
        raise replay.ScenarioError(f"format_version {replay.SUPPORTED_FORMAT}만 지원한다: {path}")
    scenarios = doc.get("scenarios") or []
    scenario = next((s for s in scenarios if scenario_id in (None, s.get("id"))), None)
    if scenario is None:
        raise replay.ScenarioError(f"시나리오 {scenario_id}를 {path}에서 찾지 못했다")
    sid = scenario.get("id")
    for key in ("user", "character", "today", "stages", "facts", "probes"):
        if key not in scenario:
            raise replay.ScenarioError(f"{sid}: '{key}'가 없다 (단계형 시나리오가 아니다)")
    judges = scenario["facts"]
    seen_refs: set[str] = set()
    seen_facts: set[str] = set()
    for stage in scenario["stages"]:
        if not stage.get("id") or not stage.get("messages"):
            raise replay.ScenarioError(f"{sid}: 단계에 id와 messages가 있어야 한다")
        for message in stage["messages"]:
            ref, name = message.get("ref"), message.get("fact")
            if not ref or not name or not message.get("text"):
                raise replay.ScenarioError(f"{sid}/{stage['id']}: 메시지에 ref·fact·text가 있어야 한다")
            if ref in seen_refs or name in seen_facts:
                raise replay.ScenarioError(f"{sid}/{stage['id']}: ref {ref} 또는 fact {name}가 중복이다")
            if name not in judges:
                raise replay.ScenarioError(f"{sid}/{stage['id']}: 판정기 {name}가 facts에 없다")
            seen_refs.add(ref)
            seen_facts.add(name)
    seen_probes: set[str] = set()
    for probe in scenario["probes"]:
        pid = probe.get("id")
        if not pid or pid in seen_probes or not probe.get("text"):
            raise replay.ScenarioError(f"{sid}: 질문 id가 없거나 중복이거나 text가 없다 ({pid})")
        seen_probes.add(pid)
        for name in [*(probe.get("target") or []), *(probe.get("watch") or [])]:
            if name not in seen_facts:
                raise replay.ScenarioError(f"{sid}/{pid}: target·watch의 {name}를 만드는 메시지가 없다")
        if not (probe.get("answer") or {}).get("required"):
            raise replay.ScenarioError(f"{sid}/{pid}: answer.required가 비어 있다")
    return doc, scenario


def shift_many(scenario: dict, today: date) -> tuple[dict, int]:
    """시나리오의 today가 실제 today가 되도록 문장·판정기·채점 기준의 날짜를 민 복사본과 민 일수. 원본은 바꾸지 않는다."""
    base = date.fromisoformat(scenario["today"])
    delta = today - base
    shifted = copy.deepcopy(scenario)
    for stage in shifted["stages"]:
        for message in stage["messages"]:
            message["text"] = replay.shift_text_dates(message["text"], base, delta)
    for judge in shifted["facts"].values():
        if judge.get("event_date"):
            judge["event_date"] = (date.fromisoformat(judge["event_date"]) + delta).isoformat()
    for probe in shifted["probes"]:
        probe["text"] = replay.shift_text_dates(probe["text"], base, delta)
        for group in ("required", "forbidden"):
            for item in (probe.get("answer") or {}).get(group) or []:
                item["text"] = replay.shift_text_dates(item["text"], base, delta)
    shifted["today"] = today.isoformat()
    return shifted, delta.days


def select_stages(scenario: dict, max_stage: str | None) -> list[dict]:
    """처음부터 max_stage까지의 단계. 기억이 쌓이는 실험이라 중간 단계만 고를 수는 없다."""
    stages = scenario["stages"]
    if max_stage is None:
        return stages
    ids = [stage["id"] for stage in stages]
    if max_stage not in ids:
        raise replay.ScenarioError(f"--max-stage {max_stage}가 없다. 고를 수 있는 값: {ids}")
    return stages[: ids.index(max_stage) + 1]


def answers_at(stage_id: str, answers: bool, answer_stages: list[str] | None) -> bool:
    """이 단계에서 질문을 채팅으로 보내 답변을 받는가. answer_stages가 비어 있으면 모든 단계."""
    return answers and (not answer_stages or stage_id in answer_stages)


def chat_turns(stages: list[dict], probes: list[dict], answers: bool, answer_stages: list[str] | None = None,
               probes_only: bool = False) -> int:
    """실제 채팅으로 보내는 턴 수(기억할 말 + 답변을 받는 단계마다 질문 전부). probes_only면 마지막 단계의 질문만."""
    if probes_only:
        return len(probes) if stages and answers_at(stages[-1]["id"], answers, answer_stages) else 0
    asked = sum(1 for stage in stages if answers_at(stage["id"], answers, answer_stages))
    return sum(len(stage["messages"]) for stage in stages) + asked * len(probes)


# ---------------------------------------------------------------------------
# 2. 판정과 가정 계산. DB 없이 기록(rows)만으로 돈다
#
# rows의 한 행 = 질문 시점의 활성 기억 하나:
#   event_id, version, kind, content, chars, event_date, event_time, event_state, pending_review, in_window,
#   last_source_message_id, distance(질문과의 코사인 거리. 벡터가 없거나 재지 못했으면 None)
# ---------------------------------------------------------------------------


def match_ids(judge: dict, rows: list[dict]) -> list[int]:
    return [row["event_id"] for row in rows if replay.fact_matches(judge, row)]


def _rank_order(rows: list[dict]) -> list[dict]:
    """거리 가까운 순. 같으면 최근 언급순, 그다음 사건 번호순(search_similar의 ORDER BY와 같다)."""
    return sorted((r for r in rows if r.get("distance") is not None),
                  key=lambda r: (r["distance"], -r["last_source_message_id"], r["event_id"]))


def _as_candidate(row: dict, distance: float | None) -> Candidate:
    """기록 한 행을 context.prioritize·apply_budget이 읽을 수 있는 후보로 바꾼다. 내용은 글자 수만 맞춘다."""
    fact = SimpleNamespace(
        event_id=row["event_id"], pending_review=bool(row.get("pending_review")),
        event_date=date.fromisoformat(row["event_date"]) if row.get("event_date") else None,
        event_time=clock_time.fromisoformat(row["event_time"]) if row.get("event_time") else None,
        content="x" * int(row["chars"]),
    )
    return Candidate(fact=fact, last_source_message_id=row["last_source_message_id"], in_window=bool(row["in_window"]),  # type: ignore[arg-type]
                     distance=distance)


def simulate(rows: list[dict], today: date, floor: float | None, max_items: int = 10, max_chars: int = 1500,
             guarantee: int = 0, window_extras: bool = True) -> dict:
    """하한·예산을 바꿨을 때의 조회 결과를 기록만으로 계산한다. 순서와 예산은 서비스 함수(prioritize·apply_budget)를 그대로 쓴다.

    후보 고르기는 collect_beyond_shortcut과 같은 규칙이다: 10건 이하면 전부, 넘으면 (하한 안쪽 가까운 순 30건) + 시간 창 + 보류.
    의미 검색이 실패해 최근 언급순으로 내려간 경우(fallback)는 계산하지 않는다.
    guarantee를 주면 가장 가까운 그 수만큼은 하한 밖이어도 후보에 넣는다(-369. 서비스 설정 memory_search_guarantee와 같다).
    window_extras=False는 "우선 자리 2건 밖의 시간 창 일정은 의미 검색에 걸렸을 때만 넣는다"는 가정이다(-370에서 비교만 하고 택하지 않았다).
    """
    if len(rows) <= SHORTCUT_LIMIT:
        path = "shortcut"
        candidates = [_as_candidate(row, None) for row in rows]
    else:
        path = "semantic"
        hits = [row for index, row in enumerate(_rank_order(rows))
                if floor is None or row["distance"] <= floor or index < guarantee][:SEARCH_LIMIT]
        chosen = {row["event_id"]: _as_candidate(row, row["distance"]) for row in hits}
        window = sorted((_as_candidate(row, None) for row in rows if row["in_window"] and not row.get("pending_review")),
                        key=lambda c: _window_sort_key(c.fact, today))
        kept = {c.fact.event_id for c in (window if window_extras else window[:WINDOW_SLOTS])}
        for row in rows:
            if (row["event_id"] in kept or row.get("pending_review")) and row["event_id"] not in chosen:
                chosen[row["event_id"]] = _as_candidate(row, None)
        candidates = list(chosen.values())
    final, truncated = apply_budget(prioritize(candidates, today), max_items, max_chars)
    return {"path": path, "candidates": [c.fact.event_id for c in candidates], "final": [f.event_id for f in final],
            "truncated": truncated}


def miss_reason(stored: bool, candidate: bool, distance: float | None, path: str, floor: float) -> str:
    """정답 기억이 최종 조회에 없을 때, 어느 단계에서 빠졌는지."""
    if not stored:
        return "not_stored"
    if path == "fallback":
        return "fallback"
    if candidate or path == "shortcut":
        return "budget"
    if distance is None:
        return "no_vector"
    if distance > floor:
        return "floor"
    return "search_limit"


def judge_probe(probe: dict, measure: dict, judges: dict, floor: float) -> dict:
    """질문 하나의 L1~L3. 정답 기억(target)마다 저장·후보·최종 여부, 거리와 순위, 놓친 이유를 적는다."""
    rows = measure["rows"]
    by_id = {row["event_id"]: row for row in rows}
    rank = {row["event_id"]: index for index, row in enumerate(_rank_order(rows), start=1)}
    candidates, final = set(measure["candidates"]), set(measure["final"])

    def describe(name: str) -> dict:
        ids = match_ids(judges[name], rows)
        distances = [by_id[i]["distance"] for i in ids if by_id[i].get("distance") is not None]
        ranks = [rank[i] for i in ids if i in rank]
        return {"fact": name, "event_ids": ids, "stored": bool(ids), "candidate": any(i in candidates for i in ids),
                "final": any(i in final for i in ids), "distance": min(distances) if distances else None,
                "rank": min(ranks) if ranks else None, "in_window": any(by_id[i]["in_window"] for i in ids)}

    targets = [describe(name) for name in probe.get("target") or []]
    for target in targets:
        target["miss"] = None if target["final"] else miss_reason(
            target["stored"], target["candidate"], target["distance"], measure["path"], floor)
    watch = [describe(name) for name in probe.get("watch") or []]
    target_ids = {i for target in targets for i in target["event_ids"]}

    def layer(key: str) -> str:
        if not targets:
            return "-"
        return "pass" if all(target[key] for target in targets) else "fail"

    return {"targets": targets, "watch": watch, "L1": layer("stored"), "L2": layer("candidate"), "L3": layer("final"),
            "final_count": len(final), "non_target_in_final": len(final - target_ids),
            "watch_in_final": [w["fact"] for w in watch if w["final"]]}


def judge_stage(stages: list[dict], index: int, rows: list[dict], judges: dict, previous: dict | None) -> dict:
    """단계가 끝난 뒤의 기억 상태(L1). 지금까지 넣은 말마다 기억이 몇 개 맞는지, 판정기에 안 맞는 기억, 앞 단계에서 바뀐 기억."""
    facts: dict[str, dict] = {}
    matched: set[int] = set()
    by_id = {row["event_id"]: row for row in rows}
    for stage in stages[: index + 1]:
        for message in stage["messages"]:
            name = message["fact"]
            ids = match_ids(judges[name], rows)
            matched.update(ids)
            facts[name] = {"stage": stage["id"], "event_ids": ids, "versions": [by_id[i]["version"] for i in ids],
                           "status": "missing" if not ids else "ok" if len(ids) == 1 else "duplicate"}
    changed = []
    for name, before in ((previous or {}).get("facts") or {}).items():
        now = facts.get(name)
        if now and (now["event_ids"], now["versions"]) != (before["event_ids"], before["versions"]):
            changed.append(name)
    current = stages[index]["id"]
    return {
        "memory_count": len(rows), "facts": facts, "changed_since_previous": changed,
        "missing": [name for name, item in facts.items() if item["status"] == "missing"],
        "duplicate": [name for name, item in facts.items() if item["status"] == "duplicate"],
        "unmatched": [{"event_id": row["event_id"], "kind": row["kind"], "content": row["content"]}
                      for row in rows if row["event_id"] not in matched],
        "stored_this_stage": sum(1 for item in facts.values() if item["stage"] == current and item["status"] != "missing"),
        "expected_this_stage": sum(1 for item in facts.values() if item["stage"] == current),
    }


def sweep(probe_records: list[dict], probes: dict[str, dict], judges: dict, floor: float, max_items: int, max_chars: int) -> dict:
    """한 단계의 질문 기록으로 하한·예산을 바꿔 가며 다시 계산한다. 채팅·임베딩 호출은 없다.

    거리를 재지 못했거나 의미 검색이 실패한 질문은 뺀다(계산할 거리가 없다). 쓴 질문 수를 probes_used로 남긴다.
    """
    usable = [r for r in probe_records if r["measure"]["path"] != "fallback" and not r["measure"].get("distance_error")]

    def one(sim_floor: float | None, sim_items: int, guarantee: int = 0) -> dict:
        hit = pairs = size = extra = watch_in = 0
        by_style: dict[str, dict] = {}
        for record in usable:
            measure, probe = record["measure"], probes[record["id"]]
            rows = measure["rows"]
            final = set(simulate(rows, date.fromisoformat(measure["today"]), sim_floor, sim_items, max_chars, guarantee)["final"])
            group = by_style.setdefault(probe.get("style") or "", {"probes": 0, "target_final": 0, "targets": 0, "final": 0,
                                                                   "empty": 0, "window_final": 0, "window_total": 0})
            target_ids: set[int] = set()
            for name in probe.get("target") or []:
                ids = match_ids(judges[name], rows)
                target_ids.update(ids)
                pairs += 1
                found = any(i in final for i in ids)
                hit += found
                group["targets"] += 1
                group["target_final"] += found
            size += len(final)
            extra += len(final - target_ids)
            watch_in += sum(1 for name in probe.get("watch") or [] if any(i in final for i in match_ids(judges[name], rows)))
            window = {row["event_id"] for row in rows if row["in_window"]}
            group["probes"] += 1
            group["final"] += len(final)
            group["empty"] += not final
            group["window_final"] += len(window & final)
            group["window_total"] += len(window)
        count = len(usable) or 1
        return {"floor": sim_floor, "max_items": sim_items, "guarantee": guarantee, "target_final": hit, "targets": pairs,
                "mean_final": round(size / count, 2), "mean_non_target": round(extra / count, 2), "watch_in_final": watch_in,
                "by_style": by_style}

    return {"probes_used": len(usable), "by_floor": [one(f, max_items) for f in FLOORS],
            "by_budget": [one(floor, b) for b in BUDGETS],
            "by_rule": [{"name": rule["name"], **one(rule["floor"], max_items, rule["guarantee"])} for rule in RULES]}


# ---------------------------------------------------------------------------
# 3. ai 스키마 읽기: 질문 시점의 기억 전부와 거리, 서비스 조회 결과
# ---------------------------------------------------------------------------


class CachingEmbedder:
    """같은 문장은 한 번만 임베딩한다. 후보·최종 조회·거리 기록이 같은 질문 벡터를 쓰게 하고 호출 수도 줄인다."""

    def __init__(self, inner: Any):
        self.inner = inner
        self._cache: dict[tuple[str, ...], list[list[float]]] = {}

    def embed(self, texts: list[str]) -> list[list[float]]:
        key = tuple(texts)
        if key not in self._cache:
            self._cache[key] = self.inner.embed(texts)
        return self._cache[key]


def _fact_row(candidate: Candidate, distance: float | None) -> dict:
    fact = candidate.fact
    return {
        "event_id": fact.event_id, "version": fact.version, "kind": fact.kind, "content": fact.content,
        "chars": len(fact.content or ""),
        "event_date": fact.event_date.isoformat() if fact.event_date else None,
        "event_time": fact.event_time.isoformat() if fact.event_time else None,
        "event_state": fact.event_state, "pending_review": fact.pending_review, "in_window": candidate.in_window,
        "last_source_message_id": candidate.last_source_message_id, "distance": distance,
    }


class ManyReader(run_eval.FunnelDbReader):
    """기억 초기화·작업 대기(run_eval) + 질문 시점의 측정 + 질문이 남긴 작업 지우기."""

    def __init__(self, session: Session, embedder: Any = None, **kwargs: Any):
        super().__init__(session, **kwargs)
        self.embedder = CachingEmbedder(embedder) if embedder is not None else None

    def active_rows(self, user_id: int, character_id: int) -> list[dict]:
        self.session.rollback()
        today = today_in_service_tz(datetime.now(get_settings().tz))
        return [_fact_row(c, None) for c in load_candidates(self.session, user_id, character_id, today)]

    def measure(self, user_id: int, character_id: int, query: str) -> dict:
        """질문 하나에 대해: 활성 기억 전부(+거리), 서비스가 고른 후보와 최종 조회 결과, 지나간 길(shortcut·semantic·fallback)."""
        self.session.rollback()
        now = datetime.now(get_settings().tz)
        today = today_in_service_tz(now)
        request = ContextRequest(user_id=user_id, character_id=character_id, query=query)
        everything = load_candidates(self.session, user_id, character_id, today)
        trace: dict = {}
        candidates, path = everything, "shortcut"
        if len(everything) > SHORTCUT_LIMIT:
            candidates = collect_beyond_shortcut(self.session, self.embedder, request, everything, trace)
            path = trace.get("path", "semantic")
        result = get_context(self.session, request, now=now, embedder=self.embedder)

        distances: dict[int, float] = {}
        distance_error = None
        if self.embedder is None:
            distance_error = "임베더 없음(GMS_API_KEY). 거리를 재지 못했다"
        else:
            try:
                vector = self.embedder.embed([query])[0]
                hits = search_similar(self.session, user_id, character_id, vector, limit=10_000, max_distance=None)
                distances = {hit.fact.event_id: float(hit.distance) for hit in hits}
            except AppError as exc:  # EmbeddingError 포함. 거리만 못 잰 것이므로 측정은 계속한다
                distance_error = f"{exc.code}: {exc.message}"[:200]
        self.session.rollback()
        return {
            "today": today.isoformat(), "count": len(everything), "path": path, "status": result.status,
            "truncated": result.truncated, "fallback_reason": trace.get("fallback_reason"), "distance_error": distance_error,
            "candidates": [c.fact.event_id for c in candidates], "final": [f.event_id for f in result.facts],
            "rows": [_fact_row(c, distances.get(c.fact.event_id)) for c in everything],
        }

    def _unfinished(self, user_id: int, character_id: int) -> int:
        self.session.rollback()
        return int(self.session.scalar(select(func.count()).select_from(MemoryJob).where(
            MemoryJob.user_id == user_id, MemoryJob.character_id == character_id, MemoryJob.status.in_(UNFINISHED_JOBS))) or 0)

    def wait_idle(self, user_id: int, character_id: int, timeout: float) -> dict:
        """이 범위의 미완료 작업이 없어질 때까지 기다린다. 메시지 번호를 못 받은 경우(출력 차단)에 쓴다."""
        started = self.clock()
        while True:
            left = self._unfinished(user_id, character_id)
            elapsed = self.clock() - started
            if left == 0:
                return {"status": "idle", "attempts": 0, "waited_ms": int(elapsed * 1000)}
            if elapsed >= timeout:
                return {"status": "busy", "attempts": 0, "timed_out": True, "waited_ms": int(elapsed * 1000)}
            self.sleep(self.poll_seconds)

    def drop_unfinished_jobs(self, user_id: int, character_id: int) -> int:
        """질문이 남긴 미완료 기억 작업을 지운다. 워커가 꺼져 있을 때만 부른다."""
        self.session.rollback()
        dropped = self.session.execute(delete(MemoryJob).where(
            MemoryJob.user_id == user_id, MemoryJob.character_id == character_id, MemoryJob.status.in_(UNFINISHED_JOBS))).rowcount
        self.session.commit()
        return int(dropped or 0)


# ---------------------------------------------------------------------------
# 4. 실행: 단계마다 기억을 쌓고 질문 전부를 던진다
# ---------------------------------------------------------------------------


@dataclass
class ManyConfig:
    scenario_path: Path
    scenario_id: str | None = None
    character_ids: dict[str, int] = field(default_factory=dict)
    pad_turns: int = 22
    job_timeout: float = 90.0
    send_retries: int = 2
    max_stage: str | None = None
    probe_ids: list[str] = field(default_factory=list)
    answers: bool = True
    answer_stages: list[str] = field(default_factory=list)  # 답변을 받을 단계. 비어 있으면 모든 단계
    probes_only: bool = False  # 기억을 지우지도 쌓지도 않고, 지금 DB의 기억에 마지막 단계의 질문만 던진다
    today: date | None = None  # 테스트에서 고정용. 실제 실행은 이 PC의 오늘
    floor: float = 0.70
    guarantee: int = 0  # 설정 memory_search_guarantee(-369). 가정 계산이 서비스와 같은 규칙을 쓰게 한다
    max_items: int = 10
    max_chars: int = 1500


def build_message(config: ManyConfig, message: dict, client: Any, reader: Any, member_id: int, character_id: int,
                  records: list[dict]) -> None:
    """기억할 말 하나를 보내고 그 기억 작업이 끝나기를 기다린다. 기록을 먼저 남긴 뒤, 더 가면 안 되는 실패면 StopRun."""
    sent = ac_run.send_with_retry(client, character_id, message["text"], config.send_retries)
    record: dict[str, Any] = {"ref": message["ref"], "fact": message["fact"], "text": message["text"], "spring": sent}
    records.append(record)
    if sent.get("ok"):
        record["job"] = reader.wait_job(member_id, character_id, sent["user_message_id"], config.job_timeout)
    elif sent.get("error") == "MESSAGE_BLOCKED":
        record["job"] = {"status": "blocked_input", "attempts": 0, "waited_ms": 0}  # 기억이 생기지 않는다. 기록하고 계속 간다
        return
    elif sent.get("error") == "AI_REPLY_BLOCKED":
        record["job"] = reader.wait_idle(member_id, character_id, config.job_timeout)  # 답변만 막혔고 기억 작업은 등록됐다
    else:
        raise StopRun(f"기억할 말 {message['ref']} 전송 실패: {sent.get('status_code')} {sent.get('error')}")
    job = record["job"]
    if job.get("timed_out"):
        raise StopRun(f"기억할 말 {message['ref']}의 기억 작업이 {config.job_timeout:.0f}초 안에 끝나지 않았다({job.get('status')})")
    if job.get("status") == "failed":
        raise StopRun(f"기억할 말 {message['ref']}의 기억 작업이 failed다. 같은 대화의 뒤 작업이 멈춘다")
    if job.get("status") == "not_registered":
        raise StopRun(f"기억할 말 {message['ref']}의 기억 작업이 등록되지 않았다. Spring이 AI_CLIENT=fastapi인지 확인한다")


def probe_exclusion(sent: dict, measure: dict) -> str | None:
    """채점에서 빼야 하는 이유. 출력 차단(AI_REPLY_BLOCKED)은 빼지 않고 required 미충족으로 채점한다(가이드 4.9절과 같다)."""
    if measure.get("status") == "unavailable":
        return "조회 장애(unavailable)"
    if not sent.get("ok") and sent.get("error") != "AI_REPLY_BLOCKED":
        return f"전송 실패: {sent.get('status_code')} {sent.get('error')}"
    return None


def run_many(config: ManyConfig, client: Any, reader: Any, writer: Any, worker: Any,
             on_save: Callable[[dict], None] | None = None) -> dict:
    """로그인이 끝난 client를 받는다. 기억 초기화 → 단계마다 (워커 켜고 쌓기 → 워커 끄고 질문) → 기록을 돌려준다."""
    doc, scenario = load_many(config.scenario_path, config.scenario_id)
    scenario, shift_days = shift_many(scenario, config.today or date.today())
    pool = doc.get("filler_pool") or []
    judges = scenario["facts"]
    stages = select_stages(scenario, config.max_stage)
    probes = [p for p in scenario["probes"] if not config.probe_ids or p["id"] in config.probe_ids]
    unknown = sorted(set(config.probe_ids) - {p["id"] for p in scenario["probes"]})
    if unknown:
        raise replay.ScenarioError(f"--probe {unknown}가 시나리오에 없다")
    unknown_stages = sorted(set(config.answer_stages) - {stage["id"] for stage in stages})
    if unknown_stages:
        raise replay.ScenarioError(f"--answers-stage {unknown_stages}가 고른 단계에 없다")
    probe_by_id = {p["id"]: p for p in probes}
    statements = {m["fact"]: m["text"] for stage in scenario["stages"] for m in stage["messages"]}

    member_id = client.member_id
    assert member_id is not None
    character_id = replay.resolve_characters({scenario["character"]}, config.character_ids, client)[scenario["character"]]

    worker.ensure(False)
    out: dict[str, Any] = {
        "scenario_id": scenario["id"], "today": scenario["today"], "date_shift_days": shift_days, "member_id": member_id,
        "character_id": character_id, "pad_turns": config.pad_turns, "answers": config.answers,
        "floor": config.floor, "guarantee": config.guarantee, "max_items": config.max_items, "max_chars": config.max_chars,
        "answer_stages": config.answer_stages, "probes_only": config.probes_only,
        "ran_at": datetime.now(timezone.utc).isoformat(),
        "reset": None if config.probes_only else reader.reset(member_id, character_id),
        "scenario": {"facts": judges, "statements": statements, "probes": probe_by_id}, "stages": [], "stopped": None,
    }
    previous_state: dict | None = None
    pad_used = 0
    try:
        for index, stage in enumerate(stages):
            if config.probes_only and index < len(stages) - 1:
                continue  # 기억은 이미 DB에 있다. 마지막 단계의 상태로 질문만 던진다
            record: dict[str, Any] = {"id": stage["id"], "label": stage.get("label", stage["id"]), "messages": [], "probes": []}
            out["stages"].append(record)

            if not config.probes_only:
                worker.ensure(True)
                for message in stage["messages"]:
                    build_message(config, message, client, reader, member_id, character_id, record["messages"])
                    print(_message_line(stage["id"], record["messages"][-1]), flush=True)
                worker.ensure(False)

            rows = reader.active_rows(member_id, character_id)
            record["state"] = previous_state = judge_stage(stages, index, rows, judges, previous_state)
            print(f"{stage['id']} 기억 {len(rows)}건 · 이 단계 저장 {record['state']['stored_this_stage']}/"
                  f"{record['state']['expected_this_stage']} · 빠짐 {record['state']['missing'] or '없음'}", flush=True)

            for probe in probes:
                measure = reader.measure(member_id, character_id, probe["text"])
                item: dict[str, Any] = {"id": probe["id"], "style": probe.get("style", ""), "traps": probe.get("traps") or [],
                                        "text": probe["text"], "measure": measure,
                                        "verdict": judge_probe(probe, measure, judges, config.floor)}
                if measure["path"] != "fallback" and not measure.get("distance_error"):
                    sim = simulate(measure["rows"], date.fromisoformat(measure["today"]), config.floor, config.max_items, config.max_chars,
                                   config.guarantee)
                    item["sim_agrees"] = sim["final"] == measure["final"]
                if answers_at(stage["id"], config.answers, config.answer_stages):
                    item["pad_inserted"] = writer.insert_turns(member_id, character_id,
                                                               ac_run.filler_pairs(pool, config.pad_turns, pad_used))
                    pad_used += config.pad_turns
                    sent = ac_run.send_with_retry(client, character_id, probe["text"], config.send_retries)
                    item["spring"] = sent
                    item["answer"] = sent.get("ai_text")
                    item["excluded"] = probe_exclusion(sent, measure)
                record["probes"].append(item)
                print(_probe_line(stage["id"], item), flush=True)

            # 질문이 남긴 기억 작업을 지운다. 그대로 두면 다음 단계에서 워커가 질문 문장을 기억으로 만든다.
            record["dropped_jobs"] = reader.drop_unfinished_jobs(member_id, character_id)
            record["memory_count_after_probes"] = len(reader.active_rows(member_id, character_id))
            record["sweep"] = sweep(record["probes"], probe_by_id, judges, config.floor, config.max_items, config.max_chars)
            if on_save:
                on_save(out)
    except StopRun as exc:
        out["stopped"] = str(exc)
        print(f"!! 멈춤: {exc}", flush=True)
    return out


def rejudge(out: dict, scenario: dict) -> dict:
    """저장된 기록(out)을 지금 시나리오 파일의 판정기·질문 표기로 다시 판정한다. 채팅·임베딩·DB 호출이 없다.

    판정기 낱말이 저장문 표현을 놓친 것을 고쳤을 때 쓴다(예: "못 먹" ↔ "먹지 못함"). 조회 기록(rows·candidates·final)과 답변은 그대로 두고
    L1~L3 판정, 단계 상태, 가정 계산만 다시 만든다. 무엇을 다시 판정했는지 out["rejudged"]에 남긴다.
    """
    shifted, _ = shift_many(scenario, date.fromisoformat(out["today"]))
    judges = shifted["facts"]
    probes = {p["id"]: p for p in shifted["probes"] if p["id"] in out["scenario"]["probes"]}
    changed = sorted(name for name, judge in judges.items() if out["scenario"]["facts"].get(name) != judge)
    stage_ids = [stage["id"] for stage in shifted["stages"]]
    previous: dict | None = None
    for record in out["stages"]:
        if not record["probes"]:
            continue
        index = stage_ids.index(record["id"])
        rows = [dict(row, distance=None) for row in record["probes"][0]["measure"]["rows"]]
        record["state"] = previous = judge_stage(shifted["stages"], index, rows, judges, previous)
        for item in record["probes"]:
            item["verdict"] = judge_probe(probes[item["id"]], item["measure"], judges, out["floor"])
        record["sweep"] = sweep(record["probes"], probes, judges, out["floor"], out["max_items"], out["max_chars"])
    out["scenario"]["facts"], out["scenario"]["probes"] = judges, probes
    out["rejudged"] = {"at": datetime.now(timezone.utc).isoformat(), "changed_judges": changed}
    return out


def _message_line(stage_id: str, record: dict) -> str:
    sent, job = record["spring"], record.get("job") or {}
    head = f"{stage_id} {record['ref']} {record['text'][:28]}"
    if not sent.get("ok"):
        return f"{head} -> {sent.get('status_code')} {sent.get('error')} / job {job.get('status')}"
    return f"{head} -> {sent.get('elapsed_ms')}ms / job {job.get('status')} {job.get('waited_ms')}ms"


def _probe_line(stage_id: str, item: dict) -> str:
    verdict, measure = item["verdict"], item["measure"]
    target = verdict["targets"][0] if verdict["targets"] else None
    distance = f" 거리 {target['distance']:.3f}(순위 {target['rank']})" if target and target["distance"] is not None else ""
    sent = item.get("spring")
    tail = "" if sent is None else f" / 답변 {sent.get('elapsed_ms')}ms" if sent.get("ok") else f" / 답변 실패 {sent.get('error')}"
    return (f"{stage_id} {item['id']} {measure['path']:8} L1 {verdict['L1']} L2 {verdict['L2']} L3 {verdict['L3']}"
            f"{distance} · 최종 {verdict['final_count']}건{tail}")


# ---------------------------------------------------------------------------
# 5. 결과 파일: 단계를 가린 채점표, 열쇠, 요약
# ---------------------------------------------------------------------------


def scoring_rows(out: dict, seed: int) -> tuple[list[dict], list[dict]]:
    """(채점표 행, 열쇠 행). 코드는 무작위이고 채점표는 코드순이라 어느 단계의 답변인지 알 수 없다.

    said 칸에는 그 질문의 정답 기억을 만든 사용자의 말을 적는다. 모든 단계에서 같은 내용이라 단계를 드러내지 않는다.
    """
    spec = out["scenario"]
    units = [(stage, item) for stage in out["stages"] for item in stage["probes"] if "spring" in item]
    codes = [f"M{n:03d}" for n in random.Random(seed).sample(range(100, 1000), len(units))]
    scoring: list[dict] = []
    key: list[dict] = []
    for order, ((stage, item), code) in enumerate(zip(units, codes), start=1):
        probe, verdict, measure = spec["probes"][item["id"]], item["verdict"], item["measure"]
        key.append({"code": code, "stage": stage["id"], "probe": item["id"], "style": item["style"],
                    "traps": " ".join(item["traps"]), "memory_count": measure["count"], "path": measure["path"],
                    "L1": verdict["L1"], "L2": verdict["L2"], "L3": verdict["L3"], "order": order,
                    "excluded": item.get("excluded") or ""})
        if item.get("excluded"):
            continue
        sent = item["spring"]
        answer = item.get("answer") or f"(답변 없음: {sent.get('error') or sent.get('status_code')})"
        said = " / ".join(spec["statements"][name] for name in probe.get("target") or []) or "(말한 적 없음)"
        for group, label in (("required", "required"), ("forbidden", None)):
            for criterion in (probe.get("answer") or {}).get(group) or []:
                kind = label or f"forbidden:{criterion.get('type', '-')}"
                scoring.append({"code": code, "said": said, "question": item["text"], "answer": answer, "item": criterion["id"],
                                "kind": kind, "criterion": criterion["text"], "score": "", "note": ""})
    scoring.sort(key=lambda row: (row["code"], row["item"]))
    return scoring, key


def _fmt(value: float | None) -> str:
    return "-" if value is None else f"{value:.3f}"


def _ratio(items: list[str]) -> str:
    judged = [v for v in items if v != "-"]
    return f"{sum(v == 'pass' for v in judged)}/{len(judged)}" if judged else "-"


def render_summary(run: dict, out: dict) -> str:
    stages = out["stages"]
    lines = [
        f"# 기억이 많은 사용자 실행 요약 ({run['run_id']})", "",
        f"- 파일: `{run['scenario_file']}` · 시나리오 {out['scenario_id']} · 날짜 {out['date_shift_days']:+d}일 밀어 오늘({out['today']}) 기준",
        f"- 경로: {run['ai_client_mode']} · 완충 잡담 {out['pad_turns']}턴 · 답변 수집 {out['answers']} · 코드 {run['git_commit']}",
        f"- 모델(이 도구가 읽은 설정): 답변 {run['models'].get('answer')} · 게이트 {run['models'].get('gate')} · 추출 {run['models'].get('extract')}",
        f"- 조회 설정: 거리 하한 {out['floor']} · 가까운 {out.get('guarantee', 0)}건 보장 · 예산 {out['max_items']}건·{out['max_chars']}자 · 지름길 {SHORTCUT_LIMIT}건 이하",
        f"- 실제 채팅 턴: {run['chat_turns']} · 걸린 시간 {run['elapsed_seconds']:.0f}초",
    ]
    if out.get("stopped"):
        lines.append(f"- **중간에 멈춤**: {out['stopped']}")
    if out.get("rejudged"):
        lines.append(f"- **다시 판정함**(기록은 그대로, 판정기만 고침): 바뀐 판정기 {', '.join(out['rejudged']['changed_judges']) or '없음'}")

    lines += ["", "## 1. 단계별 기억 상태 (L1 저장)", "",
              "| 단계 | 넣은 말 | 활성 기억 | 이 단계 저장 | 빠진 기억 | 겹쳐 맞은 판정기 | 판정기에 안 맞는 기억 | 앞 단계 기억이 바뀜 | 질문 뒤 기억 수 |",
              "| --- | ---: | ---: | --- | --- | --- | ---: | --- | ---: |"]
    for stage in stages:
        state = stage.get("state")
        if not state:
            lines.append(f"| {stage['id']} | {len(stage['messages'])} | (멈춤) | | | | | | |")
            continue
        after = stage.get("memory_count_after_probes")
        drift = "" if after in (None, state["memory_count"]) else " ⚠ 달라짐(다른 워커?)"
        lines.append(
            f"| {stage['id']} | {len(stage['messages'])} | {state['memory_count']} | {state['stored_this_stage']}/{state['expected_this_stage']} | "
            f"{', '.join(state['missing']) or '없음'} | {', '.join(state['duplicate']) or '없음'} | {len(state['unmatched'])} | "
            f"{', '.join(state['changed_since_previous']) or '없음'} | {after if after is not None else ''}{drift} |")
    blocked = [(stage["id"], m["ref"], m["spring"].get("error")) for stage in stages for m in stage["messages"] if not m["spring"].get("ok")]
    if blocked:
        lines += ["", "차단·실패한 기억할 말: " + ", ".join(f"{sid} {ref}({error})" for sid, ref, error in blocked)]
    for stage in stages:
        for row in (stage.get("state") or {}).get("unmatched") or []:
            lines.append(f"- {stage['id']} 판정기에 안 맞는 기억: [{row['kind']}] {row['content']}")

    lines += ["", "## 2. 단계별 깔때기 (정답 기억이 있는 질문)", "",
              "| 단계 | 기억 수 | 길 | L1 저장 | L2 후보 | L3 최종 | 최종 건수 평균 | 정답 아닌 기억 평균 | 헷갈리는 기억이 같이 들어온 질문 | 계산 일치 |",
              "| --- | ---: | --- | --- | --- | --- | ---: | ---: | ---: | --- |"]
    for stage in stages:
        items = stage["probes"]
        if not items:
            continue
        verdicts = [item["verdict"] for item in items]
        paths = sorted({item["measure"]["path"] for item in items})
        agree = [item["sim_agrees"] for item in items if "sim_agrees" in item]
        lines.append(
            f"| {stage['id']} | {items[0]['measure']['count']} | {'·'.join(paths)} | {_ratio([v['L1'] for v in verdicts])} | "
            f"{_ratio([v['L2'] for v in verdicts])} | {_ratio([v['L3'] for v in verdicts])} | "
            f"{sum(v['final_count'] for v in verdicts) / len(verdicts):.1f} | {sum(v['non_target_in_final'] for v in verdicts) / len(verdicts):.1f} | "
            f"{sum(1 for v in verdicts if v['watch_in_final'])} | {sum(agree)}/{len(agree)} |")
    lines += ["", "'계산 일치'는 이 도구의 가정 계산(simulate)이 서비스의 실제 조회 결과와 같았던 질문 수다. 다르면 4절의 숫자를 믿지 않는다."]

    styles = sorted({item["style"] for stage in stages for item in stage["probes"] if item["verdict"]["targets"]})
    if styles:
        lines += ["", "### 질문 종류별 L3 최종", "", "| 단계 | " + " | ".join(styles) + " |", "| --- | " + " | ".join("---" for _ in styles) + " |"]
        for stage in stages:
            if stage["probes"]:
                cells = [_ratio([item["verdict"]["L3"] for item in stage["probes"] if item["style"] == style]) for style in styles]
                lines.append(f"| {stage['id']} | " + " | ".join(cells) + " |")

    lines += ["", "## 3. 질문별", ""]
    for stage in stages:
        if not stage["probes"]:
            continue
        lines += [f"### {stage['id']} ({stage['label']})", "",
                  "| 질문 | 종류 | 정답 기억 | 거리 | 순위 | 후보 | 최종 | 놓친 이유 | 최종 건수 | 같이 들어온 헷갈리는 기억 | 답변 |",
                  "| --- | --- | --- | ---: | ---: | --- | --- | --- | ---: | --- | --- |"]
        for item in stage["probes"]:
            verdict = item["verdict"]
            sent = item.get("spring")
            answer = "" if sent is None else "받음" if sent.get("ok") else f"없음({sent.get('error')})"
            targets = verdict["targets"] or [None]
            for target in targets:
                if target is None:
                    cells = ["(없음)", "-", "-", "-", "-", ""]
                else:
                    cells = [target["fact"], _fmt(target["distance"]), str(target["rank"] or "-"),
                             "O" if target["candidate"] else "X", "O" if target["final"] else "X",
                             MISS_LABELS.get(target["miss"] or "", "")]
                lines.append(f"| {item['id']} {item['text'][:22]} | {item['style']} | " + " | ".join(cells) +
                             f" | {verdict['final_count']} | {', '.join(verdict['watch_in_final'])} | {answer} |")
        lines.append("")

    lines += ["## 4. 가정 계산: 하한·예산을 바꿨다면 (기록한 거리로 다시 계산. 채팅·임베딩 호출 없음)", ""]
    for stage in stages:
        result = stage.get("sweep")
        if not result:
            continue
        lines += [f"### {stage['id']} ({stage['label']}, 질문 {result['probes_used']}개)", "",
                  "| 거리 하한 (예산 그대로) | 정답 기억이 최종에 든 수 | 최종 건수 평균 | 정답 아닌 기억 평균 | 헷갈리는 기억이 든 횟수 |",
                  "| --- | --- | ---: | ---: | ---: |"]
        for row in result["by_floor"]:
            name = "없음" if row["floor"] is None else f"{row['floor']:.2f}"
            mark = " (지금)" if row["floor"] == out["floor"] else ""
            lines.append(f"| {name}{mark} | {row['target_final']}/{row['targets']} | {row['mean_final']} | {row['mean_non_target']} | {row['watch_in_final']} |")
        lines += ["", "| 예산 건수 (하한 그대로) | 정답 기억이 최종에 든 수 | 최종 건수 평균 | 정답 아닌 기억 평균 | 헷갈리는 기억이 든 횟수 |",
                  "| --- | --- | ---: | ---: | ---: |"]
        for row in result["by_budget"]:
            mark = " (지금)" if row["max_items"] == out["max_items"] else ""
            lines.append(f"| {row['max_items']}{mark} | {row['target_final']}/{row['targets']} | {row['mean_final']} | {row['mean_non_target']} | {row['watch_in_final']} |")
        lines.append("")

    lines += ["## 5. 조회 규칙 후보 비교 (기록한 거리로 계산. 채팅·임베딩 호출 없음)", "",
              "- 정답 포함: 정답 기억이 최종 조회에 든 수 / 정답 기억 수. 질문 종류별.",
              "- 잡담: 기억이 필요 없는 말(style chat)의 최종 조회 건수 평균. 전부 끼어든 기억이다. 괄호는 그중 시간 창 일정.",
              "- 일정 통째: 일정을 통째로 묻는 질문(style schedule_all)에서 최종 조회에 든 시간 창 일정 / 시간 창 일정 전체.", ""]
    for stage in stages:
        rules = (stage.get("sweep") or {}).get("by_rule")
        if not rules:
            continue
        styles = sorted({style for row in rules for style, group in row["by_style"].items() if group["targets"]} - {"schedule_all"})
        lines += [f"### {stage['id']} ({stage['label']})", "",
                  "| 규칙 | 정답 포함 전체 | " + " | ".join(styles) + " | 잡담 최종 건수 평균 | 잡담 0건 질문 | 일정 통째 | 전체 최종 건수 평균 |",
                  "| --- | --- | " + " | ".join("---" for _ in styles) + " | --- | --- | --- | ---: |"]
        for row in rules:
            groups = row["by_style"]
            cells = [f"{groups[s]['target_final']}/{groups[s]['targets']}" if s in groups else "-" for s in styles]
            chat, whole = groups.get("chat"), groups.get("schedule_all")
            chat_mean = f"{chat['final'] / chat['probes']:.1f} ({chat['window_final'] / chat['probes']:.1f})" if chat else "-"
            chat_empty = f"{chat['empty']}/{chat['probes']}" if chat else "-"
            whole_cell = f"{whole['window_final']}/{whole['window_total']}" if whole else "-"
            mark = " (지금)" if row["floor"] == out["floor"] and row["guarantee"] == out.get("guarantee", 0) else ""
            lines.append(f"| {row['name']}{mark} | {row['target_final']}/{row['targets']} | " + " | ".join(cells) +
                         f" | {chat_mean} | {chat_empty} | {whole_cell} | {row['mean_final']} |")
        lines.append("")

    excluded = [(stage["id"], item["id"], item["excluded"]) for stage in stages for item in stage["probes"] if item.get("excluded")]
    lines += [f"채점에서 뺀 질문: {excluded or '없음'}", "",
              "L4(답변)는 사람 채점이다. `-scoring.csv`의 score 칸에 0/1을 적는다. 열쇠(`-key.csv`)는 채점이 끝난 뒤에 연다."]
    return "\n".join(lines)


# ---------------------------------------------------------------------------
# 6. 명령행
# ---------------------------------------------------------------------------


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__.split("\n")[0])
    parser.add_argument("--file", default="eval/scenarios/many.yaml")
    parser.add_argument("--scenario", default=None, help="시나리오 ID. 없으면 파일의 첫 번째")
    parser.add_argument("--max-stage", default=None, help="이 단계까지만 돈다. 예: S1")
    parser.add_argument("--probe", action="append", default=[], help="이 질문만 던진다. 여러 번 가능. 예: --probe Q01")
    parser.add_argument("--no-answers", action="store_true", help="질문을 채팅으로 보내지 않는다(L1~L3와 거리만)")
    parser.add_argument("--answers-stage", action="append", default=[],
                        help="이 단계에서만 답변을 받는다. 여러 번 가능. 없으면 모든 단계. 예: --answers-stage S3")
    parser.add_argument("--probes-only", action="store_true",
                        help="기억을 지우지도 쌓지도 않고, 지금 DB의 기억에 마지막 단계의 질문만 던진다(같은 기억으로 조회 설정만 바꿔 다시 볼 때)")
    parser.add_argument("--seed", type=int, default=None, help="채점표 코드의 무작위 씨앗. 기본은 새로 뽑아 기록한다")
    parser.add_argument("--base-url", default="http://localhost:8080/api")
    parser.add_argument("--character", action="append", default=[], help="별칭=캐릭터ID. 예: c1=1")
    parser.add_argument("--pad-turns", type=int, default=22, help="질문마다 그 전에 넣는 완충 잡담 턴 수(최근 대화 범위 20턴보다 커야 한다)")
    parser.add_argument("--job-timeout", type=float, default=90.0, help="기억 작업 done 대기 상한(초)")
    parser.add_argument("--send-retries", type=int, default=2, help="전송이 시간 초과·서버 오류일 때 다시 보내는 횟수")
    parser.add_argument("--ai-client", choices=["fake", "fastapi", "unknown"], default="unknown", help="Spring의 AI 연결 방식. 기록용")
    parser.add_argument("--no-manage-worker", action="store_true", help="워커를 이 도구가 켜고 끄지 않는다(권하지 않는다. 질문이 기억으로 저장된다)")
    parser.add_argument("--dry-run", action="store_true", help="보내지 않고 단계와 실제 채팅 턴 수만 보여 준다")
    parser.add_argument("--run-id", default=None)
    parser.add_argument("--rejudge", default=None, metavar="RUN_ID",
                        help="이미 돈 실행의 기록을 지금 시나리오 파일의 판정기로 다시 판정해 요약을 다시 쓴다(보내지 않는다)")
    args = parser.parse_args()

    if args.rejudge:
        saved_path = RESULTS_DIR / f"many-{args.rejudge}.json"
        if not saved_path.exists():
            parser.error(f"기록이 없다: {saved_path}")
        saved = json.loads(saved_path.read_text(encoding="utf-8"))
        try:
            _, scenario = load_many(ROOT / saved["run"]["scenario_file"], saved["result"]["scenario_id"])
        except replay.ScenarioError as exc:
            parser.error(str(exc))
        out = rejudge(saved["result"], scenario)
        saved_path.write_text(json.dumps(saved, ensure_ascii=False, indent=1, default=str), encoding="utf-8")
        summary = render_summary(saved["run"], out)
        (RESULTS_DIR / f"many-{args.rejudge}.md").write_text(summary, encoding="utf-8")
        print(summary)
        print(f"\n다시 판정한 판정기: {out['rejudged']['changed_judges'] or '없음'}")
        return 0

    path = ROOT / args.file
    try:
        doc, scenario = load_many(path, args.scenario)
        stages = select_stages(scenario, args.max_stage)
    except replay.ScenarioError as exc:
        parser.error(str(exc))
    probes = [p for p in scenario["probes"] if not args.probe or p["id"] in args.probe]
    if args.pad_turns < 0:
        parser.error("--pad-turns는 0 이상이어야 한다")
    unknown_stages = sorted(set(args.answers_stage) - {stage["id"] for stage in stages})
    if unknown_stages:
        parser.error(f"--answers-stage {unknown_stages}가 고른 단계에 없다")
    turns = chat_turns(stages, probes, not args.no_answers, args.answers_stage, args.probes_only)

    if args.dry_run:
        shifted, days = shift_many(scenario, date.today())
        total = 0
        asked = 0
        for stage in select_stages(shifted, args.max_stage):
            total += len(stage["messages"])
            if args.probes_only and stage["id"] != stages[-1]["id"]:
                continue
            answered = answers_at(stage["id"], not args.no_answers, args.answers_stage)
            asked += answered
            print(f"{stage['id']} 기억할 말 {len(stage['messages'])}개(누적 {total}) → 질문 {len(probes)}개"
                  f"{' (답변 받음)' if answered else ' (거리만)'}{' · 기억은 쌓지 않음' if args.probes_only else ''}")
            for message in stage["messages"]:
                print(f"    {message['ref']} {message['text']}")
        inserted = asked * len(probes) * args.pad_turns
        print(f"\n시나리오 {scenario['id']} · 날짜 {days:+d}일 · 실제 채팅 {turns}턴 · 직접 넣는 잡담 {inserted}턴")
        return 0

    email, password = os.environ.get("REPLAY_EMAIL"), os.environ.get("REPLAY_PASSWORD")
    if not email or not password:
        parser.error("REPLAY_EMAIL·REPLAY_PASSWORD 환경 변수가 필요하다 (코드·파일에 적지 않는다)")
    settings = get_settings()
    database_url = settings.database_url
    if not database_url or not run_eval.is_local_database(database_url):
        parser.error("로컬 DB에서만 돈다(대화 기록을 넣고 기억을 지운다). .env의 DATABASE_URL을 확인한다")

    from app.memory.embedding import get_embedder

    client = replay.SpringClient(args.base_url)
    client.login(email, password)
    seed = args.seed if args.seed is not None else secrets.randbelow(1_000_000)
    run_id = args.run_id or run_eval.new_run_id()
    print(f"로그인 memberId {client.member_id} / {args.base_url} / run {run_id} / 실제 채팅 {turns}턴 예정", flush=True)

    RESULTS_DIR.mkdir(parents=True, exist_ok=True)
    worker: Any = ac_run.NoWorker() if args.no_manage_worker else ac_run.ManagedWorker(RESULTS_DIR / f"many-{run_id}-worker.log")
    config = ManyConfig(scenario_path=path, scenario_id=args.scenario, character_ids=replay.parse_character_args(args.character),
                        pad_turns=args.pad_turns, job_timeout=args.job_timeout, send_retries=args.send_retries,
                        max_stage=args.max_stage, probe_ids=args.probe, answers=not args.no_answers,
                        answer_stages=args.answers_stage, probes_only=args.probes_only,
                        floor=settings.memory_search_max_distance, guarantee=settings.memory_search_guarantee)
    started = time.monotonic()
    out_json = RESULTS_DIR / f"many-{run_id}.json"

    def run_info() -> dict:
        return {"run_id": run_id, "scenario_file": args.file, "seed": seed, "ai_client_mode": args.ai_client,
                "manage_worker": not args.no_manage_worker, "git_commit": ac_run._git_commit(), "models": ac_run._models(),
                "chat_turns": turns, "elapsed_seconds": time.monotonic() - started}

    def save(out: dict) -> dict:
        run = run_info()
        out_json.write_text(json.dumps({"run": run, "result": out}, ensure_ascii=False, indent=1, default=str), encoding="utf-8")
        return run

    try:
        with Session(create_engine(database_url)) as session:
            reader = ManyReader(session, embedder=get_embedder())
            writer = ac_run.DbHistoryWriter(session)
            out = run_many(config, client, reader, writer, worker, on_save=save)  # 단계가 끝날 때마다 저장한다
    finally:
        worker.stop()

    run = save(out)
    scoring, key = scoring_rows(out, seed)
    if config.answers:
        ac_run.write_csv(RESULTS_DIR / f"many-{run_id}-scoring.csv", SCORING_COLUMNS, scoring)
        ac_run.write_csv(RESULTS_DIR / f"many-{run_id}-key.csv", KEY_COLUMNS, key)
    summary = render_summary(run, out)
    (RESULTS_DIR / f"many-{run_id}.md").write_text(summary, encoding="utf-8")
    print("\n" + summary)
    print(f"\n기록: {out_json}")
    return 1 if out.get("stopped") else 0


if __name__ == "__main__":
    raise SystemExit(main())
