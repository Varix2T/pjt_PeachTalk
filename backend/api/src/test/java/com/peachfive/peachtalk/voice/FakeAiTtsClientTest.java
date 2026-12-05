package com.peachfive.peachtalk.voice;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.peachfive.peachtalk.common.storage.FakeImageStorage;
import com.peachfive.peachtalk.common.storage.StoredImage;
import com.peachfive.peachtalk.voice.dto.AiTtsRequest;
import com.peachfive.peachtalk.voice.dto.AiTtsResponse;
import com.peachfive.peachtalk.voice.service.AiTtsException;
import com.peachfive.peachtalk.voice.service.FakeAiTtsClient;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import org.junit.jupiter.api.Test;

// 가짜 음성 합성: FastAPI·S3 없이 키와 재생 가능한 WAV를 만든다 (S15P31C109-315)
class FakeAiTtsClientTest {

    private final FakeImageStorage storage = new FakeImageStorage("http://localhost:8080/api/images");
    private final FakeAiTtsClient client = new FakeAiTtsClient(storage);

    private static AiTtsRequest request(String text) {
        return new AiTtsRequest(1L, 2L, 3L, text, "happy", "komi_voice");
    }

    @Test
    void synthesize_uploadsWav_atFastApiKey() throws IOException {
        AiTtsResponse response = client.synthesize(request("반가워"));

        assertThat(response.storageKey()).isEqualTo("chat-audio/2/3.wav");
        assertThat(response.contentType()).isEqualTo("audio/wav");
        StoredImage stored = storage.read("chat-audio/2/3.wav").orElseThrow();
        assertThat(stored.contentType()).isEqualTo("audio/wav");
        try (var content = stored.content()) {
            byte[] wav = content.readAllBytes();
            assertThat(new String(Arrays.copyOfRange(wav, 0, 4), StandardCharsets.US_ASCII)).isEqualTo("RIFF");
            assertThat(new String(Arrays.copyOfRange(wav, 8, 12), StandardCharsets.US_ASCII)).isEqualTo("WAVE");
        }
    }

    // [음성실패]가 들어 있으면 FastAPI 합성 실패를 흉내 내고 파일을 올리지 않는다
    @Test
    void failMark_throws_andUploadsNothing() {
        assertThatThrownBy(() -> client.synthesize(request("[음성실패] 반가워")))
                .isInstanceOf(AiTtsException.class)
                .satisfies(e -> assertThat(((AiTtsException) e).getReason()).isEqualTo("TTS_UPSTREAM_ERROR"));
        assertThat(storage.contains("chat-audio/2/3.wav")).isFalse();
    }
}
