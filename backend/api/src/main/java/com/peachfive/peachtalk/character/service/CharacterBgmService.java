package com.peachfive.peachtalk.character.service;

import com.peachfive.peachtalk.character.entity.Character;
import com.peachfive.peachtalk.character.repository.CharacterRepository;
import com.peachfive.peachtalk.common.exception.BusinessException;
import com.peachfive.peachtalk.common.exception.ErrorCode;
import com.peachfive.peachtalk.common.security.MemberAccessChecker;
import com.peachfive.peachtalk.common.storage.ImageStorage;
import com.peachfive.peachtalk.common.storage.StoredImage;
import java.io.IOException;
import java.io.InputStream;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.stereotype.Service;

@Service
public class CharacterBgmService {
    // 작은 BGM만 제공한다. 메모리 사용량을 제한하고 Spring의 Resource Range 응답을 사용한다.
    static final int MAX_BYTES = 16 * 1024 * 1024;
    private final CharacterRepository characters;
    private final ImageStorage storage;
    private final MemberAccessChecker members;

    public CharacterBgmService(CharacterRepository characters, ImageStorage storage, MemberAccessChecker members) {
        this.characters = characters;
        this.storage = storage;
        this.members = members;
    }

    public ByteArrayResource read(Long memberId, Long characterId) {
        members.checkUsable(memberId);
        Character character = characters.findById(characterId)
                .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND));
        // 숨긴 캐릭터의 BGM은 내보내지 않는다 (S15P31C109-404)
        if (character.isHidden()) {
            throw new BusinessException(ErrorCode.CHARACTER_HIDDEN);
        }
        String key = character.getBgmStorageKey();
        // DB를 통한 다른 회원 파일·다른 캐릭터 파일 접근도 막는다.
        if (key == null || !key.matches("characters/" + characterId + "/bgm/[A-Za-z0-9_-]+\\.wav")) {
            throw new BusinessException(ErrorCode.NOT_FOUND);
        }
        StoredImage audio = storage.read(key).orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND));
        try (InputStream input = audio.content()) {
            if (audio.contentLength() > MAX_BYTES) throw new BusinessException(ErrorCode.SERVICE_UNAVAILABLE);
            byte[] bytes = input.readNBytes(MAX_BYTES + 1);
            if (bytes.length > MAX_BYTES || bytes.length < 12
                    || bytes[0] != 'R' || bytes[1] != 'I' || bytes[2] != 'F' || bytes[3] != 'F'
                    || bytes[8] != 'W' || bytes[9] != 'A' || bytes[10] != 'V' || bytes[11] != 'E') {
                throw new BusinessException(ErrorCode.SERVICE_UNAVAILABLE);
            }
            return new ByteArrayResource(bytes);
        } catch (IOException e) {
            throw new BusinessException(ErrorCode.SERVICE_UNAVAILABLE);
        }
    }
}
