package com.peachfive.peachtalk.user;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.peachfive.peachtalk.user.entity.Member;
import com.peachfive.peachtalk.user.entity.MemberImageType;
import com.peachfive.peachtalk.user.repository.MemberRepository;
import com.peachfive.peachtalk.user.service.MemberImageAccessPolicy;
import java.time.LocalDate;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

// 회원 이미지 접근 규칙: 본인의 지금 프로필·배경 이미지만 볼 수 있다 (S15P31C109-207)
// DB 없이 회원 조회만 가짜로 바꿔 확인한다
class MemberImageAccessPolicyTest {

    private static final Long MEMBER_ID = 101L;
    private static final String PROFILE_KEY = "members/101/profile-7f3a9c2e.jpg";
    private static final String BACKGROUND_KEY = "members/101/background-1b2c3d4e.png";

    private final MemberRepository memberRepository = mock(MemberRepository.class);
    private final MemberImageAccessPolicy policy = new MemberImageAccessPolicy(memberRepository);

    private Member member;

    @BeforeEach
    void setUp() {
        member = new Member("img@example.com", "hashed", "이미지", LocalDate.of(2001, 3, 14), null);
        member.changeImageKey(MemberImageType.PROFILE, PROFILE_KEY);
        member.changeImageKey(MemberImageType.BACKGROUND, BACKGROUND_KEY);
        when(memberRepository.findById(MEMBER_ID)).thenReturn(Optional.of(member));
    }

    @Test
    void supports_onlyMembersPath() {
        assertThat(policy.supports(PROFILE_KEY)).isTrue();
        assertThat(policy.supports("chat-audio/3/123.wav")).isFalse();
        assertThat(policy.supports("membersX/101/profile-7f3a9c2e.jpg")).isFalse();
        assertThat(policy.supports("characters/1/profile.png")).isFalse();
    }

    @Test
    void canRead_ownCurrentProfileAndBackground() {
        assertThat(policy.canRead(MEMBER_ID, PROFILE_KEY)).isTrue();
        assertThat(policy.canRead(MEMBER_ID, BACKGROUND_KEY)).isTrue();
    }

    @Test
    void canRead_otherMembersImage_isDenied() {
        assertThat(policy.canRead(MEMBER_ID, "members/202/profile-aaaa1111.jpg")).isFalse();
    }

    @Test
    void canRead_oldKeyAfterChange_isDenied() {
        member.changeImageKey(MemberImageType.PROFILE, "members/101/profile-99999999.jpg");

        assertThat(policy.canRead(MEMBER_ID, PROFILE_KEY)).isFalse();
    }

    @Test
    void canRead_afterImageRemoved_isDenied() {
        member.changeImageKey(MemberImageType.BACKGROUND, null);

        assertThat(policy.canRead(MEMBER_ID, BACKGROUND_KEY)).isFalse();
    }

    @Test
    void canRead_unknownMember_isDenied() {
        when(memberRepository.findById(999L)).thenReturn(Optional.empty());

        assertThat(policy.canRead(999L, PROFILE_KEY)).isFalse();
    }
}
