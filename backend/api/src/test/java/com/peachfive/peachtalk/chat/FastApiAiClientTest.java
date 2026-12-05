package com.peachfive.peachtalk.chat;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.peachfive.peachtalk.chat.dto.AiChatRequest;
import com.peachfive.peachtalk.chat.dto.AiChatRequest.AiMessage;
import com.peachfive.peachtalk.chat.dto.AiChatRequest.Persona;
import com.peachfive.peachtalk.chat.dto.AiChatResponse;
import com.peachfive.peachtalk.chat.service.FastApiAiClient;
import com.peachfive.peachtalk.common.exception.BusinessException;
import com.peachfive.peachtalk.common.exception.ErrorCode;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

// FastAPI 응답 상태를 앱 오류로 바꾸는 규칙 (S15P31C109-244)
// 테스트 안에서 가짜 FastAPI 서버를 잠깐 띄워 일부러 504·500 같은 응답을 돌려준다.
// HttpServer: JDK에 기본으로 들어 있는 작은 HTTP 서버. 포트 0을 주면 비어 있는 포트를 알아서 고른다
class FastApiAiClientTest {

    private static final Duration READ_TIMEOUT = Duration.ofSeconds(1);

    private HttpServer server;

    @AfterEach
    void stopServer() {
        if (server != null) {
            server.stop(0);
        }
    }

    // /chat에 오면 status와 body로 응답하는 가짜 FastAPI를 띄우고, 그 주소를 쓰는 클라이언트를 돌려준다
    private FastApiAiClient fakeFastApi(int status, String body, Duration delay) throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/chat", exchange -> {
            try {
                Thread.sleep(delay.toMillis());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, bytes.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(bytes);
            }
        });
        server.start();
        String baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
        return new FastApiAiClient(baseUrl, Duration.ofSeconds(1), READ_TIMEOUT);
    }

    private static AiChatRequest request() {
        AiMessage message = new AiMessage(1L, "user", "안녕", OffsetDateTime.now());
        return new AiChatRequest(1L, 1L, message, List.of(), new Persona("코미", "프로필", 1));
    }

    private static ErrorCode errorCodeOf(Throwable e) {
        return ((BusinessException) e).getErrorCode();
    }

    @Test
    void fastApi200_returnsAnswer() throws IOException {
        FastApiAiClient client = fakeFastApi(200,
                "{\"result\":\"ANSWER\",\"answer\":{\"text\":\"반가워\",\"emotion\":\"happy\"}}", Duration.ZERO);

        AiChatResponse response = client.chat(request());

        assertThat(response.answer().text()).isEqualTo("반가워");
    }

    // FastAPI가 자기 시간 제한을 넘겨 먼저 504를 보내면 앱에도 시간 초과로 알린다
    @Test
    void fastApi504_becomesAiTimeout() throws IOException {
        FastApiAiClient client = fakeFastApi(504,
                "{\"code\":\"PERSONA_TIMEOUT\",\"message\":\"시간 초과\"}", Duration.ZERO);

        assertThatThrownBy(() -> client.chat(request()))
                .isInstanceOf(BusinessException.class)
                .satisfies(e -> assertThat(errorCodeOf(e)).isEqualTo(ErrorCode.AI_TIMEOUT));
    }

    @Test
    void fastApi500_becomesAiServiceError() throws IOException {
        FastApiAiClient client = fakeFastApi(500, "{\"code\":\"INTERNAL_ERROR\"}", Duration.ZERO);

        assertThatThrownBy(() -> client.chat(request()))
                .satisfies(e -> assertThat(errorCodeOf(e)).isEqualTo(ErrorCode.AI_SERVICE_ERROR));
    }

    @Test
    void fastApi503_becomesAiServiceError() throws IOException {
        FastApiAiClient client = fakeFastApi(503, "{\"code\":\"MEMORY_JOB_UNAVAILABLE\"}", Duration.ZERO);

        assertThatThrownBy(() -> client.chat(request()))
                .satisfies(e -> assertThat(errorCodeOf(e)).isEqualTo(ErrorCode.AI_SERVICE_ERROR));
    }

    // Spring이 기다리는 시간(여기서는 1초)을 넘기면 FastAPI 응답과 상관없이 시간 초과 (기존 동작)
    @Test
    void noAnswerWithinReadTimeout_becomesAiTimeout() throws IOException {
        FastApiAiClient client = fakeFastApi(200, "{\"result\":\"ANSWER\"}", Duration.ofSeconds(3));

        assertThatThrownBy(() -> client.chat(request()))
                .satisfies(e -> assertThat(errorCodeOf(e)).isEqualTo(ErrorCode.AI_TIMEOUT));
    }
}
