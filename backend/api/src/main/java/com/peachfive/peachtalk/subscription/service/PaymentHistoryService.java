package com.peachfive.peachtalk.subscription.service;

import com.peachfive.peachtalk.common.config.ClockConfig;
import com.peachfive.peachtalk.common.exception.BusinessException;
import com.peachfive.peachtalk.common.exception.ErrorCode;
import com.peachfive.peachtalk.subscription.dto.PaymentHistoryItem;
import com.peachfive.peachtalk.subscription.dto.PaymentHistoryResponse;
import com.peachfive.peachtalk.subscription.entity.Payment;
import com.peachfive.peachtalk.subscription.entity.PaymentRefund;
import com.peachfive.peachtalk.subscription.entity.PaymentRefundStatus;
import com.peachfive.peachtalk.subscription.entity.Plan;
import com.peachfive.peachtalk.subscription.repository.PaymentRefundRepository;
import com.peachfive.peachtalk.subscription.repository.PaymentRepository;
import com.peachfive.peachtalk.subscription.repository.PlanRepository;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Slice;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

// PAY-2 내 결제 내역 (S15P31C109-232)
// 이용 제한 회원(403) 확인은 컨트롤러에서 MemberAccessChecker로 한다
@Service
public class PaymentHistoryService {

    public static final int DEFAULT_PAGE = 0;
    public static final int DEFAULT_SIZE = 20;
    public static final int MAX_SIZE = 50;

    private static final String INVALID_PAGE_MESSAGE = "페이지 값이 올바르지 않습니다.";

    private final PaymentRepository paymentRepository;
    private final PlanRepository planRepository;
    private final PaymentRefundRepository paymentRefundRepository;

    public PaymentHistoryService(PaymentRepository paymentRepository, PlanRepository planRepository,
                                 PaymentRefundRepository paymentRefundRepository) {
        this.paymentRepository = paymentRepository;
        this.planRepository = planRepository;
        this.paymentRefundRepository = paymentRefundRepository;
    }

    // 승인된 결제만 승인 시각 최신순. page는 0부터, size는 1~50 (범위 밖이면 400, 잘라내지 않는다)
    // 플랜 이름은 이 페이지에 나온 플랜만 한 번에 읽는다 (판매 중지된 플랜도 이름이 나와야 해서 active 조건 없음)
    @Transactional(readOnly = true)
    public PaymentHistoryResponse getMyPayments(Long memberId, int page, int size) {
        if (page < 0 || size < 1 || size > MAX_SIZE) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, INVALID_PAGE_MESSAGE);
        }

        Slice<Payment> payments = paymentRepository.findApprovedByMemberId(memberId, PageRequest.of(page, size));

        Set<String> planCodes = payments.stream().map(Payment::getPlanCode).collect(Collectors.toSet());
        Map<String, Plan> plans = planRepository.findAllById(planCodes).stream()
                .collect(Collectors.toMap(Plan::getCode, Function.identity()));

        // 환불도 이 페이지의 결제 것만 한 번에 읽는다 (결제당 최대 하나, S15P31C109-385)
        List<Long> paymentIds = payments.stream().map(Payment::getId).toList();
        Map<Long, PaymentRefundStatus> refundStatuses = paymentIds.isEmpty() ? Map.of()
                : paymentRefundRepository.findByPaymentIdIn(paymentIds).stream()
                        .collect(Collectors.toMap(PaymentRefund::getPaymentId, PaymentRefund::getStatus));

        List<PaymentHistoryItem> items = payments.stream()
                .map(payment -> toItem(payment, plans.get(payment.getPlanCode()), refundStatuses.get(payment.getId())))
                .toList();
        return new PaymentHistoryResponse(items, page, size, payments.hasNext());
    }

    // plan은 없을 수 없다 (payments.plan_code가 plans를 참조하는 외래 키)
    // approvedAt: 승인된 결제는 항상 있다 (DB 제약 ck_payments_approved)
    //             앱에 내보내는 시각은 한국 시간(+09:00)으로 맞춘다 (SUB-2·회원 API와 같음, S15P31C109-285)
    //             DB에서 읽은 값은 UTC로 올 수 있다
    // refundStatus: 환불이 없으면 null
    private static PaymentHistoryItem toItem(Payment payment, Plan plan, PaymentRefundStatus refundStatus) {
        String type = payment.isFirstPayment() ? PaymentHistoryItem.TYPE_FIRST : PaymentHistoryItem.TYPE_RENEWAL;
        OffsetDateTime approvedAt = payment.getApprovedAt().atZoneSameInstant(ClockConfig.KST).toOffsetDateTime();
        return new PaymentHistoryItem(payment.getId(), PaymentOrderService.orderName(plan), payment.getPlanCode(),
                payment.getAmount(), type, approvedAt, card(payment), refundStatus);
    }

    // 결제에 카드 정보가 하나도 없으면 null (SUB-2의 card: null과 같은 방식)
    private static PaymentHistoryItem.Card card(Payment payment) {
        if (payment.getCardCompany() == null && payment.getCardMaskedNumber() == null) {
            return null;
        }
        return new PaymentHistoryItem.Card(payment.getCardCompany(), payment.getCardMaskedNumber());
    }
}
