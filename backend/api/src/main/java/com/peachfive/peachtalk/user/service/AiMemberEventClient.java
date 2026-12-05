package com.peachfive.peachtalk.user.service;

import java.time.OffsetDateTime;

/**
 * 회원에게 생긴 일을 AI 서비스(FastAPI)에 알린다. 지금은 회원 탈퇴 알림만 있다.
 *
 * 탈퇴한 회원의 장기기억(ai 스키마)을 어떻게 처리할지(삭제·보관 기간 등)는 FastAPI가 정한다.
 * 메인 API는 "이 회원이 언제 탈퇴했다"는 사실만 전달한다. (ai 스키마는 FastAPI 소유, 아키텍처 v3)
 *
 * 구현체는 설정 peachtalk.ai.member-event-client 값으로 하나만 등록된다.
 *  - fake: FakeAiMemberEventClient (지금은 이것뿐. 실제로 전달하지 않는다)
 *  - fastapi: FastAPI 연동 계약(S15P31C109-85, 윤성용)이 정해지면 추가한다
 */
public interface AiMemberEventClient {

    /**
     * 회원 탈퇴를 알린다. 탈퇴가 커밋된 뒤에 호출한다.
     * withdrawnAt은 FastAPI가 그 뒤에 도착한 기억 추출 결과를 버리는 기준으로 쓸 수 있다.
     * 전달에 실패하면 RuntimeException을 던진다. 호출하는 쪽은 탈퇴를 되돌리지 않고 로그만 남긴다.
     */
    void notifyWithdrawn(Long memberId, OffsetDateTime withdrawnAt);
}
