"""eval/gate_miss.py 단위 테스트 (S15P31C109-390). DB·GMS를 부르지 않는다."""

from __future__ import annotations

import asyncio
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


tool = _load("gate_miss")


def _row(job_id: int, stage: str, gate_yes, message: str = "말", status: str = "done") -> dict:
    return {"job_id": job_id, "status": status, "stage": stage, "gate_yes": gate_yes, "message": message, "previous": None, "applied": 0}


def test_verdict_of_reads_rule_gate_no_gate_yes():
    assert tool.verdict_of(_row(1, "rule", None)) == "rule"
    assert tool.verdict_of(_row(2, "gate", "false")) == "gate_no"
    assert tool.verdict_of(_row(3, "extract", "true")) == "gate_yes"


def test_sheet_hides_verdict_and_skips_unfinished_or_empty_rows():
    rows = [_row(1, "rule", None), _row(2, "gate", "false"), _row(3, "extract", "true"),
            _row(4, "gate", "false", status="failed"), _row(5, "gate", "false", message="")]
    sheet, key = tool.build_sheet(rows, seed=1)
    assert len(sheet) == len(key) == 3
    assert set(sheet[0]) == {"no", "previous", "message", "label", "note"}  # 판정·작업 번호가 정답표에 없다
    assert sorted(row["job_id"] for row in key) == [1, 2, 3]
    assert [row["no"] for row in sheet] == [row["no"] for row in key] == [1, 2, 3]
    assert tool.build_sheet(rows, seed=1)[1] == key  # 같은 씨앗이면 같은 순서


def test_confusion_counts_miss_and_false_pass_and_handles_ambiguous():
    verdicts = {1: "gate_yes", 2: "gate_no", 3: "rule", 4: "gate_yes", 5: "gate_no", 6: "gate_no"}
    labels = {1: 1, 2: 1, 3: 1, 4: 0, 5: 0, 6: None}
    main = tool.confusion(labels, verdicts)
    assert (main["tp"], main["fn"], main["fp"], main["tn"]) == (1, 2, 1, 1)
    assert main["miss"]["k"] == 2 and main["miss"]["n"] == 3
    assert main["false_pass"]["k"] == 1 and main["false_pass"]["n"] == 2
    assert main["missed_at"] == {"rule": 1, "gate": 1}
    assert tool.confusion(labels, verdicts, ambiguous_as=1)["miss"]["k"] == 3
    assert tool.confusion(labels, verdicts, ambiguous_as=0)["miss"]["k"] == 2


def test_rate_gives_exact_upper_bound_only_when_zero():
    assert "upper_exact" in tool.rate(0, 30) and 0.09 < tool.rate(0, 30)["upper_exact"] < 0.10
    assert "upper_exact" not in tool.rate(3, 30)
    assert tool.rate(0, 0)["rate"] is None


def test_read_labels_rejects_blank_label(tmp_path):
    path = tmp_path / "sheet.csv"
    tool.write_csv(path, [{"no": 1, "previous": "", "message": "가", "label": "1", "note": ""},
                          {"no": 2, "previous": "", "message": "나", "label": "", "note": ""}])
    with pytest.raises(ValueError):
        tool.read_labels(path)


def test_shipped_case_set_is_well_formed():
    items = tool.load_set(ROOT / "eval" / "scenarios" / "gate.yaml")
    assert sum(item["label"] for item in items) == 70 and len(items) == 110


def test_name_fix_case_set_is_well_formed():
    items = tool.load_set(ROOT / "eval" / "scenarios" / "gate_name.yaml")
    assert sum(item["label"] for item in items) == 20 and len(items) == 30
    assert {item["type"] for item in items} == {"name", "lookalike"}


class _FakeGate:
    """'응'으로 시작하면 아니오, 그 밖은 예라고 답하는 가짜 게이트."""

    model = "fake"

    async def complete(self, messages):
        from app.memory.llm import LlmReply

        user = messages[-1]["content"]
        text = "아니오" if user.rstrip().endswith("응") else "예"
        return LlmReply(text=text, model="fake", prompt_tokens=1, completion_tokens=1, elapsed_ms=1)


def test_run_set_skips_gate_for_rule_hits_and_summarizes_by_type():
    items = [
        {"id": "A", "label": 1, "type": "explicit", "text": "나 내일 면접이야"},
        {"id": "B", "label": 1, "type": "short_reply", "text": "응", "previous": "면접 21일 맞아?"},
        {"id": "C", "label": 0, "type": "chat", "text": "ㅋㅋㅋ"},
    ]
    results = asyncio.run(tool.run_set(items, repeat=2, gate_llm=_FakeGate(), concurrency=2))
    by_id = {result["id"]: result for result in results}
    assert by_id["C"]["rule_skipped"] and by_id["C"]["calls"] == []
    assert [call["passed"] for call in by_id["A"]["calls"]] == [True, True]
    assert [call["passed"] for call in by_id["B"]["calls"]] == [False, False]
    summary = tool.summarize_run(results)
    assert summary["by_type"]["short_reply"]["always_blocked"] == 1
    assert summary["by_type"]["explicit"]["blocked_items"] == 0
    assert summary["by_type"]["chat"]["always_blocked"] == 1  # 규칙에서 걸러진 잡담
    assert [case["id"] for case in summary["blocked_cases"] if case["label"] == 1] == ["B"]
