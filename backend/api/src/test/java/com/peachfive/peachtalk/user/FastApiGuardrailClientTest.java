package com.peachfive.peachtalk.user;

import static org.assertj.core.api.Assertions.assertThat;

import com.peachfive.peachtalk.user.service.FakeAiGuardrailClient;
import com.peachfive.peachtalk.user.service.FastApiGuardrailClient;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

// 닉네임 입력 검사 연결부 (S15P31C109-303)
// FastAPI 판정을 그대로 따르고, 판정을 받지 못하면(오류 상태·시간 초과·연결 실패·빈 응답) 통과로 처리한다
// 테스트 안에서 가짜 FastAPI 서버를 잠깐 띄운다 (FastApiAiClientTest와 같은 방식)
class FastApiGuardrailClientTest {

    private static final Duration READ_TIMEOUT = Duration.ofSeconds(1);

    private HttpServer server;
    // 가짜 서버가 받은 요청 본문
    private final AtomicReference<String> receivedBody = new AtomicReference<>();

    @AfterEach
    void stopServer() {
        if (server != null) {
            server.stop(0);
        }
    }

    // /guardrail/input에 오면 status와 body로 응답하는 가짜 FastAPI를 띄우고, 그 주소를 쓰는 클라이언트를 돌려준다
    private FastApiGuardrailClient fakeFastApi(int status, String body, Duration delay) throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/guardrail/input", exchange -> {
            receivedBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            try {
                Thread.sleep(delay.toMillis());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, bytes.length == 0 ? -1 : bytes.length);
            if (bytes.length > 0) {
                try (OutputStream out = exchange.getResponseBody()) {
                    out.write(bytes);
                }
            }
            exchange.close();
        });
        server.start();
        String baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
        return new FastApiGuardrailClient(baseUrl, Duration.ofSeconds(1), READ_TIMEOUT);
    }

    // ===== 판정을 받은 경우 =====

    @Test
    void blockedFalse_passes_andSendsOnlyText() throws IOException {
        FastApiGuardrailClient client = fakeFastApi(200, "{\"blocked\":false}", Duration.ZERO);

        assertThat(client.isBlocked("피치사랑")).isFalse();
        // FastAPI는 text 외 필드가 있으면 422로 거부한다
        assertThat(receivedBody.get()).isEqualTo("{\"text\":\"피치사랑\"}");
    }

    @Test
    void blockedTrue_blocks() throws IOException {
        FastApiGuardrailClient client = fakeFastApi(200,
                "{\"blocked\":true,\"reason\":\"욕설\",\"message\":\"부적절한 표현 또는 요청을 감지했습니다.\"}",
                Duration.ZERO);

        assertThat(client.isBlocked("나쁜닉네임")).isTrue();
    }

    // ===== 판정을 받지 못한 경우: 모두 통과 =====

    @Test
    void fastApi502_passes() throws IOException {
        FastApiGuardrailClient client = fakeFastApi(502,
                "{\"code\":\"GUARDRAIL_UPSTREAM_ERROR\",\"message\":\"검사 모델 호출에 실패했습니다.\"}", Duration.ZERO);

        assertThat(client.isBlocked("피치사랑")).isFalse();
    }

    @Test
    void fastApi503_passes() throws IOException {
        FastApiGuardrailClient client = fakeFastApi(503,
                "{\"code\":\"GUARDRAIL_NOT_CONFIGURED\",\"message\":\"검사 모델 설정을 확인해야 합니다.\"}", Duration.ZERO);

        assertThat(client.isBlocked("피치사랑")).isFalse();
    }

    @Test
    void fastApi504_passes() throws IOException {
        FastApiGuardrailClient client = fakeFastApi(504,
                "{\"code\":\"GUARDRAIL_TIMEOUT\",\"message\":\"검사 모델 응답 시간이 초과되었습니다.\"}", Duration.ZERO);

        assertThat(client.isBlocked("피치사랑")).isFalse();
    }

    @Test
    void fastApi422_passes() throws IOException {
        FastApiGuardrailClient client = fakeFastApi(422, "{\"code\":\"VALIDATION_ERROR\"}", Duration.ZERO);

        assertThat(client.isBlocked("피치사랑")).isFalse();
    }

    @Test
    void noAnswerWithinReadTimeout_passes() throws IOException {
        FastApiGuardrailClient client = fakeFastApi(200, "{\"blocked\":true}", Duration.ofSeconds(3));

        assertThat(client.isBlocked("피치사랑")).isFalse();
    }

    @Test
    void emptyBody_passes() throws IOException {
        FastApiGuardrailClient client = fakeFastApi(200, "", Duration.ZERO);

        assertThat(client.isBlocked("피치사랑")).isFalse();
    }

    @Test
    void responseWithoutBlocked_passes() throws IOException {
        FastApiGuardrailClient client = fakeFastApi(200, "{}", Duration.ZERO);

        assertThat(client.isBlocked("피치사랑")).isFalse();
    }

    // 서버가 떠 있지 않은 포트로 보내면 연결이 거부된다
    @Test
    void connectionRefused_passes() throws IOException {
        int closedPort;
        try (ServerSocket socket = new ServerSocket(0)) {
            closedPort = socket.getLocalPort();
        }
        FastApiGuardrailClient client = new FastApiGuardrailClient(
                "http://127.0.0.1:" + closedPort, Duration.ofSeconds(1), READ_TIMEOUT);

        assertThat(client.isBlocked("피치사랑")).isFalse();
    }

    // ===== 가짜 구현 =====

    @Test
    void fakeClient_blocksOnlyMarkedText() {
        FakeAiGuardrailClient fake = new FakeAiGuardrailClient();

        assertThat(fake.isBlocked("피치" + FakeAiGuardrailClient.BLOCK_MARK)).isTrue();
        assertThat(fake.isBlocked("피치사랑")).isFalse();
    }
}
