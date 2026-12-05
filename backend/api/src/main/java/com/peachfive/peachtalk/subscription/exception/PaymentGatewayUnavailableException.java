package com.peachfive.peachtalk.subscription.exception;

import com.peachfive.peachtalk.common.exception.BusinessException;
import com.peachfive.peachtalk.common.exception.ErrorCode;

// 결제 채널 장애·연결 실패·시간 초과처럼 결과를 알 수 없음. 우리 쪽 설정·요청 오류도 여기에 포함한다
// 잡지 않고 두면 502 PG_UNAVAILABLE로 응답한다
// 결제였다면 실제로는 승인됐을 수 있으므로 결제를 FAILED로 바꾸지 말고 READY로 둔 뒤
// 나중에 PaymentGateway.findPaymentByOrderId로 확인한다
public class PaymentGatewayUnavailableException extends BusinessException {

    public PaymentGatewayUnavailableException() {
        super(ErrorCode.PG_UNAVAILABLE);
    }
}
