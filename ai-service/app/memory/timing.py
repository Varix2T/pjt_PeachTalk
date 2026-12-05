"""답변 전 기억 구간 시간 재기 (S15P31C109-238).

무엇을 재나
- `register_job`(작업 등록)과 `get_context`(기억 조회). 둘 다 답변이 나가기 전에 돌아 Spring 읽기 타임아웃(30초) 예산을 쓴다.
- 게이트·추출·임베딩 저장은 응답 뒤 워커에서 돌므로 여기서 재지 않는다.

어떻게 남기나
- 항상: INFO 로그 한 줄 (`memory.timing stage=context ms=12 path=shortcut ...`).
- 설정 `MEMORY_TIMING_FILE`이 있을 때만: 그 파일에 JSON 한 줄씩 덧붙인다(JSONL). `eval/memory_timing_report.py`가 읽어 집계한다.
  운영에서는 비워 둔다. 파일 쓰기 실패는 로그만 남기고 채팅을 막지 않는다.

기록 한 줄의 열
- at(UTC ISO), stage(register|context), ms, ok(bool), error(예외 이름·메시지 앞부분, 실패일 때만),
  user_id, character_id, message_id(등록일 때), path(조회일 때: shortcut|semantic|fallback|proactive), status(조회 결과), facts(조회 건수) 등.
  `measure()`가 돌려주는 dict에 호출 중 값을 넣으면 그대로 기록된다.

사용
    with measure("register", user_id=1, character_id=2, message_id=101) as rec:
        ...  # 예외가 나도 ok=False로 기록하고 다시 올린다
    with measure("context", user_id=1, character_id=2) as rec:
        rec["path"] = "semantic"
"""

from __future__ import annotations

import json
import logging
import time
from collections.abc import Iterator
from contextlib import contextmanager
from datetime import datetime, timezone
from pathlib import Path
from typing import Any

from app.core.config import get_settings

log = logging.getLogger(__name__)

STAGES = ("register", "context")
PATHS = ("shortcut", "semantic", "fallback", "proactive")


@contextmanager
def measure(stage: str, **fields: Any) -> Iterator[dict[str, Any]]:
    """구간 하나를 재서 기록한다. 본문에서 돌려받은 dict에 열을 더 넣을 수 있다."""
    if stage not in STAGES:
        raise ValueError(f"stage는 {STAGES} 중 하나다: {stage}")
    record: dict[str, Any] = {"stage": stage, **fields}
    started = time.perf_counter()
    try:
        yield record
    except BaseException as exc:
        record["ok"] = False
        record["error"] = f"{type(exc).__name__}: {exc}"[:200]
        raise
    else:
        record.setdefault("ok", True)
    finally:
        record["ms"] = int((time.perf_counter() - started) * 1000)
        record["at"] = datetime.now(timezone.utc).isoformat(timespec="milliseconds")
        _emit(record)


def _emit(record: dict[str, Any]) -> None:
    """로그 한 줄은 항상, 파일은 설정이 있을 때만. 어느 쪽도 예외를 밖으로 내지 않는다."""
    try:
        log.info("memory.timing %s", " ".join(f"{k}={v}" for k, v in record.items() if k != "at"))
    except Exception:  # noqa: BLE001  로그 포맷 실패로 채팅을 막지 않는다
        pass
    path = get_settings().memory_timing_file
    if not path:
        return
    try:
        with Path(path).open("a", encoding="utf-8") as handle:
            handle.write(json.dumps(record, ensure_ascii=False, default=str) + "\n")
    except OSError as exc:
        log.warning("기억 시간 기록 파일에 쓰지 못했습니다(%s): %s", path, exc)


def read_records(path: Path) -> list[dict[str, Any]]:
    """JSONL을 읽는다. 깨진 줄은 건너뛰고 개수를 로그에 남긴다(보고 스크립트용)."""
    records: list[dict[str, Any]] = []
    broken = 0
    for line in path.read_text(encoding="utf-8").splitlines():
        if not line.strip():
            continue
        try:
            records.append(json.loads(line))
        except json.JSONDecodeError:
            broken += 1
    if broken:
        log.warning("기록 파일에서 깨진 줄 %d개를 건너뜀: %s", broken, path)
    return records
