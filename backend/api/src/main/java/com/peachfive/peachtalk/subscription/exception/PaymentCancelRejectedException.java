package com.peachfive.peachtalk.subscription.exception;

// 결제 채널이 결제 취소를 거절함 (취소할 수 없는 결제·금액, 없는 결제 등). 다시 요청해도 같은 결과다
// 복구 작업(S15P31C109-233)과 즉시 해지 환불(385) 안에서 받아 기록으로 바꾸므로 HTTP 응답 코드에 연결하지 않는다
// (즉시 해지는 환불 기록을 FAILED로 두고 200으로 응답한다)
// providerCode·providerMessage: 채널이 준 거절 사유. 결제 기록·로그에 남겨 사람이 확인한다
public class PaymentCancelRejectedException extends RuntimeException {

    private final String providerCode;
    private final String providerMessage;

    public PaymentCancelRejectedException(String providerCode, String providerMessage) {
        super("결제 취소 거절: " + providerCode);
        this.providerCode = providerCode;
        this.providerMessage = providerMessage;
    }

    public String getProviderCode() {
        return providerCode;
    }

    public String getProviderMessage() {
        return providerMessage;
    }
}
