package com.peachfive.peachtalk.voice.service;

import com.peachfive.peachtalk.common.storage.ImageFile;
import com.peachfive.peachtalk.common.storage.ImageStorage;
import com.peachfive.peachtalk.voice.dto.AiTtsRequest;
import com.peachfive.peachtalk.voice.dto.AiTtsResponse;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

// FastAPI 없이 개발·테스트할 때 쓰는 가짜 음성 합성. peachtalk.ai.tts-client=fake 이거나 값이 없으면 등록된다
// FastAPI처럼 chat-audio/{characterId}/{messageId}.wav 키에 WAV를 올리고 그 키를 돌려준다.
// 올리는 파일은 0.1초짜리 무음 WAV다. 저장소가 fake면 서버 메모리에만 있어서 S3 없이 재생 API까지 확인할 수 있다
// 답변 본문에 [음성실패]를 넣으면 FastAPI 합성 실패(502 TTS_UPSTREAM_ERROR)를 흉내 낸다
@Component
@ConditionalOnProperty(name = "peachtalk.ai.tts-client", havingValue = "fake", matchIfMissing = true)
public class FakeAiTtsClient implements AiTtsClient {

    static final String FAIL_MARK = "[음성실패]";
    private static final String WAV_CONTENT_TYPE = "audio/wav";
    private static final byte[] SILENT_WAV = silentWav();

    private final ImageStorage storage;

    public FakeAiTtsClient(ImageStorage storage) {
        this.storage = storage;
    }

    // 메시지별 합성 요청 횟수. 테스트에서 같은 답변이 한 번만 합성됐는지 확인할 때 쓴다
    private final Map<Long, AtomicInteger> calls = new ConcurrentHashMap<>();

    @Override
    public AiTtsResponse synthesize(AiTtsRequest request) {
        calls.computeIfAbsent(request.messageId(), id -> new AtomicInteger()).incrementAndGet();
        if (request.text().contains(FAIL_MARK)) {
            throw new AiTtsException("TTS_UPSTREAM_ERROR", "가짜 음성 합성 실패");
        }
        String key = AiTtsResponse.KEY_PREFIX + request.characterId() + "/" + request.messageId() + ".wav";
        storage.upload(key, new ImageFile(SILENT_WAV, WAV_CONTENT_TYPE, "wav"));
        return new AiTtsResponse(key, WAV_CONTENT_TYPE);
    }

    public int callCount(Long messageId) {
        AtomicInteger count = calls.get(messageId);
        return count == null ? 0 : count.get();
    }

    // 16kHz·16비트·모노 PCM 0.1초 무음 (헤더 44바이트 + 데이터 3200바이트)
    private static byte[] silentWav() {
        int sampleRate = 16_000;
        int dataSize = sampleRate / 10 * 2;
        ByteBuffer wav = ByteBuffer.allocate(44 + dataSize).order(ByteOrder.LITTLE_ENDIAN);
        wav.put("RIFF".getBytes(StandardCharsets.US_ASCII)).putInt(36 + dataSize)
                .put("WAVE".getBytes(StandardCharsets.US_ASCII))
                .put("fmt ".getBytes(StandardCharsets.US_ASCII)).putInt(16)
                .putShort((short) 1)              // PCM
                .putShort((short) 1)              // 모노
                .putInt(sampleRate)
                .putInt(sampleRate * 2)           // 초당 바이트 수
                .putShort((short) 2)              // 샘플 하나의 바이트 수
                .putShort((short) 16)             // 비트 수
                .put("data".getBytes(StandardCharsets.US_ASCII)).putInt(dataSize);
        return wav.array();   // 나머지는 0 = 무음
    }
}
