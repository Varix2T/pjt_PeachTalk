package com.peachfive.peachtalk.user;

import static org.assertj.core.api.Assertions.assertThat;

import com.peachfive.peachtalk.user.entity.MemberImageType;
import org.junit.jupiter.api.Test;

// 회원 이미지 저장소 키 규칙: members/{memberId}/{종류}-{임의 8자}.{확장자}
class MemberImageTypeTest {

    @Test
    void profileKey_followsRule() {
        assertThat(MemberImageType.PROFILE.newKey(101L, "jpg"))
                .matches("members/101/profile-[0-9a-f]{8}\\.jpg");
    }

    @Test
    void backgroundKey_followsRule() {
        assertThat(MemberImageType.BACKGROUND.newKey(101L, "png"))
                .matches("members/101/background-[0-9a-f]{8}\\.png");
    }

    @Test
    void newKey_isDifferentEveryTime() {
        // 바꿀 때마다 새 주소가 되어야 앱·CDN 캐시에 옛 이미지가 남지 않는다
        assertThat(MemberImageType.PROFILE.newKey(101L, "jpg"))
                .isNotEqualTo(MemberImageType.PROFILE.newKey(101L, "jpg"));
    }
}
