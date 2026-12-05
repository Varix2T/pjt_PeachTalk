package com.peachfive.peachtalk.user.repository;

import com.peachfive.peachtalk.user.entity.MemberConsent;
import org.springframework.data.jpa.repository.JpaRepository;

// 지금은 저장(save)만 쓰므로 기본 기능으로 충분하다
public interface MemberConsentRepository extends JpaRepository<MemberConsent, Long> {
}
