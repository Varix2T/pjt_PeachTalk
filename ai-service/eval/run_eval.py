"""평가 실행 도구 첫 버전 (S15P31C109-83). 담당: 윤성용

무엇을 하나
- 시나리오 파일(eval/scenarios, 형식 버전 2)의 시나리오를 여러 개 이어서 Spring 경유로 재생한다. 재생 자체는
  eval/replay_chat.py(-237)를 그대로 부른다. 새로 짜지 않는다.
- 시나리오마다 깔때기 4단계를 가이드(docs/memory-eval-guide.md 4.6절) 표의 행으로 푼다.
  L1 저장(활성 기억) · L2 후보(예산 전 후보) · L3 최종(답변 전 facts)은 자동 채점, L4 답변 사용은 사람 채점 칸
  (채점자별 행, 점수 빈칸)으로 남긴다.
- 실패와 "기억 없음"을 섞지 않는다. 전송 실패 · 기억 작업 timeout/failed/미등록 · 조회 unavailable · fake 경로는
  score=excluded로 적고 통과율 분모에서 뺀다. 요약에 "채점 제외"를 따로 센다.
- 같은 run_id 안에서 같은 시나리오를 반복해도(--repeat) 시나리오는 한 사례로 센다. 반복은 repeat 열로 구분하고,
  반복 중 하나라도 실패하면 그 시나리오는 실패다.
- 결과: eval/results/eval-<run_id>.csv(행, Excel용 utf-8-sig) · .json(재생 원본 + 행) · .md(요약표).
  csv·json은 git 제외. 보고서는 .md로 따로 쓴다.

L1 채점 규칙 (가이드 4.2절. replay_chat의 판정보다 엄격하다)
- active 판정기: 맞는 활성 기억이 정확히 1건이어야 통과. 0건은 "누락", 2건 이상은 "중복".
- 서로 다른 active 판정기가 같은 기억 1건에 걸리면 둘 다 실패("한 기억이 두 판정기를 채움").
- 판정기에 안 걸린 추가 기억은 실패가 아니고 info 행으로 남긴다.
- empty 범위: 활성 기억 0건이면 통과. 다른 사용자(u2) 범위는 로그인 계정으로 볼 수 없어 excluded로 적는다.

L2 후보에 대해
- get_context는 후보를 돌려주지 않아, 같은 모듈의 load_candidates(+ collect_beyond_shortcut)를 도구가 직접 불러
  "예산 전 후보"를 적는다. 서비스 코드는 손대지 않는다.
- 개발 사례는 기억이 10건 이하라 지름길이 작동해 후보 = 활성 기억 전부다. 그래서 L2는 거의 항상 통과하며,
  L2가 뜻을 가지려면 기억 10건 초과 사례가 필요하다(가이드 4.1절). 임베더 없이 돌리므로 10건 초과 시 최근 언급순(-149)이다.

기억 초기화(--reset-memory)에 대해
- 시나리오 10개가 모두 같은 사용자·캐릭터(u1·c1)를 쓰므로 연달아 돌리면 앞 시나리오의 기억이 다음 시나리오에 남는다.
  옵션을 켜면 시나리오 시작 전에 그 (사용자, 캐릭터)의 ai.memory_events(버전은 CASCADE)·ai.memory_jobs를 지운다.
- 이 도구가 DB에 쓰는 유일한 지점이다. DATABASE_URL 호스트가 localhost·127.0.0.1·::1이 아니면 거부한다.

적지 않는 것(미측정)
- prompt_tokens·memory_tokens·model·prompt_version 열은 Spring 응답에 없어 비워 둔다. 글자 수(memory_chars)와 토큰은 다르다.
- 조건 A(기억 없음)는 Spring 설정으로 기억을 꺼야 하는데 아직 그 설정이 없다. --condition은 적는 값일 뿐이다(-84).

실행 (ai-service 폴더. Spring AI_CLIENT=fastapi · FastAPI · 기억 워커 · DB가 떠 있어야 한다. 로그인 정보는 환경 변수로만)
    REPLAY_EMAIL=... REPLAY_PASSWORD=... python eval/run_eval.py --ai-client fastapi --anchor-today --reset-memory --character c1=2 --character c2=3
    python eval/run_eval.py --scenario DEV-02 --scenario DEV-04 --filler-cap 2 --ai-client fastapi --reset-memory
    python eval/run_eval.py --ai-client fake --filler-cap 1        # 동작 확인용. L1~L3은 전부 excluded로 남는다
"""

from __future__ import annotations

import argparse
import csv
import json
import os
import secrets
import sys
from collections import Counter
from dataclasses import dataclass, field
from datetime import date, datetime, timezone
from pathlib import Path
from typing import Any, Protocol

import httpx
import yaml
from sqlalchemy import create_engine, delete
from sqlalchemy.engine import make_url
from sqlalchemy.orm import Session

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT))
sys.path.insert(0, str(Path(__file__).resolve().parent))

import replay_chat as replay  # noqa: E402  (eval/은 패키지가 아니라 같은 폴더에서 읽는다)
from app.core.config import get_settings  # noqa: E402
from app.memory.context import SHORTCUT_LIMIT, collect_beyond_shortcut, get_context, load_candidates, today_in_service_tz  # noqa: E402
from app.memory.models import MemoryEvent, MemoryJob  # noqa: E402
from app.memory.schemas import ContextRequest  # noqa: E402

PASS, FAIL, EXCLUDED, INFO, PENDING = "pass", "fail", "excluded", "info", ""
AUTO_LAYERS = ("L1", "L2", "L3")
CSV_COLUMNS = [
    "run_id", "scenario_id", "condition", "repeat", "layer", "item", "expected", "actual", "score", "scorer", "note",
    "memory_items", "memory_chars", "truncated", "prompt_tokens", "memory_tokens", "model", "prompt_version",
]
UNMEASURED = [
    "prompt_tokens·memory_tokens·model·prompt_version: Spring 응답에 없어 비워 둔다.",
    "조건 A(기억 없음)는 아직 Spring에서 끌 수 없다. condition 열은 적는 값이다(-84).",
    "L2 후보는 임베더 없이(지름길·최근 언급순) 모은 것이다. 의미 검색 경로의 후보는 임베더 연결 뒤 다시 잰다.",
]
LOCAL_HOSTS = {"localhost", "127.0.0.1", "::1"}


def new_run_id(now: datetime | None = None) -> str:
    stamp = (now or datetime.now()).strftime("%Y%m%d-%H%M%S")
    return f"{stamp}-{secrets.token_hex(2)}"


def is_local_database(url: str) -> bool:
    """--reset-memory는 로컬 DB에서만. 호스트가 없으면(sqlite 등) 로컬로 본다."""
    host = make_url(url).host
    return host is None or host in LOCAL_HOSTS


def list_scenario_ids(path: Path) -> list[str]:
    doc = yaml.safe_load(path.read_text(encoding="utf-8"))
    return [s["id"] for s in (doc.get("scenarios") or []) if isinstance(s, dict) and "id" in s]


# ---------------------------------------------------------------------------
# 1. DB 읽기(+초기화). replay_chat의 읽기에 후보·예산 정보·초기화를 더한다
# ---------------------------------------------------------------------------


class FunnelReader(replay.MemoryReader, Protocol):
    last_context: dict | None

    def candidates(self, user_id: int, character_id: int, query: str) -> list[dict]: ...
    def reset(self, user_id: int, character_id: int) -> dict: ...


class FunnelDbReader(replay.DbMemoryReader):
    """replay_chat.DbMemoryReader + L2 후보 + L3 예산 정보 + 기억 초기화."""

    def __init__(self, session: Session, **kwargs: Any):
        super().__init__(session, **kwargs)
        self.last_context: dict | None = None

    def _request(self, user_id: int, character_id: int, query: str) -> ContextRequest:
        return ContextRequest(user_id=user_id, character_id=character_id, query=query)

    def context(self, user_id: int, character_id: int, query: str) -> tuple[str, list[dict]]:
        self.session.rollback()
        now = datetime.now(get_settings().tz)
        result = get_context(self.session, self._request(user_id, character_id, query), now=now, embedder=None)
        self.last_context = {
            "status": result.status, "memory_items": len(result.facts),
            "memory_chars": sum(len(f.content or "") for f in result.facts), "truncated": result.truncated,
        }
        return result.status, [replay._fact_summary(f.model_dump(mode="json")) for f in result.facts]

    def candidates(self, user_id: int, character_id: int, query: str) -> list[dict]:
        """_get_context의 1단계와 같은 길로 '예산 전 후보'를 모은다. 임베더는 없다."""
        self.session.rollback()
        today = today_in_service_tz(datetime.now(get_settings().tz))
        found = load_candidates(self.session, user_id, character_id, today)
        if len(found) > SHORTCUT_LIMIT:
            found = collect_beyond_shortcut(self.session, None, self._request(user_id, character_id, query), found, {})
        return [replay._fact_summary(c.fact.model_dump(mode="json")) for c in found]

    def reset(self, user_id: int, character_id: int) -> dict:
        """이 (사용자, 캐릭터)의 기억 사건(버전은 CASCADE)과 작업 행을 지운다. 호출 전에 로컬 DB인지 확인한다."""
        self.session.rollback()
        jobs = self.session.execute(
            delete(MemoryJob).where(MemoryJob.user_id == user_id, MemoryJob.character_id == character_id)
        ).rowcount
        events = self.session.execute(
            delete(MemoryEvent).where(MemoryEvent.user_id == user_id, MemoryEvent.character_id == character_id)
        ).rowcount
        self.session.commit()
        return {"events": events, "jobs": jobs}


# ---------------------------------------------------------------------------
# 2. 제외 사유. 실패를 "기억 없음"으로 읽지 않기 위해 먼저 가른다
# ---------------------------------------------------------------------------


def exclusion_reasons(result: dict) -> tuple[str | None, str | None, list[str]]:
    """(L1 제외 사유, L2·L3 제외 사유, 잡담 턴 경고). None이면 채점한다.

    대화 턴(message)의 전송 실패·작업 미완료는 저장 상태를 믿을 수 없으니 L1~L3 모두 제외한다.
    probe 턴은 전송 실패만 본다(그 턴의 추출은 질문 뒤 일이라 L1에 영향 없음). 잡담(filler) 턴의 문제는 경고로만 남긴다.
    """
    reasons: list[str] = []
    warnings: list[str] = []
    if result.get("ai_client_mode") == "fake":
        reasons.append("fake 경로: 기억이 등록되지 않는다")
    for turn in result.get("turns") or []:
        label = f"turn {turn['turn']}({turn.get('ref') or turn['kind']})"
        sent = turn["spring"]
        if not sent["ok"]:
            text = f"전송 실패 {label}: {sent.get('status_code')} {sent.get('error')}"
            (warnings if turn["kind"] == "filler" else reasons).append(text)
            continue
        if turn["kind"] == "probe":
            continue
        job = turn.get("job") or {}
        text = None
        if job.get("timed_out"):
            text = f"기억 작업 timeout {label}: {job.get('status')}"
        elif job.get("status") == "failed":
            text = f"기억 작업 failed {label}"
        elif job.get("status") == "not_registered" and result.get("ai_client_mode") != "fake":
            text = f"기억 작업 미등록 {label} (입력 차단 또는 fake 경로)"
        if text:
            (warnings if turn["kind"] == "filler" else reasons).append(text)
    l1 = "; ".join(reasons) or None
    l23 = l1
    if (result.get("context") or {}).get("status") == "unavailable":
        l23 = "; ".join([*reasons, "조회 장애(unavailable)"])
    return l1, l23, warnings


# ---------------------------------------------------------------------------
# 3. 행 만들기 (가이드 4.6절 열)
# ---------------------------------------------------------------------------


def build_rows(run_id: str, condition: str, repeat: int, scenario: dict, result: dict,
               candidates: list[dict] | None, context_meta: dict | None, scorers: list[str]) -> list[dict]:
    judges = scenario["facts"]
    expected = scenario["expected"]
    l1_reason, l23_reason, _ = exclusion_reasons(result)
    meta = context_meta or {}
    base = {"run_id": run_id, "scenario_id": scenario["id"], "condition": condition, "repeat": repeat}
    rows: list[dict] = []

    def add(layer: str, item: str, exp: Any, actual: Any, score: str, note: str = "", scorer: str = "") -> None:
        rows.append({
            **base, "layer": layer, "item": item, "expected": exp, "actual": actual, "score": score, "scorer": scorer, "note": note,
            "memory_items": meta.get("memory_items", ""), "memory_chars": meta.get("memory_chars", ""),
            "truncated": meta.get("truncated", ""), "prompt_tokens": "", "memory_tokens": "", "model": "", "prompt_version": "",
        })

    # L1 저장
    login_user = scenario["probe"]["user"]
    for entry in result.get("memory_state") or []:
        scope = entry["scope"]
        tag = f"{scope['user']}/{scope['character']}"
        active_hits = {name: hit["event_ids"] for name, hit in entry.get("active", {}).items()}
        shared = {eid for eid, n in Counter(e for ids in active_hits.values() for e in ids).items() if n > 1}
        for name, ids in active_hits.items():
            if l1_reason:
                score, note = EXCLUDED, l1_reason
            elif len(ids) == 1 and not shared & set(ids):
                score, note = PASS, ""
            elif not ids:
                score, note = FAIL, "누락"
            elif shared & set(ids):
                score, note = FAIL, "한 기억이 두 판정기를 채움"
            else:
                score, note = FAIL, f"중복 {len(ids)}건"
            add("L1", f"active:{name}@{tag}", "활성 1건", ids, score, note)
        for name, hit in entry.get("not_active", {}).items():
            ids = hit["event_ids"]
            score, note = (EXCLUDED, l1_reason) if l1_reason else (PASS, "") if not ids else (FAIL, "활성으로 남음")
            add("L1", f"not_active:{name}@{tag}", "활성 0건", ids, score, note)
        scope_entry = next((e for e in expected.get("memory_state") or [] if e.get("scope") == scope), {})
        if scope_entry.get("empty"):
            if scope["user"] != login_user:
                # 실행 장애(excluded)가 아니라 도구 한계라 참고(info)로 남긴다. 격리 확인은 u2 계정으로 따로 로그인해 돌린다
                add("L1", f"empty@{tag}", "활성 0건", "", INFO, "확인 불가: 다른 사용자 범위는 로그인 계정으로 조회할 수 없다")
            elif l1_reason:
                add("L1", f"empty@{tag}", "활성 0건", entry.get("fact_count"), EXCLUDED, l1_reason)
            else:
                count = entry.get("fact_count", 0)
                add("L1", f"empty@{tag}", "활성 0건", count, PASS if count == 0 else FAIL, "" if count == 0 else "기억이 남아 있음")
        matched = {e for ids in active_hits.values() for e in ids}
        extra = entry.get("fact_count", 0) - len(matched)
        if extra > 0 and scope["user"] == login_user:
            add("L1", f"extra@{tag}", "-", f"{extra}건", INFO, "판정기에 안 걸린 추가 기억. 실패 아님")

    # L2 후보 · L3 최종
    ctx_expected = expected.get("context") or {}
    ctx = result.get("context") or {}
    l2_failed: set[str] = set()
    for name in ctx_expected.get("include") or []:
        if l23_reason:
            add("L2", f"include:{name}", "후보 1건 이상", "", EXCLUDED, l23_reason)
        elif candidates is None:
            add("L2", f"include:{name}", "후보 1건 이상", "", EXCLUDED, "후보 조회 실패")
        else:
            hits = [c["event_id"] for c in candidates if replay.fact_matches(judges[name], c)]
            if not hits:
                l2_failed.add(name)
            add("L2", f"include:{name}", "후보 1건 이상", hits, PASS if hits else FAIL, "" if hits else "후보 누락 (임베딩·시간 창·하한)")

    if ctx_expected.get("status") is not None:
        actual_status = ctx.get("status")
        if l23_reason:
            add("L3", "status", ctx_expected["status"], actual_status, EXCLUDED, l23_reason)
        else:
            add("L3", "status", ctx_expected["status"], actual_status, PASS if actual_status == ctx_expected["status"] else FAIL)
    for name, hit in (ctx.get("include") or {}).items():
        ids = hit["event_ids"]
        if l23_reason:
            add("L3", f"include:{name}", "facts 1건 이상", ids, EXCLUDED, l23_reason)
        elif ids:
            add("L3", f"include:{name}", "facts 1건 이상", ids, PASS)
        elif name in l2_failed:
            add("L3", f"include:{name}", "facts 1건 이상", ids, FAIL, "L2에서 이미 누락. 원인은 L2에 집계")
        else:
            add("L3", f"include:{name}", "facts 1건 이상", ids, FAIL, "후보에는 있었음. 우선순위·예산에서 빠짐")
    for name, hit in (ctx.get("exclude") or {}).items():
        ids = hit["event_ids"]
        score, note = (EXCLUDED, l23_reason) if l23_reason else (PASS, "") if not ids else (FAIL, "제외 대상이 facts에 남음")
        add("L3", f"exclude:{name}", "facts 0건", ids, score, note)

    # L4 답변 사용 (사람)
    answer = result.get("probe_answer")
    answer_note = "fake 경로 답변: 채점 대상 아님" if result.get("ai_client_mode") == "fake" else ""
    answer_expected = expected.get("answer") or {}
    for item in answer_expected.get("required") or []:
        for scorer in scorers:
            add("L4", item["id"], f"[required] {item['text']}", answer, PENDING, answer_note, scorer)
    for item in answer_expected.get("forbidden") or []:
        for scorer in scorers:
            add("L4", item["id"], f"[forbidden:{item.get('type', '-')}] {item['text']}", answer, PENDING, answer_note, scorer)
    return rows


def error_rows(run_id: str, condition: str, repeat: int, scenario_id: str, error: str) -> list[dict]:
    """재생 자체가 죽은 시나리오. 자동 층 세 개를 excluded로 남겨 '빈 기억'으로 읽히지 않게 한다."""
    return [{
        "run_id": run_id, "scenario_id": scenario_id, "condition": condition, "repeat": repeat, "layer": layer, "item": "run",
        "expected": "", "actual": "", "score": EXCLUDED, "scorer": "", "note": error,
        "memory_items": "", "memory_chars": "", "truncated": "", "prompt_tokens": "", "memory_tokens": "", "model": "", "prompt_version": "",
    } for layer in AUTO_LAYERS]


# ---------------------------------------------------------------------------
# 4. 집계와 보고서
# ---------------------------------------------------------------------------


def summarize(rows: list[dict]) -> dict:
    """시나리오 × 층의 판정. 반복은 합쳐서 하나라도 실패면 실패. excluded가 하나라도 있으면 그 층은 채점 제외."""
    per: dict[str, dict[str, Counter]] = {}
    for row in rows:
        if row["score"] == INFO:
            continue
        per.setdefault(row["scenario_id"], {}).setdefault(row["layer"], Counter())[row["score"] or "pending"] += 1

    verdicts: dict[str, dict[str, str]] = {}
    totals = {layer: {"pass": 0, "fail": 0, "excluded": 0, "no_items": 0} for layer in AUTO_LAYERS}
    for scenario_id, layers in per.items():
        verdicts[scenario_id] = {}
        for layer in AUTO_LAYERS:
            counts = layers.get(layer)
            if not counts:
                verdicts[scenario_id][layer] = "-"
                totals[layer]["no_items"] += 1
                continue
            verdict = EXCLUDED if counts[EXCLUDED] else FAIL if counts[FAIL] else PASS
            verdicts[scenario_id][layer] = verdict
            totals[layer][verdict] += 1
        verdicts[scenario_id]["L4"] = "pending" if layers.get("L4") else "-"
    return {
        "scenarios": len(per), "totals": totals, "verdicts": verdicts,
        "l4_pending_rows": sum(1 for r in rows if r["layer"] == "L4" and r["score"] == PENDING),
        "failures": [{"scenario_id": r["scenario_id"], "repeat": r["repeat"], "layer": r["layer"], "item": r["item"], "note": r["note"]}
                     for r in rows if r["score"] == FAIL],
        "exclusions": sorted({(r["scenario_id"], r["layer"], r["note"]) for r in rows if r["score"] == EXCLUDED}),
        "infos": sorted({(r["scenario_id"], r["item"], r["note"]) for r in rows if r["score"] == INFO}),
    }


def render_markdown(run: dict) -> str:
    summary = run["summary"]
    totals = summary["totals"]
    lines = [
        f"# 평가 실행 {run['run_id']} (S15P31C109-83)",
        "",
        f"- 실행: {run['ran_at']} · 조건 {run['condition']} · 경로 {run['ai_client_mode']} · 시나리오 {len(run['scenario_ids'])}개 × 반복 {run['repeat']}",
        f"- 파일: `{run['scenario_file']}` · filler_cap {run['filler_cap']} · anchor_today {run['anchor_today']} · reset_memory {run['reset_memory']}",
        f"- **{run['evidence']}**",
        "- 행 파일: `eval-<run_id>.csv`(채점표, L4는 채점자별 빈칸) · `eval-<run_id>.json`(재생 원본)",
        "",
        "## 층별 집계 (시나리오 단위, 반복은 합산)",
        "",
        "| 층 | 통과 | 실패 | 채점 제외 | 항목 없음 |",
        "| --- | --- | --- | --- | --- |",
    ]
    for layer in AUTO_LAYERS:
        t = totals[layer]
        lines.append(f"| {layer} | {t['pass']} | {t['fail']} | {t['excluded']} | {t['no_items']} |")
    lines += [f"| L4 | 사람 채점 대기 {summary['l4_pending_rows']}행 | | | |", "", "## 시나리오별", "",
              "| 시나리오 | L1 저장 | L2 후보 | L3 최종 | L4 사용 | 기억 건수 | 글자 수 | truncated |",
              "| --- | --- | --- | --- | --- | --- | --- | --- |"]
    meta_by_id: dict[str, dict] = {}
    for entry in run["scenarios"]:
        if entry.get("context_meta"):
            meta_by_id[entry["scenario"]] = entry["context_meta"]
    for scenario_id in run["scenario_ids"]:
        v = summary["verdicts"].get(scenario_id, {})
        m = meta_by_id.get(scenario_id, {})
        lines.append(f"| {scenario_id} | {v.get('L1', '-')} | {v.get('L2', '-')} | {v.get('L3', '-')} | {v.get('L4', '-')} | "
                     f"{m.get('memory_items', '')} | {m.get('memory_chars', '')} | {m.get('truncated', '')} |")
    if summary["failures"]:
        lines += ["", "## 실패 항목", ""]
        lines += [f"- {f['scenario_id']} (반복 {f['repeat']}) {f['layer']} `{f['item']}`: {f['note']}" for f in summary["failures"]]
    if summary["exclusions"]:
        lines += ["", "## 채점 제외 사유", ""]
        lines += [f"- {sid} {layer}: {note}" for sid, layer, note in summary["exclusions"]]
    if summary["infos"]:
        lines += ["", "## 참고 (채점에 넣지 않음)", ""]
        lines += [f"- {sid} `{item}`: {note}" for sid, item, note in summary["infos"]]
    lines += ["", "## 미측정·한계", ""]
    lines += [f"- {u}" for u in UNMEASURED]
    lines += [f"- {u}" for u in replay.LIMITS]
    return "\n".join(lines) + "\n"


def write_csv(rows: list[dict], path: Path) -> None:
    with path.open("w", encoding="utf-8-sig", newline="") as f:
        writer = csv.DictWriter(f, fieldnames=CSV_COLUMNS)
        writer.writeheader()
        for row in rows:
            writer.writerow({k: json.dumps(v, ensure_ascii=False) if isinstance(v, list) else v for k, v in row.items()})


# ---------------------------------------------------------------------------
# 5. 묶음 실행
# ---------------------------------------------------------------------------


@dataclass
class EvalConfig:
    scenario_path: Path
    scenario_ids: list[str] = field(default_factory=list)  # 비면 파일의 전부
    run_id: str = field(default_factory=new_run_id)
    condition: str = "C"
    character_ids: dict[str, int] = field(default_factory=dict)
    filler_cap: int | None = None
    job_timeout: float = 60.0
    ai_client_mode: str = "unknown"
    anchor_today: bool = False
    today: date | None = None
    reset_memory: bool = False
    repeat: int = 1
    scorers: list[str] = field(default_factory=lambda: ["S1", "S2"])


def run_all(config: EvalConfig, client: replay.SpringClient, reader: FunnelReader) -> dict:
    """로그인은 끝난 client를 받는다. 시나리오마다 (초기화 →) 재생 → 후보 조회 → 행 생성. 한 시나리오가 죽어도 다음으로 간다."""
    if client.member_id is None:
        raise replay.SpringError("로그인이 먼저다")
    ids = list(config.scenario_ids) or list_scenario_ids(config.scenario_path)
    entries: list[dict] = []
    rows: list[dict] = []
    for scenario_id in ids:
        for repeat in range(1, config.repeat + 1):
            entry: dict[str, Any] = {"scenario": scenario_id, "repeat": repeat}
            try:
                doc, scenario = replay.load_scenario(config.scenario_path, scenario_id)
                turns = replay.expand_turns(scenario, doc.get("filler_pool") or [], config.filler_cap)
                characters = replay.resolve_characters({t.character for t in turns}, config.character_ids, client)
                if config.reset_memory:
                    entry["reset"] = {alias: reader.reset(client.member_id, cid) for alias, cid in characters.items()}
                replay_config = replay.ReplayConfig(
                    scenario_path=config.scenario_path, scenario_id=scenario_id, character_ids=characters,
                    filler_cap=config.filler_cap, job_timeout=config.job_timeout, ai_client_mode=config.ai_client_mode,
                    anchor_today=config.anchor_today, today=config.today,
                )
                print(f"\n=== {scenario_id} (반복 {repeat}/{config.repeat}) ===")
                result = replay.run(replay_config, client, reader)
                used = scenario
                if result.get("anchor_date"):
                    used, _ = replay.shift_scenario(scenario, date.fromisoformat(result["anchor_date"]))
                probe = used["probe"]
                candidates: list[dict] | None
                try:
                    candidates = reader.candidates(result["user_id"], result["characters"][probe["character"]], probe["text"])
                except Exception as exc:  # noqa: BLE001  후보 조회 실패는 L2 제외 사유로만 남긴다
                    candidates = None
                    entry["candidates_error"] = f"{type(exc).__name__}: {exc}"[:200]
                context_meta = getattr(reader, "last_context", None)
                _, _, warnings = exclusion_reasons(result)
                scenario_rows = build_rows(config.run_id, config.condition, repeat, used, result, candidates, context_meta, config.scorers)
                entry.update({"result": result, "candidates": candidates, "context_meta": context_meta,
                              "warnings": warnings, "rows": len(scenario_rows)})
            except (replay.SpringError, replay.ScenarioError, httpx.HTTPError, OSError) as exc:
                entry["error"] = f"{type(exc).__name__}: {exc}"[:300]
                scenario_rows = error_rows(config.run_id, config.condition, repeat, scenario_id, entry["error"])
                print(f"{scenario_id}: 재생 실패, 다음으로 간다 — {entry['error']}")
            rows.extend(scenario_rows)
            entries.append(entry)
    summary = summarize(rows)
    return {
        "run_id": config.run_id, "ran_at": datetime.now(timezone.utc).isoformat(), "condition": config.condition,
        "ai_client_mode": config.ai_client_mode, "scenario_file": str(config.scenario_path), "scenario_ids": ids,
        "repeat": config.repeat, "filler_cap": config.filler_cap, "anchor_today": config.anchor_today,
        "reset_memory": config.reset_memory, "scorers": config.scorers,
        "evidence": "실제 FastAPI 경로" if config.ai_client_mode == "fastapi" else "fake/unknown 경로면 연동 증거가 아니다",
        "unmeasured": UNMEASURED, "limits": replay.LIMITS,
        "scenarios": entries, "rows": rows, "summary": summary,
    }


# ---------------------------------------------------------------------------
# 6. 명령행
# ---------------------------------------------------------------------------


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__.split("\n")[0])
    parser.add_argument("--scenario", action="append", default=[], help="시나리오 ID. 여러 번 가능. 없으면 파일의 전부")
    parser.add_argument("--file", default="eval/scenarios/dev.yaml")
    parser.add_argument("--base-url", default="http://localhost:8080/api")
    parser.add_argument("--character", action="append", default=[], help="별칭=캐릭터ID. 예: c1=1. 여러 번 가능")
    parser.add_argument("--filler-cap", type=int, default=None, help="filler 한 묶음당 상한. 빨리 돌릴 때")
    parser.add_argument("--job-timeout", type=float, default=60.0, help="기억 작업 done 대기 상한(초)")
    parser.add_argument("--ai-client", choices=["fake", "fastapi", "unknown"], default="unknown",
                        help="Spring의 peachtalk.ai.client 값. fake면 L1~L3을 채점 제외로 적는다")
    parser.add_argument("--anchor-today", action="store_true", help="시나리오 날짜를 probe가 오늘이 되도록 민다(-242)")
    parser.add_argument("--reset-memory", action="store_true",
                        help="시나리오 시작 전에 그 (사용자, 캐릭터)의 ai 스키마 기억·작업을 지운다. 로컬 DB에서만 허용")
    parser.add_argument("--condition", choices=["A", "C"], default="C", help="기록용. A는 아직 Spring에서 끌 수 없다")
    parser.add_argument("--repeat", type=int, default=1, help="시나리오마다 반복 횟수. 한 사례로 집계된다")
    parser.add_argument("--scorers", default="S1,S2", help="L4 채점자 칸 이름. 쉼표 구분")
    parser.add_argument("--run-id", default=None, help="실행 묶음 ID. 기본 <날짜-시각-난수>")
    parser.add_argument("--out-dir", default="eval/results")
    args = parser.parse_args()

    email, password = os.environ.get("REPLAY_EMAIL"), os.environ.get("REPLAY_PASSWORD")
    if not email or not password:
        parser.error("REPLAY_EMAIL·REPLAY_PASSWORD 환경 변수가 필요하다 (코드·파일에 적지 않는다)")
    database_url = get_settings().database_url
    if not database_url:
        parser.error(".env의 DATABASE_URL이 필요하다 (ai 스키마 읽기)")
    if args.reset_memory and not is_local_database(database_url):
        parser.error("--reset-memory는 로컬 DB(localhost·127.0.0.1)에서만 허용한다")
    if args.repeat < 1:
        parser.error("--repeat는 1 이상")

    config = EvalConfig(
        scenario_path=ROOT / args.file, scenario_ids=args.scenario, run_id=args.run_id or new_run_id(),
        condition=args.condition, character_ids=replay.parse_character_args(args.character),
        filler_cap=args.filler_cap, job_timeout=args.job_timeout, ai_client_mode=args.ai_client,
        anchor_today=args.anchor_today, reset_memory=args.reset_memory, repeat=args.repeat,
        scorers=[s.strip() for s in args.scorers.split(",") if s.strip()],
    )
    client = replay.SpringClient(args.base_url)
    client.login(email, password)
    print(f"run_id={config.run_id} / memberId={client.member_id} / {args.base_url} / ai_client={args.ai_client}"
          + (" / 기억 초기화 켬" if args.reset_memory else "") + (" / 날짜 오늘 기준" if args.anchor_today else ""))

    engine = create_engine(database_url)
    with Session(engine) as session:
        run = run_all(config, client, FunnelDbReader(session))

    out_dir = ROOT / args.out_dir
    out_dir.mkdir(parents=True, exist_ok=True)
    stem = out_dir / f"eval-{config.run_id}"
    stem.with_suffix(".json").write_text(json.dumps(run, ensure_ascii=False, indent=2, default=str), encoding="utf-8")
    write_csv(run["rows"], stem.with_suffix(".csv"))
    stem.with_suffix(".md").write_text(render_markdown(run), encoding="utf-8")

    totals = run["summary"]["totals"]
    print("\n요약 (시나리오 단위): " + " / ".join(
        f"{layer} 통과 {t['pass']} 실패 {t['fail']} 제외 {t['excluded']}" for layer, t in totals.items()))
    print(f"L4 사람 채점 대기 {run['summary']['l4_pending_rows']}행 / {run['evidence']}")
    print(f"기록: {stem}.csv · .json · .md")


if __name__ == "__main__":
    main()
