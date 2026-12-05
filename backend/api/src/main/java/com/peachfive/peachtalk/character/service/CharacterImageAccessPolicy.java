package com.peachfive.peachtalk.character.service;

import com.peachfive.peachtalk.character.repository.CharacterImageRepository;
import com.peachfive.peachtalk.common.storage.ImageAccessPolicy;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

// 캐릭터 갤러리·배경 사진(characters/{캐릭터ID}/gallery|background/...)은 로그인한 회원 누구나 볼 수 있다 (S15P31C109-359)
// 단, 지금 character_images에 등록돼 있는 키만 허용한다
//  - 관리자가 지운 사진·교체 전 배경: DB에 없으므로 거부 (S3 파일이 아직 남아 있어도 못 본다)
//  - 키 안의 캐릭터 번호는 따로 해석하지 않는다 (DB에 있는 키인지만 본다)
// 맡는 경로를 gallery·background로 좁혀 둔다. 포토카드처럼 회원마다 볼 수 있는 사진이 다른 종류는 별도 규칙으로 추가한다
// 탈퇴·이용 제한 확인은 조회 API가 MemberAccessChecker로 먼저 한다
@Component
public class CharacterImageAccessPolicy implements ImageAccessPolicy {

    // 관리자 사진 등록이 만드는 키의 앞부분. 예) characters/3/gallery/7f3a9c2e.png
    private static final Pattern KEY_PREFIX = Pattern.compile("^characters/\\d+/(gallery|background)/");

    private final CharacterImageRepository characterImageRepository;

    public CharacterImageAccessPolicy(CharacterImageRepository characterImageRepository) {
        this.characterImageRepository = characterImageRepository;
    }

    @Override
    public boolean supports(String key) {
        return KEY_PREFIX.matcher(key).find();
    }

    @Override
    public boolean canRead(Long memberId, String key) {
        return characterImageRepository.existsByImageKey(key);
    }
}
