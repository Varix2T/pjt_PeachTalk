package com.peachfive.peachtalk.user.repository;

import com.peachfive.peachtalk.user.entity.Member;
import com.peachfive.peachtalk.user.entity.MemberStatus;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

public interface MemberRepository extends JpaRepository<Member, Long> {

    // 가입·중복 확인: 탈퇴하지 않은 회원 중 같은 이메일·닉네임이 있는지
    // DB 부분 UNIQUE 인덱스와 같은 기준. status에는 MemberStatus.WITHDRAWN을 넘긴다
    boolean existsByEmailIgnoreCaseAndStatusNot(String email, MemberStatus status);

    boolean existsByNicknameAndStatusNot(String nickname, MemberStatus status);

    // 로그인: 탈퇴하지 않은 회원을 이메일로 찾는다
    Optional<Member> findByEmailIgnoreCaseAndStatusNot(String email, MemberStatus status);
}
