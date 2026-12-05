"""재시도·잠금 뒤 기억 작업 중복 확인 (S15P31C109-263).

Spring(-215 Redis 잠금, -216 같은 메시지 재시도)이 dev에 들어간 뒤, 기억 쪽 가정
"(user, character, message) 한 작업 행"이 실제 경로에서 지켜지는지 세 경우로 확인한다.
설계: backend/docs/chat-duplicate-request.md, ai-service/docs/memory-context-contract.md 10절.

| 경우 | 보내는 것 | 기대 |
| --- | --- | --- |
| 1 | 같은 clientMessageId로 두 번 | 둘 다 200, 같은 메시지 ID, memory_jobs 한 행(두 번째는 FastAPI를 안 부름) |
| 2-fail | FastAPI를 일부러 실패시킨 상태(GMS_TIMEOUT_SECONDS 아주 짧게)로 한 번 | 504, 사용자 메시지는 저장, 작업 행은 registered |
| 2-retry | FastAPI를 정상으로 다시 띄운 뒤 같은 clientMessageId로 다시 | 200, 같은 메시지 ID, 같은 작업 행이 registered → queued |
| 3 | 답변 생성 중 같은 대화에 다른 clientMessageId로 | 두 번째 409 CHAT_REPLY_IN_PROGRESS, 메시지도 작업 행도 안 생김 |

실행 (ai-service 폴더, Spring `AI_CLIENT=fastapi`·FastAPI·DB·Redis가 떠 있어야 한다. 로그인 정보는 .env의 REPLAY_EMAIL·REPLAY_PASSWORD):

    python eval/retry_check.py --case 1 --character 3
    python eval/retry_check.py --case 2 --phase fail --character 3    # FastAPI를 GMS_TIMEOUT_SECONDS=0.001로 띄운 상태
    python eval/retry_check.py --case 2 --phase retry                 # FastAPI를 정상 설정으로 다시 띄운 뒤
    python eval/retry_check.py --case 3 --character 3

결과는 표준 출력(markdown 표 한 줄씩)과 `eval/results/retry-check-<날짜>.json`(git 제외)에 남는다.
2-fail과 2-retry 사이의 clientMessageId는 `eval/results/retry-check-state.json`(git 제외)으로 넘긴다.
"""
from __future__ import annotations

import argparse
import json
import os
import sys
import threading
import time
import uuid
from datetime import date
from pathlib import Path
from typing import Any

import httpx
from sqlalchemy import create_engine, text
from sqlalchemy.orm import Session

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))

from app.core.config import get_settings  # noqa: E402
from eval.replay_chat import SpringClient  # noqa: E402

RESULTS_DIR = Path(__file__).resolve().parent / "results"
STATE_FILE = RESULTS_DIR / "retry-check-state.json"

# 답변이 몇 초는 걸려야 3번(생성 중 두 번째 요청)이 잡힌다. 길고 구체적인 질문으로 둔다.
TEXTS = {
    1: "오늘 저녁엔 순한 로제 떡볶이 먹을까 하는데, 너라면 뭐랑 같이 먹을 것 같아?",
    2: "다음 주 수요일 오후 2시에 피치회사 면접이 잡혔어. 긴장되는데 뭐부터 준비하면 좋을까?",
    3: "요즘 아침에 일어나기가 너무 힘든데, 너는 아침에 뭐 하면서 잠 깨? 세 가지만 알려줘.",
}
TEXT_SECOND = "방금 보낸 거 말고, 그냥 오늘 날씨 어때?"


# ---------------------------------------------------------------------------
# 1. DB 읽기 (쓰지 않는다)
# ---------------------------------------------------------------------------


class DbReader:
    """public.messages·ai.memory_jobs를 읽기만 한다. 같은 DB의 두 스키마를 한 접속으로 본다."""

    def __init__(self, session: Session):
        self.session = session

    def message(self, client_message_id: str) -> dict | None:
        self.session.rollback()
        row = self.session.execute(text(
            "select id, conversation_id, role, status, created_at from public.messages "
            "where client_message_id = :cid"
        ), {"cid": client_message_id}).mappings().first()
        if row is None:
            return None
        nxt = self.session.execute(text(
            "select id, role, status from public.messages where conversation_id = :conv and id > :mid order by id limit 1"
        ), {"conv": row["conversation_id"], "mid": row["id"]}).mappings().first()
        return {"id": row["id"], "conversation_id": row["conversation_id"], "status": row["status"],
                "next_message": None if nxt is None else dict(nxt)}

    def jobs_for_message(self, user_id: int, character_id: int, message_id: int) -> list[dict]:
        self.session.rollback()
        rows = self.session.execute(text(
            "select id, status, attempts, request_id, created_at, updated_at from ai.memory_jobs "
            "where user_id = :u and character_id = :c and source_message_id = :m order by id"
        ), {"u": user_id, "c": character_id, "m": message_id}).mappings().all()
        return [dict(r) for r in rows]

    def job_count(self, user_id: int, character_id: int) -> int:
        self.session.rollback()
        return int(self.session.execute(text(
            "select count(*) from ai.memory_jobs where user_id = :u and character_id = :c"
        ), {"u": user_id, "c": character_id}).scalar_one())


# ---------------------------------------------------------------------------
# 2. 전송 (SpringClient.send는 clientMessageId를 새로 만들므로 같은 ID를 넣는 전송을 따로 둔다)
# ---------------------------------------------------------------------------


def send_with_id(client: SpringClient, character_id: int, text_: str, client_message_id: str) -> dict:
    started = time.perf_counter()
    try:
        response = client.http.post(
            f"{client.base_url}/chats/{character_id}/messages",
            json={"text": text_, "clientMessageId": client_message_id},
            headers=client._headers(),
        )
    except httpx.HTTPError as exc:
        return {"client_message_id": client_message_id, "status_code": None,
                "error": f"{type(exc).__name__}: {exc}"[:200], "elapsed_ms": _ms(started)}
    result: dict[str, Any] = {"client_message_id": client_message_id, "status_code": response.status_code,
                              "elapsed_ms": _ms(started)}
    try:
        body = response.json()
    except ValueError:
        result["error"] = response.text[:200]
        return result
    if response.status_code == 200:
        result["user_message_id"] = int(body["userMessage"]["id"])
        result["ai_message_id"] = int(body["aiMessage"]["id"])
        result["ai_text"] = body["aiMessage"]["text"][:80]
    else:
        result["code"] = body.get("code")
    return result


def _ms(started: float) -> int:
    return int((time.perf_counter() - started) * 1000)


# ---------------------------------------------------------------------------
# 3. 판정. 순수 함수라 단위 테스트 대상
# ---------------------------------------------------------------------------


def judge_case1(first: dict, second: dict, jobs: list[dict]) -> tuple[bool, str]:
    if first.get("status_code") != 200 or second.get("status_code") != 200:
        return False, f"응답 코드 {first.get('status_code')} / {second.get('status_code')}"
    if first.get("user_message_id") != second.get("user_message_id"):
        return False, "재시도가 다른 사용자 메시지 ID를 받았다"
    if first.get("ai_message_id") != second.get("ai_message_id"):
        return False, "재시도가 다른 답변 메시지 ID를 받았다 (FastAPI를 다시 불렀을 가능성)"
    if len(jobs) != 1:
        return False, f"작업 행 {len(jobs)}개"
    return True, "같은 메시지·답변 ID, 작업 행 1개"


def judge_case2_fail(sent: dict, message: dict | None, jobs: list[dict]) -> tuple[bool, str]:
    if sent.get("status_code") != 504:
        return False, f"응답 코드 {sent.get('status_code')} ({sent.get('code')})"
    if message is None:
        return False, "사용자 메시지가 저장되지 않았다"
    if message.get("next_message") is not None:
        return False, "답변이 저장돼 있다"
    if len(jobs) != 1 or jobs[0]["status"] != "registered":
        return False, f"작업 행 {[(j['id'], j['status']) for j in jobs]}"
    return True, "504, 메시지 저장, 답변 없음, 작업 registered"


def judge_case2_retry(before_jobs: list[dict], sent: dict, message_id: int, jobs: list[dict]) -> tuple[bool, str]:
    if sent.get("status_code") != 200:
        return False, f"응답 코드 {sent.get('status_code')} ({sent.get('code')})"
    if sent.get("user_message_id") != message_id:
        return False, f"재시도가 다른 사용자 메시지 ID {sent.get('user_message_id')} (처음 {message_id})"
    if len(jobs) != 1:
        return False, f"작업 행 {len(jobs)}개"
    if before_jobs and jobs[0]["id"] != before_jobs[0]["id"]:
        return False, f"작업 행이 바뀌었다 {before_jobs[0]['id']} → {jobs[0]['id']}"
    if jobs[0]["status"] not in ("queued", "running", "done", "retry"):
        return False, f"작업 상태 {jobs[0]['status']} (queued로 넘어가지 않음)"
    return True, f"200, 같은 메시지 ID, 같은 작업 행 registered → {jobs[0]['status']}"


def judge_case3(first: dict, second: dict, second_message: dict | None,
                jobs_before: int, jobs_after: int) -> tuple[bool, str]:
    if first.get("status_code") != 200:
        return False, f"첫 요청 응답 코드 {first.get('status_code')} ({first.get('code')})"
    if second.get("status_code") != 409 or second.get("code") != "CHAT_REPLY_IN_PROGRESS":
        return False, f"두 번째 요청 {second.get('status_code')} ({second.get('code')}), 409 CHAT_REPLY_IN_PROGRESS 기대"
    if second_message is not None:
        return False, "두 번째 메시지가 저장됐다"
    if jobs_after - jobs_before != 1:
        return False, f"작업 행이 {jobs_after - jobs_before}개 늘었다 (1개 기대)"
    return True, "409, 두 번째 메시지·작업 행 없음, 작업 행 1개만 증가"


# ---------------------------------------------------------------------------
# 4. 실행
# ---------------------------------------------------------------------------


def run_case1(client: SpringClient, db: DbReader, character_id: int) -> dict:
    cid = str(uuid.uuid4())
    first = send_with_id(client, character_id, TEXTS[1], cid)
    second = send_with_id(client, character_id, TEXTS[1], cid)
    jobs = db.jobs_for_message(client.member_id, character_id, first.get("user_message_id", -1))
    ok, why = judge_case1(first, second, jobs)
    return {"case": "1", "ok": ok, "why": why, "first": first, "second": second, "jobs": jobs}


def run_case2_fail(client: SpringClient, db: DbReader, character_id: int) -> dict:
    cid = str(uuid.uuid4())
    sent = send_with_id(client, character_id, TEXTS[2], cid)
    message = db.message(cid)
    jobs = db.jobs_for_message(client.member_id, character_id, message["id"]) if message else []
    ok, why = judge_case2_fail(sent, message, jobs)
    STATE_FILE.write_text(json.dumps({"client_message_id": cid, "character_id": character_id,
                                      "message_id": message["id"] if message else None,
                                      "jobs": jobs}, ensure_ascii=False, default=str), encoding="utf-8")
    return {"case": "2-fail", "ok": ok, "why": why, "sent": sent, "message": message, "jobs": jobs}


def run_case2_retry(client: SpringClient, db: DbReader) -> dict:
    state = json.loads(STATE_FILE.read_text(encoding="utf-8"))
    character_id = int(state["character_id"])
    sent = send_with_id(client, character_id, TEXTS[2], state["client_message_id"])
    time.sleep(2)  # mark_queued_later는 응답 뒤 BackgroundTasks로 돈다
    jobs = db.jobs_for_message(client.member_id, character_id, int(state["message_id"]))
    ok, why = judge_case2_retry(state["jobs"], sent, int(state["message_id"]), jobs)
    return {"case": "2-retry", "ok": ok, "why": why, "sent": sent, "jobs_before": state["jobs"], "jobs": jobs}


def run_case3(client: SpringClient, db: DbReader, character_id: int, gap_seconds: float) -> dict:
    jobs_before = db.job_count(client.member_id, character_id)
    cid_a, cid_b = str(uuid.uuid4()), str(uuid.uuid4())
    results: dict[str, dict] = {}

    def first():
        results["first"] = send_with_id(client, character_id, TEXTS[3], cid_a)

    thread = threading.Thread(target=first)
    thread.start()
    time.sleep(gap_seconds)
    results["second"] = send_with_id(client, character_id, TEXT_SECOND, cid_b)
    thread.join()
    time.sleep(2)
    jobs_after = db.job_count(client.member_id, character_id)
    second_message = db.message(cid_b)
    ok, why = judge_case3(results["first"], results["second"], second_message, jobs_before, jobs_after)
    return {"case": "3", "ok": ok, "why": why, "first": results["first"], "second": results["second"],
            "second_message": second_message, "jobs_before": jobs_before, "jobs_after": jobs_after}


def _login_info() -> tuple[str, str]:
    """REPLAY_EMAIL·REPLAY_PASSWORD. 환경 변수가 없으면 .env에서 읽는다. 값은 출력하지 않는다."""
    email, password = os.environ.get("REPLAY_EMAIL"), os.environ.get("REPLAY_PASSWORD")
    if email and password:
        return email, password
    env_path = Path(__file__).resolve().parents[1] / ".env"
    values: dict[str, str] = {}
    if env_path.exists():
        for line in env_path.read_text(encoding="utf-8").splitlines():
            if "=" in line and not line.lstrip().startswith("#"):
                key, _, value = line.partition("=")
                values[key.strip()] = value.strip()
    email, password = email or values.get("REPLAY_EMAIL"), password or values.get("REPLAY_PASSWORD")
    if not email or not password:
        raise SystemExit("REPLAY_EMAIL·REPLAY_PASSWORD가 필요하다 (환경 변수 또는 .env)")
    return email, password


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--case", required=True, choices=["1", "2", "3"])
    parser.add_argument("--phase", choices=["fail", "retry"], help="--case 2에서만")
    parser.add_argument("--character", type=int, default=None, help="캐릭터 ID (2-retry는 state에서 읽는다)")
    parser.add_argument("--base-url", default="http://localhost:8080/api")
    parser.add_argument("--gap", type=float, default=0.5, help="3번에서 첫 요청 뒤 두 번째 요청까지 기다리는 초")
    args = parser.parse_args(argv)
    if args.case == "2" and not args.phase:
        parser.error("--case 2에는 --phase fail|retry가 필요하다")
    if args.case != "2" or args.phase == "fail":
        if args.character is None:
            parser.error("--character가 필요하다")

    database_url = get_settings().database_url
    if not database_url:
        parser.error(".env의 DATABASE_URL이 필요하다")
    client = SpringClient(args.base_url, timeout=60.0)
    client.login(*_login_info())
    with Session(create_engine(database_url)) as session:
        db = DbReader(session)
        if args.case == "1":
            result = run_case1(client, db, args.character)
        elif args.phase == "fail":
            result = run_case2_fail(client, db, args.character)
        elif args.phase == "retry":
            result = run_case2_retry(client, db)
        else:
            result = run_case3(client, db, args.character, args.gap)

    result["member_id"] = client.member_id
    result["at"] = time.strftime("%Y-%m-%dT%H:%M:%S%z")
    RESULTS_DIR.mkdir(exist_ok=True)
    out = RESULTS_DIR / f"retry-check-{date.today().isoformat()}.json"
    with out.open("a", encoding="utf-8") as handle:
        handle.write(json.dumps(result, ensure_ascii=False, default=str) + "\n")
    print(f"| {result['case']} | {'통과' if result['ok'] else '실패'} | {result['why']} |")
    print(json.dumps({k: v for k, v in result.items() if k not in ("case", "ok", "why")},
                     ensure_ascii=False, default=str, indent=1))
    return 0 if result["ok"] else 1


if __name__ == "__main__":
    raise SystemExit(main())
