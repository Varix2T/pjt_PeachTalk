"""연결 재사용·수명·요청 분리를 모의 HTTP 및 루프백 서버로 검증한다. GMS는 호출하지 않는다."""

import json
from concurrent.futures import ThreadPoolExecutor
from contextlib import closing
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from threading import Thread

import httpx
import pytest
from fastapi.testclient import TestClient
from pydantic import SecretStr

from app.core.config import Settings
from app.core.errors import AppError
from app.guardrail import cli, model_client
from app.guardrail.model_client import GmsModelClient, GuardrailSettings

ENVELOPE = {"choices": [{"finish_reason": "stop", "message": {
    "content": '{"blocked":false,"reason":null}',
}}]}


def make_client(transport):
    return GmsModelClient(
        Settings(_env_file=None, gms_api_key=SecretStr("test-only"), gms_base_url=None),
        GuardrailSettings(_env_file=None, model="test", timeout_sec=3,
                          chat_completions_url="https://example.invalid/chat/completions"),
        transport=transport,
    )


@pytest.mark.parametrize("server_closes", [False, True])
def test_real_pool_reuses_socket_or_opens_new_one_when_server_closed_it(server_closes):
    ports, bodies = [], []

    class Handler(BaseHTTPRequestHandler):
        protocol_version = "HTTP/1.1"

        def do_POST(self):
            ports.append(self.client_address[1])
            bodies.append(json.loads(self.rfile.read(int(self.headers["Content-Length"]))))
            content = json.dumps(ENVELOPE).encode()
            self.send_response(200)
            self.send_header("Content-Length", str(len(content)))
            if server_closes:
                self.send_header("Connection", "close")
                self.close_connection = True
            self.end_headers()
            self.wfile.write(content)
            self.wfile.flush()

        def log_message(self, *_):
            pass

    server = ThreadingHTTPServer(("127.0.0.1", 0), Handler)
    worker = Thread(target=lambda: server.serve_forever(poll_interval=0.01), daemon=True)
    worker.start()

    class LoopbackTransport(httpx.HTTPTransport):
        def handle_request(self, request):
            # 테스트 전송만 루프백으로 보낸다. 운영 URL 검증은 HTTPS 그대로 유지한다.
            request.url = request.url.copy_with(scheme="http", host="127.0.0.1", port=server.server_port)
            return super().handle_request(request)

    client = make_client(LoopbackTransport(retries=0, trust_env=False))
    reports = []
    try:
        with closing(client):
            assert client.inspect("rules", "first", on_timing=reports.append).blocked is False
            pool = client._http_client
            assert client.inspect("rules", "second", on_timing=reports.append).blocked is False
            assert client._http_client is pool
        assert pool.is_closed
    finally:
        client.close()
        server.shutdown()
        server.server_close()
        worker.join(timeout=3)
    assert len(ports) == 2
    assert len(set(ports)) == (2 if server_closes else 1)
    assert [body["messages"][1]["content"] for body in bodies] == ["first", "second"]
    assert reports[0]["connection_reused"] is False
    assert reports[1]["connection_reused"] is (not server_closes)
    if not server_closes:
        assert reports[1]["connect_s"] == 0.0


def test_redirect_is_not_followed_or_retried():
    requests = []

    def handle(request):
        requests.append(request)
        return httpx.Response(302, headers={"Location": "https://other.example.invalid"})

    with closing(make_client(httpx.MockTransport(handle))) as client:
        with pytest.raises(AppError) as error:
            client.inspect("rules", "test")
    assert error.value.code == "GUARDRAIL_UPSTREAM_ERROR"
    assert len(requests) == 1


def test_shared_connection_does_not_copy_response_cookies_or_previous_text_to_next_request():
    requests = []

    def handle(request):
        requests.append(request)
        return httpx.Response(200, json=ENVELOPE, headers={"Set-Cookie": "session=previous; Path=/"})

    with closing(make_client(httpx.MockTransport(handle))) as client:
        client.inspect("rules", "first")
        client.inspect("rules", "second")
    assert all("cookie" not in request.headers for request in requests)
    assert all(request.headers["authorization"] == "Bearer test-only" for request in requests)
    assert json.loads(requests[1].content)["messages"] == [
        {"role": "system", "content": "rules"}, {"role": "user", "content": "second"},
    ]


def test_timeout_is_not_retried_and_next_explicit_request_can_succeed():
    calls = []

    def handle(request):
        calls.append(request)
        if len(calls) == 1:
            raise httpx.ReadTimeout("offline failure")
        return httpx.Response(200, json=ENVELOPE)

    with closing(make_client(httpx.MockTransport(handle))) as client:
        with pytest.raises(AppError) as error:
            client.inspect("rules", "first")
        assert error.value.code == "GUARDRAIL_TIMEOUT"
        assert len(calls) == 1
        assert client.inspect("rules", "second").blocked is False
    assert len(calls) == 2


def test_api_requests_share_client_and_shutdown_closes_pool(monkeypatch):
    from main import app

    client = make_client(httpx.MockTransport(lambda _: httpx.Response(200, json=ENVELOPE)))
    monkeypatch.setattr(model_client, "_shared_client", client)
    with TestClient(app) as api:
        assert api.post("/guardrail/input", json={"text": "first"}).status_code == 200
        pool = client._http_client
        assert api.post("/guardrail/output", json={"text": "second"}).status_code == 200
        assert client._http_client is pool
        assert model_client.get_model_client() is client
    assert client.is_closed and pool.is_closed
    assert model_client._shared_client is None


def test_factory_is_shared_across_threads_and_does_not_open_pool_until_inspection(monkeypatch):
    monkeypatch.setattr(model_client, "_shared_client", None)
    monkeypatch.setattr(model_client, "get_settings", lambda: Settings(_env_file=None))
    try:
        with ThreadPoolExecutor(max_workers=4) as workers:
            clients = list(workers.map(lambda _: model_client.get_model_client(), range(8)))
        assert all(client is clients[0] for client in clients)
        assert clients[0]._http_client is None
    finally:
        model_client.close_model_client()
    assert clients[0].is_closed


def test_standalone_cli_closes_its_client(monkeypatch):
    client = make_client(httpx.MockTransport(lambda _: httpx.Response(200, json=ENVELOPE)))
    monkeypatch.setattr(cli, "get_model_client", lambda: client)
    monkeypatch.setattr("sys.argv", ["guardrail"])
    monkeypatch.setattr("builtins.input", lambda _: "/quit")
    assert cli.main() == 0
    assert client.is_closed
