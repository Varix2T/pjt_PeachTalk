package com.peachfive.peachtalk.user.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

// 회원 탈퇴 요청 (Notion AUTH-7, POST /api/members/me/withdrawal, application/json)
// 비밀번호가 틀리면 400 PASSWORD_MISMATCH (형식 오류인 400 VALIDATION_FAILED와 구분)
public record WithdrawMemberRequest(
        // 본인 확인용 현재 비밀번호
        @NotBlank(message = "비밀번호를 입력해 주세요.")
        String password,

        // 유료 구독 중일 때만 의미가 있다. true가 아니면 409 ACTIVE_SUBSCRIPTION_NOT_CONFIRMED
        // Free 회원은 보내지 않아도 된다
        Boolean confirmActiveSubscription,

        // 탈퇴 사유 (선택). DB 컬럼 withdrawal_reason VARCHAR(200)과 맞춘다. 빈 문자열이면 저장하지 않는다
        @Size(max = 200, message = "탈퇴 사유는 200자 이하로 입력해 주세요.")
        String reason) {

    // null은 확인하지 않은 것으로 본다
    public boolean isActiveSubscriptionConfirmed() {
        return Boolean.TRUE.equals(confirmActiveSubscription);
    }

    // 요청이 로그에 찍혀도 비밀번호가 남지 않게 한다 (record 기본 toString은 모든 값을 보여 준다)
    @Override
    public String toString() {
        return "WithdrawMemberRequest[password=****, confirmActiveSubscription=" + confirmActiveSubscription
                + ", reason=" + reason + "]";
    }
}
