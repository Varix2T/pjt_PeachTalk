"""시간 없이 날짜만 말한 일정이 어떻게 저장되는지 실제 GMS로 확인 (S15P31C109-332). 담당: 윤성용

APK 첫 배포 때 면접 날짜만 말하고 시간을 말하지 않았더니 기억에 "면접이 있음"만 남고 날짜가 없었다. 운영 DB 점검(11-09)에서도
"피치회사 면접"이 날짜 없는 사실(fact)로 저장돼 있었다. 설계는 "날짜 있는 일정, 시각은 비움"으로 저장하게 돼 있다.
여기서는 여러 형태의 문장을 추출기에 직접 넣어 어디서 날짜가 빠지는지 가른다.

경우
- 한 번에 말함(S): 날짜를 다 말함 / 일만 말함 / 상대 표현(다음 주 월요일, 모레, 내일 오후) / 감정이 섞임 / 날짜+시간(비교) / 날짜 없음(비교)
- 나눠서 말함(T): 먼저 "면접 봐"라고만 하고 나중에 날짜를 말함 / 날짜를 먼저 말하고 나중에 시간을 말함 /
  "다음 주"라고만 하고 나중에 날짜를 말함. 앞 메시지의 후보를 실제로 적용한 뒤 다음 메시지를 추출한다(워커와 같은 순서).
- 지난 날짜·기존 사실(P): 이미 지난 날짜를 말함 / 날짜 없는 "면접" 사실이 먼저 저장돼 있는 상태에서 날짜를 말함.
후보 적용은 워커와 같은 함수(worker.apply_candidate)에 보류 여부와 상관없이 넘긴다.

날짜는 실행한 날 기준으로 만든다(실제 서비스가 진짜 시계를 쓰므로). 경우마다 가짜 사용자를 따로 써서 서로 섞이지 않는다.
DB는 개발 DB를 쓰되 바깥 트랜잭션을 끝에 되돌려 흔적을 남기지 않는다.

비용: 메시지 약 15개 × (게이트 1 + 추출 1). 유료 호출이므로 요청이 있을 때만 돌린다.

실행 (ai-service 폴더, .env에 GMS 설정 필요)
    python eval/date_only_check.py
    python eval/date_only_check.py --case T1 --case S2        # 일부만
    python eval/date_only_check.py --tag after-fix            # 결과 파일 이름에 꼬리표

결과: 표준 출력(markdown 표) + `eval/results/date-only-check-<날짜>[-꼬리표].json`(git 제외).
"""

from __future__ import annotations

import argparse
import asyncio
import json
import sys
from datetime import date, datetime, timedelta, timezone
from pathlib import Path

from sqlalchemy import create_engine
from sqlalchemy.orm import Session

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT))

from app.core.config import get_settings  # noqa: E402
from app.memory import service  # noqa: E402
from app.memory.embedding import get_embedder  # noqa: E402
from app.memory.extraction import ExtractionError, extract  # noqa: E402
from app.memory.llm import get_extract_llm, get_gate_llm, get_memory_runtime  # noqa: E402
from app.memory.schemas import ExtractionInput, MemoryEventCreate, RecentMessage, SourceMessage  # noqa: E402
from app.memory.worker import apply_candidate  # noqa: E402

KST = timezone(timedelta(hours=9))
USER_BASE = 990_950
CHARACTER = 990_911
REPLY = "그렇구나! 알려 줘서 고마워."


def build_cases(today: date) -> list[dict]:
    """경우 목록. expect_date는 끝난 뒤 활성 기억에 있어야 할 일정 날짜(없어야 하면 None), expect_time은 시각("HH:MM" 또는 None)."""
    d = today + timedelta(days=9)  # 9일 뒤. 다음 주 안쪽
    next_monday = today - timedelta(days=today.weekday()) + timedelta(days=7)
    early = today - timedelta(days=5)  # 이번 달에서는 이미 지난 날. 일만 말하면 다음 달로 읽어야 한다
    full = f"{d.month}월 {d.day}일"
    past = today - timedelta(days=22)  # 지난달의 어느 날
    return [
        {"id": "S1", "label": "날짜를 다 말함, 시간 없음", "steps": [f"{full}에 피치회사 면접이 있어."], "expect_date": d, "expect_time": None},
        {"id": "S2", "label": "일만 말함", "steps": [f"{d.day}일에 피치회사 면접 봐."], "expect_date": d, "expect_time": None},
        {"id": "S3", "label": "상대 표현: 다음 주 월요일", "steps": ["다음 주 월요일에 피치회사 면접 있어."], "expect_date": next_monday, "expect_time": None},
        {"id": "S4", "label": "상대 표현: 모레", "steps": ["모레 피치회사 면접이야."], "expect_date": today + timedelta(days=2), "expect_time": None},
        {"id": "S5", "label": "상대 표현 + 대강의 때: 내일 오후", "steps": ["내일 오후에 피치회사 면접 보러 가."], "expect_date": today + timedelta(days=1), "expect_time": None},
        {"id": "S6", "label": "감정이 섞임", "steps": [f"피치회사 면접이 {full}인데 벌써 너무 떨려."], "expect_date": d, "expect_time": None},
        # -333부터: 어느 달인지 확실하지 않은 날짜는 일정으로 확정하지 않고 사용자의 말 그대로 사실로 남긴다
        {"id": "S7", "label": "이번 달에는 이미 지난 날(일만). 확정하지 않아야 한다", "steps": [f"{early.day}일에 피치회사 면접이 잡혔어."], "expect_date": None, "expect_time": None},
        {"id": "S8", "label": "비교: 날짜와 시간을 다 말함", "steps": [f"{full} 오후 2시에 피치회사 면접이 있어."], "expect_date": d, "expect_time": "14:00"},
        {"id": "S9", "label": "비교: 날짜가 없음", "steps": ["나 곧 피치회사 면접 봐."], "expect_date": None, "expect_time": None},
        {"id": "T1", "label": "먼저 '면접 봐', 나중에 날짜", "steps": ["나 피치회사 면접 보게 됐어.", f"면접 날짜는 {full}이야."], "expect_date": d, "expect_time": None},
        {"id": "T2", "label": "먼저 날짜, 나중에 시간", "steps": [f"{full}에 피치회사 면접이 있어.", "아 그리고 면접 시간은 오후 2시야."], "expect_date": d, "expect_time": "14:00"},
        {"id": "T3", "label": "먼저 '다음 주에', 나중에 날짜", "steps": ["다음 주에 피치회사 면접이 있어.", f"면접이 {next_monday.day}일로 잡혔어."], "expect_date": next_monday, "expect_time": None},
        # 지난 날짜: 개발용 예시 문장("10월 19일 …")을 그 날짜가 지난 뒤에 넣은 경우. 기대는 "말한 날짜 그대로 저장"이다
        {"id": "P1", "label": "이미 지난 날짜(달까지 말함), 시간 없음", "steps": [f"{past.month}월 {past.day}일에 피치회사 면접이 있어."], "expect_date": past, "expect_time": None},
        {"id": "P2", "label": "이미 지난 날짜 + 시간 + 취향(학습 예시 그대로)",
         "steps": [f"{past.month}월 {past.day}일 오후 2시에 피치회사 면접이 있어. 매운 건 잘 못 먹지만 순한 로제 떡볶이는 좋아해."], "expect_date": past, "expect_time": "14:00"},
        # 날짜 없는 사실이 먼저 저장돼 있던 경우(운영 DB에서 본 모양)에 날짜를 말함
        {"id": "P3", "label": "날짜 없는 '면접' 사실이 이미 있음 → 날짜를 말함", "seed_fact": "사용자는 피치회사 면접을 볼 예정임",
         "steps": [f"면접 날짜는 {full}이야."], "expect_date": d, "expect_time": None},
    ]


def _fact_line(fact) -> dict:
    return {"event_id": fact.event_id, "kind": fact.kind, "content": fact.content, "event_date": fact.event_date.isoformat() if fact.event_date else None,
            "event_time": fact.event_time.strftime("%H:%M") if fact.event_time else None, "event_state": fact.event_state,
            "pending_review": fact.pending_review}


async def run_case(session: Session, case: dict, index: int, now: datetime, llms: tuple) -> dict:
    gate_llm, extract_llm, embedder = llms
    user_id = USER_BASE + index
    steps: list[dict] = []
    previous: str | None = None
    if case.get("seed_fact"):
        service.create_event(session, MemoryEventCreate(user_id=user_id, character_id=CHARACTER, kind="fact", event_key="interview:피치회사",
                                                         content=case["seed_fact"], source_message_id=90), embedder)
    for number, body in enumerate(case["steps"], start=1):
        recent = [RecentMessage(role="user", text=previous), RecentMessage(role="assistant", text=REPLY)] if previous else []
        given = ExtractionInput(user_id=user_id, character_id=CHARACTER, recent=recent,
                                message=SourceMessage(message_id=100 + number, text=body, at=now + timedelta(minutes=number)))
        step: dict = {"text": body}
        try:
            report = await extract(session, given, gate_llm, extract_llm, embedder)
        except ExtractionError as exc:
            step["error"] = exc.message
            steps.append(step)
            break
        step.update(stage=report.stage, gate=report.gate.raw if report.gate else None, presented=report.presented_event_ids,
                    candidates=[c.model_dump(mode="json", exclude_none=True) for c in report.result.candidates],
                    rejected=[{"reason": r.reason, "raw": r.raw} for r in report.rejected],
                    tokens=[(u.stage, u.prompt_tokens, u.completion_tokens, u.elapsed_ms) for u in report.usage], applied=[])
        for candidate in report.result.candidates:
            # 워커(jobs.process_job)와 똑같이 보류 여부와 상관없이 apply_candidate에 넘긴다. 보류 처리는 그 안에서 정해진다.
            try:
                outcome = apply_candidate(session, candidate, user_id, CHARACTER, 100 + number, embedder)
                step["applied"].append(outcome + (f" [후보는 보류였음: {candidate.review_reason}]" if candidate.needs_review else ""))
            except Exception as exc:  # noqa: BLE001  적용 실패도 기록한다
                session.rollback()
                step["applied"].append(f"apply failed: {type(exc).__name__}: {exc}"[:300])
        steps.append(step)
        previous = body
    facts = [_fact_line(f) for f in service.list_active_events(session, user_id, CHARACTER).facts]
    return {**{k: v for k, v in case.items() if k not in ("expect_date",)}, "expect_date": case["expect_date"].isoformat() if case["expect_date"] else None,
            "steps": steps, "facts": facts, "verdict": judge(case, facts)}


def judge(case: dict, facts: list[dict]) -> str:
    """끝난 뒤 활성 기억이 기대와 맞는지. 날짜 있는 일정이 기대인데 없으면 어떤 모양으로 남았는지 적는다."""
    schedules = [f for f in facts if f["kind"] == "schedule"]
    wanted = case["expect_date"].isoformat() if case["expect_date"] else None
    if wanted is None:
        return "기대대로(일정 없음)" if not schedules else f"불일치: 날짜를 말하지 않았는데 일정 {schedules[0]['event_date']}로 저장"
    match = [f for f in schedules if f["event_date"] == wanted]
    if match:
        time_ok = match[0]["event_time"] == case["expect_time"]
        return "기대대로" if time_ok else f"날짜는 맞음, 시각 불일치(저장 {match[0]['event_time']}, 기대 {case['expect_time']})"
    if schedules:
        return f"불일치: 다른 날짜 {schedules[0]['event_date']}로 저장(기대 {wanted})"
    kinds = sorted({f["kind"] for f in facts})
    return f"불일치: 날짜 있는 일정이 없음. 남은 기억 {kinds or '없음'}"


def render(results: list[dict], today: date, models: str) -> str:
    lines = [f"## 날짜만 말한 일정 저장 확인 ({today.isoformat()})", "", models, "",
             "| 경우 | 무엇 | 보낸 말 | 끝난 뒤 활성 기억 | 판정 |", "| --- | --- | --- | --- | --- |"]
    for r in results:
        said = " → ".join(f"\"{s['text']}\"" for s in r["steps"])
        facts = "<br>".join(f"{f['kind']} {f['event_date'] or '-'} {f['event_time'] or '-'}: {f['content']}"
                            + (" [보류]" if f["pending_review"] else "") for f in r["facts"]) or "(없음)"
        lines.append(f"| {r['id']} | {r['label']} | {said} | {facts} | {r['verdict']} |")
    lines += ["", "### 메시지별 추출 결과", ""]
    for r in results:
        for number, step in enumerate(r["steps"], start=1):
            if "error" in step:
                lines.append(f"- {r['id']}-{number} \"{step['text']}\": 실패 {step['error']}")
                continue
            candidates = "; ".join(
                f"{c['action']} {c['kind']} date={c.get('event_date')} time={c.get('event_time')} target={c.get('target_event_id')}"
                + (f" changed={c.get('changed_fields')}" if c.get("changed_fields") else "") + (" [보류]" if c.get("needs_review") else "")
                for c in step["candidates"]) or "후보 없음"
            rejected = "; ".join(f"거부: {x['reason']} ← {x['raw'].get('action')} {x['raw'].get('kind')} date={x['raw'].get('event_date')}"
                                 for x in step["rejected"])
            lines.append(f"- {r['id']}-{number} \"{step['text']}\": stage {step['stage']}, 게이트 {step['gate']!r} → {candidates}"
                         + (f" / {rejected}" if rejected else "") + (f" / 적용 {step['applied']}" if step["applied"] else ""))
    passed = sum(1 for r in results if r["verdict"].startswith("기대대로"))
    lines += ["", f"기대대로 {passed}/{len(results)}"]
    return "\n".join(lines)


async def run(session: Session, cases: list[dict], now: datetime) -> list[dict]:
    llms = (get_gate_llm(), get_extract_llm(), get_embedder())
    results = []
    for index, case in enumerate(cases):
        print(f"{case['id']} {case['label']} ...", flush=True)
        results.append(await run_case(session, case, index, now, llms))
    return results


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__.split("\n")[0])
    parser.add_argument("--case", action="append", default=[], help="경우 ID. 여러 번 가능. 없으면 전부")
    parser.add_argument("--tag", default="", help="결과 파일 이름에 붙일 꼬리표")
    args = parser.parse_args()

    now = datetime.now(KST)
    today = now.date()
    cases = [c for c in build_cases(today) if not args.case or c["id"] in args.case]
    runtime = get_memory_runtime()
    models = f"게이트 {runtime.gate_runtime().gms_model} · 추출 {runtime.extract_runtime().gms_model} · 기준 시각 {now:%Y-%m-%d %H:%M} (KST)"

    engine = create_engine(get_settings().database_url)
    with engine.connect() as connection:
        transaction = connection.begin()
        session = Session(bind=connection, join_transaction_mode="create_savepoint")
        try:
            results = asyncio.run(run(session, cases, now))
        finally:
            session.close()
            transaction.rollback()  # 흔적을 남기지 않는다

    report = render(results, today, models)
    out = ROOT / "eval" / "results" / f"date-only-check-{today.isoformat()}{'-' + args.tag if args.tag else ''}.json"
    out.write_text(json.dumps({"models": models, "results": results}, ensure_ascii=False, indent=1, default=str), encoding="utf-8")
    print()
    print(report)
    print(f"\n원본: {out}")


if __name__ == "__main__":
    main()
