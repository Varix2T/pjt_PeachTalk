"""eval/prompt_size.py 단위 테스트 (S15P31C109-389). DB·GMS를 부르지 않는다."""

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


tool = _load("prompt_size")
PERSONA = {"name": "아야", "profile": tool.filler(1000), "version": 1}


def test_filler_has_exact_length():
    assert [len(tool.filler(n)) for n in (0, 1, 14, 15, 500)] == [0, 1, 14, 15, 500]


def test_parse_turns_accepts_ascending_and_rejects_others():
    assert tool.parse_turns("0, 5,20") == [0, 5, 20]
    for bad in ("20,5", "5,5", "", "-1,5"):
        with pytest.raises(ValueError):
            tool.parse_turns(bad)


def test_request_keeps_only_recent_twenty_turns():
    assert len(tool.make_request(5, 10, 15, PERSONA).history) == 10
    assert len(tool.make_request(300, 10, 15, PERSONA).history) == 40


def test_prompt_stops_growing_after_twenty_turns_but_full_history_keeps_growing():
    lengths, memory = (30, 60), (10, 35)
    at5, at20, at300 = (tool.measure(turns, lengths, memory, PERSONA) for turns in (5, 20, 300))
    assert at5["total"] < at20["total"] == at300["total"]
    assert at20["full"] == at20["total"]
    assert at300["full"] == at300["total"] + 280 * 90
    assert at20["history"] == 20 * 90 and at20["current"] == 30


def test_memory_part_is_zero_without_facts_and_grows_with_facts():
    lengths = (30, 60)
    none = tool.measure(20, lengths, (0, 0), PERSONA)
    some = tool.measure(20, lengths, (10, 35), PERSONA)
    full = tool.measure(20, lengths, (10, 150), PERSONA)
    assert none["memory"] == 0
    assert 10 * 35 < some["memory"] < full["memory"]
    assert none["fixed"] == some["fixed"] == full["fixed"]
