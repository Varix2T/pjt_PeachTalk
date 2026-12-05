package com.peachfive.peachtalk.user.service;

/**
 * 닉네임처럼 회원이 정한 문장이 부적절한지 AI 서비스(FastAPI) 입력 검사로 확인한다.
 * 닉네임은 채팅마다 페르소나 프롬프트에 들어가므로(S15P31C109-272) 가입·수정 단계에서 막는다.
 *
 * 구현체는 설정 peachtalk.ai.guardrail-client 값으로 하나만 등록된다.
 *  - fake: FakeAiGuardrailClient (기본값. FastAPI를 부르지 않는다)
 *  - fastapi: FastApiGuardrailClient (POST /guardrail/input)
 */
public interface AiGuardrailClient {

    /**
     * 차단해야 하면 true.
     * 검사 서버 장애·시간 초과처럼 판정을 받지 못하면 false(통과)로 돌려준다.
     * 가입·수정이 검사 서버 때문에 멈추지 않게 하기 위해서다 (S15P31C109-303).
     */
    boolean isBlocked(String text);
}
