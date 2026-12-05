"""eval/proactive_timing.py (S15P31C109-265) 단위 테스트. DB 없이 가짜 호출로 집계만 확인한다."""

from __future__ import annotations

import importlib.util
import sys
from pathlib import Path

import pytest

ROOT = Path(__file__).resolve().parents[1]
_spec = importlib.util.spec_from_file_location("eval_proactive_timing", ROOT / "eval" / "proactive_timing.py")
pt = importlib.util.module_from_spec(_spec)
sys.modules[_spec.name] = pt
_spec.loader.exec_module(pt)


def test_percentile_nearest_rank():
    assert pt.percentile_nearest_rank([5, 1, 3], 0.5) == 3
    assert pt.percentile_nearest_rank(list(range(1, 21)), 0.95) == 19
    assert pt.percentile_nearest_rank([7], 0.95) == 7


def test_measure_many_separates_first_call():
    ticks = iter([0.0, 0.5, 1.0, 1.01, 2.0, 2.02, 3.0, 3.03])  # 첫 호출 500ms, 나머지 10·20·30ms
    results = iter([("ok", 3), ("ok", 3), ("empty", 0), ("ok", 2)])
    summary = pt.measure_many(lambda: next(results), turns=4, clock=lambda: next(ticks))
    assert summary["count"] == 4 and summary["first_ms"] == 500 and summary["max_ms"] == 500
    rest = summary["without_first"]
    assert rest["count"] == 3 and rest["median_ms"] == 20 and rest["p95_ms"] == 30
    assert summary["statuses"] == {"empty": 1, "ok": 3} and summary["facts_min"] == 0 and summary["facts_max"] == 3


def test_measure_many_single_turn_has_no_rest():
    summary = pt.measure_many(lambda: ("ok", 1), turns=1)
    assert summary["without_first"] is None


def test_summarize_rejects_empty():
    with pytest.raises(ValueError):
        pt.summarize([], [], [])


def test_render_mentions_function_level_limit():
    summary = pt.measure_many(lambda: ("ok", 1), turns=2)
    text = pt.render(summary, 2, 2)
    assert "함수 수준" in text and "| 전체 |" in text and "| 첫 호출 제외 |" in text
