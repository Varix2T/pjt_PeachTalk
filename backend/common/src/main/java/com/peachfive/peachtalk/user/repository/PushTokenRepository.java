package com.peachfive.peachtalk.user.repository;

import com.peachfive.peachtalk.user.entity.PushToken;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

// 삭제 메서드는 부르는 쪽이 트랜잭션을 건다 (api는 서비스 @Transactional, batch는 커밋 뒤 REQUIRES_NEW)
public interface PushTokenRepository extends JpaRepository<PushToken, Long> {

    // 등록(upsert)·삭제: 토큰은 전체에서 하나뿐이다
    Optional<PushToken> findByToken(String token);

    // 배치 발송 잡: 회원의 기기 전부에 보낸다
    List<PushToken> findAllByMemberId(Long memberId);

    // 배치 발송 잡: FCM이 등록 해제됐다고 답한 토큰을 지운다
    void deleteAllByTokenIn(Collection<String> tokens);

    // 회원 탈퇴: 그 회원의 토큰을 모두 지운다
    void deleteAllByMemberId(Long memberId);
}
