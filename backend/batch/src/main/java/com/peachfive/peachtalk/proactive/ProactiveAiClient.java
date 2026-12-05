package com.peachfive.peachtalk.proactive;

/**
 * FastAPI 선제발화 생성 요청(POST /proactive) 클라이언트.
 * 구현체는 설정 peachtalk.ai.client 값으로 하나만 등록된다 (fake: FakeProactiveAiClient, fastapi: FastApiProactiveAiClient).
 * api의 AiClient와 같은 방식이며, 실패는 ProactiveAiException으로 던진다.
 */
public interface ProactiveAiClient {

    ProactiveResponse generate(ProactiveRequest request);
}
