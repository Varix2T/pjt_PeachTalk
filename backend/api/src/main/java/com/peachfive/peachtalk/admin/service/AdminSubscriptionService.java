package com.peachfive.peachtalk.admin.service;

import com.peachfive.peachtalk.admin.dto.AdminPageResponse;
import com.peachfive.peachtalk.admin.dto.AdminPaymentResponse;
import com.peachfive.peachtalk.admin.dto.AdminSubscriptionResponse;
import com.peachfive.peachtalk.admin.repository.AdminPaymentQueryRepository;
import com.peachfive.peachtalk.admin.repository.AdminPaymentRefundQueryRepository;
import com.peachfive.peachtalk.admin.repository.AdminSubscriptionQueryRepository;
import com.peachfive.peachtalk.common.exception.BusinessException;
import com.peachfive.peachtalk.common.exception.ErrorCode;
import com.peachfive.peachtalk.subscription.entity.AutoRenewal;
import com.peachfive.peachtalk.subscription.entity.AutoRenewalStatus;
import com.peachfive.peachtalk.subscription.entity.Payment;
import com.peachfive.peachtalk.subscription.entity.PaymentRefund;
import com.peachfive.peachtalk.subscription.entity.PaymentRefundStatus;
import com.peachfive.peachtalk.subscription.entity.PaymentStatus;
import com.peachfive.peachtalk.user.entity.Member;
import com.peachfive.peachtalk.user.repository.MemberRepository;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

// 관리자 구독·결제 현황 조회 (S15P31C109-342). 읽기 전용이다: 환불·해지·플랜 변경은 하지 않는다 (환불 기록은 보여 주기만 한다, 387)
// 관리자인지는 여기서 보지 않는다. /api/admin/** 경로에서 SecurityConfig·AdminAccessInterceptor가 먼저 막는다 (329)
@Service
@Transactional(readOnly = true)
public class AdminSubscriptionService {

    private static final int MAX_SIZE = 100;
    private static final String INVALID_PAGE_MESSAGE = "page는 0 이상, size는 1~" + MAX_SIZE + " 사이로 보내 주세요.";

    private final AdminSubscriptionQueryRepository subscriptionRepository;
    private final AdminPaymentQueryRepository paymentRepository;
    private final AdminPaymentRefundQueryRepository refundRepository;
    private final MemberRepository memberRepository;

    public AdminSubscriptionService(AdminSubscriptionQueryRepository subscriptionRepository,
                                    AdminPaymentQueryRepository paymentRepository,
                                    AdminPaymentRefundQueryRepository refundRepository,
                                    MemberRepository memberRepository) {
        this.subscriptionRepository = subscriptionRepository;
        this.paymentRepository = paymentRepository;
        this.refundRepository = refundRepository;
        this.memberRepository = memberRepository;
    }

    // 유료 구독 계약 목록. 최근에 시작한 계약이 먼저 (id 내림차순)
    // status가 없으면 이용 중인 계약만(자동 갱신 중 + 해지 예약), 있으면 그 상태만 (ENDED로 끝난 계약도 볼 수 있다)
    public AdminPageResponse<AdminSubscriptionResponse> getSubscriptions(AutoRenewalStatus status, int page, int size) {
        Pageable pageable = newestFirst(page, size);
        Page<AutoRenewal> contracts = status == null
                ? subscriptionRepository.findByStatusNot(AutoRenewalStatus.ENDED, pageable)
                : subscriptionRepository.findByStatus(status, pageable);

        Map<Long, Member> members = findMembers(contracts.stream().map(AutoRenewal::getMemberId).toList());
        List<AdminSubscriptionResponse> items = contracts.stream()
                .map(contract -> AdminSubscriptionResponse.of(contract, members.get(contract.getMemberId())))
                .toList();
        return new AdminPageResponse<>(items, page, size, contracts.getTotalElements());
    }

    // 결제 목록. 최근에 만든 결제가 먼저 (id 내림차순)
    // status가 없으면 모든 상태 (주문만 만든 READY, 실패·취소 포함)
    // refundStatus가 있으면 환불이 그 상태인 결제만 (S15P31C109-387. status와 함께 주면 둘 다 맞는 결제)
    public AdminPageResponse<AdminPaymentResponse> getPayments(PaymentStatus status, PaymentRefundStatus refundStatus,
                                                               int page, int size) {
        Pageable pageable = newestFirst(page, size);
        Page<Payment> payments = findPayments(status, refundStatus, pageable);

        List<Long> paymentIds = payments.stream().map(Payment::getId).toList();
        Map<Long, Member> members = findMembers(payments.stream().map(Payment::getMemberId).toList());
        Map<Long, PaymentRefund> refunds = findRefunds(paymentIds);
        List<AdminPaymentResponse> items = payments.stream()
                .map(payment -> AdminPaymentResponse.of(payment, members.get(payment.getMemberId()),
                        refunds.get(payment.getId())))
                .toList();
        return new AdminPageResponse<>(items, page, size, payments.getTotalElements());
    }

    private Page<Payment> findPayments(PaymentStatus status, PaymentRefundStatus refundStatus, Pageable pageable) {
        if (refundStatus == null) {
            return status == null
                    ? paymentRepository.findAllBy(pageable)
                    : paymentRepository.findByStatus(status, pageable);
        }
        return status == null
                ? paymentRepository.findByRefundStatus(refundStatus, pageable)
                : paymentRepository.findByStatusAndRefundStatus(status, refundStatus, pageable);
    }

    // 이 쪽에 나온 결제의 환불을 한 번에 읽는다 (결제 하나에 환불은 최대 하나)
    private Map<Long, PaymentRefund> findRefunds(Collection<Long> paymentIds) {
        if (paymentIds.isEmpty()) {
            return Map.of();
        }
        return refundRepository.findByPaymentIdIn(paymentIds).stream()
                .collect(Collectors.toMap(PaymentRefund::getPaymentId, Function.identity()));
    }

    // page는 0부터, size는 1~100 (범위 밖이면 400, 잘라내지 않는다)
    private Pageable newestFirst(int page, int size) {
        if (page < 0 || size < 1 || size > MAX_SIZE) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, INVALID_PAGE_MESSAGE);
        }
        return PageRequest.of(page, size, Sort.by(Sort.Direction.DESC, "id"));
    }

    // 이 쪽에 나온 회원을 한 번에 읽는다 (행마다 따로 읽지 않는다)
    private Map<Long, Member> findMembers(Collection<Long> memberIds) {
        if (memberIds.isEmpty()) {
            return Map.of();
        }
        return memberRepository.findAllById(memberIds.stream().distinct().toList()).stream()
                .collect(Collectors.toMap(Member::getId, Function.identity()));
    }
}
