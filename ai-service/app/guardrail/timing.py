"""HTTPX 전송 추적으로 요청별 연결 준비·재사용 및 응답 대기 시간을 계측한다."""

from time import perf_counter
from typing import Callable

TimingValues = dict[str, float | bool | None]
TimingCallback = Callable[[TimingValues], None]


class RequestTiming:
    def __init__(self):
        self.values: TimingValues = {
            "connect_s": None, "response_wait_s": None, "body_read_s": None,
            "connection_reused": None,
        }
        self._connect_started = None
        self._headers_started = None
        self._target_request = False

    def trace(self, event: str, info: dict) -> None:
        now = perf_counter()
        if event in {"connection.connect_tcp.started", "connection.start_tls.started"}:
            if self._connect_started is None:
                self._connect_started = now
            self.values["connection_reused"] = False
            self.values["connect_s"] = None
        elif event.endswith(".send_request_headers.started"):
            # 프록시 CONNECT 응답 대기는 최종 GMS 응답 대기와 구분한다.
            self._target_request = getattr(info.get("request"), "method", None) in {b"POST", "POST"}
            if self._target_request:
                reused = self._connect_started is None
                self.values["connection_reused"] = reused
                self.values["connect_s"] = 0.0 if reused else now - self._connect_started
        elif self._target_request and event.endswith(".receive_response_headers.started"):
            self._headers_started = now
        elif self._target_request and event.endswith((".receive_response_headers.complete", ".receive_response_headers.failed")):
            if self._headers_started is not None:
                self.values["response_wait_s"] = now - self._headers_started

    def finish(self, total_seconds: float) -> None:
        now = perf_counter()
        if self._connect_started is not None and self.values["connect_s"] is None:
            self.values["connect_s"] = now - self._connect_started
        if self._headers_started is not None and self.values["response_wait_s"] is None:
            self.values["response_wait_s"] = now - self._headers_started
        self.values["request_total_s"] = total_seconds


def print_inspection_timing(timings: TimingValues, *, label: str = "검사") -> None:
    fields = (
        ("connect_s", "연결 준비"), ("response_wait_s", "응답 헤더 대기"),
        ("body_read_s", "본문 수신"), ("request_total_s", "요청 전체"),
    )
    values = []
    for key, name in fields:
        seconds = timings.get(key)
        values.append(f"{name}={seconds:.3f}초" if seconds is not None else f"{name}=미측정")
    reused = timings.get("connection_reused")
    connection = "재사용" if reused is True else "새 연결 시도" if reused is False else "미측정"
    print(f"[가드레일 시간: {label}] 연결={connection}, " + ", ".join(values))
