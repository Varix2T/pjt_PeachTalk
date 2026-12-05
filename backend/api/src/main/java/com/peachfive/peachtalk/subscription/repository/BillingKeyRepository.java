package com.peachfive.peachtalk.subscription.repository;

import com.peachfive.peachtalk.subscription.entity.BillingKey;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

public interface BillingKeyRepository extends JpaRepository<BillingKey, Long> {

    // 회원의 카드 전체, 최근 등록 순(id 내림차순). 카드 목록·탈퇴 시 카드 삭제에서 쓴다
    List<BillingKey> findAllByMemberIdOrderByIdDesc(Long memberId);

    // 내 카드 하나. 남의 카드면 비어 있다 (구독 시작의 저장 카드 결제·카드 삭제에서 쓴다)
    Optional<BillingKey> findByIdAndMemberId(Long id, Long memberId);
}
