"""기억 워커의 실패·복구 규칙이 실제 프로세스에서 시간이 흐르며 그대로 동작하는지 확인 (S15P31C109-264).

-229의 규칙은 단위 테스트(가짜 시계)로만 확인했다. 여기서는 진짜 워커 프로세스(`python -m app.memory.jobs`)를 띄우고
DB의 작업 행 상태가 바뀌는 시각을 1초마다 읽어 표로 남긴다. 확인하는 규칙 네 가지:

  1. 실패 → retry(30초×시도) → 3회째 failed            (사용자 A, 메시지 101)
  2. failed 뒤 같은 사용자×캐릭터의 다음 작업은 대기하고  (사용자 A, 메시지 102: 끝까지 queued여야 한다)
     다른 범위는 그대로 진행된다                          (사용자 B, 메시지 101: done)
  3. 집은 워커가 죽으면 lease(120초) 뒤 queued로 회수돼 다시 처리된다   (사용자 C)
  4. 응답 전 FastAPI가 죽어 registered에 남으면 600초 뒤 queued로 회수돼 처리된다   (사용자 D)

GMS 호출 없이 만든다(비용 0).
- 실패는 게이트 모델 주소를 닫힌 포트(127.0.0.1:9)로 바꿔 만든다. 연결 거부 → MemoryLlmError(network) →
  ExtractionError(MEMORY_EXTRACTION_UNAVAILABLE). 실패 기록 경로(record_failure)는 실제 GMS 장애와 같다.
- 성공은 0단계 규칙에 걸리는 글("ㅋㅋㅋ")로 만든다. 게이트를 부르지 않고 stage=rule로 done이 된다.
- "죽은 워커"는 이 도구가 claim_next로 작업을 집은 뒤 처리하지 않고 버려 두는 것으로 흉내 낸다(running + lease_until).
- "응답 전 사망"은 register_job만 하고 mark_queued를 부르지 않는 것으로 흉내 낸다(registered 그대로).

실행 (ai-service 폴더, 로컬 DB만. 워커는 이 도구가 띄우고 끝에 끈다. FastAPI·Spring 불필요):

    python eval/worker_failure_check.py                 # 실제 값(30·120·600초). 약 11분
    python eval/worker_failure_check.py --fast          # 3·10·20초로 줄여 도구 자체를 점검. 약 1분
    python eval/worker_failure_check.py --skip-registered   # 4번(600초)을 빼고 약 2분

테스트 사용자 번호(기본 9001~9004)는 ai 스키마에서만 쓰이는 가짜 번호다. 시작할 때 그 번호의 작업·기억을 지운다.
결과: 표준 출력(markdown 표) + `eval/results/worker-failure-check-<날짜>.json`(git 제외) + 워커 로그 `.log`(git 제외).
"""

from __future__ import annotations

import argparse
import json
import os
import subprocess
import sys
import time
from datetime import date, datetime, timezone
from pathlib import Path

from sqlalchemy import create_engine, text
from sqlalchemy.orm import Session

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT))

from app.core.config import get_settings  # noqa: E402
from app.memory import jobs  # noqa: E402
from app.memory.schemas import ExtractionInput, SourceMessage  # noqa: E402
from eval.run_eval import is_local_database  # noqa: E402

RESULTS_DIR = ROOT / "eval" / "results"
CLOSED_PORT_URL = "http://127.0.0.1:9/v1/chat/completions"  # 아무도 듣지 않는 포트 → 연결 거부
FAIL_TEXT = "10월 19일 오후 2시에 피치회사 면접이 있어."  # 규칙을 통과해 게이트(=실패 지점)까지 간다
SKIP_TEXT = "ㅋㅋㅋ"  # 0단계 규칙에서 끝난다. LLM 호출 없음
FAST_SETTINGS = {
    "MEMORY_JOB_RETRY_BASE_SECONDS": "3",
    "MEMORY_JOB_LEASE_SECONDS": "10",
    "MEMORY_JOB_REGISTERED_TIMEOUT_SECONDS": "20",
    "MEMORY_WORKER_INTERVAL_SECONDS": "1",
}


# ---------------------------------------------------------------------------
# 준비: 테스트 행 지우기, 작업 넣기
# ---------------------------------------------------------------------------


def _input(user_id: int, character_id: int, message_id: int, text_: str) -> ExtractionInput:
    return ExtractionInput(
        user_id=user_id,
        character_id=character_id,
        message=SourceMessage(message_id=message_id, text=text_, at=datetime.now(timezone.utc)),
    )


def clean_test_rows(session: Session, user_ids: list[int]) -> None:
    """테스트 사용자 번호의 작업·기억만 지운다. 다른 사용자는 건드리지 않는다."""
    params = {"ids": list(user_ids)}
    session.execute(
        text("DELETE FROM ai.memory_versions WHERE event_id IN (SELECT id FROM ai.memory_events WHERE user_id = ANY(:ids))"),
        params,
    )
    session.execute(text("DELETE FROM ai.memory_events WHERE user_id = ANY(:ids)"), params)
    session.execute(text("DELETE FROM ai.memory_jobs WHERE user_id = ANY(:ids)"), params)
    session.commit()


def seed_jobs(session: Session, base: int, character_id: int, skip_registered: bool) -> dict[str, dict]:
    """경우별 작업을 만들고 {라벨: {job_id, user_id, message_id, expect}}를 돌려준다. 만든 순서가 집는 순서다."""
    cases: dict[str, dict] = {}

    # 3. 죽은 워커: 먼저 만들고 바로 집어 버려 둔다. claim_next는 가장 오래된 집을 수 있는 작업을 고르므로 첫 번째여야 한다.
    job = jobs.register_job(session, _input(base + 2, character_id, 101, SKIP_TEXT))
    jobs.mark_queued(session, job.id)
    claimed = jobs.claim_next(session)
    assert claimed is not None and claimed.id == job.id, "죽은 워커 흉내용 작업을 집지 못했다"
    cases["C-lease"] = {
        "job_id": job.id, "user_id": base + 2, "message_id": 101, "expect": "done",
        "lease_until": claimed.lease_until.isoformat(), "note": "running으로 집은 뒤 버려 둠. lease 뒤 queued→done이어야 한다",
    }

    # 1. 실패→retry→failed
    job = jobs.register_job(session, _input(base, character_id, 101, FAIL_TEXT))
    jobs.mark_queued(session, job.id)
    cases["A-fail"] = {"job_id": job.id, "user_id": base, "message_id": 101, "expect": "failed",
                       "note": "게이트 연결 거부로 실패. retry 2번 뒤 failed"}

    # 2a. 같은 범위 뒤 작업: 끝까지 queued
    job = jobs.register_job(session, _input(base, character_id, 102, SKIP_TEXT))
    jobs.mark_queued(session, job.id)
    cases["A-wait"] = {"job_id": job.id, "user_id": base, "message_id": 102, "expect": "queued",
                       "note": "A-fail 뒤에 있어 집히면 안 된다(attempts 0 유지)"}

    # 2b. 다른 범위: 진행
    job = jobs.register_job(session, _input(base + 1, character_id, 101, SKIP_TEXT))
    jobs.mark_queued(session, job.id)
    cases["B-other"] = {"job_id": job.id, "user_id": base + 1, "message_id": 101, "expect": "done",
                        "note": "A와 다른 사용자. 바로 done"}

    # 4. 응답 전 사망: registered 그대로
    if not skip_registered:
        job = jobs.register_job(session, _input(base + 3, character_id, 101, SKIP_TEXT))
        cases["D-registered"] = {"job_id": job.id, "user_id": base + 3, "message_id": 101, "expect": "done",
                                 "created_at": job.created_at.isoformat(),
                                 "note": "queued로 바꾸지 않음. registered_timeout 뒤 queued→done이어야 한다"}
    return cases


# ---------------------------------------------------------------------------
# 관찰: 1초마다 상태 읽기, 바뀐 것만 기록
# ---------------------------------------------------------------------------


def read_jobs(session: Session, job_ids: list[int]) -> dict[int, dict]:
    rows = session.execute(
        text(
            "SELECT id, status, attempts, next_retry_at, lease_until, updated_at, result->>'error' AS error "
            "FROM ai.memory_jobs WHERE id = ANY(:ids)"
        ),
        {"ids": list(job_ids)},
    ).mappings()
    return {r["id"]: dict(r) for r in rows}


def _iso(value: datetime | None) -> str | None:
    return value.isoformat() if value else None


def observe(
    session: Session,
    cases: dict[str, dict],
    worker: subprocess.Popen,
    *,
    poll: float,
    timeout: float,
    settle: float,
) -> list[dict]:
    """상태 전환을 기록한다. 기대 최종 상태에 모두 닿으면 settle초 더 보고(대기 작업이 그대로인지) 끝낸다."""
    label_of = {c["job_id"]: label for label, c in cases.items()}
    job_ids = list(label_of)
    started = time.monotonic()
    t0 = datetime.now(timezone.utc)
    last = {jid: None for jid in job_ids}
    transitions: list[dict] = []
    done_since: float | None = None

    while True:
        now = read_jobs(session, job_ids)
        session.rollback()  # 읽기 트랜잭션을 닫아 다음 읽기가 새 스냅샷을 보게
        for jid, row in now.items():
            key = (row["status"], row["attempts"])
            if key != last[jid]:
                transitions.append({
                    "t": round(time.monotonic() - started, 1),
                    "at": _iso(row["updated_at"]),
                    "case": label_of[jid],
                    "job_id": jid,
                    "status": row["status"],
                    "attempts": row["attempts"],
                    "next_retry_at": _iso(row["next_retry_at"]),
                    "lease_until": _iso(row["lease_until"]),
                    "error": row["error"],
                })
                last[jid] = key
        finals_reached = all(
            now[c["job_id"]]["status"] == c["expect"] for c in cases.values() if c["expect"] != "queued"
        )
        if finals_reached and done_since is None:
            done_since = time.monotonic()
        if done_since is not None and time.monotonic() - done_since >= settle:
            break
        if time.monotonic() - started > timeout:
            print(f"!! {timeout:.0f}초 안에 기대 상태에 닿지 못했다. 지금까지의 기록만 남긴다.", file=sys.stderr)
            break
        if worker.poll() is not None:
            print(f"!! 워커 프로세스가 먼저 끝났다(exit {worker.returncode}). 로그를 확인하라.", file=sys.stderr)
            break
        time.sleep(poll)
    for tr in transitions:
        tr["t0"] = t0.isoformat()
    return transitions


# ---------------------------------------------------------------------------
# 판정: 기대 vs 관측
# ---------------------------------------------------------------------------


def _parse(value: str | None) -> datetime | None:
    return datetime.fromisoformat(value) if value else None


def judge(cases: dict[str, dict], transitions: list[dict], final: dict[int, dict], settings) -> list[dict]:
    """규칙별로 기대값·관측값·통과 여부를 만든다. 시간은 초 단위, 워커 주기(2초)만큼의 늦음은 허용한다."""
    slack = settings.memory_worker_interval_seconds + 1.5  # 워커 주기 + 폴링 1초 + 반올림
    checks: list[dict] = []

    def rows(label: str) -> list[dict]:
        return [t for t in transitions if t["case"] == label]

    # 1. A-fail: running(1) → retry(1, +30) → running(2) → retry(2, +60) → running(3) → failed(3)
    a = rows("A-fail")
    retries = [t for t in a if t["status"] == "retry"]
    failed = [t for t in a if t["status"] == "failed"]
    base = settings.memory_job_retry_base_seconds
    for i, tr in enumerate(retries, start=1):
        planned = (_parse(tr["next_retry_at"]) - _parse(tr["at"])).total_seconds() if tr["next_retry_at"] else None
        checks.append({
            "rule": f"1. {i}번째 실패 뒤 다음 시도까지 예약 간격", "expected": f"{base * i}s",
            "observed": f"{planned:.0f}s" if planned is not None else "(없음)",
            "ok": planned is not None and abs(planned - base * i) <= 1,
        })
    # 예약 시각이 지난 뒤 첫 워커 주기에 다시 집는가. 집는 순간의 updated_at(DB 시각)을 예약 시각과 비교한다.
    # 폴링(1초)이 running을 놓치고 다음 상태만 볼 수 있으므로 "attempts가 i+1인 첫 기록"을 쓴다.
    for i, tr in enumerate(retries, start=1):
        nxt = next((t for t in a if t["attempts"] == i + 1), None)
        if nxt and tr["next_retry_at"]:
            late = (_parse(nxt["at"]) - _parse(tr["next_retry_at"])).total_seconds()
            observed, ok = f"예약 + {late:.0f}s ({nxt['status']}로 관측)", 0 <= late <= slack
        else:
            observed, ok = "(다음 시도 없음)", False
        checks.append({"rule": f"1. {i}번째 예약 시각 뒤 첫 주기에 다시 집기", "expected": f"예약 + 0~{slack:.0f}s",
                       "observed": observed, "ok": ok})
    checks.append({
        "rule": "1. 3회째 실패 뒤 failed", "expected": f"attempts={settings.memory_job_max_attempts}, failed",
        "observed": f"attempts={failed[0]['attempts']}, failed ({failed[0]['error']})" if failed else "(failed 안 됨)",
        "ok": bool(failed) and failed[0]["attempts"] == settings.memory_job_max_attempts,
    })

    # 2. A-wait는 끝까지 queued·attempts 0. B-other는 done
    wait_row = final[cases["A-wait"]["job_id"]]
    checks.append({
        "rule": "2. failed 뒤 같은 범위 다음 작업은 대기", "expected": "queued, attempts=0",
        "observed": f"{wait_row['status']}, attempts={wait_row['attempts']}",
        "ok": wait_row["status"] == "queued" and wait_row["attempts"] == 0,
    })
    b = rows("B-other")
    b_done = next((t for t in b if t["status"] == "done"), None)
    checks.append({
        "rule": "2. 다른 범위는 진행", "expected": "done (첫 주기 안)",
        "observed": f"done at {b_done['t']:.0f}s" if b_done else "(done 안 됨)",
        "ok": b_done is not None and b_done["t"] <= slack + 5,  # 첫 주기에 A-fail 연결 거부(2초쯤)를 먼저 겪을 수 있다
    })

    # 3. C-lease: lease 만료 뒤 queued로 회수되고 같은 주기에 바로 다시 집힌다(queued는 순간이라 폴링에 안 보인다).
    #    그래서 "attempts 2로 처음 관측된 기록"의 시각을 lease_until과 비교한다.
    c = rows("C-lease")
    c_again = next((t for t in c if t["attempts"] >= 2), None)
    c_done = next((t for t in c if t["status"] == "done"), None)
    lease_until = _parse(cases["C-lease"]["lease_until"])
    if c_again and lease_until:
        late = (_parse(c_again["at"]) - lease_until).total_seconds()
        checks.append({
            "rule": "3. 죽은 워커의 running 작업은 lease 만료 뒤 회수돼 다시 집힘", "expected": f"lease_until + 0~{slack:.0f}s",
            "observed": f"lease_until + {late:.0f}s ({c_again['status']}, attempts={c_again['attempts']})", "ok": 0 <= late <= slack,
        })
    else:
        checks.append({"rule": "3. 죽은 워커의 running 작업은 lease 만료 뒤 회수돼 다시 집힘", "expected": "attempts 2 기록",
                       "observed": "(없음)", "ok": False})
    checks.append({
        "rule": "3. 회수된 작업은 다시 처리돼 done", "expected": "done",
        "observed": f"done at {c_done['t']:.0f}s (attempts={c_done['attempts']})" if c_done else "(done 안 됨)",
        "ok": c_done is not None,
    })

    # 4. D-registered: created + registered_timeout 뒤 queued → 같은 주기에 집혀 done. registered가 아닌 첫 기록을 본다.
    if "D-registered" in cases:
        d = rows("D-registered")
        d_moved = next((t for t in d if t["status"] != "registered"), None)
        d_done = next((t for t in d if t["status"] == "done"), None)
        created = _parse(cases["D-registered"]["created_at"])
        limit = settings.memory_job_registered_timeout_seconds
        if d_moved and created:
            elapsed = (_parse(d_moved["at"]) - created).total_seconds()
            checks.append({
                "rule": "4. registered에 남은 작업은 registered_timeout 뒤 회수", "expected": f"{limit}s + 0~{slack:.0f}s",
                "observed": f"{elapsed:.0f}s ({d_moved['status']}로 관측)", "ok": limit <= elapsed <= limit + slack,
            })
        else:
            checks.append({"rule": "4. registered에 남은 작업은 registered_timeout 뒤 회수", "expected": "상태 변화",
                           "observed": "(없음)", "ok": False})
        checks.append({
            "rule": "4. 회수된 작업은 처리돼 done", "expected": "done",
            "observed": f"done at {d_done['t']:.0f}s" if d_done else "(done 안 됨)", "ok": d_done is not None,
        })
    return checks


# ---------------------------------------------------------------------------
# 출력
# ---------------------------------------------------------------------------


def render(cases: dict[str, dict], transitions: list[dict], checks: list[dict], settings, fast: bool) -> str:
    lines = [
        f"## 워커 실패·복구 확인 ({date.today().isoformat()}{', --fast' if fast else ''})",
        "",
        f"설정: retry {settings.memory_job_retry_base_seconds}s×시도, 최대 {settings.memory_job_max_attempts}회, "
        f"lease {settings.memory_job_lease_seconds}s, registered_timeout {settings.memory_job_registered_timeout_seconds}s, "
        f"워커 주기 {settings.memory_worker_interval_seconds}s",
        "",
        "### 상태 전환 (t = 워커 시작 뒤 초)",
        "",
        "| t | 경우 | 상태 | 시도 | 다음 시도 예약 | lease 만료 | 오류 |",
        "| ---: | --- | --- | ---: | --- | --- | --- |",
    ]
    for tr in transitions:
        nra = tr["next_retry_at"][11:19] if tr["next_retry_at"] else ""
        lu = tr["lease_until"][11:19] if tr["lease_until"] else ""
        lines.append(f"| {tr['t']:.0f} | {tr['case']} | {tr['status']} | {tr['attempts']} | {nra} | {lu} | {tr['error'] or ''} |")
    lines += ["", "### 기대 vs 관측", "", "| 규칙 | 기대 | 관측 | 판정 |", "| --- | --- | --- | --- |"]
    for ch in checks:
        lines.append(f"| {ch['rule']} | {ch['expected']} | {ch['observed']} | {'통과' if ch['ok'] else '**불일치**'} |")
    passed = sum(1 for c in checks if c["ok"])
    lines += ["", f"통과 {passed}/{len(checks)}"]
    return "\n".join(lines)


# ---------------------------------------------------------------------------
# main
# ---------------------------------------------------------------------------


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--user-base", type=int, default=9001, help="테스트 사용자 번호 시작(4개 연속 사용)")
    parser.add_argument("--character", type=int, default=1)
    parser.add_argument("--poll", type=float, default=1.0, help="상태 읽기 간격(초)")
    parser.add_argument("--timeout", type=float, default=None, help="전체 제한(초). 기본은 registered_timeout+180")
    parser.add_argument("--settle", type=float, default=8.0, help="기대 상태에 닿은 뒤 대기 작업이 그대로인지 더 보는 시간(초)")
    parser.add_argument("--skip-registered", action="store_true", help="4번(registered 회수) 생략")
    parser.add_argument("--fast", action="store_true", help="3·10·20초로 줄여 도구를 점검(보고서용 아님)")
    args = parser.parse_args()

    if args.fast:
        os.environ.update(FAST_SETTINGS)
    get_settings.cache_clear()
    settings = get_settings()
    if not is_local_database(settings.database_url):
        print("로컬 DB가 아니어서 실행하지 않는다(테스트 행을 만들고 지운다).", file=sys.stderr)
        return 2

    user_ids = [args.user_base + i for i in range(4)]
    engine = create_engine(settings.database_url)
    with Session(engine) as session:
        clean_test_rows(session, user_ids)
        cases = seed_jobs(session, args.user_base, args.character, args.skip_registered)
    print(f"작업 {len(cases)}개 준비: " + ", ".join(f"{k}=#{v['job_id']}" for k, v in cases.items()), flush=True)

    env = dict(os.environ)
    env["MEMORY_GATE_CHAT_URL"] = CLOSED_PORT_URL
    env.setdefault("MEMORY_GATE_MODEL", "gate-unreachable")
    env.pop("MEMORY_TIMING_FILE", None)  # 측정 기록을 섞지 않는다
    env["PYTHONUTF8"] = "1"
    RESULTS_DIR.mkdir(exist_ok=True)
    stamp = date.today().isoformat() + ("-fast" if args.fast else "")
    log_path = RESULTS_DIR / f"worker-failure-worker-{stamp}.log"
    with log_path.open("w", encoding="utf-8") as log_file:
        worker = subprocess.Popen([sys.executable, "-m", "app.memory.jobs"], cwd=ROOT, env=env, stdout=log_file, stderr=subprocess.STDOUT)
        timeout = args.timeout or settings.memory_job_registered_timeout_seconds + 180
        print(f"워커 시작(pid {worker.pid}). 최대 {timeout:.0f}초 관찰. 로그: {log_path}", flush=True)
        try:
            with Session(engine) as session:
                transitions = observe(session, cases, worker, poll=args.poll, timeout=timeout, settle=args.settle)
                final = read_jobs(session, [c["job_id"] for c in cases.values()])
        finally:
            worker.terminate()
            try:
                worker.wait(timeout=10)
            except subprocess.TimeoutExpired:
                worker.kill()

    checks = judge(cases, transitions, final, settings)
    report = render(cases, transitions, checks, settings, args.fast)
    out = RESULTS_DIR / f"worker-failure-check-{stamp}.json"
    out.write_text(
        json.dumps({"cases": cases, "transitions": transitions, "checks": checks,
                    "settings": {k: getattr(settings, k) for k in (
                        "memory_job_retry_base_seconds", "memory_job_max_attempts", "memory_job_lease_seconds",
                        "memory_job_registered_timeout_seconds", "memory_worker_interval_seconds")}},
                  ensure_ascii=False, indent=1, default=str),
        encoding="utf-8",
    )
    print(report)
    print(f"\n원본: {out}")
    return 0 if all(c["ok"] for c in checks) else 1


if __name__ == "__main__":
    raise SystemExit(main())
