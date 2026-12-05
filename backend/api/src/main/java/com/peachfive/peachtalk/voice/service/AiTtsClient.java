package com.peachfive.peachtalk.voice.service;

import com.peachfive.peachtalk.voice.dto.AiTtsRequest;
import com.peachfive.peachtalk.voice.dto.AiTtsResponse;

/**
 * FastAPI 음성 합성 요청(POST /tts) 클라이언트 (S15P31C109-315).
 * 구현체는 설정 peachtalk.ai.tts-client 값으로 하나만 등록된다 (fake: FakeAiTtsClient, fastapi: FastApiAiTtsClient).
 */
public interface AiTtsClient {

    // 합성한 WAV를 저장소에 올리고 그 키를 돌려준다. 키는 chat-audio/로 시작한다
    // 실패하면 AiTtsException (시간 초과·FastAPI 오류·연결 실패·응답 형식 오류)
    AiTtsResponse synthesize(AiTtsRequest request);
}
