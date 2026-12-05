"""eval/worker_overlap_check.py 집계 함수 (S15P31C109-236). 서버 없이 순수 함수만 본다."""
from eval.worker_overlap_check import phase_stats, summarize, worst


def _s(phase, ms, ok=True):
    return {"t": 0.0, "phase": phase, "ms": ms, "ok": ok}


def test_summarize_counts_stalls_over_threshold():
    st = summarize([_s("x", 5), _s("x", 10), _s("x", 150), _s("x", 400)], stall_ms=100)
    assert st["n"] == 4
    assert st["p50"] == 80  # (10+150)/2
    assert st["max"] == 400
    assert st["stalls"] == 2
    assert st["stall_total_ms"] == 350  # (150-100) + (400-100)


def test_summarize_ignores_failed_samples_but_counts_them():
    st = summarize([_s("x", 5), _s("x", 999, ok=False)])
    assert st["n"] == 1 and st["failed"] == 1 and st["max"] == 5


def test_summarize_empty():
    assert summarize([]) == {"n": 0}


def test_phase_stats_splits_by_phase_and_worst_sorts_desc():
    samples = [_s("idle", 5), _s("extract_1", 300), _s("idle", 7), _s("extract_1", 20)]
    st = phase_stats(samples)
    assert set(st) == {"idle", "extract_1"}
    assert st["idle"]["max"] == 7 and st["extract_1"]["max"] == 300
    assert [s["ms"] for s in worst(samples, 2)] == [300, 20]
