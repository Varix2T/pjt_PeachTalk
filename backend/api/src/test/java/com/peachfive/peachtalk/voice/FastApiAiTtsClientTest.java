package com.peachfive.peachtalk.voice;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.peachfive.peachtalk.voice.dto.AiTtsRequest;
import com.peachfive.peachtalk.voice.dto.AiTtsResponse;
import com.peachfive.peachtalk.voice.service.AiTtsException;
import com.peachfive.peachtalk.voice.service.FastApiAiTtsClient;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

// FastAPI POST /tts 응답을 합성 결과·실패 원인으로 바꾸는 규칙 (S15P31C109-315)
// 테스트 안에서 가짜 FastAPI 서버(JDK HttpServer)를 잠깐 띄워 정해 둔 상태·본문으로 응답한다
class FastApiAiTtsClientTest {

    private static final Duration READ_TIMEOUT = Duration.ofSeconds(1);

    private HttpServer server;
    private final AtomicReference<String> receivedBody = new AtomicReference<>();

    @AfterEach
    void stopServer() {
        if (server != null) {
            server.stop(0);
        }
    }

    // /tts에 오면 받은 본문을 기억해 두고 status와 body로 응답하는 가짜 FastAPI
    private FastApiAiTtsClient fakeFastApi(int status, String body, Duration delay) throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/tts", exchange -> {
            receivedBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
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
        return new FastApiAiTtsClient(baseUrl, Duration.ofSeconds(1), READ_TIMEOUT);
    }

    private static AiTtsRequest request() {
        return new AiTtsRequest(1L, 2L, 3L, "오늘 많이 힘들었겠다.", "worried", "niah_voice");
    }

    private static String reasonOf(Throwable e) {
        return ((AiTtsException) e).getReason();
    }

    // 계약대로 camelCase 본문을 보내고, 받은 키를 돌려준다
    @Test
    void fastApi200_returnsStorageKey_andSendsContractBody() throws IOException {
        FastApiAiTtsClient client = fakeFastApi(200,
                "{\"storageKey\":\"chat-audio/2/3.wav\",\"contentType\":\"audio/wav\"}", Duration.ZERO);

        AiTtsResponse response = client.synthesize(request());

        assertThat(response.storageKey()).isEqualTo("chat-audio/2/3.wav");
        assertThat(receivedBody.get())
                .contains("\"userId\":1", "\"characterId\":2", "\"messageId\":3",
                        "\"text\":\"오늘 많이 힘들었겠다.\"", "\"emotion\":\"worried\"", "\"voiceId\":\"niah_voice\"");
    }

    // FastAPI 오류는 본문의 code를 원인으로 남긴다
    @Test
    void fastApiError_usesFastApiCodeAsReason() throws IOException {
        FastApiAiTtsClient client = fakeFastApi(422,
                "{\"code\":\"VOICE_NOT_CONFIGURED\",\"message\":\"등록되지 않은 음성입니다.\"}", Duration.ZERO);

        assertThatThrownBy(() -> client.synthesize(request()))
                .isInstanceOf(AiTtsException.class)
                .satisfies(e -> assertThat(reasonOf(e)).isEqualTo("VOICE_NOT_CONFIGURED"));
    }

    @Test
    void fastApi504_usesTtsTimeoutAsReason() throws IOException {
        FastApiAiTtsClient client = fakeFastApi(504,
                "{\"code\":\"TTS_TIMEOUT\",\"message\":\"음성 합성 시간이 초과되었습니다.\"}", Duration.ZERO);

        assertThatThrownBy(() -> client.synthesize(request()))
                .satisfies(e -> assertThat(reasonOf(e)).isEqualTo("TTS_TIMEOUT"));
    }

    // 오류 본문이 {code, message}가 아니면 HTTP 상태로 대신한다
    @Test
    void fastApiErrorWithoutCode_usesHttpStatusAsReason() throws IOException {
        FastApiAiTtsClient client = fakeFastApi(500, "Internal Server Error", Duration.ZERO);

        assertThatThrownBy(() -> client.synthesize(request()))
                .satisfies(e -> assertThat(reasonOf(e)).isEqualTo("HTTP_500"));
    }

    // Spring이 기다리는 시간(여기서는 1초)을 넘기면 TIMEOUT
    @Test
    void noAnswerWithinReadTimeout_isTimeout() throws IOException {
        FastApiAiTtsClient client = fakeFastApi(200,
                "{\"storageKey\":\"chat-audio/2/3.wav\",\"contentType\":\"audio/wav\"}", Duration.ofSeconds(3));

        assertThatThrownBy(() -> client.synthesize(request()))
                .satisfies(e -> assertThat(reasonOf(e)).isEqualTo(AiTtsException.TIMEOUT));
    }

    // FastAPI가 꺼져 있으면 CONNECTION_FAILED
    @Test
    void fastApiDown_isConnectionFailed() throws IOException {
        FastApiAiTtsClient client = fakeFastApi(200, "{}", Duration.ZERO);
        server.stop(0);
        server = null;

        assertThatThrownBy(() -> client.synthesize(request()))
                .satisfies(e -> assertThat(reasonOf(e)).isEqualTo(AiTtsException.CONNECTION_FAILED));
    }

    // chat-audio/ 밖의 키나 키 없는 응답은 받지 않는다 (DB 제약과 같은 규칙)
    @Test
    void keyOutsideChatAudio_isInvalidResponse() throws IOException {
        FastApiAiTtsClient client = fakeFastApi(200,
                "{\"storageKey\":\"members/1/profile.png\",\"contentType\":\"audio/wav\"}", Duration.ZERO);

        assertThatThrownBy(() -> client.synthesize(request()))
                .satisfies(e -> assertThat(reasonOf(e)).isEqualTo(AiTtsException.INVALID_RESPONSE));
    }

    @Test
    void missingKey_isInvalidResponse() throws IOException {
        FastApiAiTtsClient client = fakeFastApi(200, "{\"contentType\":\"audio/wav\"}", Duration.ZERO);

        assertThatThrownBy(() -> client.synthesize(request()))
                .satisfies(e -> assertThat(reasonOf(e)).isEqualTo(AiTtsException.INVALID_RESPONSE));
    }
}
