package com.peachfive.peachtalk.admin.repository;

import com.peachfive.peachtalk.subscription.entity.AutoRenewal;
import com.peachfive.peachtalk.subscription.entity.AutoRenewalStatus;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.repository.Repository;

// 관리자 구독 현황 조회 전용 (S15P31C109-342). 조회만 한다
// 구독 기능의 AutoRenewalRepository는 "회원 한 명의 계약"을 다루는 조회뿐이라 전체 목록용을 따로 둔다
// "유료 구독" 한 건 = 자동 갱신 계약(auto_renewals) 한 행. 회원당 살아 있는 계약은 하나다
public interface AdminSubscriptionQueryRepository extends Repository<AutoRenewal, Long> {

    // 특정 상태의 계약
    Page<AutoRenewal> findByStatus(AutoRenewalStatus status, Pageable pageable);

    // 그 상태가 아닌 계약. ENDED를 넘겨 "이용 중(자동 갱신 중 + 해지 예약)"을 찾는 데 쓴다
    Page<AutoRenewal> findByStatusNot(AutoRenewalStatus status, Pageable pageable);
}
