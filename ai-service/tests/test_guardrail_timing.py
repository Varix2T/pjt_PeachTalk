"""HTTPX 추적 이벤트로 구간별 시간·연결 재사용 표시를 오프라인 검증한다."""

from types import SimpleNamespace

import pytest

from app.guardrail import timing


def test_new_connection_includes_tcp_tls_and_proxy_setup(monkeypatch):
    now = [0.0]
    monkeypatch.setattr(timing, "perf_counter", lambda: now[0])
    measured = timing.RequestTiming()
    measured.trace("connection.connect_tcp.started", {})
    now[0] = 0.05
    measured.trace("http11.send_request_headers.started", {"request": SimpleNamespace(method=b"CONNECT")})
    measured.trace("http11.receive_response_headers.started", {})
    now[0] = 0.4
    measured.trace("http11.receive_response_headers.complete", {})
    measured.trace("connection.start_tls.started", {})
    now[0] = 0.5
    measured.trace("http11.send_request_headers.started", {"request": SimpleNamespace(method=b"POST")})
    now[0] = 0.6
    measured.trace("http11.receive_response_headers.started", {})
    now[0] = 2.1
    measured.trace("http11.receive_response_headers.complete", {})
    measured.finish(2.2)
    assert measured.values["connect_s"] == 0.5
    assert measured.values["response_wait_s"] == 1.5
    assert measured.values["connection_reused"] is False


def test_reused_connection_is_zero_only_when_real_request_trace_exists(monkeypatch):
    now = [10.0]
    monkeypatch.setattr(timing, "perf_counter", lambda: now[0])
    measured = timing.RequestTiming()
    measured.trace("http11.send_request_headers.started", {"request": SimpleNamespace(method=b"POST")})
    measured.trace("http11.receive_response_headers.started", {})
    now[0] = 10.25
    measured.trace("http11.receive_response_headers.complete", {})
    measured.finish(0.3)
    assert measured.values["connect_s"] == 0.0
    assert measured.values["response_wait_s"] == 0.25
    assert measured.values["connection_reused"] is True
    untraced = timing.RequestTiming()
    untraced.finish(0.3)
    assert untraced.values["connect_s"] is None
    assert untraced.values["connection_reused"] is None


@pytest.mark.parametrize("phase", ["connect", "headers"])
def test_partial_failure_reports_elapsed_phase_without_inventing_other_values(monkeypatch, phase):
    now = [1.0]
    monkeypatch.setattr(timing, "perf_counter", lambda: now[0])
    measured = timing.RequestTiming()
    if phase == "connect":
        measured.trace("connection.connect_tcp.started", {})
    else:
        measured.trace("http11.send_request_headers.started", {"request": SimpleNamespace(method=b"POST")})
        measured.trace("http11.receive_response_headers.started", {})
    now[0] = 1.25
    measured.finish(0.25)
    key = "connect_s" if phase == "connect" else "response_wait_s"
    assert measured.values[key] == 0.25
    assert measured.values["body_read_s"] is None


def test_timing_display_distinguishes_unknown_from_reuse(capsys):
    timing.print_inspection_timing({
        "connect_s": 0.0, "response_wait_s": 1.5, "body_read_s": 0.0, "request_total_s": 1.7,
        "connection_reused": True,
    }, label="출력 2차")
    timing.print_inspection_timing({"request_total_s": 0.3}, label="입력")
    lines = capsys.readouterr().out.splitlines()
    assert lines[0] == (
        "[가드레일 시간: 출력 2차] 연결=재사용, 연결 준비=0.000초, 응답 헤더 대기=1.500초, "
        "본문 수신=0.000초, 요청 전체=1.700초"
    )
    assert "연결=미측정" in lines[1] and "연결 준비=미측정" in lines[1]
