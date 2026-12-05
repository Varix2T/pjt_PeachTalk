package com.peachfive.peachtalk.character;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.peachfive.peachtalk.character.repository.CharacterImageRepository;
import com.peachfive.peachtalk.character.service.CharacterImageAccessPolicy;
import org.junit.jupiter.api.Test;

// 캐릭터 사진 접근 규칙: gallery·background 경로만 맡고, DB에 등록된 키면 누구나 볼 수 있다 (S15P31C109-359)
// DB 없이 사진 조회만 가짜로 바꿔 확인한다
class CharacterImageAccessPolicyTest {

    private static final Long MEMBER_ID = 101L;
    private static final String GALLERY_KEY = "characters/3/gallery/7f3a9c2e.png";
    private static final String BACKGROUND_KEY = "characters/3/background/d40c9e11.png";

    private final CharacterImageRepository characterImageRepository = mock(CharacterImageRepository.class);
    private final CharacterImageAccessPolicy policy = new CharacterImageAccessPolicy(characterImageRepository);

    @Test
    void supports_onlyGalleryAndBackgroundPaths() {
        assertThat(policy.supports(GALLERY_KEY)).isTrue();
        assertThat(policy.supports(BACKGROUND_KEY)).isTrue();

        assertThat(policy.supports("members/101/profile-7f3a9c2e.jpg")).isFalse();
        assertThat(policy.supports("chat-audio/3/123.wav")).isFalse();
        assertThat(policy.supports("characters/3/photocards/a1b2c3d4.png")).isFalse(); // 포토카드는 별도 규칙
        assertThat(policy.supports("characters/abc/gallery/7f3a9c2e.png")).isFalse();  // 캐릭터 번호는 숫자
        assertThat(policy.supports("characters/gallery/7f3a9c2e.png")).isFalse();
        assertThat(policy.supports("xcharacters/3/gallery/7f3a9c2e.png")).isFalse();
    }

    @Test
    void canRead_registeredKey_isAllowed() {
        when(characterImageRepository.existsByImageKey(GALLERY_KEY)).thenReturn(true);

        assertThat(policy.canRead(MEMBER_ID, GALLERY_KEY)).isTrue();
    }

    @Test
    void canRead_unregisteredKey_isDenied() {
        when(characterImageRepository.existsByImageKey(BACKGROUND_KEY)).thenReturn(false);

        assertThat(policy.canRead(MEMBER_ID, BACKGROUND_KEY)).isFalse();
    }
}
