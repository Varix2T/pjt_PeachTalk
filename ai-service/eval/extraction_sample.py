"""기억 추출 실제 호출 확인 (S15P31C109-79). 담당: 윤성용

무엇을 하나
- 학습 예시(101 면접+취향 → 125 날짜 정정 → 130 취소 → 171 기분 → 140 잊어줘)를 순서대로 실제 GMS로 추출한다.
- 메시지마다 게이트 판정·보여 준 후보·후보 JSON·거부·호출 수·토큰·지연을 기록한다(티켓 완료 기준).
- 추출은 적용하지 않으므로, 다음 메시지가 앞 결과를 볼 수 있게 이 스크립트가 워커 대신 통과 후보를 DB에 적용한다.
  보류(needs_review)는 적용하지 않고 held로 남긴다. 삭제 보류는 건너뛴다.
- DB는 개발 DB를 쓰되 바깥 트랜잭션을 끝에 되돌려 흔적을 남기지 않는다(--keep을 주면 남긴다).

비용: 메시지 5개 × (게이트 1 + 추출 1) + 임베딩(기억 6건 이상일 때만). 유료 호출이므로 요청이 있을 때만 돌린다.

실행 (ai-service 폴더, .env에 GMS_API_KEY·GMS_* 설정 필요)
    python eval/extraction_sample.py
    python eval/extraction_sample.py --out eval/results/extraction-sample-2026-10-30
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
from app.memory.worker import apply_candidate  # noqa: E402
from app.memory.schemas import (  # noqa: E402
    ExtractionInput,
    ExtractionReport,
    MemoryCandidate,
    RecentMessage,
    SourceMessage,
)

KST = timezone(timedelta(hours=9))
USER = 990_901
CHARACTER = 990_911
REPLY = "그렇구나! 알려 줘서 고마워."

# (message_id, 발화 시각, 본문, 기대)
MESSAGES = [
    (101, datetime(2026, 10, 12, 20, 0, tzinfo=KST), "10월 19일 오후 2시에 피치회사 면접이 있어. 매운 건 잘 못 먹지만 순한 로제 떡볶이는 좋아해.", "create 일정 1 + 취향 1(제약·예외 한 사건)"),
    (125, datetime(2026, 10, 15, 21, 0, tzinfo=KST), "그 면접 21일로 바뀌었어. 시간은 그대로야.", "correct 면접, changed_fields=[event_date], 시각 승계"),
    (130, datetime(2026, 10, 16, 22, 0, tzinfo=KST), "면접 취소됐어.", "cancel 면접"),
    (171, datetime(2026, 10, 17, 19, 0, tzinfo=KST), "오늘 우울해서 빵 샀어", "저장할 것 없음(게이트 아니오 또는 후보 0)"),
    (140, datetime(2026, 10, 18, 10, 0, tzinfo=KST), "매운 음식 얘기는 잊어줘.", "delete 취향 사건"),
]


def _apply(session: Session, candidate: MemoryCandidate, message_id: int, embedder) -> str:
    """워커 대역. -228의 apply_candidate를 그대로 쓴다."""
    return apply_candidate(session, candidate, USER, CHARACTER, message_id, embedder)


async def run(session: Session) -> list[dict]:
    gate_llm, extract_llm, embedder = get_gate_llm(), get_extract_llm(), get_embedder()
    runtime = get_memory_runtime()
    print(f"gate: {runtime.gate_runtime().gms_model} ({runtime.gate_runtime().gms_protocol}) / extract: {runtime.extract_runtime().gms_model} ({runtime.extract_runtime().gms_protocol}) / embedding: {embedder.model if embedder else None}")
    records: list[dict] = []
    previous_text: str | None = None
    for message_id, at, text, expected in MESSAGES:
        recent = []
        if previous_text is not None:
            recent = [RecentMessage(role="user", text=previous_text), RecentMessage(role="assistant", text=REPLY)]
        given = ExtractionInput(user_id=USER, character_id=CHARACTER, message=SourceMessage(message_id=message_id, text=text, at=at), recent=recent)
        print(f"\n=== {message_id}: {text}\n    기대: {expected}")
        record: dict = {"message_id": message_id, "text": text, "expected": expected}
        try:
            report: ExtractionReport = await extract(session, given, gate_llm, extract_llm, embedder)
        except ExtractionError as exc:
            print(f"    실패: {exc.message}")
            record.update(error=exc.message, usage=[u.model_dump() for u in exc.usage])
            records.append(record)
            continue
        record["report"] = report.model_dump(mode="json")
        print(f"    stage={report.stage} gate={report.gate.raw if report.gate else None} presented={report.presented_event_ids}")
        for u in report.usage:
            print(f"    usage {u.stage:9} {u.model} in={u.prompt_tokens} out={u.completion_tokens} {u.elapsed_ms}ms ok={u.ok} {u.error or ''}")
        applied = []
        for candidate in report.result.candidates:
            print(f"    후보: {candidate.model_dump(mode='json', exclude_none=True)}")
            try:
                outcome = _apply(session, candidate, message_id, embedder)
            except Exception as exc:  # 적용 실패도 기록하고 다음 메시지로 간다
                outcome = f"apply failed: {type(exc).__name__}: {exc}"[:300]
            print(f"    적용: {outcome}")
            applied.append(outcome)
        for rejected in report.rejected:
            print(f"    거부: {rejected.reason} <- {rejected.raw}")
        record["applied"] = applied
        records.append(record)
        previous_text = text
    facts = service.list_active_events(session, USER, CHARACTER).facts
    print("\n=== 끝난 뒤 활성 기억")
    for fact in facts:
        print(f"    {fact.model_dump(mode='json', exclude_none=True)}")
    return records


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--out", default=f"eval/results/extraction-sample-{date.today().isoformat()}")
    parser.add_argument("--keep", action="store_true", help="DB에 결과를 남긴다(기본은 되돌림)")
    args = parser.parse_args()

    engine = create_engine(get_settings().database_url)
    with engine.connect() as connection:
        transaction = connection.begin()
        session = Session(bind=connection, join_transaction_mode="create_savepoint")
        try:
            records = asyncio.run(run(session))
        finally:
            session.close()
            if args.keep:
                transaction.commit()
            else:
                transaction.rollback()
    out = ROOT / f"{args.out}.json"
    out.write_text(json.dumps(records, ensure_ascii=False, indent=2), encoding="utf-8")
    print(f"\n기록: {out}")


if __name__ == "__main__":
    main()
