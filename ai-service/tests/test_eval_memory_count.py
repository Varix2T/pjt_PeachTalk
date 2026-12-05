"""eval/memory_count_latency.py 단위 테스트 (S15P31C109-384). DB·GMS를 부르지 않는다."""

from __future__ import annotations

import importlib.util
import sys
from pathlib import Path

import pytest

ROOT = Path(__file__).resolve().parents[1]


def _load(name: str):
    sys.path.insert(0, str(ROOT / "eval"))
    spec = importlib.util.spec_from_file_location(name, ROOT / "eval" / f"{name}.py")
    module = importlib.util.module_from_spec(spec)
    sys.modules[name] = module
    spec.loader.exec_module(module)
    return module


@pytest.fixture(scope="module")
def tool():
    # 도구는 불러올 때 측정용 환경변수(하한 풀기·지연 기록 끄기)를 넣는다. 다른 테스트에 새지 않게 되돌린다.
    patch = pytest.MonkeyPatch()
    patch.setenv("MEMORY_SEARCH_MAX_DISTANCE", "0.70")
    patch.setenv("MEMORY_TIMING_FILE", "")
    try:
        yield _load("memory_count_latency")
    finally:
        patch.undo()


def test_parse_levels_accepts_ascending_and_rejects_others(tool):
    assert tool.parse_levels("10, 100,1000", 3) == [10, 100, 1000]
    assert tool.parse_levels("0,100000", 0) == [0, 100000]
    for bad in ("100,10", "10,10", "", "2,10"):
        with pytest.raises(ValueError):
            tool.parse_levels(bad, 3)


def test_scan_summary_reads_scan_kinds_and_execution_time(tool):
    plan = [
        "Sort (actual rows=100 loops=1)",
        "  ->  Nested Loop (actual rows=100 loops=1)",
        "        ->  Bitmap Heap Scan on memory_events e (actual rows=100 loops=1)",
        "              ->  Bitmap Index Scan on ix_memory_events_owner (actual rows=100 loops=1)",
        "        ->  Index Scan using ux_memory_versions_current on memory_versions v (actual rows=1 loops=100)",
        "Planning Time: 0.210 ms",
        "Execution Time: 1.234 ms",
    ]
    summary = tool.scan_summary(plan)
    assert summary["scans"] == ["Bitmap Heap Scan", "Index Scan ux_memory_versions_current"]
    assert summary["execution_ms"] == pytest.approx(1.234)


def test_random_vector_is_repeatable_and_right_length(tool):
    first, again, other = tool.random_vector(384), tool.random_vector(384), tool.random_vector(385)
    assert len(first) == 1536
    assert first == again and first != other


def test_instant_embedder_returns_one_vector_per_text(tool):
    embedder = tool.InstantEmbedder([0.1, 0.2])
    assert embedder.embed(["가", "나"]) == [[0.1, 0.2], [0.1, 0.2]]
