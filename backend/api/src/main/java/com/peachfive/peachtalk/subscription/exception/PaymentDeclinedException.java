package com.peachfive.peachtalk.subscription.exception;

import com.peachfive.peachtalk.common.exception.BusinessException;
import com.peachfive.peachtalk.common.exception.ErrorCode;

// 카드사가 결제·카드 등록을 거절함 (한도 초과, 정지 카드 등). 같은 카드로 다시 시도해도 안 된다
// 잡지 않고 두면 402 PAYMENT_FAILED로 응답한다 (앱에는 ErrorCode의 메시지만 나간다)
// providerCode·providerMessage: 채널이 준 거절 사유. Payment.fail(...)로 결제 기록에 남긴다
public class PaymentDeclinedException extends BusinessException {

    private final String providerCode;
    private final String providerMessage;

    public PaymentDeclinedException(String providerCode, String providerMessage) {
        super(ErrorCode.PAYMENT_FAILED);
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
